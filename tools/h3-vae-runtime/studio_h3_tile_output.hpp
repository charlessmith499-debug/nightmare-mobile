#pragma once
#include <algorithm>
#include <cstdint>

namespace studio_h3 {
// A tile has already been overlap-blended by the existing H3 decoder.
// Emit its valid prefix in order; discard only final padding frames.
template <typename Sink>
bool emit_tile(int64_t available, int64_t expected, int64_t& written, Sink&& sink) {
    if (available < 0 || expected <= 0 || written < 0 || written > expected) return false;
    const int64_t take = std::min(available, expected - written);
    if (take > 0 && !sink(take)) return false;
    written += take;
    return true;
}
}
