#pragma once
#include <cstdint>
#include <limits>

namespace nightmare::h3 {
// Pure native shot-boundary planner. No media is published until both streams
// and the next latent checkpoint have been durably written.
struct OverlapAssembly {
    int64_t video_frames_to_drop = 0;
    int64_t audio_samples_to_drop = 0;
    int64_t output_video_frames = 0;
    int64_t output_audio_samples = 0;
    bool valid = false;
};
inline OverlapAssembly exact_overlap(int64_t generated_frames, int64_t overlap_frames,
                                     int64_t fps_num, int64_t fps_den,
                                     int64_t sample_rate, int64_t generated_samples,
                                     int64_t prior_output_frames) {
    OverlapAssembly result;
    if (generated_frames <= overlap_frames || overlap_frames < 0 || fps_num <= 0 ||
        fps_den <= 0 || sample_rate <= 0 || generated_samples < 0 ||
        prior_output_frames < 0 || fps_den > INT64_MAX / sample_rate) return result;
    const int64_t scale = fps_den * sample_rate;
    if (generated_frames > INT64_MAX - prior_output_frames ||
        generated_frames > INT64_MAX / scale ||
        prior_output_frames > INT64_MAX / scale ||
        prior_output_frames + generated_frames > INT64_MAX / scale) return result;
    // Round the global frame boundaries to audio samples. Independent rounding
    // per shot would accumulate drift at every join.
    const int64_t start = prior_output_frames * scale / fps_num;
    const int64_t overlap_end = (prior_output_frames + overlap_frames) * scale / fps_num;
    const int64_t output_end = (prior_output_frames + generated_frames) * scale / fps_num;
    if (overlap_end < start || output_end < overlap_end) return result;
    const int64_t drop = overlap_end - start;
    const int64_t remaining = output_end - overlap_end;
    if (drop > generated_samples || remaining > generated_samples - drop) return result;
    result.video_frames_to_drop = overlap_frames;
    result.audio_samples_to_drop = drop;
    result.output_video_frames = generated_frames - overlap_frames;
    result.output_audio_samples = remaining;
    result.valid = true;
    return result;
}
}
