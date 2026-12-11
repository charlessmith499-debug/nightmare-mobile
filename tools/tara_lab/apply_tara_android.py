"""Apply the optional TARA entry point after the standard Android engine patches."""
from pathlib import Path
import sys

wrapper, model, pipeline, abi = map(Path, sys.argv[1:])
engine = wrapper / "DitEngine.cpp"
export_map = wrapper / "dit_engine.map"


def replace(text, old, new):
    if text.count(old) != 1:
        raise ValueError(f"Expected exactly one anchor: {old}")
    return text.replace(old, new, 1)


source = engine.read_text()
declarations = abi.read_text()
tara_type = declarations.split("// Optional TARA extension.", 1)[1].split("} dit_tara_params;", 1)[0]
tara_type = "typedef struct {" + tara_type.split("typedef struct {", 1)[1] + "} dit_tara_params;"
source = replace(source, "bool engine_generate_video(", tara_type + """

thread_local const dit_tara_params *active_tara = nullptr;

bool engine_generate_video(""")
anchor = "  gen.vae_tiling_params.temporal_tiling = params->temporal_tiling;"
source = replace(source, anchor, """  sd_image_t references[2]{};
  std::vector<sd_image_t> guide_frames;
  sd_ref_video_t guide{};
  if (active_tara) {
    const auto &tara = *active_tara;
    references[0] = ref;
    references[1] = {static_cast<uint32_t>(tara.second_width),
                     static_cast<uint32_t>(tara.second_height), 3,
                     const_cast<uint8_t *>(tara.second_image_rgb)};
    const size_t frame_bytes = static_cast<size_t>(tara.guide_width) * tara.guide_height * 3;
    guide_frames.reserve(static_cast<size_t>(tara.guide_frames));
    for (int i = 0; i < tara.guide_frames; ++i) {
      guide_frames.push_back({static_cast<uint32_t>(tara.guide_width),
                              static_cast<uint32_t>(tara.guide_height), 3,
                              const_cast<uint8_t *>(tara.guide_rgb) + frame_bytes * i});
    }
    guide.frames = guide_frames.data();
    guide.frame_count = tara.guide_frames;
    guide.fps = tara.guide_fps;
    gen.ref_images = references;
    gen.ref_images_count = 2;
    gen.ref_videos = &guide;
    gen.ref_videos_count = 1;
  }

""" + anchor)
source += """
extern "C" __attribute__((visibility("default"))) bool dit_generate_tara(
    dit_ctx *ctx, const dit_video_params *params, const dit_tara_params *tara,
    dit_progress_cb progress, dit_preview_cb preview, dit_frame_cb frame, void *user_data) {
  if (!ctx || !params || !tara) return false;
  if (active_tara || !params->ref_image_rgb || params->ref_width <= 0 ||
      params->ref_height <= 0 || params->control_rgb ||
      (params->start_image_rgb && (params->start_width != params->width ||
                                  params->start_height != params->height)) ||
      !tara->second_image_rgb || tara->second_width <= 0 || tara->second_height <= 0 ||
      !tara->guide_rgb || tara->guide_width <= 0 || tara->guide_width > 4096 ||
      tara->guide_height <= 0 || tara->guide_height > 4096 ||
      tara->guide_fps != 24 || params->fps != 24 ||
      tara->guide_frames != params->frames || tara->guide_frames < 5 ||
      tara->guide_frames > 209 || (tara->guide_frames - 5) % 17 != 0) {
    ctx->last_error = "Invalid H3 TARA reference images or guide";
    return false;
  }
  struct ResetTara {
    ~ResetTara() { active_tara = nullptr; }
  } reset;
  active_tara = tara;
  try {
    return engine_generate_video(ctx, params, progress, preview, frame, user_data);
  } catch (const std::exception &e) {
    sd_set_progress_callback(nullptr, nullptr);
    sd_set_preview_callback(nullptr, PREVIEW_NONE, 0, false, false, nullptr);
    g_active = ActiveGeneration{};
    if (ctx->sd) sd_cancel_generation(ctx->sd, SD_CANCEL_RESET);
    ctx->last_error = e.what();
    return false;
  }
}
"""
mode = '            const char* tara_mode=std::getenv("NM_H3_TARA_LAB");'
updated_model = replace(model.read_text(), mode, mode + """
            // The Android wrapper only submits H3 guide videos for TARA.
            if (!tara_mode && std::any_of(reference_blocks.begin(), reference_blocks.end(),
                    [](const auto& block) {
                        return block.kind == MiniMaxH3ReferenceKind::VIDEO ||
                               block.kind == MiniMaxH3ReferenceKind::VIDEO_AUDIO;
                    })) {
                tara_mode = "compact";
            }""")
