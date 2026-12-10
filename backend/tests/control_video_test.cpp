#include "../src/ControlVideo.hpp"

#include <array>
#include <cassert>

int main() {
  char path[] = "/tmp/nightmare-control-video-XXXXXX";
  const int fd = mkstemp(path);
  assert(fd >= 0);
  ScopeExit cleanup{[&] {
    close(fd);
    unlink(path);
  }};

  // A sparse 2.3 GB RGB payload exercises a large file without writing or
  // allocating the intervening bytes. 1280 x 720 x 832 x 3 = 2,300,313,600.
  std::array<uint8_t, 20> header{
      'N', 'M', 'V', '1', 0, 5, 0, 0, 208, 2, 0, 0, 64, 3, 0, 0, 24};
  assert(write(fd, header.data(), header.size()) == ssize_t(header.size()));
  const off_t last = 20 + 2300313600LL - 1;
  const uint8_t sample = 173;
  assert(pwrite(fd, &sample, 1, last) == 1);
  {
    ControlVideo clip(path);
    assert(clip.width == 1280 && clip.height == 720 && clip.frames == 832);
    assert(clip.rgb()[0] == 0 && clip.rgb()[last - 20] == sample);
  }

  auto rejects_file = [&] {
    try {
      ControlVideo clip(path);
      return false;
    } catch (const std::invalid_argument &) {
      return true;
    }
  };
  assert(ftruncate(fd, last) == 0);
  assert(rejects_file());
  assert(ftruncate(fd, 19) == 0);
  assert(rejects_file());
  header[4] = 1;
  header[5] = 16;  // Width 4097, outside the accepted range.
  assert(pwrite(fd, header.data(), header.size(), 0) == ssize_t(header.size()));
  assert(rejects_file());
}
