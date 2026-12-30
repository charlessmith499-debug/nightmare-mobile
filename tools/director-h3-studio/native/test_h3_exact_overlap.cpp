#include "h3_exact_overlap.hpp"
#include <cassert>
#include <cstdint>
using nightmare::h3::exact_overlap;
int main() {
    auto first = exact_overlap(56, 22, 24, 1, 48000, 112000, 0);
    assert(first.valid && first.video_frames_to_drop == 22);
    assert(first.audio_samples_to_drop == 44000);
    assert(first.output_video_frames == 34 && first.output_audio_samples == 68000);
    auto second = exact_overlap(56, 5, 24, 1, 48000, 112000, 34);
    assert(second.valid && second.audio_samples_to_drop == 10000);
    assert(second.output_video_frames == 51 && second.output_audio_samples == 102000);
    assert(!exact_overlap(5, 5, 24, 1, 48000, 10000, 0).valid);
    assert(!exact_overlap(56, 22, 24, 1, 48000, 100, 0).valid);
    // 30000/1001: cumulative rational boundary must not drift.
    auto ntsc = exact_overlap(56, 5, 30000, 1001, 48000, 100000, 97);
    assert(ntsc.valid && ntsc.audio_samples_to_drop > 0);
    assert(!exact_overlap(56, 22, 24, 1, 48000, 112000, INT64_MAX - 10).valid);
}
