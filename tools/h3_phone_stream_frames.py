#!/usr/bin/env python3
"""Return verified H3 handoff frames by file, then deliver using a single RGB buffer.
Apply after native handoff, VAE streaming, and ABI113 engine staging.
Both remote and local handoff decoding use file-backed output; ordinary
non-handoff native generation still returns an array.
"""
from pathlib import Path
import sys
root=Path(sys.argv[1])
sd=root/"3rdparty/stable-diffusion.cpp"
pending={}
def edit(p,old,new):
    s=pending.get(p,p.read_text())
    if s.count(old)!=1:
        raise RuntimeError(f"{p}: expected one anchor, got {s.count(old)}")
    pending[p]=s.replace(old,new)
video=sd/"src/pipeline/video.cpp"
engine=root/"dit/DitEngine.cpp"
header=sd/"include/studio_nmv_reader.hpp"
if header.exists(): raise RuntimeError("reader already staged")
pending[header]=(Path(__file__).parent/"h3-vae-runtime/studio_nmv_reader.hpp").read_text()
edit(video,"#include <sys/stat.h>",'#include <sys/stat.h>\n#include "../../include/studio_nmv_reader.hpp"')
s=video.read_text()
start=s.index("    static sd_image_t* studio_h3_read_remote_frames(")
end=s.index("    static sd_image_t* studio_h3_try_remote(",start)
edit(video,s[start:end],"")
edit(video,"static sd_image_t* studio_h3_try_remote(","static bool studio_h3_try_remote(")
# Limit pointer-to-bool replacements to the paired helper.
s=pending[video]
start=s.index("    static bool studio_h3_try_remote(")
end=s.index("    // Keep the original H3 float output",start)
old=s[start:end]
new=old.replace("return nullptr;","return false;").replace(
"""                    auto result = studio_h3_read_remote_frames(frames, req, count);
                    if (result && sd->get_cancel_flag() != SD_CANCEL_ALL) {
                        LOG_INFO("Studio H3 paired VAE supplied verified-shape frames");
                        return result;
                    }
                    if (result) free_sd_images(result, req.frames);""",
"""                    studio_nmv::Reader reader;
                    if (reader.open(frames.c_str(),req.width,req.height,req.frames,req.fps) &&
                        sd->get_cancel_flag() != SD_CANCEL_ALL) {
                        if (count) *count=req.frames;
                        LOG_INFO("Studio H3 paired VAE supplied verified-shape frame file");
                        return true;
                    }""")
if "studio_h3_read_remote_frames" in new: raise RuntimeError("paired frame replacement failed")
edit(video,old,new)
edit(video,
"""        if (measure && !local_only) {
            result = studio_h3_try_remote(sd, request, final_latent, studio_handoff_dir, num_frames_out);
        }
        const bool remote_decoded = result != nullptr;""",
"""        const bool remote_decoded = measure && !local_only && frames_out && num_frames_out &&
            studio_h3_try_remote(sd, request, final_latent, studio_handoff_dir, num_frames_out);""")
edit(video,"if (!result && sd->get_cancel_flag() != SD_CANCEL_ALL) {",
           """bool local_file_decoded = false;
        if (!remote_decoded && measure && frames_out && num_frames_out &&
            sd->get_cancel_flag() != SD_CANCEL_ALL) {
            decode_start = std::chrono::steady_clock::now();
            // Keep local and peer files distinct: a late peer write must not
            // overwrite a verified local result.
            const std::string local_frames = measure_root + "/local-frames.nmv";
            if (studio_h3_write_nmv(sd, request, final_latent, local_frames.c_str())) {
                studio_nmv::Reader reader;
                local_file_decoded = reader.open(local_frames.c_str(),request.width,request.height,request.frames,request.fps);
            }
            if (local_file_decoded) {
                *num_frames_out = request.frames;
                LOG_INFO("Studio H3 local VAE supplied file-backed frames");
            } else {
                std::remove(local_frames.c_str());
            }
        }
        if (!remote_decoded && !local_file_decoded && !result && sd->get_cancel_flag() != SD_CANCEL_ALL) {""")
edit(video,"if (measure && result && sd->get_cancel_flag() != SD_CANCEL_ALL) {",
           "if (measure && (result || remote_decoded || local_file_decoded) && sd->get_cancel_flag() != SD_CANCEL_ALL) {")
edit(video,
"""        if (result == nullptr) {
            free_sd_audio(generated_audio);
            return false;
        }""",
"""        if ((!result && !remote_decoded && !local_file_decoded) || sd->get_cancel_flag() == SD_CANCEL_ALL) {
            if (result) free_sd_images(result, num_frames_out ? *num_frames_out : 0);
            free_sd_audio(generated_audio);
            return false;
        }""")
# On file-backed success, the existing end of generate_video sets frames_out=nullptr
# and returns the original audio; the plugin interprets the sentinel only when
# the call explicitly supplied a private handoff directory.
edit(sd/"include/stable-diffusion.h",
     "// Experimental one-shot generation with app-owned local rendezvous.",
     """// Experimental one-shot generation with app-owned local rendezvous.
 // On file-backed handoff success, frames==NULL and count>0; read local-frames.nmv or frames.nmv
 // in the rendezvous directory. Audio is returned as usual.""")
edit(engine,'#include "stable-diffusion.h"',
            '#include "stable-diffusion.h"\n#include "../3rdparty/stable-diffusion.cpp/include/studio_nmv_reader.hpp"')
edit(engine,
"""  if (!ok || frame_count < 1 || !frames) {""",
"""  const bool paired_file = ok && !cancelled && frame_count > 0 && !frames &&
      params->studio_handoff_dir && params->studio_handoff_dir[0];
  if (!ok || cancelled || frame_count < 1 || (!frames && !paired_file)) {""")
edit(engine,
"""  bool delivered = true;
  std::vector<uint8_t> rgb;
  for (int i = 0; i < frame_count && delivered; ++i) {""",
"""  if (paired_file) {
    // The original audio callback above has already completed. Keep the same
    // frame indices, count, dimensions and RGB bytes as the array path.
    studio_nmv::Reader reader;
    const std::string root = params->studio_handoff_dir;
    const std::string local_path = root + "/local-frames.nmv";
    const std::string path = root + "/frames.nmv";
    if (!reader.open(local_path.c_str(),gen.width,gen.height,frame_count,gen.fps) &&
        !reader.open(path.c_str(),gen.width,gen.height,frame_count,gen.fps)) {
      ctx->last_error = "invalid paired video frame file";
      return false;
    }
    std::vector<uint8_t> rgb;
    try {
      for (int i=0;i<frame_count;++i) {
        if (!reader.read(rgb) ||
            !on_frame(i,frame_count,rgb.data(),gen.width,gen.height,user_data)) {
          ctx->last_error = "paired frame delivery stopped";
          return false;
        }
      }
    } catch (...) {
      ctx->last_error = "paired frame buffer allocation or delivery failed";
      return false;
    }
    return true;
  }
  bool delivered = true;
  std::vector<uint8_t> rgb;
  for (int i = 0; i < frame_count && delivered; ++i) {""")
# Graph-cut caching normally uses a direct device copy (dit/051). Its
# view/non-contiguous fallback in dit/064 instead allocates a host staging
# buffer the size of the entire activation. Preserve the same byte ranges
# and copy order, using the same 2 MiB staging limit as the RPC transport.
# This does not change graph boundaries, precision, attention or sampling.
copy_source=(Path(__file__).parent/"h3-vae-runtime/studio_bounded_copy.hpp").read_text()
pending[sd/"src/core/studio_bounded_copy.hpp"]=copy_source
pending[sd/"ggml/src/studio_bounded_copy.hpp"]=copy_source
edit(sd/"src/core/runner_cache.cpp",
     '#include "core/runner_cache.h"',
     '#include "core/runner_cache.h"\n#include "core/studio_bounded_copy.hpp"')
