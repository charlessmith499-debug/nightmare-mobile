// Compile against the pinned, patched upstream source. Exercise its actual
// engine_generate_video implementation with an instrumented SD C boundary.
// No weights are loaded, and no generated video is claimed.
#include "DitEngine.cpp"

#include <cassert>

static_assert(DIT_ENGINE_ABI_VERSION == 112 || DIT_ENGINE_ABI_VERSION == 113);
#if DIT_ENGINE_ABI_VERSION == 113
static uint8_t actors[2][32*32*3] = {{10}, {11}};
static bool with_actors;
#endif
struct sd_ctx_t {};
static sd_progress_cb_t progress_callback;
static uint8_t pixels[4][12] = {{11}, {22}, {33}, {44}};
static int calls, releases, callbacks, delivered, cancels, resets;
static bool cancel_requested, director;

void sd_vid_gen_params_init(sd_vid_gen_params_t *p) { *p = {}; }
void sd_set_progress_callback(sd_progress_cb_t cb, void *) {
  progress_callback = cb;
}
void sd_set_preview_callback(sd_preview_cb_t, preview_t, int, bool, bool, void *) {}
void sd_cancel_generation(sd_ctx_t *, sd_cancel_mode_t mode) {
  if (mode == SD_CANCEL_ALL) ++cancels;
  if (mode == SD_CANCEL_RESET) ++resets;
}
sample_method_t str_to_sample_method(const char *) { std::abort(); }
void free_sd_audio(sd_audio_t *) { std::abort(); }
void free_sd_images(sd_image_t *, int count) {
  assert(count == 1);
  ++releases;
}

bool generate_video(sd_ctx_t *, const sd_vid_gen_params_t *p, sd_image_t **out,
                    int *count, sd_audio_t **) {
  ++calls;
#if DIT_ENGINE_ABI_VERSION == 113
  assert(p->h3_identity_count == (with_actors ? 2 : 0));
  assert(p->ref_images_count == p->h3_identity_count);
  for (int i=0; i<p->h3_identity_count; ++i) {
    assert(p->ref_images[i].data == actors[i]);
    assert(p->ref_images[i].width == 32 && p->ref_images[i].height == 32);
  }
#endif
  assert(p->h3_director_guides == director);
  assert(p->init_image.data == pixels[0]);
  if (director) {
    assert(p->video_frames == 56 && p->fps == 24);
    assert(p->end_image.data == pixels[3]);
    assert(p->h3_timed_guide_count == 2);
    for (int i = 0; i < 2; ++i) {
      const auto &guide = p->h3_timed_guide_images[i];
      assert(guide.width == 2 && guide.height == 2 && guide.channel == 3);
      assert(guide.data == pixels[i + 1]);
      assert(p->h3_timed_guide_frames[i] == (i ? 40 : 17));
    }
  } else {
    assert(!p->end_image.data && p->h3_timed_guide_count == 0);
  }
  forward_log(static_cast<sd_log_level_t>(0), "generate_video 2x2x56", nullptr);
  progress_callback(1, 4, .25f, nullptr);
  // Simulate a late success after the upstream cancellation boundary.
  static sd_image_t frame{2, 2, 3, pixels[0]};
  *out = &frame;
  *count = 1;
  return true;
}

static bool run(dit_ctx &ctx, dit_video_params &params) {
  return engine_generate_video(
      &ctx, &params,
      [](int step, int total, float, void *) {
        assert(step == 1 && total == 4);
        ++callbacks;
        return !cancel_requested;
      },
      nullptr,
      [](int, int, const uint8_t *, int, int, void *) {
        ++delivered;
        return true;
      },
      nullptr);
}