updated_model = replace(
    updated_model,
    "        if (audio_t > 0) {\n            int64_t audio_start = row;",
    """        if (!reference_blocks.empty() && !keyframe_indices.empty()) {
            // The video pipeline appends the prior section's last frame after
            // the two identities and guide. Align it to target frame zero.
            if (keyframe_indices.numel() != 1 || keyframe_indices[0] != 0 ||
                condition_videos.empty())
                throw std::runtime_error("Invalid H3 continuation keyframe");
            const auto index = condition_videos.size() - 1;
            const auto& condition = condition_videos[index];
            auto axes = condition_spatial_axes(condition);
            const int64_t count = condition.shape()[2] *
                                  static_cast<int64_t>(axes.first.size() * axes.second.size());
            for (int64_t t = 0; t < condition.shape()[2]; ++t) {
                for (float h : axes.first) {
                    for (float w : axes.second) append_position(cursor, h, w);
                }
            }
            layout.sequence_segments.push_back({row, row + count, SequenceKind::CONDITION_VIDEO,
                                                static_cast<int32_t>(index)});
            layout.segments.push_back({row, row + count, condition_time_row * 3});
            row += count;
        }

        if (audio_t > 0) {
            int64_t audio_start = row;""",
)
updated_pipeline = replace(
    pipeline.read_text(),
    "            if (has_references && (!start_image.empty() || !end_image.empty())) {",
    """            const bool tara_continuation =
                sd_vid_gen_params->ref_images_count == 2 &&
                sd_vid_gen_params->ref_videos_count == 1 &&
                sd_vid_gen_params->ref_audios_count == 0 &&
                !start_image.empty() && end_image.empty();
            if (has_references && !tara_continuation && (!start_image.empty() || !end_image.empty())) {""",
)
updated_pipeline = replace(
    updated_pipeline,
    "            if (!has_references && (!start_image.empty() || !end_image.empty())) {",
    """            if (tara_continuation && !add_keyframe(start_image, 0, "continuation")) {
                return std::nullopt;
            }
            if (!has_references && (!start_image.empty() || !end_image.empty())) {""",
)
updated_exports = replace(export_map.read_text(), "    dit_engine_get_api;", "    dit_engine_get_api;\n    dit_generate_tara;")
# Android keeps the VAE and vision encoder's working buffers small and checks
# shared system RAM before materializing each native graph segment.
src = pipeline.parent.parent
updated_pipeline = replace(
    updated_pipeline,
    '#include "core/rng.hpp"',
    '#include "core/rng.hpp"\n#include "core/tara_memory.h"',
)
updated_pipeline = replace(
    updated_pipeline,
    "        sd->reset_cancel_flag();",
    """        const bool tara = sd_version_is_minimax_h3(sd->version) &&
                          sd_vid_gen_params->ref_images_count == 2 &&
                          sd_vid_gen_params->ref_videos_count == 1 &&
                          sd_vid_gen_params->ref_audios_count == 0;
        struct TaraMemoryScope {
            bool previous = sd::tara_memory::active;
            explicit TaraMemoryScope(bool enabled) {
                sd::tara_memory::active = enabled;
            }
            ~TaraMemoryScope() {
                sd::tara_memory::active = previous;
            }
        } tara_memory(tara);
        if (tara) {
            LOG_INFO("[video-memory] TARA adapter setup (%ux%u, %d frames)",
                     sd_vid_gen_params->width, sd_vid_gen_params->height,
                     sd_vid_gen_params->video_frames);
        }
        sd->reset_cancel_flag();""",
)
for before, log in (
    ("                    auto image = ensure_image_tensor_channels(\n"
     "                        sd_image_to_tensor(sd_vid_gen_params->ref_images[i]),",
     '                    if (sd::tara_memory::active) LOG_INFO("[video-memory] TARA identity %d VAE encode", i + 1);'),
    ("                    auto video_latent = sd->encode_first_stage(video);",
     '                    if (sd::tara_memory::active) LOG_INFO("[video-memory] TARA guide VAE encode (%dx%d, %d frames)",\n'
     '                                                         width, height, normalized_frames);'),
    ('            if (tara_continuation && !add_keyframe(start_image, 0, "continuation")) {',
     '            if (tara_continuation) LOG_INFO("[video-memory] TARA continuation frame VAE encode");'),
    ("        ImageGenerationEmbeds embeds = prepare_video_generation_embeds(sd,",
     '        if (tara) LOG_INFO("[video-memory] TARA vision and text conditioning");'),
    ('        LOG_VERBOSE("sample %dx%dx%d", W, H, T);',
     '        if (tara) LOG_INFO("[video-memory] TARA diffusion sampling setup");'),
    ("        auto result = decode_video_outputs(sd,",
     '        if (tara) LOG_INFO("[video-memory] TARA video decode");'),
):
    updated_pipeline = replace(updated_pipeline, before, log + "\n" + before)

