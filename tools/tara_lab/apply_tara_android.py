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
source = replace(source, '#include "DitEngine.h"',
    '#include "DitEngine.h"\n#include "../3rdparty/stable-diffusion.cpp/src/core/tara_memory.h"')
source = replace(source, "  sd_params.taesd_path = params->taesd_path;",
    """  sd_params.taesd_path = params->taesd_path;
  // H3 keeps the original reference encoder resident only for encoding.
  if (params->audio_vae_path && params->vae_path && params->taesd_path)
    sd_params.tae_preview_only = true;""")
declarations = abi.read_text()
tara_type = declarations.split("} dit_tara_params;", 1)[0]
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
extern "C" __attribute__((visibility("default"))) bool dit_generate_tara_v2(
    dit_ctx *ctx, const dit_video_params *params, const dit_tara_params *tara,
    dit_progress_cb progress, dit_preview_cb preview, dit_frame_cb frame, void *user_data) {
  if (!ctx || !params || !tara) return false;
  if (active_tara || (tara->options & ~7u) != 0 || !params->ref_image_rgb || params->ref_width <= 0 ||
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
    ~ResetTara() {
      active_tara = nullptr;
      sd::tara_memory::thermal_checkpoint = nullptr;
      sd::tara_memory::request_options = 0;
    }
  } reset;
  active_tara = tara;
  sd::tara_memory::request_options = tara->options;
  sd::tara_memory::thermal_checkpoint = [] {
    if (g_active.progress && !g_active.progress(0, -1, 0.0f, g_active.user_data)) {
      throw std::runtime_error("TARA thermal checkpoint cancelled");
    }
  };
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
extern "C" __attribute__((visibility("default"))) bool dit_generate_tara_pair_v1(
    dit_ctx *ctx, const dit_video_params *params, const dit_tara_params *tara,
    const float *boxes, size_t count, dit_progress_cb progress,
    dit_preview_cb preview, dit_frame_cb frame, void *user_data) {
  if (!ctx || !params || !tara || !boxes || tara->guide_frames < 5 ||
      tara->guide_frames > 209 || count != static_cast<size_t>(tara->guide_frames) * 8 ||
      sd::tara_memory::subject_boxes)
    return false;
  for (size_t i = 0; i < count; i += 4) {
    const float *box = boxes + i;
    const bool empty = box[0] == 0.f && box[1] == 0.f && box[2] == 0.f && box[3] == 0.f;
    if (!empty && !(box[0] >= 0.f && box[1] >= 0.f && box[0] < box[2] &&
                    box[1] < box[3] && box[2] <= 1.f && box[3] <= 1.f)) {
      ctx->last_error = "Invalid TARA dancer coordinates";
      return false;
    }
  }
  struct ResetSubjects {
    ~ResetSubjects() {
      sd::tara_memory::subject_boxes = nullptr;
      sd::tara_memory::subject_frames = 0;
      sd::tara_memory::reported_subjects = false;
    }
  } reset;
  sd::tara_memory::subject_boxes = boxes;
  sd::tara_memory::subject_frames = tara->guide_frames;
  return dit_generate_tara_v2(ctx, params, tara, progress, preview, frame, user_data);
}

extern "C" __attribute__((visibility("default"))) void dit_set_tara_cpu_threads(int threads) {
  sd::tara_memory::cpu_thread_limit.store(std::clamp(threads, 0, 32));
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
updated_exports = replace(export_map.read_text(), "    dit_engine_get_api;",
    "    dit_engine_get_api;\n    dit_generate_tara_v2;\n    dit_generate_tara_pair_v1;\n    dit_set_tara_cpu_threads;")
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
            sd::tara_memory::reported_attention = false;
            sd::tara_memory::reported_mask = false;
            if (sd::tara_memory::enabled(1u) && !sd->preview_vae)
                throw std::runtime_error("TAEH3 decoder is unavailable");
            sd::tara_memory::checkpoint();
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

engine_header = src / "pipeline/diffusion_engine.h"
updated_engine_header = replace(
    engine_header.read_text(),
    "    std::vector<RuntimeLora> runtime_lora_models;",
    """    std::vector<RuntimeLora> runtime_lora_models;
    struct TaraIdentity {
        sd::Tensor<float> image;
        sd::Tensor<float> latent;
    };
    std::weak_ptr<VAE> tara_identity_vae;
    std::array<TaraIdentity, 2> tara_identities;""",
)
updated_pipeline = replace(
    updated_pipeline,
    "                    auto latent        = sd->encode_first_stage(image);",
    """                    const bool share_identity = sd::tara_memory::active && !sd->apply_lora_immediately &&
                        image.numel() <= 1024 * 1024 &&
                        std::none_of(sd->runtime_lora_models.begin(), sd->runtime_lora_models.end(),
                                     [](const auto& lora) { return lora.module == SDBackendModule::VAE; });
                    if (!share_identity || sd->tara_identity_vae.lock() != sd->first_stage_model) {
                        sd->tara_identities = {};
                        sd->tara_identity_vae = sd->first_stage_model;
                    }
                    sd::Tensor<float> latent;
                    if (share_identity) {
                        auto& cached = sd->tara_identities[i];
                        if (cached.image.shape() == image.shape() &&
                            std::equal(image.data(), image.data() + image.numel(), cached.image.data())) {
                            latent = cached.latent;
                            LOG_INFO("[video-memory] TARA identity %d reused", i + 1);
                        } else {
                            cached = {};
                            latent = sd->encode_first_stage(image);
                            if (!latent.empty()) cached = {image, latent};
                        }
                    } else {
                        latent = sd->encode_first_stage(image);
                    }""",
)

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
updated_vae = replace(
    updated_vae,
    """                SD_UNUSED(tile);
                return VAE::encode(n_threads, chunk, tiling, circular_x, circular_y);""",
    """                SD_UNUSED(tile);
                if (!sd::tara_memory::active) {
                    return VAE::encode(n_threads, chunk, tiling, circular_x, circular_y);
                }
                auto guarded = tiling;
                for (int size : {8, 6, 4}) {
                    guarded.tile_size_x = size;
                    guarded.tile_size_y = size;
                    try {
                        return VAE::encode(n_threads, chunk, guarded, circular_x, circular_y);
                    } catch (const sd::tara_memory::LowMemory&) {
                        runner_end();
                        if (size == 4) throw;
                        LOG_INFO("[video-memory] TARA guide encode retry with smaller tiles");
                    }
                }
                return sd::Tensor<float>{};""",
)

conditioner = src / "conditioning/conditioner.hpp"
updated_conditioner = replace(
    conditioner.read_text(),
    "                                      12845056,",
    "                                      sd::tara_memory::active ? 384 * 384 : 12845056,",
)
updated_conditioner = updated_conditioner.replace("#include ", '#include "core/tara_memory.h"\n\n#include ', 1)

# Reuse per-picture vision outputs only within the same loaded conditioner.
# Full Qwen text conditioning still depends on the changing guide and prompt.
updated_conditioner = replace(
    updated_conditioner,
    "    const std::vector<MiniMaxH3PresentationItem>* minimax_h3_references = nullptr;",
    """    const std::vector<MiniMaxH3PresentationItem>* minimax_h3_references = nullptr;
    bool tara_reuse_vision = false;""",
)
updated_conditioner = replace(
    updated_conditioner,
    "struct LLMEmbedder : public Conditioner {",
    """struct LLMEmbedder : public Conditioner {
    struct TaraPictureVision {
        sd::Tensor<float> pixels;
        std::vector<sd::Tensor<float>> outputs;
    };
    std::array<TaraPictureVision, 2> tara_vision;""",
)
updated_conditioner = replace(
    updated_conditioner,
    '''                            prompt += "<Picture " + std::to_string(++picture_index) + ">: ";
                            add_vision_outputs(llm->encode_image_outputs(n_threads,
                                                                         resized,
                                                                         false),''',
    '''                            prompt += "<Picture " + std::to_string(++picture_index) + ">: ";
                            auto vision = [&]() {
                                if (!conditioner_params.tara_reuse_vision || picture_index > 2) {
                                    tara_vision = {};
                                    return llm->encode_image_outputs(n_threads, resized, false);
                                }
                                auto& cached = tara_vision[picture_index - 1];
                                if (!cached.outputs.empty() && cached.pixels.shape() == resized.shape() &&
                                    std::equal(resized.data(), resized.data() + resized.numel(), cached.pixels.data())) {
                                    LOG_INFO("[tara-audit] Picture %d vision embedding cache hit", picture_index);
                                    return cached.outputs;
                                }
                                cached = {};
                                auto outputs = llm->encode_image_outputs(n_threads, resized, false);
                                size_t bytes = resized.numel() * sizeof(float);
                                for (const auto& tensor : outputs) bytes += tensor.numel() * sizeof(float);
                                if (outputs.size() == 4 && bytes <= (8U << 20) &&
                                    sd::tara_memory::can_allocate(sd::tara_memory::available_kib(), bytes)) {
                                    cached = {resized, outputs};
                                }
                                LOG_INFO("[tara-audit] Picture %d vision encoded", picture_index);
                                return outputs;
                            }();
                            add_vision_outputs(std::move(vision),''',
)
updated_pipeline = replace(
    updated_pipeline,
    "        condition_params.minimax_h3_references = &latents.minimax_presentation_refs;",
    """        condition_params.minimax_h3_references = &latents.minimax_presentation_refs;
        condition_params.tara_reuse_vision = sd::tara_memory::active && !sd->apply_lora_immediately &&
            std::none_of(sd->runtime_lora_models.begin(), sd->runtime_lora_models.end(),
                         [](const auto& lora) { return lora.module == SDBackendModule::TE; });""",
)
updated_pipeline = replace(
    updated_pipeline,
    "        sd->lora_stat();",
    """        if (tara) {
            for (const auto& adapter : sd->runtime_lora_models) {
                const auto& path = adapter.spec.path;
                if (adapter.module == SDBackendModule::DIFFUSION &&
                    path.find("minimax_h3_motion_transfer_tara_v1.0_ref2va.safetensors") != std::string::npos) {
                    LOG_INFO("[tara-audit] Motion LoRA on diffusion at %.3f, tensors %zu, applied %zu, incompatible %zu",
                             adapter.spec.multiplier, adapter.model->lora_tensors.size(),
                             adapter.model->applied_lora_tensors.size(), adapter.model->skipped_incompatible_lora_tensors.size());
                }
            }
        }
        sd->lora_stat();""",
)
updated_pipeline = replace(
    updated_pipeline,
    "                    latents.minimax_presentation_refs.push_back(std::move(video_item));",
    """                    if (sd::tara_memory::active) {
                        LOG_INFO("[tara-audit] Video 1 guide encoded, %d source frames, %lld latent frames",
                                 normalized_frames, static_cast<long long>(video_latent.shape()[2]));
                    }
                    latents.minimax_presentation_refs.push_back(std::move(video_item));""",
)
updated_model = replace(
    updated_model,
    "                if (mode==\"compact\") {",
    """                if (mode=="compact") {
                    if (sd::tara_memory::active && !sd::tara_memory::reported_attention) {
                        sd::tara_memory::reported_attention = true;
                        LOG_INFO("[tara-audit] Compact motion attention active for native Video 1; image positions preserved");
                    }""",
)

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
weights_header = src / "core/segment_weight_pipeline.h"
updated_weights_header = replace(
    weights_header.read_text(),
    "        void segment_end();",
    "        void segment_end(bool evict_finished = false);",
)
weights_source = src / "core/segment_weight_pipeline.cpp"
updated_weights_source = replace(
    weights_source.read_text(),
    """    void SegmentWeightPipeline::segment_end() {
        if (auto manager = residency_manager_.lock()) {
            manager->release_compute_backend_params(pinned_params_);
        }""",
    """    void SegmentWeightPipeline::segment_end(bool evict_finished) {
        if (auto manager = residency_manager_.lock()) {
            manager->release_compute_backend_params(pinned_params_);
            if (evict_finished) manager->evict_compute_backend_params(pinned_params_);
        }""",
)
updated_runner = replace(
    updated_runner,
    "    const bool segments_changed = plan.segments.size() != logged_segment_count_;",
    """    // Android's physical-memory limit is independent of the HTP mapper's
    // budget. Retire each TARA block when it finishes using its weights.
    const bool stream_tara = sd::tara_memory::active && segmented && get_desc() == "minimax_h3";
    const bool segments_changed = plan.segments.size() != logged_segment_count_;""",
)
updated_runner = replace(
    updated_runner,
    """        const auto& segment = plan.segments[index];
        const bool last     = index + 1 == plan.segments.size();""",
    """        sd::tara_memory::checkpoint();
        const int64_t setup_started = ggml_time_ms();
        const auto& segment = plan.segments[index];
        const bool last     = index + 1 == plan.segments.size();""",
)
updated_runner = replace(
    updated_runner,
    "        bool executed = false;",
    """        const int64_t compute_started = ggml_time_ms();
        const int compute_threads = sd::tara_memory::threads_for(n_threads);
        bool executed = false;""",
)
updated_runner = updated_runner.replace("execute_segment(segment_graph, n_threads)",
                                        "execute_segment(segment_graph, compute_threads)")
updated_runner = replace(
    updated_runner,
    """        if (!executed ||
            !cache_.capture(segment_graph) ||""",
    """        if (sd::tara_memory::active) {
            LOG_INFO("[tara-timing] %s %s setup %lld ms compute %lld ms cpu threads %d",
                     get_desc().c_str(), ggml_backend_name(runtime_backend),
                     static_cast<long long>(compute_started - setup_started),
                     static_cast<long long>(ggml_time_ms() - compute_started), compute_threads);
        }
        if (!executed ||
            !cache_.capture(segment_graph) ||""",
)
updated_runner = replace(
    updated_runner,
    "    if (!runner_start()) {",
    "    sd::tara_memory::checkpoint();\n    if (!runner_start()) {",
)
updated_runner = replace(
    updated_runner,
    """            ggml_context* context;
            ~SegmentCleanup() {""",
    """            ggml_context* context;
            bool evict_finished;
            ~SegmentCleanup() {""",
)
updated_runner = replace(
    updated_runner,
    "                weights.segment_end();",
    "                weights.segment_end(evict_finished);",
)
updated_runner = replace(
    updated_runner,
    "        } segment_cleanup{*this, weights, bindings, segment_context};",
    "        } segment_cleanup{*this, weights, bindings, segment_context, stream_tara};",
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
cache_header = src / "core/runner_cache.h"
updated_cache_header = replace(
    cache_header.read_text(),
    "        void prune(const std::unordered_set<std::string>& keep_names);",
    """        void prune(const std::unordered_set<std::string>& keep_names);
        void release_spares() { spare_.clear(); }""",
)
cache = src / "core/runner_cache.cpp"
updated_cache = replace(
    cache.read_text(),
    '#include "core/util.h"',
    '#include "core/util.h"\n#include "core/tara_memory.h"',
)
updated_cache = replace(
    updated_cache,
    """            std::vector<uint8_t> data(ggml_nbytes(source));
            ggml_backend_tensor_get(source, data.data(), 0, data.size());
            ggml_backend_tensor_set(tensor, data.data(), 0, data.size());""",
    """            const size_t total = ggml_nbytes(source);
            std::vector<uint8_t> data(sd::tara_memory::active ? std::min(total, size_t{4 << 20}) : total);
            for (size_t offset = 0; offset < total; offset += data.size()) {
                const size_t count = std::min(data.size(), total - offset);
                ggml_backend_tensor_get(source, data.data(), offset, count);
                ggml_backend_tensor_set(tensor, data.data(), offset, count);
            }""",
)
updated_cache = replace(
    updated_cache,
    "        size_t total_size      = 0;",
    """        size_t total_size = 0;
        size_t transfer_scratch = 0;
        std::unordered_set<const CachedTensor*> reused;""",
)
updated_cache = replace(
    updated_cache,
    """            const size_t tensor_size = GGML_PAD(
                ggml_backend_buft_get_alloc_size(buffer_type, source), alignment);""",
    """            if (sd::tara_memory::active) {
                // CPU scratch is shared by each consecutive view transfer.
                if (source->view_src != nullptr || !ggml_is_contiguous(source)) {
                    transfer_scratch = std::max(transfer_scratch, std::min(ggml_nbytes(source), size_t{4 << 20}));
                }
                bool found = false;
                for (const auto& spare : spare_) {
                    if (ggml_backend_buffer_get_type(spare->buffer) == buffer_type &&
                        spare->fits(source) && reused.insert(spare.get()).second) {
                        found = true;
                        break;
                    }
                }
                if (found) continue;
            }
            const size_t tensor_size = GGML_PAD(
                ggml_backend_buft_get_alloc_size(buffer_type, source), alignment);""",
)
updated_cache = replace(
    updated_cache,
    "        return total_size;",
    "        return transfer_scratch > SIZE_MAX - total_size ? SIZE_MAX : total_size + transfer_scratch;",
)
updated_cache = replace(
    updated_cache,
    "            if (spare_.size() < 4) {",
    """            const bool can_keep = sd::tara_memory::active
                ? spare_.empty() && ggml_backend_buffer_get_size(it->second->buffer) <= (96ULL << 20)
                : spare_.size() < 4;
            if (can_keep) {""",
)
updated_runner = replace(
    updated_runner,
    """        const size_t cut_bytes       = last ? 0 : cut_cache_.estimate_output_bytes(graph, segment);
        const size_t new_cache_bytes = add_bytes(cut_bytes, cache_.pending_bytes(segment_graph));""",
    """        const auto cache_bytes = [&]() {
            const size_t cut_bytes = last ? 0 : cut_cache_.estimate_output_bytes(graph, segment);
            return add_bytes(cut_bytes, cache_.pending_bytes(segment_graph));
        };""",
)
updated_runner = updated_runner.replace("memory_requests(measurement.buffers, new_cache_bytes)",
                                        "memory_requests(measurement.buffers, cache_bytes())")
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
                    if (!sd::tara_memory::can_allocate(sd::tara_memory::available_kib(), pending)) {
                        cut_cache_.release_spares();
                        sync_runtime_residency();
                        requests = memory_requests(measurement.buffers, cache_bytes());
                        if (!weights.ensure_segment_capacity(index, requests)) return false;
                        pending = pending_bytes(requests, current);
                    }
                }
                const auto available = sd::tara_memory::available_kib();
                if (!sd::tara_memory::can_allocate(available, pending)) {
                    const auto weight_bytes = manager ? manager->inspect_compute_backend_params(current).missing_bytes : 0;
                    LOG_WARN("[video-memory] TARA memory guard · %s segment %zu/%zu, weights %.1f MiB, workspace and cache %.1f MiB",
                             get_desc().c_str(), index + 1, plan.segments.size(),
                             weight_bytes / 1048576.0, (pending - weight_bytes) / 1048576.0);
                    sd::tara_memory::require_headroom(pending);
                }
            }
            return true;""",
)
updated_runner = replace(
    updated_runner,
    """        LOG_DEBUG("%s executing segment %zu/%zu: %s", get_desc().c_str(),""",
    """        if (sd::tara_memory::active && get_desc() == "minimax_h3") {
            LOG_INFO("[tara-segment] %zu/%zu %s, available %llu MiB, cut cache %.1f MiB",
                     index + 1, plan.segments.size(), ggml_backend_name(runtime_backend),
                     sd::tara_memory::available_kib() / 1024,
                     cut_cache_.resident_bytes(ggml_backend_get_device(runtime_backend)) / 1048576.0);
        }
        LOG_DEBUG("%s executing segment %zu/%zu: %s", get_desc().c_str(),""",
)

updated_model = replace(
    updated_model,
    "        sd::Tensor<float> tara_query_input_cache, tara_key_input_cache;",
    """        sd::Tensor<float> tara_query_input_cache, tara_key_input_cache;
        sd::Tensor<ggml_fp16_t> tara_native_mask;""",
)
updated_model = replace(
    updated_model,
    "                    auto f=tara_factor(layout,guide,video_input_cache.shape()[2],config.attention_head_dim);",
    """                    auto f=tara_factor(layout,guide,video_input_cache.shape()[2],config.attention_head_dim);
                    if (sd::tara_memory::subject_boxes) {
                        std::vector<int> picture_indices;
                        for (const auto& block : reference_blocks)
                            if (block.kind == MiniMaxH3ReferenceKind::IMAGE) picture_indices.push_back(block.video_index);
                        const auto bound = tara_bind_subjects(f, layout, picture_indices,
                            video_input_cache.shape()[0] / 2, video_input_cache.shape()[1] / 2,
                            video_input_cache.shape()[2], config.attention_head_dim,
                            sd::tara_memory::subject_boxes, sd::tara_memory::subject_frames);
                        if (!sd::tara_memory::reported_subjects) {
                            sd::tara_memory::reported_subjects = true;
                            LOG_INFO("[tara-audit] Dancer placement weighted %zu queries for Picture 1 and %zu for Picture 2",
                                     bound[0], bound[1]);
                        }
                    }
                    tara_native_mask = {};
                    if (sd::tara_memory::enabled(4u) && f.tokens <= 4096 &&
                        sd::tara_memory::can_allocate(sd::tara_memory::available_kib(),
                                                       4ULL * f.tokens * f.tokens)) {
                        tara_native_mask = sd::Tensor<ggml_fp16_t>(
                            {f.tokens, f.tokens}, tara_attention_mask(f, config.attention_head_dim));
                        tara_inputs.native_mask = make_input(tara_native_mask);
                    }""",
)
updated_model = replace(
    updated_model,
    '        ggml_flash_attn_ext_set_prec(out,GGML_PREC_F32);',
    """        if (sd::tara_memory::enabled(4u) && !sd::tara_memory::reported_mask) {
            sd::tara_memory::reported_mask = true;
            LOG_INFO("[tara-audit] Temporal attention %s on %s, head width %lld",
                     out->src[3] ? "native F16 mask" : "compact fallback",
                     ggml_backend_name(backend), static_cast<long long>(out->src[0]->ne[0]));
        }
        ggml_flash_attn_ext_set_prec(out,GGML_PREC_F32);""",
)
updated_pipeline = replace(
    updated_pipeline,
    "        sd::Tensor<float> vid = sd->decode_first_stage(video_latent, true);",
    """        sd::Tensor<float> vid;
        if (sd::tara_memory::enabled(1u)) {
            if (!sd->preview_vae)
                throw std::runtime_error("TAEH3 decoder is unavailable");
            LOG_INFO("[tara-audit] Final video decoder TAEH3");
            auto tiling = sd->vae_tiling_params;
            tiling.enabled = true;
            tiling.tile_size_x = 12;
            tiling.tile_size_y = 12;
            vid = sd->preview_vae->decode(sd->n_threads, video_latent, tiling, true,
                                          sd->circular_x, sd->circular_y);
            if (vid.empty() || vid.shape()[0] != request.width || vid.shape()[1] != request.height ||
                vid.shape()[2] != request.frames || vid.shape()[3] != 3)
                throw std::runtime_error("TAEH3 decoder did not produce the requested frame grid");
        } else {
            vid = sd->decode_first_stage(video_latent, true);
        }""",
)
updated_pipeline = replace(
    updated_pipeline,
    "            latents.audio_length > 0 &&\n            sd->audio_vae_model != nullptr) {",
    """            latents.audio_length > 0 &&
            sd->audio_vae_model != nullptr && !sd::tara_memory::enabled(2u)) {
            if (tara) LOG_INFO("[video-memory] TARA audio decode");""",
)
updated_model = updated_model.replace("#include ", '#include "core/tara_memory.h"\n\n#include ', 1)
updated_runner = replace(
    updated_runner,
    "        if (!weights.segment_start(index, ensure_capacity)) {",
    """        const int64_t weights_started = ggml_time_ms();
        if (!weights.segment_start(index, ensure_capacity)) {""",
)
updated_runner = replace(
    updated_runner,
    "        // Preparing weights can execute LoRA graphs and reclaim an idle workspace.",
    """        const int64_t weights_ms = ggml_time_ms() - weights_started;
        // Preparing weights can execute LoRA graphs and reclaim an idle workspace.""",
)
updated_runner = replace(
    updated_runner,
    "        copy_data_to_backend_tensor(segment_graph, false);",
    """        const int64_t upload_started = ggml_time_ms();
        copy_data_to_backend_tensor(segment_graph, false);
        const int64_t upload_ms = ggml_time_ms() - upload_started;""",
)
updated_runner = replace(
    updated_runner,
    "    workspace_.synchronize();\n    if (status != GGML_STATUS_SUCCESS) {",
    """    const auto sync_started = ggml_time_ms();
    workspace_.synchronize();
    if (sd::tara_memory::active)
        sd::tara_memory::sync_ms = ggml_time_ms() - sync_started;
    if (status != GGML_STATUS_SUCCESS) {""",
)
updated_runner = replace(
    updated_runner,
    "        if (sd::tara_memory::active) {\n            LOG_INFO(\"[tara-timing]",
    """        if (sd::tara_memory::active) {
            LOG_INFO("[tara-profile] %s %s %zu/%zu weights %lld ms inputs %lld ms sync %lld ms",
                     get_desc().c_str(), ggml_backend_name(runtime_backend), index + 1, plan.segments.size(),
                     static_cast<long long>(weights_ms), static_cast<long long>(upload_ms),
                     static_cast<long long>(sd::tara_memory::sync_ms));
            LOG_INFO("[tara-timing]""",
)

engine.write_text(source)
model.write_text(updated_model)
pipeline.write_text(updated_pipeline)
export_map.write_text(updated_exports)
vae.write_text(updated_vae)
conditioner.write_text(updated_conditioner)
runner.write_text(updated_runner)
weights_header.write_text(updated_weights_header)
weights_source.write_text(updated_weights_source)
cache_header.write_text(updated_cache_header)
cache.write_text(updated_cache)
engine_header.write_text(updated_engine_header)
(src / "core/tara_memory.h").write_text("""#pragma once

#include <algorithm>
#include <atomic>
#include <cstddef>
#include <cstdio>
#include <cstdint>
#include <stdexcept>
#include <string>

namespace sd::tara_memory {
    inline thread_local bool active = false;
    inline thread_local bool reported_attention = false;
    inline thread_local bool reported_mask = false;
    inline thread_local uint32_t request_options = 0;
    inline thread_local const float* subject_boxes = nullptr;
    inline thread_local int subject_frames = 0;
    inline thread_local bool reported_subjects = false;
    inline bool enabled(uint32_t option) {
        return active && (request_options & option) != 0;
    }
    inline thread_local int64_t sync_ms = 0;
    inline thread_local void (*thermal_checkpoint)() = nullptr;
    inline std::atomic<int> cpu_thread_limit{0};
    constexpr size_t reserve_kib = 1024 * 1024;

    inline void checkpoint() {
        if (active && thermal_checkpoint) thermal_checkpoint();
    }

    inline int threads_for(int requested) {
        const int limit = active ? cpu_thread_limit.load() : 0;
        return limit == 0 ? requested : std::min(limit, requested);
    }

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
