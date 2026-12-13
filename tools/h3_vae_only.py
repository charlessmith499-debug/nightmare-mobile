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

for path, text in pending.items():
    path.write_text(text)
print("Applied experimental H3 VAE-only context; no model/device validation claimed")
