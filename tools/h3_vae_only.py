#!/usr/bin/env python3
"""Experimental VAE-only context for the H3 latent split. Apply after h3_native_split.py.
No changes to the production ABI or normal context initialization by default.
"""
from pathlib import Path
import sys

root = Path(sys.argv[1])
pending = {}
def edit(file, old, new):
    p = root / file
    text = pending.get(p, p.read_text())
    if text.count(old) != 1:
        raise RuntimeError(f"{file}: expected one anchor, found {text.count(old)}")
    pending[p] = text.replace(old, new)

edit("src/pipeline/diffusion_engine.h", "bool init(const sd_ctx_params_t* sd_ctx_params);",
     "bool init(const sd_ctx_params_t* sd_ctx_params, bool studio_h3_vae_only = false);")
edit("src/pipeline/diffusion_engine.cpp",
     "bool StableDiffusionGGML::init(const sd_ctx_params_t* sd_ctx_params) {",
     "bool StableDiffusionGGML::init(const sd_ctx_params_t* sd_ctx_params, bool studio_h3_vae_only) {")
edit("src/pipeline/diffusion_engine.cpp",
     """    version = model_loader.get_sd_version();
    if (version == VERSION_COUNT) {""",
     """    if (studio_h3_vae_only && (external_vae_is_invalid ||
        model_loader.get_tensor_storage_map().empty())) return false;
    // VAE-only weights need not contain a diffusion-model version signature.
    // The dedicated constructor selects H3; registered tensor validation
    // must still confirm every required H3 VAE tensor before use.
    version = studio_h3_vae_only ? VERSION_MINIMAX_H3 : model_loader.get_sd_version();
    if (version == VERSION_COUNT) {""")
edit("src/pipeline/diffusion_engine.cpp",
     """    diffusion_conv_direct = sd_ctx_params->diffusion_conv_direct;
    return apply_model_update(std::move(model_loader), std::move(configuration), all_runner_groups());""",
     """    if (studio_h3_vae_only) {
        if (!model_manager->set_loader(std::move(model_loader))) return false;
        config_ = std::move(configuration);
        apply_lora_immediately = false;
        model_manager->set_writable_mmap(false);
        model_manager->prepare_file_io();
        if (!build_vae_runners() || !first_stage_model || preview_vae || audio_vae_model)
            return false;
        if (!model_manager->validate_registered_tensors()) return false;
        if (model_manager->registered_params_size({ModelComponent::VAE}) == 0 ||
            model_manager->registered_params_size({ModelComponent::Conditioner, ModelComponent::Diffusion,
                                                   ModelComponent::HighNoiseDiffusion}) != 0) return false;
        LOG_INFO("Studio H3 VAE-only context ready (no diffusion or text runners)");
        return true;
    }
    diffusion_conv_direct = sd_ctx_params->diffusion_conv_direct;
    return apply_model_update(std::move(model_loader), std::move(configuration), all_runner_groups());""")

edit("include/stable-diffusion.h", "typedef struct upscaler_ctx_t upscaler_ctx_t;",
     """// Dedicated private experimental decoder handle; not interchangeable with sd_ctx_t.
typedef struct studio_h3_vae_ctx_t studio_h3_vae_ctx_t;
SD_API studio_h3_vae_ctx_t* studio_h3_vae_new(const char* vae_path, const char* backend,
                                              int threads, const char* max_vram);
SD_API bool studio_h3_vae_decode(studio_h3_vae_ctx_t* ctx, const sd_vid_gen_params_t* params,
                                 const char* local_path, sd_image_t** frames, int* count);
SD_API void studio_h3_vae_cancel(studio_h3_vae_ctx_t* ctx);
SD_API void studio_h3_vae_free(studio_h3_vae_ctx_t* ctx);
typedef struct upscaler_ctx_t upscaler_ctx_t;""")

