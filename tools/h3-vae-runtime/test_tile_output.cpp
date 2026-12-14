#include "studio_h3_tile_output.hpp"
#include <cassert>
#include <cstdio>
#include <vector>

int main() {
    // Synthetic already-blended tiles, including padding on the last tile.
    // Compare streaming to the former concatenate-then-crop behavior.
    for (int64_t expected = 22; expected <= 243; expected += 17) {
        std::vector<int> reference, streamed;
        int64_t written = 0;
        int next = 0;
        for (int64_t t = 0; t < (expected + 16) / 17; ++t) {
            const int64_t count = t == (expected + 16) / 17 - 1 ? 25 : 17;
            std::vector<int> tile;
            for (int64_t k = 0; k < count; ++k) tile.push_back(next++);
            reference.insert(reference.end(), tile.begin(), tile.end());
            assert(studio_h3::emit_tile(count, expected, written, [&](int64_t take) {
                streamed.insert(streamed.end(), tile.begin(), tile.begin() + take);
                return true;
            }));
        }
        reference.resize(expected);
        assert(written == expected && streamed == reference);
        assert(studio_h3::emit_tile(10, expected, written, [](int64_t) { assert(false); return false; }));
    }
    int64_t written = 0;
    assert(!studio_h3::emit_tile(17, 22, written, [](int64_t) { return false; }));
    assert(written == 0);
    assert(!studio_h3::emit_tile(-1, 22, written, [](int64_t) { return true; }));
    puts("H3 temporal output: order, final padding, frame count and sink failure passed");
}
