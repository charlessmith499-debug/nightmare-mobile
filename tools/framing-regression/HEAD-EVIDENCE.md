# Head evidence validation

Evaluated the archived 36 contact-sheet panels, using the saved MoveNet raw outputs and OpenCV frontal/profile Haar cascades (including mirrored profile detection).

- White attempt 1: 7/12 frames have two MoveNet instance scores >= 0.2; 5/12 have only one. White attempt 2: 6/12 have two, 6/12 only one. The 11 missing-instance frames do not contain reliable independent facial landmarks for the second person in the existing output.
- Frontal/profile Haar cascades on the upper 45% of each frame, enlarged 2x, equalized, scale factor 1.1, minNeighbors 4, minSize 20: no two-face detection in any of the 24 white panels. One blue panel yields two candidates, one apparently on background scenery. Do not use this detector to approve shots.
- Fixed 20x20 grayscale head-template matching with local search initialized from the first panel's MoveNet landmarks can follow displacement, but the woman's template includes her hat and does not establish independent head retention after removal. Blue drift terminal frames can produce misleading interior matches. Do not promote template correlation to verified head evidence.

Decision: keep existing acceptance safeguards. Independent head detection must be tested on overlap, profiles, occlusion, thrown props, and actual subject loss before it can approve continuation. Horizontal evidence remains a separate risk signal. No APK release or on-device generation verification from these experiments.