edit(sd/"src/core/runner_cache.cpp",
     """            std::vector<uint8_t> data(ggml_nbytes(source));
            ggml_backend_tensor_get(source, data.data(), 0, data.size());
            ggml_backend_tensor_set(tensor, data.data(), 0, data.size());""",
     """            studio_h3::bounded_copy(ggml_nbytes(source),
                [&](void* data,size_t offset,size_t bytes){ggml_backend_tensor_get(source,data,offset,bytes);},
                [&](const void* data,size_t offset,size_t bytes){ggml_backend_tensor_set(tensor,data,offset,bytes);});""")
# Preserve direct native copies and existing host fast paths. Only the
# incompatible nonhost fallback in an explicit Studio RPC launch needs
# bounded host staging; upstream currently mallocs the entire tensor.
edit(sd/"ggml/src/ggml-backend.cpp",
     '#include "ggml-backend-impl.h"',
     '#include "ggml-backend-impl.h"\n#include "studio_bounded_copy.hpp"')
edit(sd/"ggml/src/ggml-backend.cpp",
     """        size_t nbytes = ggml_nbytes(src);
        void * data = malloc(nbytes);
        ggml_backend_tensor_get(src, data, 0, nbytes);
        ggml_backend_tensor_set(dst, data, 0, nbytes);
        free(data);""",
     """        size_t nbytes = ggml_nbytes(src);
        if (getenv("NM_STUDIO_H3_RPC") != nullptr) {
            studio_h3::bounded_copy(nbytes,
                [&](void* data,size_t offset,size_t bytes){ggml_backend_tensor_get(src,data,offset,bytes);},
                [&](const void* data,size_t offset,size_t bytes){ggml_backend_tensor_set(dst,data,offset,bytes);});
        } else {
            void * data = malloc(nbytes);
            ggml_backend_tensor_get(src, data, 0, nbytes);
            ggml_backend_tensor_set(dst, data, 0, nbytes);
            free(data);
        }""")
# Separate publishing the sampled video latent from waiting for the tablet.
# The phone can decode audio while the paired worker decodes video. Preserve
# the original packed tensor until audio extraction and local fallback end.
edit(video,
     """    static bool studio_h3_try_remote(StableDiffusionGGML* sd,
                                          const GenerationRequest& req,
                                          const sd::Tensor<float>& packed,
                                          const char* dir, int* count) {""",
     """    static bool studio_h3_publish_remote(StableDiffusionGGML* sd,
                                          const GenerationRequest& req,
                                          const sd::Tensor<float>& packed,
                                          const char* dir) {""")
edit(video,
     """        LOG_INFO("Studio H3 video latent ready for paired VAE");
        const auto deadline = std::chrono::steady_clock::now() + std::chrono::minutes(17);
        while""",
     """        LOG_INFO("Studio H3 video latent ready for paired VAE");
        return true;
    }

    static bool studio_h3_wait_remote(StableDiffusionGGML* sd,
                                      const GenerationRequest& req, const char* dir,
                                      std::chrono::steady_clock::time_point start, int* count) {
        const std::string root(dir);
        const std::string decision = root + "/decision";
        const std::string frames = root + "/frames.nmv";
        struct stat st{};
        const auto deadline = start + std::chrono::minutes(17);
        while""")
edit(video,
     """        sd_audio_t* generated_audio = nullptr;""",
     """        const bool measure = studio_handoff_dir && !h3_video_latent_path &&
            !latent_upscale_enabled && sd_version_is_minimax_h3(sd->version);
        const std::string measure_root = measure ? studio_handoff_dir : "";
        struct stat local_marker{};
        const bool local_only = measure && ::stat((measure_root + "/prefer-local").c_str(), &local_marker) == 0;
        auto decode_start = std::chrono::steady_clock::now();
        bool published = false;
        if (measure && !local_only && frames_out && num_frames_out &&
            sd->get_cancel_flag() != SD_CANCEL_ALL) {
            try {
                // Apply exactly the same conditioning-frame removal as the
                // later local path. Audio extraction still reads the original.
                if (latents.video_conditioning_frame_count > 0 || latents.ref_image_num > 0) {
                    auto video = latents.video_conditioning_frame_count > 0
                        ? sd::ops::slice(final_latent, 2, 0, latents.video_target_frame_count > 0
                            ? latents.video_target_frame_count
                            : final_latent.shape()[2] - latents.video_conditioning_frame_count)
                        : sd::ops::slice(final_latent, 2, latents.ref_image_num, final_latent.shape()[2]);
                    if (latents.video_conditioning_frame_count > 0 && latents.ref_image_num > 0)
                        video = sd::ops::slice(video, 2, latents.ref_image_num, video.shape()[2]);
                    published = studio_h3_publish_remote(sd, request, video, studio_handoff_dir);
                } else {
                    published = studio_h3_publish_remote(sd, request, final_latent, studio_handoff_dir);
                }
            } catch (...) {
                LOG_WARN("Studio H3 early latent handoff failed; retaining local fallback");
            }
            if (published) LOG_INFO("Studio H3 paired VAE may overlap phone audio decoding");
        }

        sd_audio_t* generated_audio = nullptr;""")
edit(video,
     """        const bool measure = studio_handoff_dir && !latent_upscale_enabled && sd_version_is_minimax_h3(sd->version);
        const std::string measure_root = measure ? studio_handoff_dir : "";
        struct stat local_marker{};
        const bool local_only = measure && ::stat((measure_root + "/prefer-local").c_str(), &local_marker) == 0;
        auto decode_start = std::chrono::steady_clock::now();
        const bool remote_decoded = measure && !local_only && frames_out && num_frames_out &&
            studio_h3_try_remote(sd, request, final_latent, studio_handoff_dir, num_frames_out);""",
     """        if (!published && measure && !local_only && frames_out && num_frames_out) {
            decode_start = std::chrono::steady_clock::now();
            published = studio_h3_publish_remote(sd, request, final_latent, studio_handoff_dir);
        }
        const bool remote_decoded = published &&
            studio_h3_wait_remote(sd, request, studio_handoff_dir, decode_start, num_frames_out);""")
# H3's temporal decoder used repeated whole-output concatenations, followed
# by another full-tensor crop. Keep the same tile plan, padding, overlap
# weights and final frame count, but assemble the result directly.
vae=sd/"src/model/vae/minimax_h3_vae.hpp"
edit(vae,
     """            auto result = process_vae_temporal_tiles(input, plan, [&](const sd::Tensor<float>& chunk, const VAETemporalTile& tile) {
                auto decoded = VAE::decode(n_threads,""",
     """            const int64_t expected_frames = std::max<int64_t>(1, ((x.shape()[2] - 2) / 5) * 17 + 5);
            sd::Tensor<float> result;
            int64_t written = 0;
            for (const auto& tile : plan.tiles) {
                auto chunk = sd::ops::slice(input, 2, tile.start, tile.end);
                auto decoded = VAE::decode(n_threads,""")
edit(vae,
     """                return first;
            });
            if (result.empty()) {
                return {};
            }

            int64_t expected_frames = input.shape()[2] <= 1 ? 1 : ((x.shape()[2] - 2) / 5) * 17 + 5;
            expected_frames         = std::max<int64_t>(1, expected_frames);
            if (result.shape()[2] > expected_frames) {
                result = sd::ops::slice(result, 2, 0, expected_frames);
            }
            return result;""",
     """                if (first.empty() || first.dim() < 3) return {};
                if (result.empty()) {
                    auto shape = first.shape();
                    shape[2] = expected_frames;
                    result = sd::Tensor<float>(std::move(shape));
                }
                auto shape = first.shape();
                shape[2] = expected_frames;
                if (shape != result.shape()) return {};
                const int64_t take = std::min<int64_t>(first.shape()[2], expected_frames - written);
                if (take > 0) {
                    if (take != first.shape()[2])
                        first = sd::ops::slice(first, 2, 0, take);
                    sd::ops::slice_assign(&result, 2, written, written + take, first);
                    written += take;
                }
            }
            // Preserve the old behavior for an unexpectedly short decode.
            if (written == 0) return {};
            if (written < expected_frames)
                result = sd::ops::slice(result, 2, 0, written);
            return result;""")
