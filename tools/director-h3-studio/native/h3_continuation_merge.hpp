#pragma once
#include <cstdint>

namespace nightmare::h3 {
// ABI115 conditioning merge contract. ABI114's ordinary render path is unchanged.
struct ContinuationInputs {
    int engine_abi = 0;
    int width = 0, height = 0, fps = 0, frames = 0;
    int previous_width = 0, previous_height = 0, previous_fps = 0, previous_frames = 0;
    int overlap_frames = 0;
    int identity_count = 0, timed_guide_count = 0;
    const int32_t *timed_guide_frames = nullptr;
    bool continuation_requested = false;
    bool hard_cut = false;
    bool has_start_image = false;
    bool has_end_image = false;
    bool has_latent_file = false;
    bool audio_enabled = false;
    bool previous_audio_enabled = false;
    bool audio_latents_present = false;
    bool exact_overlap_assembler = false;
};
enum class MergeMode { Independent, Continue, Reject };
struct MergeResult {
    MergeMode mode;
    int held_frames;
    bool condition_start_image;
    bool condition_end_image;
    const char *reason;
};
inline MergeResult validate_continuation(const ContinuationInputs &in) {
    const MergeResult independent{MergeMode::Independent, 0, in.has_start_image, in.has_end_image, "independent shot"};
    if (!in.continuation_requested || in.hard_cut) return independent;
    auto reject = [](const char *reason) { return MergeResult{MergeMode::Reject, 0, false, false, reason}; };
    if (in.engine_abi < 115) return reject("paired ABI115 required");
    if (!in.has_latent_file) return reject("continuation checkpoint missing");
    if (!in.exact_overlap_assembler) return reject("exact overlap assembly required");
    if (in.width <= 0 || in.height <= 0 || in.fps <= 0 || in.frames <= 0 ||
        in.previous_width != in.width || in.previous_height != in.height || in.previous_fps != in.fps)
        return reject("incompatible frame geometry");
    if (in.overlap_frames != 5 && in.overlap_frames != 22) return reject("invalid H3 overlap");
    if (in.previous_frames < in.overlap_frames || in.frames <= in.overlap_frames)
        return reject("insufficient frames for overlap");
    if (in.identity_count < 0 || in.identity_count > 4 || in.timed_guide_count < 0 || in.timed_guide_count > 2)
        return reject("invalid Director conditioning count");
    // A pose guide in the retained interval would conflict with frozen latents.
    // Guides are in the new clip's frame coordinates, strictly ordered.
    if (in.timed_guide_count && !in.timed_guide_frames)
        return reject("timed-guide frame indices missing");
    int32_t last = in.overlap_frames - 1;
    for (int k = 0; k < in.timed_guide_count; ++k) {
        const int32_t frame = in.timed_guide_frames[k];
        if (frame <= last || frame >= in.frames - 1)
            return reject("timed guide overlaps held frames or is unordered");
        last = frame;
    }
    if (in.audio_enabled != in.previous_audio_enabled || (in.audio_enabled && !in.audio_latents_present))
        return reject("audio continuation unavailable");
    // Held video/audio latents own the opening interval; avoid double-conditioning frame zero.
    // Identity references, interior pose guides and the end image remain available.
    return {MergeMode::Continue, in.overlap_frames, false, in.has_end_image, "continue with held opening latents"};
}
}
