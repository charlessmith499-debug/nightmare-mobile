#!/usr/bin/env python3
"""Experimental native rendezvous. Apply after h3_native_split.py and h3_vae_only.py.
A caller supplies a fresh, app-private directory. The same native sampling
invocation retains the original latent until remote decode succeeds or falls
back to the existing local VAE. This is not part of the shipping engine ABI.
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

edit("src/pipeline/generation.h",
     "sd_audio_t** audio_out, const char* h3_video_latent_path = nullptr);",
     "sd_audio_t** audio_out, const char* h3_video_latent_path = nullptr, const char* studio_handoff_dir = nullptr);")
edit("src/pipeline/video.cpp", "#include <cstring>",
     "#include <cstring>\n#include <chrono>\n#include <thread>\n#include <string>\n#include <sys/stat.h>")
edit("src/pipeline/video.cpp",
     "    bool studio_h3_decode(StableDiffusionGGML* sd,",
     """    // NMV1 contains exact RGB8 frames, never encoded video or peer paths.
    static sd_image_t* studio_h3_read_remote_frames(const std::string& path,
                                                   const GenerationRequest& req,
                                                   int* count) {
        std::unique_ptr<FILE, decltype(&std::fclose)> f(std::fopen(path.c_str(), "rb"), &std::fclose);
        if (!f) return nullptr;
        char magic[4];
        int32_t meta[4] = {};
        if (std::fread(magic, 1, 4, f.get()) != 4 || std::memcmp(magic, "NMV1", 4) ||
            std::fread(meta, sizeof(int32_t), 4, f.get()) != 4 ||
            meta[0] != req.width || meta[1] != req.height ||
            meta[2] != req.frames || meta[3] != req.fps) return nullptr;
        const int64_t stride = int64_t(req.width) * req.height * 3;
        const int64_t bytes = 20 + stride * req.frames;
        if (stride <= 0 || bytes > 512LL * 1024 * 1024 ||
            std::fseek(f.get(), 0, SEEK_END) || std::ftell(f.get()) != bytes ||
            std::fseek(f.get(), 20, SEEK_SET)) return nullptr;
        auto frames = static_cast<sd_image_t*>(std::calloc(req.frames, sizeof(sd_image_t)));
        if (!frames) return nullptr;
        for (int i = 0; i < req.frames; ++i) {
            auto& frame = frames[i];
            frame.width = req.width; frame.height = req.height; frame.channel = 3;
            frame.data = static_cast<uint8_t*>(std::malloc(static_cast<size_t>(stride)));
            if (!frame.data || std::fread(frame.data, 1, size_t(stride), f.get()) != size_t(stride)) {
                free_sd_images(frames, req.frames);
                return nullptr;
            }
        }
        if (count) *count = req.frames;
        return frames;
    }

    static sd_image_t* studio_h3_try_remote(StableDiffusionGGML* sd,
                                          const GenerationRequest& req,
                                          const sd::Tensor<float>& packed,
                                          const char* dir, int* count) {
        if (!dir || !*dir || sd->get_cancel_flag() == SD_CANCEL_ALL ||
            studio_h3_count(studio_h3_shape(sd, req)) == 0 ||
            20 + int64_t(req.width) * req.height * 3 * req.frames > 512LL * 1024 * 1024)
            return nullptr;
        const std::string root(dir);
        const std::string part = root + "/latent.part";
        const std::string latent = root + "/latent.h3";
        const std::string decision = root + "/decision";
        const std::string frames = root + "/frames.nmv";
        struct stat st{};
        if (::stat(root.c_str(), &st) != 0 || !S_ISDIR(st.st_mode)) return nullptr;
        // A fresh private directory is required. Publish only after full write.
        if (::stat(latent.c_str(), &st) == 0 || ::stat(decision.c_str(), &st) == 0 ||
            ::stat(frames.c_str(), &st) == 0) return nullptr;
        if (!studio_h3_save(sd, req, packed, part.c_str())) return nullptr;
        if (std::rename(part.c_str(), latent.c_str()) != 0) {
            std::remove(part.c_str());
            return nullptr;
        }
        LOG_INFO("Studio H3 video latent ready for paired VAE");
        const auto deadline = std::chrono::steady_clock::now() + std::chrono::minutes(17);
        while (std::chrono::steady_clock::now() < deadline &&
               sd->get_cancel_flag() != SD_CANCEL_ALL) {
            if (::stat(root.c_str(), &st) != 0) break;
            std::unique_ptr<FILE, decltype(&std::fclose)> f(std::fopen(decision.c_str(), "rb"), &std::fclose);
            if (f) {
                char message[16] = {};
                const auto size = std::fread(message, 1, sizeof(message)-1, f.get());
                if (size == 6 && !std::memcmp(message, "remote", 6)) {
                    auto result = studio_h3_read_remote_frames(frames, req, count);
                    if (result && sd->get_cancel_flag() != SD_CANCEL_ALL) {
                        LOG_INFO("Studio H3 paired VAE supplied verified-shape frames");
                        return result;
                    }
                    if (result) free_sd_images(result, req.frames);
                }
                break; // Explicit local, invalid result or failed response.
            }
            std::this_thread::sleep_for(std::chrono::milliseconds(200));
        }
        LOG_INFO("Studio H3 paired VAE unavailable; decoding retained latent locally");
        return nullptr;
    }

    bool studio_h3_decode(StableDiffusionGGML* sd,""")

edit("src/pipeline/video.cpp",
     "sd_audio_t** audio_out, const char* h3_video_latent_path) {",
     "sd_audio_t** audio_out, const char* h3_video_latent_path, const char* studio_handoff_dir) {")
edit("src/pipeline/video.cpp",
     "        auto result = decode_video_outputs(sd, latent_upscale_enabled ? hires_request : request, final_latent, num_frames_out);",
     """        sd_image_t* result = nullptr;
        const bool measure = studio_handoff_dir && !latent_upscale_enabled && sd_version_is_minimax_h3(sd->version);
        const std::string measure_root = measure ? studio_handoff_dir : "";
        struct stat local_marker{};
        const bool local_only = measure && ::stat((measure_root + "/prefer-local").c_str(), &local_marker) == 0;
        auto decode_start = std::chrono::steady_clock::now();
        if (measure && !local_only) {
            result = studio_h3_try_remote(sd, request, final_latent, studio_handoff_dir, num_frames_out);
        }
        const bool remote_decoded = result != nullptr;
        // No resampling on ordinary peer failure. Retain the original native
        // tensor and original audio until this decision has been resolved.
        if (!result && sd->get_cancel_flag() != SD_CANCEL_ALL) {
            decode_start = std::chrono::steady_clock::now();
            result = decode_video_outputs(sd, latent_upscale_enabled ? hires_request : request, final_latent, num_frames_out);
        }
        if (measure && result && sd->get_cancel_flag() != SD_CANCEL_ALL) {
            const auto ms = std::chrono::duration_cast<std::chrono::milliseconds>(
                std::chrono::steady_clock::now() - decode_start).count();
            const std::string path = measure_root + "/timing";
            const std::string part = path + ".part";
            if (FILE* f = std::fopen(part.c_str(), "wbx")) {
                const bool wrote = std::fprintf(f, "%s %lld\\n", remote_decoded ? "remote" : "local",
                    static_cast<long long>(std::max<int64_t>(1, ms))) > 0;
                if (std::fclose(f) == 0 && wrote) std::rename(part.c_str(), path.c_str());
                else std::remove(part.c_str());
            }
        }""")

edit("include/stable-diffusion.h", "typedef struct upscaler_ctx_t upscaler_ctx_t;",
     """// Experimental one-shot generation with app-owned local rendezvous.
SD_API bool studio_h3_generate_with_handoff(sd_ctx_t* ctx, const sd_vid_gen_params_t* params,
                                            const char* local_dir, sd_image_t** frames,
                                            int* count, sd_audio_t** audio_out);
typedef struct upscaler_ctx_t upscaler_ctx_t;""")
edit("src/stable-diffusion.cpp", "SD_API void free_sd_images(sd_image_t* result_images, int num_images) {",
     """SD_API bool studio_h3_generate_with_handoff(sd_ctx_t* ctx, const sd_vid_gen_params_t* params,
                                            const char* local_dir, sd_image_t** frames,
                                            int* count, sd_audio_t** audio_out) {
    if (frames) *frames = nullptr;
    if (count) *count = 0;
    if (audio_out) *audio_out = nullptr;
    if (!ctx || !ctx->sd || !params || !frames || !count) return false;
    StableDiffusionGGML::ExecutionScope execution(*ctx->sd);
    return execution.ready && sd::pipeline::generate_video(ctx->sd, params, frames, count,
                                                           audio_out, nullptr, local_dir);
}

SD_API void free_sd_images(sd_image_t* result_images, int num_images) {""")
for path,text in pending.items():
    path.write_text(text)
print("Applied experimental same-latent remote/local decode rendezvous")
