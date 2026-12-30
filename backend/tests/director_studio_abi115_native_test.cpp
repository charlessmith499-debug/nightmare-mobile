// Exercise production DitEngine.cpp with a recording SD C boundary.
#include "DitEngine.cpp"
#include <cassert>
#include <fstream>

static_assert(DIT_ENGINE_ABI_VERSION == 115);
struct sd_ctx_t {};
static sd_progress_cb_t progress_cb;
static uint8_t pixels[32 * 32 * 3]{};
static int calls, handoffs, cancels, resets;
static bool expect_hold, expect_keep, delivery = true, cancel = false;
void sd_vid_gen_params_init(sd_vid_gen_params_t *p) { *p = {}; }
void sd_set_progress_callback(sd_progress_cb_t cb, void *) { progress_cb = cb; }
void sd_set_preview_callback(sd_preview_cb_t, preview_t, int, bool, bool, void *) {}
void sd_cancel_generation(sd_ctx_t *, sd_cancel_mode_t m) {
  if (m == SD_CANCEL_ALL) ++cancels;
  if (m == SD_CANCEL_RESET) ++resets;
}
sample_method_t str_to_sample_method(const char *) { std::abort(); }
void free_sd_images(sd_image_t *, int n) { assert(n == 1); }
void free_sd_audio(sd_audio_t *) { std::abort(); }
bool generate_video(sd_ctx_t *, const sd_vid_gen_params_t *p, sd_image_t **out,
                    int *count, sd_audio_t **) {
  ++calls;
  assert(bool(p->nm_continue_latents) == expect_hold);
  assert(bool(p->nm_keep_latents) == expect_keep);
  assert(p->nm_continue_frames == (expect_hold ? 5 : 0));
  if (expect_hold) {
    assert(!p->init_image.data);
    assert(p->ref_images_count == 1 && p->ref_images[0].data == pixels);
    assert(p->studio_count == 2 && p->studio_frames[0] == 17 && p->studio_frames[1] == 55);
  }
  if (expect_keep) {
    std::ofstream f(p->nm_keep_latents, std::ios::binary);
    f << std::string(64, 'c');
    assert(f.good());
  }
  forward_log(static_cast<sd_log_level_t>(0), "generate_video 32x32x56", nullptr);
  if (progress_cb) progress_cb(1, 4, .25f, nullptr);
  static sd_image_t frame{32, 32, 3, pixels};
  *out = &frame;
  *count = 1;
  return true;
}
bool studio_h3_generate_with_handoff(sd_ctx_t *ctx, const sd_vid_gen_params_t *p,
                                    const char *, sd_image_t **out, int *n, sd_audio_t **audio) {
  ++handoffs;
  return generate_video(ctx,p,out,n,audio);
}
static bool run(dit_ctx &ctx, dit_video_params &p) {
  return engine_generate_video(&ctx,&p,
    [](int, int, float, void*) { return !cancel; }, nullptr,
    [](int, int, const uint8_t*, int, int, void*) { return delivery; }, nullptr);
}
static bool exists(const std::string& name) { return ::access(name.c_str(), F_OK) == 0; }
int main() {
  char dir[] = "/tmp/studio-abi115-XXXXXX";
  assert(::mkdtemp(dir));
  std::string in = std::string(dir)+"/in", out = std::string(dir)+"/out";
  std::ofstream(in) << std::string(64,'i');
  sd_ctx_t sd;
  dit_ctx ctx;
  ctx.sd = &sd;
  ctx.h3 = true;
  dit_video_params p{};
  p.width=p.height=32; p.frames=56; p.fps=24; p.steps=4;
  p.start_image_rgb=pixels; p.start_width=p.start_height=32;
  assert(run(ctx,p)); // baseline image-to-video
  p.start_image_rgb=nullptr;
  p.keep_latents_path=out.c_str();
  expect_keep=true;
  assert(run(ctx,p) && exists(out) && !exists(out+".pending"));
  const int before = calls;
  assert(!run(ctx,p) && calls==before); // no replacement of an existing checkpoint
  std::remove(out.c_str());
  p.continue_latents_path=in.c_str(); p.continue_frames=5;
  const uint8_t* refs[]={pixels,pixels,pixels};
  int dims[]={32,32,32}, indices[]={-1000,17,55};
  p.av_reference_count=3; p.av_reference_rgb=refs;
  p.av_reference_width=dims; p.av_reference_height=dims; p.av_frame_indices=indices;
  p.studio_handoff_dir=dir;
  expect_hold=true;
  assert(run(ctx,p) && handoffs==1 && exists(out)); // actual production route
  std::remove(out.c_str());
  indices[1]=4;
  assert(!run(ctx,p) && !exists(out));
  indices[1]=17;
  p.start_image_rgb=pixels;
  assert(!run(ctx,p));
  p.start_image_rgb=nullptr;
  p.continue_frames=6;
  assert(!run(ctx,p));
  p.continue_frames=5;
  p.fps=25; assert(!run(ctx,p)); p.fps=24;
  ctx.h3=false; assert(!run(ctx,p)); ctx.h3=true;
  delivery=false;
  assert(!run(ctx,p) && !exists(out) && !exists(out+".pending"));
  delivery=true; cancel=true;
  assert(!run(ctx,p) && !exists(out) && !exists(out+".pending") && cancels && resets);
  cancel=false;
  assert(run(ctx,p) && exists(out));
  std::remove(out.c_str()); std::remove(in.c_str());
  assert(!run(ctx,p));
  p.continue_latents_path=nullptr; p.continue_frames=5;
  assert(!run(ctx,p));
  assert(::rmdir(dir)==0);
  std::puts("ABI115 production wrapper: baseline, checkpoint, continuation, identity, timed-guide, handoff, cancellation passed");
}