# Stream each finalized temporal tile directly into the RGB writer, using
# the same implementation as ordinary array decode. No change to model
# math or to the overlap algorithm; the sink only changes output storage.
tile_header=sd/"src/model/vae/studio_h3_tile_output.hpp"
if tile_header.exists(): raise RuntimeError("tile output header already staged")
pending[tile_header]=(Path(__file__).parent/"h3-vae-runtime/studio_h3_tile_output.hpp").read_text()
edit(vae, "#include <cstdlib>", '#include <cstdlib>\n#include <functional>\n#include "studio_h3_tile_output.hpp"')
edit(vae,
     """                                 bool silent       = false) override {
            auto input  = ensure_video_shape(x);
            auto tiling = h3_tiling(tiling_params);""",
     """                                 bool silent       = false) override {
            return decode_tiles(n_threads, x, tiling_params, decode_video,
                                circular_x, circular_y, silent, {}, nullptr);
        }

        using TileSink = std::function<bool(const sd::Tensor<float>&, int64_t)>;

        bool decode_to_sink(int n_threads, const sd::Tensor<float>& x,
                            sd_tiling_params_t tiling_params, bool circular_x,
                            bool circular_y, const TileSink& sink) {
            bool complete = false;
            if (!sink || x.empty() || x.dim() != 5 || x.shape()[2] <= 1) return false;
            decode_tiles(n_threads, x, tiling_params, true, circular_x, circular_y,
                         false, sink, &complete);
            return complete;
        }

        sd::Tensor<float> decode_tiles(int n_threads, const sd::Tensor<float>& x,
                                      sd_tiling_params_t tiling_params, bool decode_video,
                                      bool circular_x, bool circular_y, bool silent,
                                      const TileSink& sink, bool* complete) {
            auto input  = ensure_video_shape(x);
            auto tiling = h3_tiling(tiling_params);""")
edit(vae,
     """                if (first.empty() || first.dim() < 3) return {};
                if (result.empty()) {""",
     """                if (first.empty() || first.dim() < 3) return {};
                if (sink) {
                    if (!studio_h3::emit_tile(first.shape()[2], expected_frames, written,
                        [&](int64_t take) { return sink(first, take); })) return {};
                    continue;
                }
                if (result.empty()) {""")
edit(vae,
     """            // Preserve the old behavior for an unexpectedly short decode.
            if (written == 0) return {};""",
     """            if (sink) {
                if (complete) *complete = written == expected_frames;
                return {};
            }
            // Preserve the old behavior for an unexpectedly short decode.
            if (written == 0) return {};""")
edit(video, '#include "model/vae/vae.hpp"', '#include "model/vae/vae.hpp"\n#include "model/vae/minimax_h3_vae.hpp"')
edit(video,
     """        auto vid = latent.shape()[3] > sd->get_latent_channel()
            ? sd->decode_first_stage(sd::ops::slice(latent, 3, 0, sd->get_latent_channel()), true)
            : sd->decode_first_stage(latent, true);
        if (vid.empty() || vid.dim() < 4 || vid.shape()[0] != req.width ||
            vid.shape()[1] != req.height || vid.shape()[2] < req.frames ||
            vid.shape()[3] != 3 || sd->get_cancel_flag() == SD_CANCEL_ALL) return false;""",
     """        if (sd->get_cancel_flag() == SD_CANCEL_ALL) return false;
        auto runner = std::dynamic_pointer_cast<MiniMaxH3VAE::MiniMaxH3VideoVAERunner>(sd->first_stage_model);
        if (!runner) return false;""")
edit(video,
     """            for (int i=0; ok && i<req.frames; ++i) {
                if (sd->get_cancel_flag()==SD_CANCEL_ALL) { ok=false; break; }
                auto image = tensor_to_sd_image(vid,i);
                std::unique_ptr<uint8_t,decltype(&std::free)> pixels(image.data,&std::free);
                ok = pixels && image.width==uint32_t(req.width) &&
                    image.height==uint32_t(req.height) && image.channel==3 &&
                    std::fwrite(pixels.get(),1,size_t(stride),f)==size_t(stride);
            }""",
     """            int64_t emitted = 0;
            bool io_failed = false;
            auto sink = [&](const sd::Tensor<float>& tile, int64_t count) {
                if (tile.dim() < 4 || tile.shape()[0] != req.width ||
                    tile.shape()[1] != req.height || tile.shape()[3] != 3 ||
                    count < 0 || count > tile.shape()[2]) return false;
                for (int64_t i=0; i<count && emitted<req.frames; ++i) {
                    if (sd->get_cancel_flag()==SD_CANCEL_ALL) return false;
                    auto image = tensor_to_sd_image(tile,static_cast<int>(i));
                    std::unique_ptr<uint8_t,decltype(&std::free)> pixels(image.data,&std::free);
                    if (!pixels || image.width!=uint32_t(req.width) ||
                        image.height!=uint32_t(req.height) || image.channel!=3 ||
                        std::fwrite(pixels.get(),1,size_t(stride),f)!=size_t(stride)) {
                        io_failed = true;
                        return false;
                    }
                    ++emitted;
                }
                return true;
            };
            if (ok) {
                auto normalized = latent.shape()[3] > sd->get_latent_channel()
                    ? runner->diffusion_to_vae_latents(sd::ops::slice(latent, 3, 0, sd->get_latent_channel()))
                    : runner->diffusion_to_vae_latents(latent);
                ok = runner->decode_to_sink(sd->n_threads, normalized, sd->vae_tiling_params,
                                             sd->circular_x, sd->circular_y, sink) &&
                     emitted == req.frames;
                if (ok) LOG_INFO("Studio H3 streamed %lld finalized VAE frames", (long long)emitted);
                // Recover only from a model/geometry failure, not a failed
                // output write or cancellation. The original decoder retains
                // its retry tiling and the same latent; no diffusion rerun.
                if (!ok && !io_failed && sd->get_cancel_flag()!=SD_CANCEL_ALL &&
                    std::fseek(f,20,SEEK_SET)==0) {
                    emitted = 0;
                    LOG_WARN("Studio H3 tile output unavailable; retrying original VAE");
                    auto vid = latent.shape()[3] > sd->get_latent_channel()
                        ? sd->decode_first_stage(sd::ops::slice(latent,3,0,sd->get_latent_channel()),true)
                        : sd->decode_first_stage(latent,true);
                    ok = !vid.empty() && vid.dim()>=4 && vid.shape()[2]>=req.frames &&
                         sink(vid,req.frames) && emitted==req.frames;
                }
            }""")
# Keep exact diffusion math and the existing overlapped weight preloading.
# Measure its critical path rather than guessing whether another offload
# or larger residency budget is faster on the physical devices.
runner=sd/"src/core/ggml_runner.cpp"
edit(runner,
     """    std::optional<Tensor<float>> output = Tensor<float>();
    for (size_t index = 0; index < plan.segments.size(); ++index) {""",
     """    std::optional<Tensor<float>> output = Tensor<float>();
    int64_t studio_weight_us = 0, studio_exec_us = 0, studio_capture_us = 0;
    size_t studio_preload_attempts = 0, studio_preload_successes = 0;
    const int64_t studio_start = ggml_time_us();
    for (size_t index = 0; index < plan.segments.size(); ++index) {""")
edit(runner,
     """        if (!weights.segment_start(index, ensure_capacity)) {
            return fail_segment("weight preparation");
        }""",
     """        const int64_t studio_weight_start = ggml_time_us();
        if (!weights.segment_start(index, ensure_capacity)) {
            return fail_segment("weight preparation");
        }
        studio_weight_us += ggml_time_us() - studio_weight_start;""")
edit(runner,
     """        bool executed = false;
        if (!last && !prefetch_requests.empty() && weights.can_preload_next(index)) {
            std::thread worker([&] { executed = execute_segment(segment_graph, n_threads); });
            weights.preload_next(index, prefetch_requests.front());
            worker.join();""",
     """        bool executed = false;
        const int64_t studio_exec_start = ggml_time_us();
        if (!last && !prefetch_requests.empty() && weights.can_preload_next(index)) {
            ++studio_preload_attempts;
            std::thread worker([&] { executed = execute_segment(segment_graph, n_threads); });
            if (weights.preload_next(index, prefetch_requests.front()))
                ++studio_preload_successes;
            worker.join();""")
