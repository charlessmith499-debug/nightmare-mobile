#pragma once
#include <cstddef>
#include <cmath>
#include <limits>
namespace h3_anchor {
// Experimental x0 projection. Packed layout: [W,H,T,Cvideo+Caudio,1].
// Clean anchor is a separate, already encoded [W,H,1,Cvideo,1] slice.
// No allocation, no audio writes, no sampler evaluation. Not a camera lock.
inline bool blend_first(float* prediction, std::size_t count,
                        const float* anchor, std::size_t anchor_count,
                        std::size_t w, std::size_t h, std::size_t t,
                        std::size_t video_channels, std::size_t packed_channels,
                        float strength) noexcept {
    const auto max = std::numeric_limits<std::size_t>::max();
    if (!prediction || !anchor || !w || !h || !t || !video_channels ||
        packed_channels < video_channels || !std::isfinite(strength) ||
        strength < 0.f || strength > .5f || w > max/h) return false;
    const auto plane = w*h;
    if (plane > max/t || plane > max/video_channels) return false;
    const auto stride = plane*t;
    if (stride > max/packed_channels || count != stride*packed_channels ||
        anchor_count != plane*video_channels) return false;
    if (strength == 0.f) return true;
    // Preflight all touched values before mutating anything.
    for (std::size_t c=0; c<video_channels; ++c)
        for (std::size_t i=0; i<plane; ++i)
            if (!std::isfinite(prediction[c*stride+i]) ||
                !std::isfinite(anchor[c*plane+i])) return false;
    for (std::size_t c=0; c<video_channels; ++c)
        for (std::size_t i=0; i<plane; ++i) {
            auto& x=prediction[c*stride+i];
            x=(1.f-strength)*x+strength*anchor[c*plane+i];
        }
    return true;
}
}
