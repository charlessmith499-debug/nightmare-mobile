#include "../src/DirectorGuideGate.hpp"
#include <cassert>
#include <initializer_list>
int main() {
  for (int abi : {0, 111, 112, 113, 114}) {
    assert(!directorTimedGuidesAvailable(abi, false));
    assert(!directorTimedGuidesAvailable(abi, true));
  }
  assert(!rejectDirectorGuideRequest({false, false, false}));
  for (int mask = 1; mask < 16; ++mask) {
    assert(rejectDirectorGuideRequest({
      (mask & 1) != 0, (mask & 2) != 0, (mask & 4) != 0, (mask & 8) != 0
    }));
  }
  return 0;
}