edit("src/stable-diffusion.cpp",
     "SD_API void free_sd_images(sd_image_t* result_images, int num_images) {",
     """struct studio_h3_vae_ctx_t {
    std::unique_ptr<StableDiffusionGGML> engine;
};

SD_API studio_h3_vae_ctx_t* studio_h3_vae_new(const char* vae_path, const char* backend,
                                              int threads, const char* max_vram) {
    if (!vae_path || !*vae_path || !backend || threads < 1 || threads > 16) return nullptr;
    // No arbitrary remote backend placement or model paths. The caller selects
    // the local trusted VAE file and verifies the decoder/weight fingerprints.
    if (std::string(backend) != "CPU" && std::string(backend) != "Vulkan0") return nullptr;
    try {
        sd_ctx_params_t p;
        sd_ctx_params_init(&p);
        p.vae_path = vae_path;
        p.n_threads = threads;
        p.backend = backend;
        p.params_backend = "CPU";
        p.max_vram = max_vram;
        p.auto_fit = false;
        p.enable_mmap = true;
        p.eager_load = false;
        p.disable_prefetch = true;
        p.flash_attn = false; // H3 VAE runner has its own tested flash-attn policy.
        p.diffusion_flash_attn = false;
        auto handle = std::make_unique<studio_h3_vae_ctx_t>();
        handle->engine = std::make_unique<StableDiffusionGGML>();
        if (!handle->engine->init(&p, true)) return nullptr;
        return handle.release();
    } catch (...) { return nullptr; }
}

SD_API bool studio_h3_vae_decode(studio_h3_vae_ctx_t* ctx, const sd_vid_gen_params_t* params,
                                 const char* local_path, sd_image_t** frames, int* count) {
    if (frames) *frames = nullptr;
    if (count) *count = 0;
    if (!ctx || !ctx->engine || !params || !local_path || !frames || !count) return false;
    auto& engine = *ctx->engine;
    // Do not use generic ExecutionScope: its model refresh may reconstruct all
    // diffusion runners. Decoder is a one-shot local context.
    StableDiffusionGGML::ContextOperation operation(engine);
    if (!operation.acquired) return false;
    bool ok = false;
    try {
        ok = sd::pipeline::studio_h3_decode(&engine, params, local_path, frames, count);
    } catch (...) { ok = false; }
    engine.end_runners();
    return ok;
}

SD_API void studio_h3_vae_cancel(studio_h3_vae_ctx_t* ctx) {
    if (ctx && ctx->engine) ctx->engine->set_cancel_flag(SD_CANCEL_ALL);
}
SD_API void studio_h3_vae_free(studio_h3_vae_ctx_t* ctx) { delete ctx; }

SD_API void free_sd_images(sd_image_t* result_images, int num_images) {""")

# H3's temporal callback already blends its overlapping chunks. Avoid growing
# concat allocations and the final full-tensor crop by writing those same
# samples into one correctly sized output. Other VAEs retain their old path.
edit("src/model/vae/vae_tiling.hpp",
     "template <typename Fn>\ninline sd::Tensor<float> process_vae_temporal_tiles_blended(",
     """template <typename Fn>
inline sd::Tensor<float> process_h3_temporal_tiles_bounded(const sd::Tensor<float>& input,
                                                            const VAETemporalTilePlan& plan,
                                                            int64_t expected_frames,
                                                            Fn&& on_processing) {
    if (expected_frames <= 0) return {};
    sd::Tensor<float> output;
    int64_t written = 0;
    for (const auto& tile : plan.tiles) {
        auto input_tile = sd::ops::slice(input, 2, tile.start, tile.end);
        auto chunk = on_processing(input_tile, tile);
        if (chunk.empty() || chunk.dim() != 5 || chunk.shape()[2] <= 0) return {};
        if (output.empty()) {
            auto shape = chunk.shape();
            shape[2] = expected_frames;
            output = sd::Tensor<float>::zeros(std::move(shape));
        }
        for (size_t d = 0; d < 5; ++d) {
            if (d != 2 && chunk.shape()[d] != output.shape()[d]) return {};
        }
        const int64_t inner = chunk.shape()[0] * chunk.shape()[1];
        const int64_t frames = chunk.shape()[2];
        const int64_t outer = chunk.numel() / (inner * frames);
        const int64_t keep = std::min(frames, expected_frames - written);
        // Tensor order is W,H,T,C,B. Copy each channel/batch plane separately.
        // Do not skip later callbacks: their overlap and failure handling remain
        // identical to the original decoder even when the padded tail is cropped.
        for (int64_t o = 0; o < outer; ++o) {
            const int64_t src = o * frames * inner;
            const int64_t dst = (o * expected_frames + written) * inner;
            for (int64_t i = 0; i < keep * inner; ++i)
                output[dst + i] = chunk[src + i];
        }
        written += keep;
    }
    if (written != expected_frames) return {};
    return output;
}

template <typename Fn>
inline sd::Tensor<float> process_vae_temporal_tiles_blended(""")
edit("src/model/vae/minimax_h3_vae.hpp",
     """            GGML_ASSERT(plan.tiles.size() == static_cast<size_t>(num_chunks));
            auto result = process_vae_temporal_tiles(input, plan, [&](const sd::Tensor<float>& chunk, const VAETemporalTile& tile) {""",
     """            GGML_ASSERT(plan.tiles.size() == static_cast<size_t>(num_chunks));
            const int64_t expected_frames = std::max<int64_t>(1, ((x.shape()[2] - 2) / 5) * 17 + 5);
            auto result = process_h3_temporal_tiles_bounded(input, plan, expected_frames, [&](const sd::Tensor<float>& chunk, const VAETemporalTile& tile) {""")
edit("src/model/vae/minimax_h3_vae.hpp",
     """            int64_t expected_frames = input.shape()[2] <= 1 ? 1 : ((x.shape()[2] - 2) / 5) * 17 + 5;
            expected_frames         = std::max<int64_t>(1, expected_frames);
            if (result.shape()[2] > expected_frames) {
                result = sd::ops::slice(result, 2, 0, expected_frames);
            }
            return result;""",
     """            return result;""")

# Only the dedicated worker context omits encoder weights. The phone's
# ordinary H3 runner still needs the encoder for reference conditioning.
edit("src/pipeline/diffusion_engine.h",
     "bool build_vae_runners();",
     "bool build_vae_runners(bool studio_decode_only = false);")
