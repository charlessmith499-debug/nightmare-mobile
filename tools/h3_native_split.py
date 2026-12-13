#!/usr/bin/env python3
"""Experimental H3-only native split against the reconstructed ABI112 engine.

This transformation is deliberately excluded from the shipping patch series.
It retains the generated audio on the sampling device and exports only the
post-conditioning video tensor. The separate decode entry point currently
requires an initialized H3 context; a VAE-only context is a subsequent gate.
"""
from pathlib import Path
import sys

root = Path(sys.argv[1])
pending = {}


def edit(file, old, new):
    p = root / file
    text = pending.get(p, p.read_text())
    if text.count(old) != 1:
        raise RuntimeError(f"{file}: expected exactly one anchor, found {text.count(old)}")
    pending[p] = text.replace(old, new)


edit("src/pipeline/generation.h", "                        sd_audio_t** audio_out);",
     """                        sd_audio_t** audio_out, const char* h3_video_latent_path = nullptr);
    bool studio_h3_decode(StableDiffusionGGML* sd, const sd_vid_gen_params_t* params,
                          const char* local_path, sd_image_t** frames, int* count);""")

edit("src/pipeline/video.cpp", '#include <cstdlib>',
     '#include <cstdlib>\n#include <cstdio>\n#include <cstdint>\n#include <cmath>\n#include <memory>\n#include <cstring>')
edit("src/pipeline/video.cpp", "                        sd_audio_t** audio_out) {",
     """                        sd_audio_t** audio_out, const char* h3_video_latent_path) {
        if (h3_video_latent_path &&
            (!sd_version_is_minimax_h3(sd->version) || sd_vid_gen_params->hires.enabled)) {
            return false;
        }""")

edit("src/pipeline/video.cpp", "    bool generate_video(StableDiffusionGGML* sd,",
     """    // H3VLAT01: local little-endian int64 header (width,height,frames,fps,
    // W,H,T,C,B), followed by ggml-order float32 video values. No audio,
    // reference tensors, prompt, file paths or model weights in the artifact.
    static constexpr int64_t studio_h3_max_values = (128LL * 1024 * 1024 - 80) / 4;

    static std::vector<int64_t> studio_h3_shape(StableDiffusionGGML* sd,
                                                  const GenerationRequest& request) {
        if (!sd_version_is_minimax_h3(sd->version) ||
            request.width < 32 || request.height < 32 ||
            request.width > 2048 || request.height > 2048 ||
            request.frames < 22 || request.frames > 243 ||
            (request.frames - 5) % 17 != 0 || request.fps != 24 ||
            request.vae_scale_factor <= 0 ||
            request.width % request.vae_scale_factor ||
            request.height % request.vae_scale_factor || sd->get_latent_channel() != 24) return {};
        return {request.width / request.vae_scale_factor,
                request.height / request.vae_scale_factor,
                sd->video_frames_to_latent_frames(request.frames), 24, 1};
    }

    static int64_t studio_h3_count(const std::vector<int64_t>& shape) {
        if (shape.size() != 5) return 0;
        int64_t n = 1;
        for (const auto d : shape) {
            if (d <= 0 || d > studio_h3_max_values / n) return 0;
            n *= d;
        }
        return n;
    }

    static bool studio_h3_save(StableDiffusionGGML* sd, const GenerationRequest& request,
                               const sd::Tensor<float>& packed, const char* path) {
        const auto shape = studio_h3_shape(sd, request);
        const auto n = studio_h3_count(shape);
        if (!path || !n || packed.empty() || (packed.dim() != 4 && packed.dim() != 5) ||
            packed.shape()[0] != shape[0] || packed.shape()[1] != shape[1] ||
            packed.shape()[2] != shape[2] || packed.shape()[3] < shape[3] ||
            (packed.dim() == 5 && packed.shape()[4] != 1)) return false;
        // H3 stores its 24 video channels contiguously before the audio.
        // The upstream audio unpacker uses the same spatial*channel offset.
        // Write the prefix directly: never allocate a second video tensor on
        // the memory-constrained sampling phone.
        if (packed.numel() < n) return false;
        const float* video = packed.data();
        const int64_t meta[4] = {request.width, request.height, request.frames, request.fps};
        FILE* f = std::fopen(path, "wbx");
        if (!f) return false;
        bool ok = std::fwrite("H3VLAT01", 1, 8, f) == 8 &&
                  std::fwrite(meta, sizeof(int64_t), 4, f) == 4 &&
                  std::fwrite(shape.data(), sizeof(int64_t), 5, f) == 5;
        for (int64_t i = 0; ok && i < n;) {
            if (sd->get_cancel_flag() == SD_CANCEL_ALL) { ok = false; break; }
            const size_t chunk = static_cast<size_t>(std::min<int64_t>(n-i, 65536));
            for (size_t j = 0; j < chunk; ++j)
                if (!std::isfinite(video[i+j])) { ok = false; break; }
            if (ok) ok = std::fwrite(video+i, sizeof(float), chunk, f) == chunk;
            i += chunk;
        }
        if (std::fclose(f) != 0 || sd->get_cancel_flag() == SD_CANCEL_ALL) ok = false;
        if (!ok) std::remove(path);
        return ok;
    }

    bool studio_h3_decode(StableDiffusionGGML* sd, const sd_vid_gen_params_t* params,
                          const char* path, sd_image_t** frames, int* count) {
        if (!path || !frames || !count || !sd_version_is_minimax_h3(sd->version) ||
            params->hires.enabled) return false;
        sd->reset_cancel_flag();
        GenerationRequest request(sd, params);
        const auto shape = studio_h3_shape(sd, request);
        const auto n = studio_h3_count(shape);
        if (!n) return false;
        std::unique_ptr<FILE, decltype(&std::fclose)> f(std::fopen(path, "rb"), &std::fclose);
        if (!f) return false;
        char magic[8];
        int64_t meta[4] = {}, dims[5] = {};
        if (std::fread(magic, 1, 8, f.get()) != 8 || std::memcmp(magic, "H3VLAT01", 8) ||
            std::fread(meta, sizeof(int64_t), 4, f.get()) != 4 ||
            std::fread(dims, sizeof(int64_t), 5, f.get()) != 5 ||
            meta[0] != request.width || meta[1] != request.height ||
            meta[2] != request.frames || meta[3] != request.fps ||
            !std::equal(shape.begin(), shape.end(), dims)) return false;
        if (std::fseek(f.get(), 0, SEEK_END) || std::ftell(f.get()) != 80 + n*4 ||
            std::fseek(f.get(), 80, SEEK_SET)) return false;
        sd::Tensor<float> latent(shape);
        for (int64_t i = 0; i < n;) {
            if (sd->get_cancel_flag() == SD_CANCEL_ALL) return false;
            const size_t chunk = static_cast<size_t>(std::min<int64_t>(n-i, 65536));
            if (std::fread(latent.data()+i, sizeof(float), chunk, f.get()) != chunk) return false;
            for (size_t j = 0; j < chunk; ++j)
                if (!std::isfinite(latent.data()[i+j])) return false;
            i += chunk;
        }
        if (std::fgetc(f.get()) != EOF || std::ferror(f.get())) return false;
        f.reset();
        sd->vae_tiling_params = params->vae_tiling_params;
        sd->apply_circular_axes(params->circular_x, params->circular_y);
        auto result = decode_video_outputs(sd, request, latent, count);
        if (!result) return false;
        bool ok = *count == request.frames && sd->get_cancel_flag() != SD_CANCEL_ALL;
        for (int i = 0; ok && i < *count; ++i)
            ok = result[i].data && result[i].width == request.width && result[i].height == request.height;
        if (!ok) { free_sd_images(result, *count); *count = 0; return false; }
        *frames = result;
        return true;
    }

    bool generate_video(StableDiffusionGGML* sd,""")

