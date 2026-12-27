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

// Expose the rejected field mask for native regression tests and diagnostics.
inline unsigned directorGuideFieldMask(const DirectorGuideFields &fields) {
  return (fields.timed_guides ? 1u : 0u) |
         (fields.end_image ? 2u : 0u) |
         (fields.director_shots ? 4u : 0u) |
         (fields.director_identities ? 8u : 0u);
}

inline bool rejectDirectorGuideRequest(const DirectorGuideFields &fields) {
  // Presence, not truthiness, is the admission boundary: even an empty
  // timed_guides array or null end_image must never fall through to ordinary H3.
  return directorGuideFieldMask(fields) != 0;
}

// Diagnostics must track the actual admission rule. ABI alone is insufficient.
inline bool directorTimedGuidesAvailable(int active_abi, bool h3) {
  return h3 && active_abi >= 112 &&
         !rejectDirectorGuideRequest({true, true, false});
}

#endif
