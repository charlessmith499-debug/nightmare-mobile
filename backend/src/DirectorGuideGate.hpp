#ifndef DIRECTOR_GUIDE_GATE_HPP
#define DIRECTOR_GUIDE_GATE_HPP

// Shared fail-closed admission rule for staged Director H3 guide requests.
// Do not enable this feature until the deployed endpoint and engine are verified.
struct DirectorGuideFields {
  bool timed_guides;
  bool end_image;
  bool director_shots;
  bool director_identities = false;
};

inline bool rejectDirectorGuideRequest(const DirectorGuideFields &fields) {
  // Presence, not truthiness, is the admission boundary: even an empty
  // timed_guides array or null end_image must never fall through to ordinary H3.
  return fields.timed_guides || fields.end_image || fields.director_shots ||
         fields.director_identities;
}

// Diagnostics must track the actual admission rule. ABI alone is insufficient.
inline bool directorTimedGuidesAvailable(int active_abi, bool h3) {
  return h3 && active_abi >= 112 &&
         !rejectDirectorGuideRequest({true, true, false});
}

#endif
