#include "../src/VideoPause.hpp"
#include <cassert>
#include <future>
#include <stdexcept>
int main() {
  VideoPause pause;
  assert(pause.wait([]{ assert(false); }) == 0);
  for (int i=0; i<100; ++i) {
    pause.set(true);
    std::promise<void> seen;
    auto task = std::async(std::launch::async, [&] {
      return pause.wait([&]{ seen.set_value(); });
    });
    seen.get_future().wait();
    pause.set(false);
    assert(task.wait_for(std::chrono::seconds(1)) == std::future_status::ready);
    assert(task.get() >= 0);
  }
  pause.set(true);
  try {
    pause.wait([]{ throw std::runtime_error("closed"); });
    assert(false);
  } catch (const std::runtime_error&) {}
  pause.set(false);
  assert(pause.wait([]{ assert(false); })==0);
}
