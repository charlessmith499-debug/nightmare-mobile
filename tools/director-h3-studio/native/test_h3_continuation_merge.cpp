#include "h3_continuation_merge.hpp"
#include <cassert>
using namespace nightmare::h3;
int main() {
    ContinuationInputs i;
    i.engine_abi = 115;
    i.width = i.previous_width = 640;
    i.height = i.previous_height = 384;
    i.fps = i.previous_fps = 24;
    i.frames = i.previous_frames = 56;
    i.overlap_frames = 22;
    i.continuation_requested = true;
    i.has_latent_file = true;
    i.exact_overlap_assembler = true;
    i.identity_count = 2;
    const int32_t guides[] = {28, 40};
    i.timed_guide_count = 2;
    i.timed_guide_frames = guides;
    i.has_start_image = i.has_end_image = true;
    i.audio_enabled = i.previous_audio_enabled = i.audio_latents_present = true;
    auto ok = validate_continuation(i);
    assert(ok.mode == MergeMode::Continue && ok.held_frames == 22);
    assert(!ok.condition_start_image && ok.condition_end_image);
    i.hard_cut = true;
    assert(validate_continuation(i).mode == MergeMode::Independent);
    i.hard_cut = false;
    i.engine_abi = 114;
    assert(validate_continuation(i).mode == MergeMode::Reject);
    i.engine_abi = 115;
    i.audio_latents_present = false;
    assert(validate_continuation(i).mode == MergeMode::Reject);
    i.audio_latents_present = true;
    i.overlap_frames = 7;
    assert(validate_continuation(i).mode == MergeMode::Reject);
    i.overlap_frames = 22;
    const int32_t conflicting[] = {18, 40};
    i.timed_guide_frames = conflicting;
    assert(validate_continuation(i).mode == MergeMode::Reject);
    i.timed_guide_frames = guides;
    assert(validate_continuation(i).mode == MergeMode::Continue);
}