edit("src/pipeline/video.cpp",
     "        auto result = decode_video_outputs(sd, latent_upscale_enabled ? hires_request : request, final_latent, num_frames_out);",
     """        if (h3_video_latent_path) {
            // Audio was decoded using the original H3 path above; preserve it.
            // This is after conditioning-frame removal and before video VAE.
            const bool ok = studio_h3_save(sd, request, final_latent, h3_video_latent_path);
            if (ok && audio_out) *audio_out = generated_audio;
            else free_sd_audio(generated_audio);
            return ok;
        }
        auto result = decode_video_outputs(sd, latent_upscale_enabled ? hires_request : request, final_latent, num_frames_out);""")

edit("include/stable-diffusion.h", "typedef struct upscaler_ctx_t upscaler_ctx_t;",
     """// Experimental H3 stage interfaces, private local file paths only.
SD_API bool studio_h3_sample_file(sd_ctx_t* ctx, const sd_vid_gen_params_t* params,
                                 const char* local_path, sd_audio_t** audio_out);
SD_API bool studio_h3_decode_file(sd_ctx_t* ctx, const sd_vid_gen_params_t* params,
                                 const char* local_path, sd_image_t** frames, int* count);
typedef struct upscaler_ctx_t upscaler_ctx_t;""")

edit("src/stable-diffusion.cpp", "SD_API void free_sd_images(sd_image_t* result_images, int num_images) {",
     """SD_API bool studio_h3_sample_file(sd_ctx_t* ctx, const sd_vid_gen_params_t* params,
                                 const char* local_path, sd_audio_t** audio_out) {
    if (audio_out) *audio_out = nullptr;
    if (!ctx || !ctx->sd || !params || !local_path) return false;
    StableDiffusionGGML::ExecutionScope execution(*ctx->sd);
    return execution.ready && sd::pipeline::generate_video(ctx->sd, params, nullptr, nullptr, audio_out, local_path);
}
SD_API bool studio_h3_decode_file(sd_ctx_t* ctx, const sd_vid_gen_params_t* params,
                                 const char* local_path, sd_image_t** frames, int* count) {
    if (frames) *frames = nullptr;
    if (count) *count = 0;
    if (!ctx || !ctx->sd || !params || !local_path || !frames || !count) return false;
    StableDiffusionGGML::ExecutionScope execution(*ctx->sd);
    return execution.ready && sd::pipeline::studio_h3_decode(ctx->sd, params, local_path, frames, count);
}

SD_API void free_sd_images(sd_image_t* result_images, int num_images) {""")

# All anchors must match before any source is changed.
for path, text in pending.items():
    path.write_text(text)
print("Applied experimental H3 video-latent split; runtime not verified")
