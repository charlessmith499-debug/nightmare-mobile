// Exercise the actual Android wrapper with an instrumented sd.cpp boundary.
#include "DitEngine.cpp"
#include "core/tara_memory.h"
#include <cassert>
#include <stdexcept>

namespace {
uint8_t first_image[] = {17, 18, 19};
uint8_t second_image[] = {23, 24, 25};
uint8_t guide_pixels[15] = {31, 32, 33, 41, 42, 43};
sd_image_t output{1, 1, 3, first_image};
int calls = 0;
int deliveries = 0;
int thermal_checkpoints = 0;
bool expect_tara = true;
bool fail_once = false;
bool expect_continuation = false;
bool reversed_pictures = false;
const float* expected_boxes = nullptr;
}

void sd_vid_gen_params_init(sd_vid_gen_params_t *params) { *params = {}; }
void sd_set_progress_callback(sd_progress_cb_t, void *) {}
void sd_set_preview_callback(sd_preview_cb_t, preview_t, int, bool, bool, void *) {}
void sd_cancel_generation(sd_ctx_t *, enum sd_cancel_mode_t) {}
void free_sd_audio(sd_audio_t *) {}
void free_sd_images(sd_image_t *, int) {}
sample_method_t str_to_sample_method(const char *) { return EULER_SAMPLE_METHOD; }

bool generate_video(sd_ctx_t *, const sd_vid_gen_params_t *request,
                    sd_image_t **frames, int *count, sd_audio_t **) {
    ++calls;
    assert(request->ref_images_count == (expect_tara ? 2 : 1));
    assert(request->ref_images[0].data == (reversed_pictures ? second_image : first_image));
    assert(request->ref_videos_count == (expect_tara ? 1 : 0));
    assert(request->init_image.data == (expect_continuation ? first_image : nullptr));
    assert(sd::tara_memory::subject_boxes == expected_boxes);
    assert(sd::tara_memory::subject_frames == (expected_boxes ? 5 : 0));
    if (expect_tara) {
        assert(request->ref_images[1].data == (reversed_pictures ? first_image : second_image));
        assert(request->ref_images[0].data != request->ref_images[1].data);
        const auto &guide = request->ref_videos[0];
        assert(guide.frame_count == 5 && guide.fps == 24);
        assert(guide.frames[0].data == guide_pixels);
        assert(guide.frames[1].data == guide_pixels + 3);
        sd::tara_memory::active = true;
        assert(sd::tara_memory::enabled(1u) && sd::tara_memory::enabled(2u) && sd::tara_memory::enabled(4u));
        sd::tara_memory::checkpoint();
        sd::tara_memory::active = false;
    }
    if (fail_once) {
        fail_once = false;
        throw std::runtime_error("test preparation failure");
    }
    *frames = &output;
    *count = 1;
    return true;
}

int main() {
    constexpr unsigned long long available = 3550 * 1024;
    assert(sd::tara_memory::can_allocate(available, 2300ULL << 20));
    assert(!sd::tara_memory::can_allocate(available, 2900ULL << 20));
    assert(!sd::tara_memory::can_allocate(610 * 1024, 0));
    assert(!sd::tara_memory::can_allocate(sd::tara_memory::reserve_kib, 1));
    assert(sd::tara_memory::can_allocate(0, 0));
    dit_set_tara_cpu_threads(2);
    assert(sd::tara_memory::threads_for(8) == 8);
    sd::tara_memory::active = true;
    assert(sd::tara_memory::threads_for(8) == 2);
    sd::tara_memory::active = false;

    dit_ctx ctx{};
    ctx.sd = reinterpret_cast<sd_ctx_t *>(&ctx);
    dit_video_params request{};
    request.fps = 24;
    request.frames = 5;
    request.ref_image_rgb = first_image;
    request.ref_width = request.ref_height = 1;
    dit_tara_params tara{second_image, 1, 1, guide_pixels, 1, 1, 5, 24, 7};
    auto deliver = [](int, int, const uint8_t *rgb, int, int, void *) {
        assert(rgb == first_image);
        ++deliveries;
        return true;
    };

    tara.guide_frames = 4;
    assert(!dit_generate_tara_v2(&ctx, &request, &tara, nullptr, nullptr, deliver, nullptr));
    assert(calls == 0);
    tara.guide_frames = 5;
    fail_once = true;
    assert(!dit_generate_tara_v2(&ctx, &request, &tara, nullptr, nullptr, deliver, nullptr));
    assert(ctx.last_error == "test preparation failure");
    assert(!active_tara && !g_active.ctx && sd::tara_memory::request_options == 0);
    auto thermal_progress = [](int step, int total, float, void *) {
        assert(step == 0 && total == -1);
        ++thermal_checkpoints;
        return true;
    };
    assert(dit_generate_tara_v2(&ctx, &request, &tara, thermal_progress, nullptr, deliver, nullptr));
    assert(thermal_checkpoints == 1 && sd::tara_memory::thermal_checkpoint == nullptr);
    float boxes[40]{};
    boxes[0] = 2.f;
    assert(!dit_generate_tara_pair_v1(&ctx, &request, &tara, boxes, 40, nullptr, nullptr, deliver, nullptr));
    assert(!dit_generate_tara_pair_v1(&ctx, &request, &tara, boxes, 39, nullptr, nullptr, deliver, nullptr));
    boxes[0] = 0.10f;
    boxes[1] = 0.15f;
    boxes[2] = 0.40f;
    boxes[3] = 0.80f;
    expected_boxes = boxes;
    assert(dit_generate_tara_pair_v1(&ctx, &request, &tara, boxes, 40, nullptr, nullptr, deliver, nullptr));
    expected_boxes = nullptr;
    assert(!sd::tara_memory::subject_boxes && sd::tara_memory::subject_frames == 0);

    request.start_image_rgb = first_image;
    request.width = request.height = 1;
    request.start_width = request.start_height = 1;
    expect_continuation = true;
    assert(dit_generate_tara_v2(&ctx, &request, &tara, nullptr, nullptr, deliver, nullptr));
    request.start_width = 2;
    assert(!dit_generate_tara_v2(&ctx, &request, &tara, nullptr, nullptr, deliver, nullptr));

    request.start_image_rgb = nullptr;
    request.ref_image_rgb = second_image;
    tara.second_image_rgb = first_image;
    expect_continuation = false;
    reversed_pictures = true;
    assert(dit_generate_tara_v2(&ctx, &request, &tara, nullptr, nullptr, deliver, nullptr));
    reversed_pictures = false;
    request.ref_image_rgb = first_image;
    expect_tara = false;
    expect_continuation = false;
    request.start_image_rgb = nullptr;
    assert(engine_generate_video(&ctx, &request, nullptr, nullptr, deliver, nullptr));
    assert(calls == 6 && deliveries == 5);
}