vae = src / "model/vae/minimax_h3_vae.hpp"
updated_vae = replace(
    vae.read_text(),
    "namespace MiniMaxH3VAE {",
    '#include "core/tara_memory.h"\n\nnamespace MiniMaxH3VAE {',
)
for axis in ("x", "y"):
    anchor = f"            params.tile_size_{axis}     = 16;"
    updated_vae = replace(updated_vae, anchor, anchor.replace("16", "sd::tara_memory::active ? 8 : 16"))
updated_vae = replace(
    updated_vae,
    "                auto encoded = VAE::encode(n_threads, input, tiling, circular_x, circular_y);",
    """                auto encoded = [&]() {
                    if (sd::tara_memory::active) {
                        // Still frames use far less workspace than a temporal tile.
                        // Try the normal H3 tile first, with the same allocation guard.
                        auto still_tiling        = tiling;
                        still_tiling.tile_size_x = 16;
                        still_tiling.tile_size_y = 16;
                        try {
                            return VAE::encode(n_threads, input, still_tiling, circular_x, circular_y);
                        } catch (const sd::tara_memory::LowMemory&) {
                            runner_end();
                            LOG_INFO("[video-memory] TARA still-image encode retry with smaller tiles");
                        }
                    }
                    return VAE::encode(n_threads, input, tiling, circular_x, circular_y);
                }();""",
)
updated_vae = replace(
    updated_vae,
    "            int64_t pad = (-input.shape()[2]) % 17;",
    """            // H3's encoder is causal: each 17-frame window starts a new
            // history and its final five-frame tail already produces the two
            // latents the pipeline keeps. The right padding only produces
            // three later latents, which the old path discards.
            const bool unpadded_tara_tail = sd::tara_memory::active && input.shape()[2] % 17 == 5;
            int64_t pad = unpadded_tara_tail ? 0 : (-input.shape()[2]) % 17;""",
)
updated_vae = replace(
    updated_vae,
    "            if (result.shape()[2] > 3) {",
    "            if (!unpadded_tara_tail && result.shape()[2] > 3) {",
)

conditioner = src / "conditioning/conditioner.hpp"
updated_conditioner = replace(
    conditioner.read_text(),
    "                                      12845056,",
    "                                      sd::tara_memory::active ? 384 * 384 : 12845056,",
)
updated_conditioner = updated_conditioner.replace("#include ", '#include "core/tara_memory.h"\n\n#include ', 1)