int main() {
  sd_ctx_t sd;
  dit_ctx ctx;
  ctx.sd = &sd;
  dit_video_params p{};
  p.steps = 4;
  p.frames = 56;
  p.fps = 24;
  p.width = p.height = p.start_width = p.start_height = 2;
  p.start_image_rgb = pixels[0];
  assert(run(ctx, p));  // Ordinary image-to-video stays on its old path.
  director = true;
  p.end_width = p.end_height = 2;
  p.end_image_rgb = pixels[3];
  const uint8_t *images[] = {pixels[1], pixels[2]};
  int32_t frames[] = {17, 40};
  p.timed_guide_rgb = images;
  p.timed_guide_frames = frames;
  p.timed_guide_count = 2;
  assert(run(ctx, p));
  for (int bad : {0, 17, 55, 56}) {
    frames[1] = bad;
    assert(!run(ctx, p));
  }
  frames[1] = 40;
  auto bad = p;
  bad.frames = 55;
  assert(!run(ctx, bad));
  bad = p;
  bad.end_image_rgb = nullptr;
  assert(!run(ctx, bad));
  bad = p;
  bad.ref_image_rgb = pixels[0];
  assert(!run(ctx, bad));
  bad = p;
  bad.control_count = 1;
  assert(!run(ctx, bad));
  assert(calls == 2 && delivered == 2);
  cancel_requested = true;
  assert(!run(ctx, p));
  assert(ctx.last_error == "cancelled" && delivered == 2);
  assert(cancels == 1 && resets == 1);
  cancel_requested = false;
  assert(run(ctx, p));
  assert(calls == 4 && releases == 4 && callbacks == 4 && delivered == 3);
  assert(!progress_callback);
#if DIT_ENGINE_ABI_VERSION == 113
  p.identity_count = 2;
  assert(!run(ctx,p)); // Missing actor photo pointers must fail before generation.
  assert(calls == 4 && delivered == 3);
  const uint8_t *photos[] = {actors[0],actors[1]};
  int32_t dims[] = {32,32};
  p.identity_widths = p.identity_heights = dims;
  p.identity_rgb = photos;
  with_actors = true;
  assert(run(ctx,p));
  frames[1] = 17;
  assert(!run(ctx,p));
  assert(calls == 5 && delivered == 4);
  frames[1] = 40;
  dims[1] = 0;
  assert(!run(ctx,p));
  assert(calls == 5 && delivered == 4);
  dims[1] = 4096;
  assert(!run(ctx,p));
  assert(calls == 5 && delivered == 4);
  dims[1] = 4097;
  assert(!run(ctx,p));
  assert(calls == 5 && delivered == 4);
  dims[1] = 32;
  p.identity_rgb = nullptr;
  assert(!run(ctx,p));
  assert(calls == 5 && delivered == 4);
  p.identity_rgb = photos;
  const uint8_t *missing_photo[] = {actors[0], nullptr};
  p.identity_rgb = missing_photo;
  assert(!run(ctx,p));
  assert(calls == 5 && delivered == 4);
  p.identity_rgb = photos;
  p.identity_count = -1;
  assert(!run(ctx,p));
  assert(calls == 5 && delivered == 4);
  p.identity_count = 5;
  assert(!run(ctx,p));
  p.identity_count = 2;
  p.identity_widths = nullptr;
  assert(!run(ctx,p));
  assert(calls == 5 && delivered == 4);
  p.identity_widths = dims;
  p.identity_heights = nullptr;
  assert(!run(ctx,p));
  assert(calls == 5 && delivered == 4);
  p.identity_heights = dims;
  p.end_image_rgb = nullptr;
  assert(!run(ctx,p));
  assert(calls == 5 && delivered == 4);
  p.end_image_rgb = pixels[3];
  p.end_width = 4;
  assert(!run(ctx,p));
  assert(calls == 5 && delivered == 4);
  p.end_width = 2;
  p.ref_image_rgb = pixels[0];
  assert(!run(ctx,p));
  assert(calls == 5 && delivered == 4);
  p.ref_image_rgb = nullptr;
  p.control_count = 1;
  assert(!run(ctx,p));
  assert(calls == 5 && delivered == 4);
  p.control_count = 0;
  // A cancelled actor-guided shot must not deliver a completed video frame.
  cancel_requested = true;
  const int delivered_before_cancel = delivered;
  assert(!run(ctx, p));
  assert(ctx.last_error == "cancelled");
  assert(delivered == delivered_before_cancel);
  assert(!progress_callback);
  cancel_requested = false;
  // Cancellation must not poison the next revision's native engine state.
  assert(run(ctx, p));
  assert(calls == 7 && delivered == 5);
  assert(!progress_callback);
#endif
}