edit(runner,
     """        if (!executed ||
            !cache_.capture(segment_graph) ||
            !cut_cache_.capture(graph, segment, get_desc().c_str())) {
            return fail_segment("execution or output caching");
        }""",
     """        studio_exec_us += ggml_time_us() - studio_exec_start;
        const int64_t studio_capture_start = ggml_time_us();
        if (!executed ||
            !cache_.capture(segment_graph) ||
            !cut_cache_.capture(graph, segment, get_desc().c_str())) {
            return fail_segment("execution or output caching");
        }
        studio_capture_us += ggml_time_us() - studio_capture_start;""")
edit(runner,
     """    if (segments_changed || peak_compute_bytes != logged_compute_bytes_) {""",
     """    if (plan.segments.size() > 1) {
        const int64_t total = ggml_time_us() - studio_start;
        LOG_INFO("Studio graph timing %s: segments=%zu total_ms=%.1f weight_wait_ms=%.1f execution_with_preload_ms=%.1f capture_ms=%.1f other_ms=%.1f preload=%zu/%zu",
                 get_desc().c_str(), plan.segments.size(), total / 1000.0,
                 studio_weight_us / 1000.0, studio_exec_us / 1000.0,
                 studio_capture_us / 1000.0,
                 (total - studio_weight_us - studio_exec_us - studio_capture_us) / 1000.0,
                 studio_preload_successes, studio_preload_attempts);
    }
    if (segments_changed || peak_compute_bytes != logged_compute_bytes_) {""")
# The eviction order depends only on the immutable segment plan. Avoid
# copying every segment's tensor pointer vector for every capacity check.
pipeline=sd/"src/core/segment_weight_pipeline.cpp"
pipeline_header=sd/"src/core/segment_weight_pipeline.h"
edit(pipeline_header,
     """        std::vector<std::vector<ggml_tensor*>> segment_params_;""",
     """        std::vector<std::vector<ggml_tensor*>> segment_params_;
        std::vector<std::vector<ggml_tensor*>> eviction_order_;""")
edit(pipeline_header,
     """        std::vector<std::vector<ggml_tensor*>> preferred_eviction_order() const;""",
     """        const std::vector<std::vector<ggml_tensor*>>& preferred_eviction_order() const;""")
edit(pipeline,
     """    }

    SegmentWeightPipeline::~SegmentWeightPipeline() {""",
     """        eviction_order_.assign(segment_params_.rbegin(), segment_params_.rend());
    }

    SegmentWeightPipeline::~SegmentWeightPipeline() {""")
edit(pipeline,
     """    std::vector<std::vector<ggml_tensor*>> SegmentWeightPipeline::preferred_eviction_order() const {
        return {segment_params_.rbegin(), segment_params_.rend()};
    }""",
     """    const std::vector<std::vector<ggml_tensor*>>& SegmentWeightPipeline::preferred_eviction_order() const {
        return eviction_order_;
    }""")
# Native RPC transport: a filesystem Unix socket in an app-private
# directory, with one worker connection. No public TCP listener.
rpc=sd/"ggml/src/ggml-rpc/ggml-rpc.cpp"
transport=sd/"ggml/src/ggml-rpc/transport.cpp"
rpc_header=sd/"ggml/include/ggml-rpc.h"
# Shipping patches add nine GGML ops, changing numeric graph op IDs.
# Upstream HELLO ignores patch mismatches, so bump the major as well:
# an unmodified peer must never deserialize a Studio graph.
edit(rpc_header, "#define RPC_PROTO_MAJOR_VERSION    6", "#define RPC_PROTO_MAJOR_VERSION    7")
edit(rpc_header, "#define RPC_PROTO_PATCH_VERSION    0", "#define RPC_PROTO_PATCH_VERSION    3")
edit(rpc_header, "GGML_OP_COUNT == 101", "GGML_OP_COUNT == 110")
edit(rpc,
     "response.major != RPC_PROTO_MAJOR_VERSION || response.minor > RPC_PROTO_MINOR_VERSION",
     "response.major != RPC_PROTO_MAJOR_VERSION || response.minor != RPC_PROTO_MINOR_VERSION || response.patch != RPC_PROTO_PATCH_VERSION")
edit(rpc,
     """    size_t pos = endpoint.find(':');""",
     """    if (endpoint.compare(0,5,"unix:")==0) {
        host=endpoint.substr(5);
        port=-1;
        return !host.empty() && (host.front()=='/' || host.front()=='@');
    }
    size_t pos = endpoint.find(':');""")
edit(transport,"#  include <sys/types.h>","#  include <sys/types.h>\n#  include <sys/un.h>\n#  include <sys/stat.h>\n#  include <cerrno>\n#  include <cstdio>")
edit(transport,
     """    if (!set_no_delay(client_socket_fd)) {""",
     """    struct sockaddr_storage peer{};
#ifdef _WIN32
    int peer_len=sizeof(peer);
#else
    socklen_t peer_len=sizeof(peer);
#endif
    const bool tcp=getsockname(client_socket_fd,reinterpret_cast<struct sockaddr*>(&peer),&peer_len)==0 &&
                   peer.ss_family==AF_INET;
    if (tcp && !set_no_delay(client_socket_fd)) {""")
edit(transport,
     """socket_ptr socket_t::create_server(const char * host, int port) {
    auto sockfd = socket(AF_INET, SOCK_STREAM, 0);""",
     """socket_ptr socket_t::create_server(const char * host, int port) {
#ifndef _WIN32
    if (port==-1) {
        sockaddr_un addr{};
        addr.sun_family=AF_UNIX;
        if (!host || host[0]!='/' || std::strlen(host)>=sizeof(addr.sun_path)) return nullptr;
        std::strcpy(addr.sun_path,host);
        auto fd=socket(AF_UNIX,SOCK_STREAM,0);
        if (!is_valid_fd(fd)) return nullptr;
        if (bind(fd,reinterpret_cast<sockaddr*>(&addr),sizeof(addr))!=0) {
            close(fd); return nullptr;
        }
        if (chmod(host,0600)!=0 || listen(fd,1)!=0) {
            close(fd); unlink(host); return nullptr;
        }
        return socket_ptr(new socket_t(std::make_unique<impl>(fd)));
    }
#endif
    auto sockfd = socket(AF_INET, SOCK_STREAM, 0);""")
edit(transport,
     """socket_ptr socket_t::connect(const char * host, int port) {
    auto sockfd = socket(AF_INET, SOCK_STREAM, 0);""",
     """socket_ptr socket_t::connect(const char * host, int port) {
#ifndef _WIN32
    if (port==-1) {
        sockaddr_un addr{};
        addr.sun_family=AF_UNIX;
        if (!host || (host[0]!='/' && host[0]!='@') ||
            std::strlen(host)>=sizeof(addr.sun_path)) return nullptr;
        socklen_t length=sizeof(addr);
        if (host[0]=='@') {
            // Android LocalServerSocket binds an abstract Unix socket.
            // The Java relay checks SO_PEERCRED before accepting native RPC.
            std::memcpy(addr.sun_path+1,host+1,std::strlen(host)-1);
            length=static_cast<socklen_t>(offsetof(sockaddr_un,sun_path)+std::strlen(host));
        } else {
            std::strcpy(addr.sun_path,host);
        }
        auto fd=socket(AF_UNIX,SOCK_STREAM,0);
        if (!is_valid_fd(fd)) return nullptr;
        if (::connect(fd,reinterpret_cast<sockaddr*>(&addr),length)!=0) {
            const int saved_errno=errno;
            std::fprintf(stderr,"Studio RPC Unix socket connect failed: errno=%d (%s)\\n",
                         saved_errno,std::strerror(saved_errno));
            close(fd); return nullptr;
        }
        return socket_ptr(new socket_t(std::make_unique<impl>(fd)));
    }
#endif
    auto sockfd = socket(AF_INET, SOCK_STREAM, 0);""")
edit(rpc,
     """        printf("Client connection closed\\n");
        fflush(stdout);
    }
    rpc_transport_shutdown();""",
     """        printf("Client connection closed\\n");
        fflush(stdout);
        if (port==-1) break;
    }
    rpc_transport_shutdown();""")
