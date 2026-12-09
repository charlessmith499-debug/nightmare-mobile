#!/usr/bin/env python3
"""Experimental native source transform against the exact local-dream SDCPP pin.
Not applied to the shipping Android engine. No network or peer-supplied paths."""
from pathlib import Path
import sys
root=Path(sys.argv[1])
def edit(file, old, new):
    p=root/file
    s=p.read_text()
    if s.count(old)!=1:
        raise RuntimeError(f"{file}: expected one exact anchor, got {s.count(old)}")
    p.write_text(s.replace(old,new))
signature="""                        sd_audio_t** audio_out) {"""
# The existing fused path remains unchanged when the optional path is null.
edit("src/pipeline/generation.h",
"""                        sd_audio_t** audio_out);""",
"""                        sd_audio_t** audio_out, const char* sample_only_path = nullptr);
    bool duo_wan_decode(StableDiffusionGGML* sd, const sd_vid_gen_params_t* params,
                        const char* local_path, sd_image_t** frames, int* count);""")
edit("src/pipeline/video.cpp", '#include <cstdlib>', '#include <cstdlib>\n#include <cstdio>\n#include <cstdint>\n#include <memory>')
edit("src/pipeline/video.cpp", signature,
"""                        sd_audio_t** audio_out, const char* sample_only_path) {
        if (sample_only_path != nullptr &&
            (sd->version != VERSION_WAN2_2_TI2V || sd_vid_gen_params->hires.enabled)) {
            return false;
        }""")
