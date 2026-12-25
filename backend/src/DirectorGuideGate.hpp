#ifndef DIRECTOR_GUIDE_GATE_HPP
#define DIRECTOR_GUIDE_GATE_HPP

// Shared fail-closed admission rule for staged Director H3 guide requests.
// Do not enable this feature until the deployed endpoint and engine are verified.
struct DirectorGuideFields {
  bool timed_guides;
  bool end_image;
  bool director_shots;
};

inline bool rejectDirectorGuideRequest(const DirectorGuideFields &fields) {
  return fields.timed_guides || fields.end_image || fields.director_shots;
}

#endif
