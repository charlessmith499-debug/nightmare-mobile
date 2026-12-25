#include "../src/DirectorGuideGate.hpp"
#include <cassert>
int main() {
  assert(!rejectDirectorGuideRequest({false, false, false}));
  for (int mask = 1; mask < 8; ++mask) {
    assert(rejectDirectorGuideRequest({
      (mask & 1) != 0, (mask & 2) != 0, (mask & 4) != 0
    }));
  }
  return 0;
}