# Limit native copies on both sides of the Studio Unix transport. Keep the
# upstream TCP path and graph serialization independent of tensor chunking.
edit(rpc, "    rpc_dispatcher() {", "    bool studio_private = false;\n    rpc_dispatcher() {")
edit(rpc, "    sock = socket_t::connect(host.c_str(), port);",
     "    studio_private = port == -1;\n    sock = socket_t::connect(host.c_str(), port);")
# GGML's endpoint cache is weak by default: a discovery or memory probe can
# release its dispatcher before backend initialization. The private Studio
# worker/relay deliberately accepts one stream per job. Retain that dispatcher
# for the native process lifetime so all logical RPC handles share it.
# Do not change ordinary TCP RPC lifetime. The process owns this cache; the OS
# closes its socket on exit, avoiding static destructor ordering with GGML.
edit(rpc, "    dispatchers[endpoint] = dispatcher;",
     """    dispatchers[endpoint] = dispatcher;
    if (endpoint.compare(0,5,"unix:")==0) {
        static auto * studio_dispatchers =
            new std::unordered_map<std::string, std::shared_ptr<rpc_dispatcher>>();
        (*studio_dispatchers)[endpoint] = dispatcher;
    }""")
# Keep at most two pending async tensor packets. One packet can be in
# flight and a producer can prepare the next one while the socket drains.
edit(rpc, """    bool push(const T &value) {
        std::unique_lock<std::mutex> lock(mutex);""",
     """    bool push(const T &value, bool bounded = false) {
        std::unique_lock<std::mutex> lock(mutex);
        if (bounded) cvar.wait(lock, [this] { return interrupted || queue.size() < 2; });""")
edit(rpc, "        queue.pop();\n        return true;",
     "        queue.pop();\n        if (queue.size() == 1) cvar.notify_all();\n        return true;")
for output in ("0", "output_size"):
    anchor = f"    msg->output_size = {output};\n    GGML_ASSERT(queue.push(msg));\n}}"
    edit(rpc, anchor, anchor.replace("queue.push(msg)",
         "queue.push(msg, studio_private && (cmd == RPC_CMD_SET_TENSOR || cmd == RPC_CMD_GET_TENSOR))"))
# New private command: a miss never substitutes a different tensor or skips transfer.
# Both binaries share the bumped RPC protocol; ordinary upstream operations keep IDs.
runtime=Path(__file__).parent/"h3-vae-runtime"
pending[rpc.parent/"studio_weight_digest.hpp"]=(runtime/"studio_weight_digest.hpp").read_text()
pending[rpc.parent/"studio_weight_source.inc"]=(runtime/"studio_weight_source.inc").read_text()
edit(rpc,"#include <thread>","#include <thread>\n#include \"gguf.h\"\n#include \"studio_weight_digest.hpp\"")
edit(rpc,"    RPC_CMD_NONE,\n    RPC_CMD_COUNT,","    RPC_CMD_NONE,\n    RPC_CMD_STUDIO_WEIGHT,\n    RPC_CMD_COUNT,")
edit(rpc,"struct rpc_msg_set_tensor_hash_rsp {",
     """struct rpc_msg_studio_weight_req {
    rpc_tensor tensor;
    uint64_t offset;
    uint64_t size;
    uint8_t digest[32];
};

struct rpc_msg_set_tensor_hash_rsp {""")
edit(rpc,"    bool set_tensor(const std::vector<uint8_t> & input);",
     """    bool set_tensor(const std::vector<uint8_t> & input);
    bool studio_weight(const rpc_msg_studio_weight_req & request, rpc_msg_set_tensor_hash_rsp & response);""")
edit(rpc,"bool rpc_server::get_cached_file(uint64_t hash, std::vector<uint8_t> & data) {",
     """#include "studio_weight_source.inc"

bool rpc_server::get_cached_file(uint64_t hash, std::vector<uint8_t> & data) {""")
edit(rpc,"            case RPC_CMD_SET_TENSOR_HASH: {",
     """            case RPC_CMD_STUDIO_WEIGHT: {
                if (!studio_private) return;
                rpc_msg_studio_weight_req request;
                if (!recv_msg(sock, &request, sizeof(request))) return;
                rpc_msg_set_tensor_hash_rsp response{};
                if (!server.studio_weight(request,response)) return;
                if (!send_msg(sock,&response,sizeof(response))) return;
                break;
            }
            case RPC_CMD_SET_TENSOR_HASH: {""")
chunks=(Path(__file__).parent/"h3-vae-runtime/studio_h3_rpc_chunks.inc").read_text()
for async_op in (False, True):
    for upload in (True, False):
        name=("set" if upload else "get")+"_tensor"
        function=(name+"_async" if async_op else "buffer_"+name)
        start=pending[rpc].index("static void ggml_backend_rpc_"+function+"(")
        end=pending[rpc].index("\n",pending[rpc].index("\n",start)+1)
        anchor=pending[rpc][start:end]
        if " * ctx = " not in anchor: raise RuntimeError("RPC context anchor changed")
        helper="studio_upload" if upload else "studio_download"
        edit(rpc, anchor, chunks+anchor+f"""
    if (ctx->dispatcher->studio_private) {{
        {helper}(*ctx->dispatcher, tensor, data, offset, size, {str(async_op).lower()});
        return;
    }}""")
        chunks=""
# Enforce the same ceiling on the worker before allocating a request or reply.
edit(rpc, "static bool recv_msg(socket_ptr sock, std::vector<uint8_t> & input) {",
     "static bool recv_msg(socket_ptr sock, std::vector<uint8_t> & input, size_t limit = SIZE_MAX) {")
edit(rpc, "    try {\n        input.resize(size);",
     "    if (size > limit) return false;\n    try {\n        input.resize(size);")
edit(rpc, "                             socket_ptr sock) {\n    rpc_server server(backends, cache_dir);",
     "                             socket_ptr sock, bool studio_private) {\n    rpc_server server(backends, cache_dir);")
edit(rpc, "        rpc_serve_client(backends, cache_dir, client_socket);",
     "        rpc_serve_client(backends, cache_dir, client_socket, port == -1);")
edit(rpc, """            case RPC_CMD_SET_TENSOR: {
                std::vector<uint8_t> input;
                if (!recv_msg(sock, input)) {""",
     """            case RPC_CMD_SET_TENSOR: {
                std::vector<uint8_t> input;
                const auto limit = studio_private ? studio_upload_header + studio_tensor_chunk : SIZE_MAX;
                if (!recv_msg(sock, input, limit)) {""")
edit(rpc, "                if (!server.get_tensor(request, response)) {",
     """                if (studio_private && request.size > studio_tensor_chunk) return;
                if (!server.get_tensor(request, response)) {""")
# Native phone plugin can register the exact pinned RPC protocol. This is
# deliberately launch-time only: remote GGML failures may abort the backend
# process, so the ordinary local context must never be mutated in place.
edit(root/"dit/CMakeLists.txt",
     'set(GGML_HEXAGON ON CACHE BOOL "" FORCE)',
     'set(GGML_HEXAGON ON CACHE BOOL "" FORCE)\nset(SD_RPC ON CACHE BOOL "" FORCE)\nset(GGML_RPC_RDMA OFF CACHE BOOL "" FORCE)')