edit("src/pipeline/diffusion_engine.cpp",
     "if (!build_vae_runners() || !first_stage_model || preview_vae || audio_vae_model)",
     "if (!build_vae_runners(true) || !first_stage_model || preview_vae || audio_vae_model)")
edit("src/pipeline/diffusion_engine.cpp",
     "bool StableDiffusionGGML::build_vae_runners() {",
     "bool StableDiffusionGGML::build_vae_runners(bool studio_decode_only) {")
edit("src/pipeline/diffusion_engine.cpp",
     "options.external_vae_is_invalid = external_vae_is_invalid;",
     """options.external_vae_is_invalid = external_vae_is_invalid;
    options.studio_decode_only = studio_decode_only;""")
edit("src/pipeline/model_builders.h",
     "bool external_vae_is_invalid = false;",
     """bool external_vae_is_invalid = false;
        bool studio_decode_only = false;""")
edit("src/pipeline/model_builders.cpp",
     """return std::make_shared<MiniMaxH3VAE::MiniMaxH3VideoVAERunner>(ctx.backends.runtime_backend(SDBackendModule::VAE),
                                                                               tensor_storage_map,
                                                                               "first_stage_model",
                                                                               weight_manager);""",
     """return std::make_shared<MiniMaxH3VAE::MiniMaxH3VideoVAERunner>(ctx.backends.runtime_backend(SDBackendModule::VAE),
                                                                               tensor_storage_map,
                                                                               "first_stage_model",
                                                                               weight_manager,
                                                                               options.studio_decode_only);""")
edit("src/model/vae/minimax_h3_vae.hpp",
     """        explicit MiniMaxH3VideoVAE(const MiniMaxH3VAEConfig& config)
            : single_frame(config.patch_size_t == 1), vit_decoder_2d(config.vit_decoder_2d) {
            blocks["encoder"]         = std::make_shared<Encoder>();
            blocks["quant_conv"]      = std::make_shared<Conv3d>(48,
                                                            48,
                                                            std::tuple{1, 1, 1});""",
     """        explicit MiniMaxH3VideoVAE(const MiniMaxH3VAEConfig& config, bool decode_only = false)
            : single_frame(config.patch_size_t == 1), vit_decoder_2d(config.vit_decoder_2d) {
            if (!decode_only) {
                blocks["encoder"] = std::make_shared<Encoder>();
                blocks["quant_conv"] = std::make_shared<Conv3d>(48, 48, std::tuple{1, 1, 1});
            }""")
edit("src/model/vae/minimax_h3_vae.hpp",
     "        MiniMaxH3VideoVAE model;",
     """        MiniMaxH3VideoVAE model;
        const bool studio_decode_only;""")
edit("src/model/vae/minimax_h3_vae.hpp",
     """std::shared_ptr<RunnerWeightManager> weight_manager = nullptr)
            : VAE(VERSION_MINIMAX_H3, backend, prefix, weight_manager),
              config(MiniMaxH3VAEConfig::detect_from_weights(tensor_storage_map, prefix)),
              model(config),""",
     """std::shared_ptr<RunnerWeightManager> weight_manager = nullptr,
                                bool decode_only = false)
            : VAE(VERSION_MINIMAX_H3, backend, prefix, weight_manager),
              config(MiniMaxH3VAEConfig::detect_from_weights(tensor_storage_map, prefix)),
              model(config, decode_only), studio_decode_only(decode_only),""")
edit("src/model/vae/minimax_h3_vae.hpp",
     """bool circular_y = false) override {
            auto input  = ensure_video_shape(x);""",
     """bool circular_y = false) override {
            if (studio_decode_only) return {};
            auto input  = ensure_video_shape(x);""")

# Restrict experimental tile settings to the decoder-only worker. Never alter
# reference encoding or normal phone decoding. The CLI's environment is set
# locally by the app, not by a remote peer. Default remains the original 16.
edit("src/model/vae/minimax_h3_vae.hpp",
     "#include <cmath>",
     "#include <cmath>\n#include <cstring>")
edit("src/model/vae/minimax_h3_vae.hpp",
     """        static sd_tiling_params_t h3_tiling(sd_tiling_params_t params) {
            params.enabled         = true;
            params.temporal_tiling = false;
            params.tile_size_x     = 16;
            params.tile_size_y     = 16;""",
     """        sd_tiling_params_t h3_tiling(sd_tiling_params_t params) const {
            int tile = 16;
            if (studio_decode_only) {
                const char* setting = std::getenv("STUDIO_H3_SPATIAL_TILE");
                if (setting && std::strcmp(setting, "12") == 0) tile = 12;
                if (setting && std::strcmp(setting, "8") == 0) tile = 8;
            }
            params.enabled         = true;
            params.temporal_tiling = false;
            params.rel_size_x      = studio_decode_only ? 0.f : params.rel_size_x;
            params.rel_size_y      = studio_decode_only ? 0.f : params.rel_size_y;
            params.tile_size_x     = tile;
            params.tile_size_y     = tile;""")

for path, text in pending.items():
    path.write_text(text)
print("Applied experimental H3 VAE-only context; no model/device validation claimed")