runner = src / "core/ggml_runner.cpp"
updated_runner = replace(
    runner.read_text(),
    '#include "core/segment_weight_pipeline.h"',
    '#include "core/segment_weight_pipeline.h"\n#include "core/tara_memory.h"',
)
updated_runner = replace(
    updated_runner,
    "    auto manager         = residency_manager.lock();\n    const bool segmented",
    """    auto manager = residency_manager.lock();
    auto pending_bytes = [&](const std::vector<DeviceMemoryRequest>& requests,
                             const std::vector<ggml_tensor*>& tensors) {
        size_t bytes = manager ? manager->inspect_compute_backend_params(tensors).missing_bytes : 0;
        for (const auto& request : requests) {
            bytes = add_bytes(bytes, request.pending_allocation_bytes);
        }
        return bytes;
    };
    const bool segmented""",
)
updated_runner = replace(
    updated_runner,
    "                           !fits(memory_requests(full_measurement.buffers, cache_.pending_bytes(graph)), params);",
    """                           [&]() {
                               const auto requests = memory_requests(full_measurement.buffers, cache_.pending_bytes(graph));
                               if (!fits(requests, params)) return true;
                               return sd::tara_memory::active &&
                                      !sd::tara_memory::can_allocate(sd::tara_memory::available_kib(),
                                                                     pending_bytes(requests, params));
                           }();""",
)
updated_runner = replace(
    updated_runner,
    "                                  segmented && manager != nullptr && manager->prefetch_enabled());",
    "                                  segmented && !sd::tara_memory::active &&\n"
    "                                      manager != nullptr && manager->prefetch_enabled());",
)
updated_runner = replace(
    updated_runner,
    "            return weights.ensure_segment_capacity(index, requests);",
    """            if (!weights.ensure_segment_capacity(index, requests)) return false;
            if (sd::tara_memory::active) {
                const auto& current = weights.params(index);
                size_t pending = pending_bytes(requests, current);
                if (segmented && manager &&
                    !sd::tara_memory::can_allocate(sd::tara_memory::available_kib(), pending)) {
                    // The device budget can still have room while Android has
                    // little shared RAM. Reclaim disk-backed weights outside
                    // this segment, leaving its weights and activations intact.
                    const std::unordered_set<ggml_tensor*> keep(current.begin(), current.end());
                    std::vector<ggml_tensor*> inactive;
                    for (auto* param : params) {
                        if (!keep.count(param)) inactive.push_back(param);
                    }
                    manager->evict_compute_backend_params(inactive);
                    pending = pending_bytes(requests, current);
                }
                sd::tara_memory::require_headroom(pending);
            }
            return true;""",
)

engine.write_text(source)
model.write_text(updated_model)
pipeline.write_text(updated_pipeline)
export_map.write_text(updated_exports)
vae.write_text(updated_vae)
conditioner.write_text(updated_conditioner)
runner.write_text(updated_runner)
(src / "core/tara_memory.h").write_text("""#pragma once

#include <cstddef>
#include <cstdio>
#include <stdexcept>
#include <string>

namespace sd::tara_memory {
    inline thread_local bool active = false;
    constexpr size_t reserve_kib = 1024 * 1024;

    class LowMemory : public std::runtime_error {
    public:
        using std::runtime_error::runtime_error;
    };

    inline unsigned long long available_kib() {
        auto* file = std::fopen("/proc/meminfo", "r");
        if (!file) return 0;
        unsigned long long available = 0;
        char line[128];
        while (std::fgets(line, sizeof(line), file)) {
            if (std::sscanf(line, "MemAvailable: %llu kB", &available) == 1) break;
        }
        std::fclose(file);
        return available;
    }

    inline bool can_allocate(unsigned long long available, size_t bytes) {
        if (available == 0) return true;
        const size_t needed_kib = bytes / 1024 + (bytes % 1024 != 0);
        return available >= reserve_kib && needed_kib <= available - reserve_kib;
    }

    inline void require_headroom(size_t bytes) {
        const auto available = available_kib();
        if (!can_allocate(available, bytes)) {
            throw LowMemory("TARA stopped to protect Android from running out of memory. " +
                                     std::to_string(available / 1024) +
                                     " MB available, next operation needs about " +
                                     std::to_string(bytes / (1024 * 1024)) +
                                     " MB. Finished sections can resume on retry.");
        }
    }
}
""")
