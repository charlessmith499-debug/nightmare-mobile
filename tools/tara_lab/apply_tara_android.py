"""Apply the optional TARA entry point after the standard Android engine patches."""
from pathlib import Path
import sys

wrapper, model, abi = map(Path, sys.argv[1:])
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
      params->ref_height <= 0 || params->start_image_rgb || params->control_rgb ||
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
updated_exports = replace(export_map.read_text(), "    dit_engine_get_api;", "    dit_engine_get_api;\n    dit_generate_tara;")
engine.write_text(source)
model.write_text(updated_model)
export_map.write_text(updated_exports)
