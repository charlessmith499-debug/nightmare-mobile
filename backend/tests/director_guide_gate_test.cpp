#include "../src/DirectorGuideGate.hpp"
#include <cassert>
#include <initializer_list>
int main() {
  for (int abi : {0, 111, 112, 114}) {
    assert(!directorTimedGuidesAvailable(abi, false));
    assert(!directorTimedGuidesAvailable(abi, true));
  }
  assert(!rejectDirectorGuideRequest({false, false, false}));
  for (int mask = 1; mask < 8; ++mask) {
    assert(rejectDirectorGuideRequest({
      (mask & 1) != 0, (mask & 2) != 0, (mask & 4) != 0
    }));
  }
  return 0;
}
