#pragma once
#include <chrono>
#include <condition_variable>
#include <mutex>

class VideoPause {
  std::mutex mutex;
  std::condition_variable changed;
  bool paused = false;

public:
  bool set(bool value) {
    {
      std::lock_guard<std::mutex> lock(mutex);
      paused = value;
    }
    if (!value) changed.notify_all();
    return value;
  }

  // Preserve five-second SSE heartbeats. Never hold the lock during socket I/O.
  template<class Heartbeat>
  long long wait(Heartbeat heartbeat) {
    using namespace std::chrono;
    std::unique_lock<std::mutex> lock(mutex);
    if (!paused) return 0;
    const auto start = steady_clock::now();
    while (paused) {
      lock.unlock();
      heartbeat();
      lock.lock();
      changed.wait_for(lock, seconds(5), [&]{ return !paused; });
    }
    return duration_cast<microseconds>(steady_clock::now() - start).count();
  }
};
