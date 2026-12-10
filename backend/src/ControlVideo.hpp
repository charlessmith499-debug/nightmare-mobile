#ifndef CONTROLVIDEO_HPP
#define CONTROLVIDEO_HPP

#include "MemUtils.hpp"

#include <cstring>
#include <stdexcept>

// NMV1 files are finalized by the app before submission and retained for the
// lifetime of the render. Keep the RGB payload backed by that file.
class ControlVideo {
 public:
  explicit ControlVideo(const std::string &path) : file_(path) {
    constexpr size_t header_size = 20;
    if (!file_.valid() || file_.size < header_size ||
        std::memcmp(file_.data, "NMV1", 4) != 0) {
      throw std::invalid_argument("control_video is not an NMV1 file: " + path);
    }
    auto read_le32 = [](const uint8_t *p) {
      return uint32_t(p[0]) | (uint32_t(p[1]) << 8) |
             (uint32_t(p[2]) << 16) | (uint32_t(p[3]) << 24);
    };
    const auto w = read_le32(file_.data + 4);
    const auto h = read_le32(file_.data + 8);
    const auto count = read_le32(file_.data + 12);
    if (w == 0 || h == 0 || count == 0 || w > 4096 || h > 4096 ||
        count > 1000) {
      throw std::invalid_argument("control_video is not an NMV1 file: " + path);
    }
    const auto bytes = uint64_t(w) * h * count * 3;
    if (bytes > file_.size - header_size) {
      throw std::invalid_argument("control_video is short: " + path);
    }
    width = static_cast<int>(w);
    height = static_cast<int>(h);
    frames = static_cast<int>(count);
    const auto rate = read_le32(file_.data + 16);
    if (rate <= INT32_MAX) fps = static_cast<int>(rate);
  }

  const uint8_t *rgb() const { return file_.data + 20; }

  int width = 0;
  int height = 0;
  int frames = 0;
  int fps = 0;

 private:
  MmapFile file_;
};

#endif