edit("src/pipeline/video.cpp",
"""    bool generate_video(StableDiffusionGGML* sd,""",
"""    // This first experiment supports only Wan 2.2 TI2V, one latent batch.
    // Shapes are derived from the local engine, never accepted from the file.
    static std::vector<int64_t> duo_wan_shape(StableDiffusionGGML* sd, const GenerationRequest& request) {
        if (sd->version != VERSION_WAN2_2_TI2V || request.width < 256 ||
            request.height < 256 || request.width > 1024 || request.height > 1024 ||
            request.frames < 1 || request.frames > 121 || request.vae_scale_factor <= 0 ||
            request.width % request.vae_scale_factor || request.height % request.vae_scale_factor) return {};
        return {request.width / request.vae_scale_factor, request.height / request.vae_scale_factor,
                sd->video_frames_to_latent_frames(request.frames), sd->get_latent_channel(), 1};
    }
    static int64_t duo_wan_count(const std::vector<int64_t>& shape) {
        if (shape.size() != 5) return 0;
        int64_t n = 1;
        const int64_t limit = (512LL * 1024 * 1024 - 48) / 4;
        for (const auto d : shape) {
            if (d <= 0 || d > limit / n) return 0;
            n *= d;
        }
        return n;
    }
    static bool duo_wan_save(StableDiffusionGGML* sd, const GenerationRequest& request,
                             const sd::Tensor<float>& latent, const char* path) {
        const auto shape = duo_wan_shape(sd, request);
        const auto n = duo_wan_count(shape);
        if (n == 0 || latent.shape() != shape || latent.numel() != n) return false;
        for (int64_t i = 0; i < n; ++i) {
            if (!std::isfinite(latent.data()[i]) ||
                ((i % 65536 == 0) && sd->get_cancel_flag() == SD_CANCEL_ALL)) return false;
        }
        // The caller creates a private directory and chooses a new local path.
        // Exclusive create prevents clobbering existing artifacts.
        FILE* f = std::fopen(path, "wbx");
        if (!f) return false;
        const int64_t rank = 5;
        bool ok = std::fwrite(&rank, sizeof(rank), 1, f) == 1 &&
                  std::fwrite(shape.data(), sizeof(int64_t), shape.size(), f) == shape.size();
        for (int64_t i = 0; ok && i < n;) {
            if (sd->get_cancel_flag() == SD_CANCEL_ALL) { ok = false; break; }
            const size_t chunk = static_cast<size_t>(std::min<int64_t>(n-i, 65536));
            ok = std::fwrite(latent.data()+i, sizeof(float), chunk, f) == chunk;
            i += chunk;
        }
        if (std::fclose(f) != 0) ok = false;
        if (sd->get_cancel_flag() == SD_CANCEL_ALL) ok = false;
        if (!ok) std::remove(path);
        return ok;
    }
    bool duo_wan_decode(StableDiffusionGGML* sd, const sd_vid_gen_params_t* params,
                        const char* local_path, sd_image_t** frames, int* count) {
        if (!local_path || !frames || !count || sd->version != VERSION_WAN2_2_TI2V ||
            params->hires.enabled) return false;
        sd->reset_cancel_flag();
        GenerationRequest request(sd, params);
        const auto shape = duo_wan_shape(sd, request);
        const auto n = duo_wan_count(shape);
        if (n == 0) return false;
        std::unique_ptr<FILE, decltype(&std::fclose)> f(std::fopen(local_path, "rb"), &std::fclose);
        if (!f) return false;
        int64_t rank = 0;
        int64_t dims[5] = {};
        if (std::fread(&rank, sizeof(rank), 1, f.get()) != 1 || rank != 5 ||
            std::fread(dims, sizeof(int64_t), 5, f.get()) != 5 ||
            !std::equal(shape.begin(), shape.end(), dims)) return false;
        // Reject truncated/trailing files before allocating the native tensor.
        if (std::fseek(f.get(), 0, SEEK_END) != 0 || std::ftell(f.get()) != 48 + n * 4 ||
            std::fseek(f.get(), 48, SEEK_SET) != 0) return false;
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
"""        auto result = decode_video_outputs(sd, latent_upscale_enabled ? hires_request : request, final_latent, num_frames_out);""",
"""        if (sample_only_path != nullptr) {
            free_sd_audio(generated_audio);
            return duo_wan_save(sd, request, final_latent, sample_only_path);
        }
        auto result = decode_video_outputs(sd, latent_upscale_enabled ? hires_request : request, final_latent, num_frames_out);""")
declarations="""// Experimental local-path interfaces; the bridge must authenticate and validate
// the artifact before calling these. Not part of the Nightmare DiT plugin ABI.
SD_API bool duo_wan_sample_file(sd_ctx_t* sd_ctx, const sd_vid_gen_params_t* params, const char* local_path);
SD_API bool duo_wan_decode_file(sd_ctx_t* sd_ctx, const sd_vid_gen_params_t* params, const char* local_path,
                                sd_image_t** frames, int* count);

"""
edit("include/stable-diffusion.h","typedef struct upscaler_ctx_t upscaler_ctx_t;",declarations+"typedef struct upscaler_ctx_t upscaler_ctx_t;")
edit("src/stable-diffusion.cpp","SD_API void free_sd_images(sd_image_t* result_images, int num_images) {",
"""SD_API bool duo_wan_sample_file(sd_ctx_t* sd_ctx, const sd_vid_gen_params_t* params, const char* local_path) {
    if (!sd_ctx || !sd_ctx->sd || !params || !local_path) return false;
    StableDiffusionGGML::ExecutionScope execution(*sd_ctx->sd);
    return execution.ready && sd::pipeline::generate_video(sd_ctx->sd, params, nullptr, nullptr, nullptr, local_path);
}
SD_API bool duo_wan_decode_file(sd_ctx_t* sd_ctx, const sd_vid_gen_params_t* params, const char* local_path,
                                sd_image_t** frames, int* count) {
    if (frames) *frames = nullptr;
    if (count) *count = 0;
    if (!sd_ctx || !sd_ctx->sd || !params || !local_path || !frames || !count) return false;
    StableDiffusionGGML::ExecutionScope execution(*sd_ctx->sd);
    return execution.ready && sd::pipeline::duo_wan_decode(sd_ctx->sd, params, local_path, frames, count);
}

SD_API void free_sd_images(sd_image_t* result_images, int num_images) {""")
print("Applied experimental Wan sample/decode entry points")