edit(engine,
     '  const char *max_vram = std::getenv("DIT_MAX_VRAM");',
     """  // Only an explicitly launched, disposable H3 RPC experiment sets this.
  // The local process owner supplies a private relay endpoint, never a
  // peer-supplied address or an arbitrary filesystem path.
  std::string studio_backend;
  std::string studio_budget;
  const char* studio_rpc = std::getenv("NM_STUDIO_H3_RPC");
  if (studio_rpc && studio_rpc[0]) {
    const std::string endpoint(studio_rpc);
    const std::string prefix="unix:/";
    const std::string suffix="/rpc.sock";
    const auto folder=endpoint.rfind("/rpc-");
    const bool valid=endpoint.compare(0,prefix.size(),prefix)==0 &&
        endpoint.size()<105 && endpoint.find("/../")==std::string::npos &&
        folder!=std::string::npos && endpoint.size()>folder+5+suffix.size() &&
        endpoint.compare(endpoint.size()-suffix.size(),suffix.size(),suffix)==0 &&
        endpoint.substr(folder+5,endpoint.size()-suffix.size()-folder-5).find_first_not_of("0123456789abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ-")==std::string::npos;
    // Existing H3 video model kind is WAN. Restrict this experiment to the
    // H3 audio-visual configuration, not ordinary Wan or image generation.
    if (!valid || !params->audio_vae_path || !params->audio_vae_path[0] ||
        !params->backend || !std::strstr(params->backend,"diffusion=HTP0")) {
      g_create_error="invalid experimental Studio H3 RPC launch";
      return nullptr;
    }
    studio_backend=params->backend;
    const std::string local="diffusion=HTP0";
    const auto position=studio_backend.find(local);
    if (position+local.size()<studio_backend.size() &&
        studio_backend[position+local.size()]!=',') {
      g_create_error="Studio RPC requires a single local diffusion backend";
      return nullptr;
    }
    studio_backend.replace(position,local.size(),"diffusion=HTP0&RPC0");
    sd_params.backend=studio_backend.c_str();
    sd_params.rpc_servers=studio_rpc;
    sd_params.split_mode="diffusion=layer";
    // Explicit per-device caps supplied only by the experimental planner.
    const char* budget=std::getenv("NM_STUDIO_H3_RPC_BUDGET");
    if (!budget || !budget[0]) {
      g_create_error="Studio RPC requires explicit per-device memory limits";
      return nullptr;
    }
    studio_budget=budget;
    sd_params.max_vram=studio_budget.c_str();
  }
  const char *max_vram = std::getenv("DIT_MAX_VRAM");""")
edit(engine,
     '  if (max_vram && max_vram[0]) sd_params.max_vram = max_vram;',
     '  if (studio_budget.empty() && max_vram && max_vram[0]) sd_params.max_vram = max_vram;')
edit(engine, '#include "stable-diffusion.h"\n#include "../3rdparty/stable-diffusion.cpp/include/studio_nmv_reader.hpp"', '#include "stable-diffusion.h"\n#include <cstring>\n#include <algorithm>\n#include "../3rdparty/stable-diffusion.cpp/include/studio_nmv_reader.hpp"')
# Optional smaller H3 graph cuts for a low-memory RPC peer. Keep the
# residual and its modulation together so the feed-forward half does not
# have to recompute the attention half or its AdaLN projection.
# This changes graph boundaries only; no model weights, precision, tokens,
# denoising schedule or output resolution are altered.
h3_model=sd/"src/model/diffusion/minimax_h3.hpp"
edit(h3_model, '#include "core/ggml_graph_cut.h"',
     '#include <cstdlib>\n#include "core/ggml_graph_cut.h"')
edit(h3_model,
     """                             const std::vector<TokenModulationSpan>& segments,
                             ggml_tensor* pe) {
            auto norm1 = std::dynamic_pointer_cast<RMSNorm>(blocks["norm1"]);""",
     """                             const std::vector<TokenModulationSpan>& segments,
                             ggml_tensor* pe,
                             const std::string& studio_attention_cut = {}) {
            auto norm1 = std::dynamic_pointer_cast<RMSNorm>(blocks["norm1"]);""")
edit(h3_model,
     """                                             config.hidden_size,
                                             2);
            h      = modulate_segments(ctx->ggml_ctx,""",
     """                                             config.hidden_size,
                                             2);
            if (!studio_attention_cut.empty()) {
                sd::ggml_graph_cut::mark_graph_cut(mods, studio_attention_cut, "modulation");
                sd::ggml_graph_cut::mark_graph_cut(x, studio_attention_cut, "residual");
            }
            h      = modulate_segments(ctx->ggml_ctx,""")
edit(h3_model,
     """                h          = block->forward(ctx, h, t_emb, segments, pe);
                sd::ggml_graph_cut::mark_graph_cut(h,""",
     """                const std::string studio_cut = std::getenv("NM_STUDIO_H3_RPC")
                    ? "minimax_h3.blocks." + std::to_string(i) + ".attention" : "";
                h          = block->forward(ctx, h, t_emb, segments, pe, studio_cut);
                sd::ggml_graph_cut::mark_graph_cut(h,""")
# Experimental RPC layer split must not require the entire 11.6 GB DiT
# to be resident. Preserve a contiguous remote suffix, then execute one
# graph cut at a time with the existing per-device capacity checks.
partition=sd/"src/core/layer_split_partition.cpp"
split_header=sd/"src/core/studio_h3_split_budget.hpp"
if split_header.exists(): raise RuntimeError("split budget header already staged")
pending[split_header]=(Path(__file__).parent/"h3-vae-runtime/studio_h3_split_budget.hpp").read_text()
edit(sd/"src/core/layer_split_partition.h",
     "        size_t segment_count          = 0;",
     """        int64_t studio_layout = 0;
        std::vector<ggml_backend_t> studio_segment_backends;
        size_t segment_count          = 0;""")
edit(sd/"src/core/ggml_runner.h",
     "    std::unordered_map<const ggml_tensor*, ggml_backend_t> graph_cut_layer_split_node_assignments_;",
     """    int64_t studio_layout_ = 0, studio_remote_bytes_ = 0;
    std::vector<ggml_backend_t> studio_segment_backends_;
    std::unordered_map<const ggml_tensor*, ggml_backend_t> graph_cut_layer_split_node_assignments_;""")
edit(runner,'#include "core/layer_split_partition.h"',
     '#include "core/layer_split_partition.h"\n#include "core/studio_h3_split_budget.hpp"')
edit(runner,
     "    graph_cut_layer_split_node_assignments_ = std::move(assignment.node_assignments);",
     """    studio_layout_=assignment.studio_layout;
    studio_remote_bytes_=assignment.bytes_by_backend.size()==2 ? assignment.bytes_by_backend[1] : 0;
    studio_segment_backends_=std::move(assignment.studio_segment_backends);
    graph_cut_layer_split_node_assignments_ = std::move(assignment.node_assignments);""")
edit(partition,'#include "core/layer_split_partition.h"',
     '#include "core/layer_split_partition.h"\n#include "core/studio_h3_split_budget.hpp"')
# The upstream capacity query also deducts a fixed 2 GiB from FREE memory.
# For the explicit Studio RPC peer, deduct only the Android safety reserve
# here; the bounded weight planner below deducts workspace from the smaller
# of this live capacity and the explicit native cap. Other backends are unchanged.
edit(partition,
     """            if (free_bytes > 0) {
                capacities[i] = std::max<int64_t>((int64_t)free_bytes - compute_headroom_bytes, 0);
            }""",
     """            const bool studio_peer=i==1 && backends.size()==2 &&
                std::getenv("NM_STUDIO_H3_RPC") != nullptr &&
                std::getenv("NM_STUDIO_H3_RPC_BUDGET") != nullptr;
            if (studio_peer || free_bytes > 0) {
                // Studio RPC explicitly returns zero when RAM is exhausted or
                // a reliable live sample is unavailable. Fail closed rather
                // than treating that response as unlimited backend capacity.
                const int64_t reserve=studio_peer ? 512ll*1024*1024 : compute_headroom_bytes;
                capacities[i] = std::max<int64_t>((int64_t)free_bytes - reserve, 0);
            }""")
