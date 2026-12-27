#include "../src/DirectorGuideGate.hpp"
#include <cassert>
#include <initializer_list>
int main() {
  for (int abi : {0, 111, 112, 113, 114}) {
    assert(!directorTimedGuidesAvailable(abi, false));
    assert(!directorTimedGuidesAvailable(abi, true));
  }
  assert(directorGuideFieldMask({false, false, false}) == 0u);
  assert(!rejectDirectorGuideRequest({false, false, false}));
  // The default fourth field must remain denied when identities are supplied.
  assert(directorGuideFieldMask({false, false, false, true}) == 8u);
  assert(rejectDirectorGuideRequest({false, false, false, true}));
  // An empty legacy request is the only shape permitted past this guard.
  assert(!rejectDirectorGuideRequest({false, false, false, false}));
  // The endpoint must reject Director fields even if the caller supplies
  // a seemingly compatible future ABI. Admission is intentionally independent
  // of the reported native engine version until actual H3 inference is proven.
  for (int abi : {111, 112, 113, 114}) {
    for (int mask = 1; mask < 16; ++mask) {
      DirectorGuideFields fields{(mask & 1) != 0, (mask & 2) != 0,
                                 (mask & 4) != 0, (mask & 8) != 0};
      assert(!directorTimedGuidesAvailable(abi, true));
      assert(rejectDirectorGuideRequest(fields));
    }
  }
  for (int mask = 1; mask < 16; ++mask) {
    DirectorGuideFields fields{(mask & 1) != 0, (mask & 2) != 0,
                               (mask & 4) != 0, (mask & 8) != 0};
    assert(directorGuideFieldMask(fields) == static_cast<unsigned>(mask));
    assert(rejectDirectorGuideRequest(fields));
  }
  return 0;
}
