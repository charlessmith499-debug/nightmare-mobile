# Archived human camera re-audit (diagnostic only)

Package 699 remains blocked. The native anchor implementation, existing challenge gate,
strict pose/framing policy, model, Android source, and APK are unchanged.

The completed 39-frame controls in run 50090679532 had insufficient automated
background coverage: fixed 17/39 supplemental (strict 11/39), zoom 0/39.
The strict method couples camera measurement to confident full-body/edge checks;
the supplemental method conservatively masks a full vertical envelope and requires
bilateral correspondences. The narrow residual regions and changing subject/prop
geometry are implicated, but exact rejection stages must be reproduced with the
original dependency set before attributing each failure.

This read-only archival audit:

* Checks pinned AVI, real prior, and original report hashes and checks every archived
  frame byte-for-pixel against an independent AVI decode.
* Uses reviewer-selected fixture-specific background boxes to look for stationary
  foliage. This is a manual diagnostic, not an automated multi-person mask.
* Uses reciprocal multiscale, locally normalized patch correlations, uniqueness,
  distributed bilateral similarity consensus and reprojection checks. Missing
  measurements remain null. Scale, translation and rotation are separate.
* Has known-transform and rejection tests; generates inlier overlays for human review
  and compares overlapping old transforms without changing their gate.
* Traces original unmodified estimator returns on the pinned original sources,
  confirms acceptance matches the archive, and reports rejection line and match
  counts. Failure to reproduce is recorded rather than silently repaired.

Initial local five-frame samples at indices 1/10/20/30/39: fixed 5/5 matches,
endpoint scale approximately 1.0007; zoom 2/5, frame 10 scale approximately
1.0731, endpoint unavailable. Neither result authorizes a corrected render under the
original prospective gate. More complete re-audit is necessary. These are
retrospective samples on one fixture, not proof of the anchor's efficacy or release.
The earlier human pair's native 4/4 evidence remains valid as activation evidence only.