edit(partition,
     """        std::vector<ggml_backend_t> backend_by_segment(plan.segments.size(), split_backends[0]);""",
     """        const bool studio_streaming = split_backends.size()==2 &&
            std::getenv("NM_STUDIO_H3_RPC") != nullptr &&
            std::getenv("NM_STUDIO_H3_RPC_BUDGET") != nullptr;
        size_t studio_single=studio_h3::no_interior_cut;
        if (studio_streaming) assignment.studio_layout=studio_h3::layout_id(segment_param_bytes);
        if (studio_streaming && reuse_assignments) {
            // Reconstruct an existing interior assignment from canonical
            // weights rather than replan against transient free RAM.
            size_t remote_count=0, last_remote=studio_h3::no_interior_cut;
            bool local_after=false;
            for(size_t i=0;i<segment_params.size();++i) {
                const bool remote=std::any_of(segment_params[i].begin(),segment_params[i].end(),
                    [&](ggml_tensor* p){return param_assignments.at(p)==split_backends[1];});
                if(remote) { ++remote_count; last_remote=i; local_after=false; }
                else if(remote_count && !segment_params[i].empty()) local_after=true;
            }
            if(remote_count==1 && local_after) studio_single=last_remote;
        }
        if (studio_streaming && !reuse_assignments) {
            const auto remote_limit = graph_cut_layer_split_backend_vram_limit(
                backend_vram_limits,1,primary_backend_vram_limit);
            const int64_t remote_capacity = studio_h3::remote_weight_budget(
                int64_t(remote_limit),backend_capacities[1]);
            auto remote_bytes = studio_h3::timed_suffix(segment_param_bytes,remote_capacity,
                std::getenv("NM_STUDIO_H3_PROFILE"));
            // No partial parameter-placement migration: fallback only for
            // a fresh graph when the normal contiguous suffix cannot fit.
            if (remote_bytes<=0 && param_assignments.empty()) {
                studio_single=studio_h3::fitting_interior_cut(segment_param_bytes,remote_capacity);
                if(studio_single!=studio_h3::no_interior_cut) {
                    remote_bytes=segment_param_bytes[studio_single];
                    LOG_INFO("%s Studio RPC: suffix does not fit; trying interior segment %zu (%.1f MiB weights)",
                             desc,studio_single,remote_bytes/1048576.0);
                }
            }
            if (remote_bytes <= 0 || remote_bytes >= total_param_bytes) {
                LOG_ERROR("%s Studio RPC: no bounded remote cut fits; live allowance %.1f MiB, native cap %.1f MiB, weight allowance %.1f MiB",
                          desc,backend_capacities[1]/1048576.0,remote_limit/1048576.0,remote_capacity/1048576.0);
                return false;
            }
            // This is assignment accounting only: it is NOT a larger physical
            // phone memory limit. Per-cut memory_requests still enforce the
            // original device budget when allocating weights and activations.
            backend_capacities[0]=total_param_bytes-remote_bytes;
            backend_capacities[1]=remote_capacity;
            LOG_INFO("%s Studio streamed split: phone %.1f MiB logical weights, remote %.1f MiB; remote cap %.1f MiB, weight allowance %.1f MiB",
                desc,backend_capacities[0]/1048576.0,remote_bytes/1048576.0,
                remote_limit/1048576.0,remote_capacity/1048576.0);
        }
        if(studio_single!=studio_h3::no_interior_cut)
            assignment.studio_layout ^= 0x4000000000000000LL;
        std::vector<ggml_backend_t> backend_by_segment(plan.segments.size(), split_backends[0]);""")
edit(partition,
     """            while (!reuse_assignments && current_backend + 1 < split_backends.size() &&
                   bytes > 0 &&
                   current_used + bytes > backend_capacities[current_backend]) {""",
     """            if (studio_single!=studio_h3::no_interior_cut) {
                current_backend=seg_idx==studio_single ? 1 : 0;
                current_used=0;
            }
            while (studio_single==studio_h3::no_interior_cut && !reuse_assignments && current_backend + 1 < split_backends.size() &&
                   bytes > 0 &&
                   current_used + bytes > backend_capacities[current_backend]) {""")
edit(partition,
     """        *assignment_out = std::move(assignment);
        return true;""",
     """        if (studio_streaming) assignment.studio_segment_backends=std::move(backend_by_segment);
        *assignment_out = std::move(assignment);
        return true;""")
edit(runner,
     """    graph_cut_layer_split_node_assignments_.clear();
    if (!graph_cut_layer_split_enabled) {""",
     """    studio_segment_backends_.clear();
    graph_cut_layer_split_node_assignments_.clear();
    if (!graph_cut_layer_split_enabled) {""")
edit(runner, "#include <algorithm>", "#include <algorithm>\n#include <cstdlib>\n#include <chrono>")
# Invalid marked cuts must not silently become an unbounded monolithic
# Studio launch. Ordinary unmarked auxiliary graphs keep upstream behavior.
edit(runner,
     """    if (!plan.valid || !plan.has_cuts || plan.segments.size() <= 1) {
        auto manager = residency_manager.lock();""",
     """    if (std::getenv("NM_STUDIO_H3_RPC") != nullptr && plan.has_cuts &&
        (!plan.valid || plan.segments.size() <= 1)) {
        LOG_ERROR("%s Studio RPC: invalid marked graph-cut plan; refusing monolithic fallback",
                  get_desc().c_str());
        return false;
    }
    if (!plan.valid || !plan.has_cuts || plan.segments.size() <= 1) {
        auto manager = residency_manager.lock();""")
edit(runner,
     """    const auto full_measurement = measure(graph, plan.compute_buffer_size);
    if (full_measurement.buffers.empty()) {
        return std::nullopt;
    }
    auto manager         = residency_manager.lock();
    const bool segmented = !is_multi_device() && !sd_backend_is_cpu(runtime_backend) &&
                           manager != nullptr && manager->segmented_compute_enabled() &&
                           plan.valid && plan.has_cuts && plan.segments.size() > 1 &&
                           !fits(memory_requests(full_measurement.buffers, cache_.pending_bytes(graph)), params);""",
     """    auto manager = residency_manager.lock();
    const bool studio_segmented = is_multi_device() && graph_cut_layer_split_enabled &&
        std::getenv("NM_STUDIO_H3_RPC") != nullptr && manager != nullptr &&
        manager->segmented_compute_enabled() && plan.valid && plan.has_cuts &&
        plan.segments.size()>1;
    if (is_multi_device() && graph_cut_layer_split_enabled &&
        std::getenv("NM_STUDIO_H3_RPC") != nullptr && plan.has_cuts && !studio_segmented) {
        LOG_ERROR("%s Studio RPC: segmented execution unavailable; refusing full graph workspace",
                  get_desc().c_str());
        return std::nullopt;
    }
    // Do not allocate/measure a monolithic multi-device workspace for an
    // explicitly streamed RPC run. Each segment is measured separately.
    const auto full_measurement = studio_segmented
        ? decltype(measure(graph,plan.compute_buffer_size)){}
        : measure(graph, plan.compute_buffer_size);
    if (!studio_segmented && full_measurement.buffers.empty()) return std::nullopt;
    const bool segmented = studio_segmented ||
                           (!is_multi_device() && !sd_backend_is_cpu(runtime_backend) &&
                           manager != nullptr && manager->segmented_compute_enabled() &&
                           plan.valid && plan.has_cuts && plan.segments.size() > 1 &&
                           !fits(memory_requests(full_measurement.buffers, cache_.pending_bytes(graph)), params));""")
edit(runner,
     """        if (!prefetch_requests.empty()) {
            weights.enqueue_next(index, prefetch_requests.front());
        }""",
     """        // Existing preload requests assume one compute backend.
        if (!studio_segmented && !prefetch_requests.empty()) {
            weights.enqueue_next(index, prefetch_requests.front());
        }""")
edit(runner,
     """        if (!last && !prefetch_requests.empty() && weights.can_preload_next(index)) {""",
     """        if (!studio_segmented && !last && !prefetch_requests.empty() && weights.can_preload_next(index)) {""")
# The isolated VAE helper can cool between graphs without dropping weights.
# Cancellation, thermal emergencies and low-memory stops remain process-owned.
edit(runner,
     "bool GGMLRunner::execute_segment(ggml_cgraph* graph, int n_threads) {",
     """bool GGMLRunner::execute_segment(ggml_cgraph* graph, int n_threads) {
    const char* marker=std::getenv("NM_STUDIO_VAE_COOLING_FILE");
    while (marker && *marker) {
        auto file=std::fopen(marker,"r");
        if (!file) break;
        std::fclose(file);
        std::this_thread::sleep_for(std::chrono::milliseconds(200));
    }""")
