#pragma once
#include <algorithm>
#include <array>
#include <cstring>
#include <cstdint>
#include <new>
#include <string>
#include <vector>

// Owned by one LLM embedder under the engine generation lock. Only the
// original RGB inputs and four outputs are retained, never token positions.
struct H3Rgb {
    const unsigned char* data = nullptr;
    int w = 0, h = 0;
};

template<class Tensor>
class H3Identity {
    using Outputs = std::vector<Tensor>;
    struct Entry {
        std::vector<unsigned char> pixels;
        int w=0,h=0;
        std::vector<int64_t> shape;
        Outputs outputs;
        size_t bytes = 0;
    };
    std::array<Entry, 2> entries;
    std::string revision;
    size_t limit = 0;
public:
    void clear() {
        for (auto& e : entries) e = Entry{};
        revision.clear();
        limit = 0;
    }
    size_t bytes() const { return entries[0].bytes + entries[1].bytes; }
    void configure(const std::string& key, size_t budget) {
        budget = std::min<size_t>(budget, 16u << 20);
        if (key != revision || budget != limit || key.empty()) {
            clear();
            if (!key.empty() && key.size() <= 256 && budget > 4096) {
                revision = key;
                limit = budget;
            }
        }
    }
    template<class Encode>
    Outputs run(int picture, H3Rgb rgb, const Tensor& image, Encode encode, bool& hit) {
        hit = false;
        if (!limit || picture < 1 || picture > 2 || image.empty() || !rgb.data ||
            rgb.w<1 || rgb.h<1 || rgb.w>1024 || rgb.h>1024) return encode();
        auto& slot = entries[picture - 1];
        const size_t length = rgb.w*rgb.h*3;
        if (slot.bytes && slot.w==rgb.w && slot.h==rgb.h && slot.shape == image.shape() &&
            std::memcmp(slot.pixels.data(), rgb.data, length) == 0) {
            try {
                Outputs result = slot.outputs;
                hit = true;
                return result;
            } catch (const std::bad_alloc&) { clear(); }
        }
        slot = Entry{};
        Outputs result = encode();
        if (!limit || result.size() != 4) return result;
        size_t remaining = limit - bytes();
        size_t cost = 2048 + length; // allowance per entry for dimensions and container metadata
        auto fits = [&](const Tensor& t) {
            if (t.empty() || t.shape().size() > 8 || cost > remaining ||
                static_cast<size_t>(t.numel()) > (remaining-cost)/sizeof(float)) return false;
            cost += t.numel()*sizeof(float);
            return true;
        };
        if (image.shape().size()>8) return result;
        for (auto& t : result) if (!fits(t)) return result;
        try { slot = Entry{{rgb.data,rgb.data+length},rgb.w,rgb.h,image.shape(),result,cost}; }
        catch (const std::bad_alloc&) { clear(); }
        return result;
    }
};