# Repeated denoising graphs reuse the established tensor placements.
# Do not ask the remote device for another capacity report just to discard
# it. Actual allocations still pass the live per-segment capacity checks.
edit(partition,
     """        std::vector<int64_t> backend_capacities = graph_cut_layer_split_backend_capacities(split_backends,
                                                                                           backend_vram_limits,
                                                                                           primary_backend_vram_limit);
        // Existing placements may already occupy the reported free VRAM. Reuse
        // them; execution checks missing weights and reclaims memory as needed.
        const bool reuse_assignments = std::all_of(seen_params.begin(), seen_params.end(), [&](ggml_tensor* param) {
            return param_assignments.count(param) != 0;
        });""",
     """        // Existing placements may already occupy the reported free VRAM. Reuse
        // them; execution checks missing weights and reclaims memory as needed.
        const bool reuse_assignments = std::all_of(seen_params.begin(), seen_params.end(), [&](ggml_tensor* param) {
            return param_assignments.count(param) != 0;
        });
        const bool studio_reuse = reuse_assignments && split_backends.size()==2 &&
            std::getenv("NM_STUDIO_H3_RPC") != nullptr &&
            std::getenv("NM_STUDIO_H3_RPC_BUDGET") != nullptr;
        std::vector<int64_t> backend_capacities = studio_reuse
            ? std::vector<int64_t>(split_backends.size(),0)
            : graph_cut_layer_split_backend_capacities(split_backends,
                                                       backend_vram_limits,
                                                       primary_backend_vram_limit);""")
# Time successful graph cuts, including weight staging and output readback.
# A remote-assigned cut may also use the phone for scheduler fallback; this
# is an assignment-level metric, not a CPU utilization claim.
edit(runner,
     """    const int64_t studio_start = ggml_time_us();
    for (size_t index = 0; index < plan.segments.size(); ++index) {
        const auto& segment = plan.segments[index];""",
     """    const int64_t studio_start = ggml_time_us();
    studio_h3::CutTimes studio_local, studio_remote;
    for (size_t index = 0; index < plan.segments.size(); ++index) {
        const auto& segment = plan.segments[index];
        const auto studio_cut_start=ggml_time_us();
        const auto before_weights=studio_weight_us, before_exec=studio_exec_us, before_capture=studio_capture_us;
        bool studio_remote_cut=false;
        if (studio_segmented) {
            if (studio_segment_backends_.size()!=plan.segments.size() ||
                studio_segment_backends_[index]==nullptr) {
                LOG_ERROR("%s Studio RPC: missing segment placement for %zu",get_desc().c_str(),index);
                return std::nullopt;
            }
            auto selected=studio_segment_backends_[index];
            studio_remote_cut=selected!=runtime_backend;
            // A shared node can belong to several graph cuts. The original
            // whole-graph map uses last-writer-wins, which can accidentally
            // move a local cut's shared operations onto the low-memory peer.
            // Restore only the current cut's intended placement before
            // measuring or allocating its workspace.
            auto place=[&](int node_index) {
                if(node_index>=0 && node_index<ggml_graph_n_nodes(graph))
                    graph_cut_layer_split_node_assignments_[ggml_graph_node(graph,node_index)]=selected;
            };
            for(int node:segment.internal_node_indices)place(node);
            for(int node:segment.output_node_indices)place(node);
        }""")
edit(runner,
     """        copy_data_to_backend_tensor(segment_graph, false);""",
     """        const auto input_start=ggml_time_us();
        copy_data_to_backend_tensor(segment_graph, false);
        const auto input_us=ggml_time_us()-input_start;""")
edit(runner,
     """        cut_cache_.prune(segment.future_cut_names);
    }
    if (plan.segments.size() > 1) {""",
     """        cut_cache_.prune(segment.future_cut_names);
        if (studio_segmented) {
            auto& times=studio_remote_cut ? studio_remote : studio_local;
            times.add(ggml_time_us()-studio_cut_start,studio_weight_us-before_weights,
                      studio_exec_us-before_exec,input_us+studio_capture_us-before_capture);
        }
    }
    if (studio_segmented) {
        studio_h3::record_graph(studio_layout_,studio_remote_bytes_,studio_local,studio_remote);
        for (const auto* t:{&studio_local,&studio_remote}) {
            LOG_INFO("%s Studio %s-assigned cuts=%lld wall=%.1f ms weights=%.1f ms execute+sync=%.1f ms input+capture=%.1f ms",
                     get_desc().c_str(),t==&studio_local?"local":"remote",(long long)t->cuts,
                     t->wall/1000.0,t->weights/1000.0,t->execution/1000.0,t->io/1000.0);
        }
    }
    if (plan.segments.size() > 1) {""")
# The existing residency manager already retains loaded weights until
# memory pressure. Avoid repeating block scans and remote capacity queries
# when an eviction candidate adds no new eligible tensor.
manager_src=sd/"src/model_manager.cpp"
edit(manager_src,
     """        for (TensorState* state : candidate_states) {
            add_evictable_state(state);
        }
        if (release_eviction_states()) {""",
     """        const auto before=eviction_states.size();
        for (TensorState* state : candidate_states) {
            add_evictable_state(state);
        }
        if (eviction_states.size()!=before && release_eviction_states()) {""")
edit(manager_src,
     """    for (TensorState* state : global_candidates) {
        add_evictable_state(state);
        if (release_eviction_states()) {""",
     """    for (TensorState* state : global_candidates) {
        const auto before=eviction_states.size();
        add_evictable_state(state);
        if (eviction_states.size()!=before && release_eviction_states()) {""")
# Keep the final live capacity check, including changes in system memory.
edit(manager_src,
     """    const auto capacity = check_capacity(request, required_states);
    LOG_WARN("model manager cannot make enough memory available""",
     """    const auto capacity = check_capacity(request, required_states);
    if (capacity.fits()) return true;
    LOG_WARN("model manager cannot make enough memory available""")
# Separate overlapping preload from synchronized execution without a device fence.
edit(runner, "    size_t studio_preload_attempts = 0, studio_preload_successes = 0;",
     """    size_t studio_preload_attempts = 0, studio_preload_successes = 0;
    int64_t compute_us = 0, preload_us = 0, upload_us = 0, alloc_scope_us = 0;
    size_t cpu_nodes = 0, assigned_nodes = 0;""")
edit(runner, "        // Preparing weights can execute LoRA graphs and reclaim an idle workspace.",
     "        const auto alloc_start = ggml_time_us();")
edit(runner, "        const auto input_us=ggml_time_us()-input_start;",
     """        const auto input_us=ggml_time_us()-input_start;
        upload_us += input_us;
        alloc_scope_us += input_start - alloc_start;
        if (!studio_segmented && workspace_.scheduler()) {
            for (int i = 0; i < ggml_graph_n_nodes(segment_graph); ++i) {
                auto backend = ggml_backend_sched_get_tensor_backend(workspace_.scheduler(), ggml_graph_node(segment_graph, i));
                if (backend) {
                    ++assigned_nodes;
                    cpu_nodes += sd_backend_is_cpu(backend);
                }
            }
        }""")
edit(runner, """            std::thread worker([&] { executed = execute_segment(segment_graph, n_threads); });
            if (weights.preload_next(index, prefetch_requests.front()))
                ++studio_preload_successes;
            worker.join();
        } else {
            executed = execute_segment(segment_graph, n_threads);""",
     """            std::thread worker([&] {
                const auto start = ggml_time_us();
                executed = execute_segment(segment_graph, n_threads);
                compute_us += ggml_time_us() - start;
            });
            const auto preload_start = ggml_time_us();
            if (weights.preload_next(index, prefetch_requests.front()))
                ++studio_preload_successes;
            preload_us += ggml_time_us() - preload_start;
            worker.join();
        } else {
            executed = execute_segment(segment_graph, n_threads);
            compute_us += ggml_time_us() - studio_exec_start;""")
edit(runner, "        const int64_t total = ggml_time_us() - studio_start;",
     """        const int64_t total = ggml_time_us() - studio_start;
        if (!studio_segmented) {
            LOG_INFO("H3PERF backend=%s compute_us=%lld preload_us=%lld upload_us=%lld alloc_scope_us=%lld scheduler_cpu_nodes=%zu assigned=%zu",
                     ggml_backend_name(runtime_backend), (long long)compute_us, (long long)preload_us,
                     (long long)upload_us, (long long)alloc_scope_us, cpu_nodes, assigned_nodes);
        }""")
for p,s in pending.items(): p.write_text(s)
print("Staged remote and local handoff file-backed output, preserving normal array fallback")
