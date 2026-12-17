"""Prospective diagnostic gate for CPU challenge runs, never a release gate."""
import math

MIN_CAMERA_COVERAGE=.70
MIN_DRIFT=.04
MIN_ZOOM=1.05
MAX_ZOOM=1.20
MIN_ARTICULATION=.08


def usable_background(report, frames):
    return (report["frames"]==frames
            and report["supplemental_camera_frames"]/frames>=MIN_CAMERA_COVERAGE
            and report["supplemental_endpoint"] is not None
            and 0<report["overlapping_frames"]==report["agreement_frames"])


def baseline_gate(scenario, strict, supplemental, frames):
    if scenario not in ("fixed","zoom") or frames<=0:
        raise ValueError("unknown scenario or invalid frame count")
    reasons=[]
    if strict["decoded_frames"]!=frames or strict["expected_frames"]!=frames:
        reasons.append("invalid decoded length")
    if not strict["prior_geometry"]["full_body"] or strict["prior_geometry"]["edge"]:
        reasons.append("original starting frame not eligible")
    if strict["articulation_coverage"]<.7 or strict["peak_articulation"] is None or strict["peak_articulation"]<MIN_ARTICULATION:
        reasons.append("intended subject movement not reliably observed")
    if not usable_background(supplemental,frames):
        reasons.append("supplemental background coverage or independent agreement insufficient")
    if scenario=="fixed":
        peak=supplemental["supplemental_peak_frame_displacement"]
        if peak is None or not math.isfinite(peak) or peak<MIN_DRIFT:
            reasons.append("baseline did not exhibit predeclared meaningful drift")
    else:
        end=supplemental["supplemental_endpoint"]
        if end is None or not MIN_ZOOM<=end["scale"]<=MAX_ZOOM:
            reasons.append("baseline did not demonstrate requested approximately 10 percent zoom")
    return {"scenario":scenario,"actual_frames":frames,"run_corrected":not reasons,
            "reasons":reasons,"criteria":{"min_camera_coverage":MIN_CAMERA_COVERAGE,
              "min_drift":MIN_DRIFT,"zoom_scale_range":[MIN_ZOOM,MAX_ZOOM],"min_articulation":MIN_ARTICULATION},
            "release_approved":False,
            "limitations":"Supplemental eligibility selects informative experimental controls only; strict pose/action/Android release validation is unchanged."}


def zoom_pair_result(b,c,common,frames):
    """Zoom must be observed at the same real endpoint on both clips."""
    coverage=common["common_coverage"]
    endpoint=common["endpoint_measured_in_both"]
    agreement=all(x["overlapping_frames"]>0 and x["agreement_frames"]==x["overlapping_frames"] for x in (b,c))
    bs=(b["supplemental_endpoint"] or {}).get("scale")
    cs=(c["supplemental_endpoint"] or {}).get("scale")
    if coverage<MIN_CAMERA_COVERAGE or not endpoint or not agreement:
        verdict="INCONCLUSIVE: inadequate common measurement or cross-check"
    elif bs is None or not MIN_ZOOM<=bs<=MAX_ZOOM:
        verdict="INCONCLUSIVE: control did not demonstrate intended zoom"
    elif cs is None or not MIN_ZOOM<=cs<=MAX_ZOOM or cs-1<.75*(bs-1):
        verdict="FAIL: anchor suppressed or overshot intended zoom"
    else:
        verdict="CANDIDATE: intended zoom retained; strict and manual checks still required"
    return {"scenario":"zoom","frames":frames,"baseline_endpoint_scale":bs,
            "corrected_endpoint_scale":cs,"common_coverage":coverage,
            "endpoint_measured_in_both":endpoint,"background_diagnostic":verdict,
            "release_approved":False}
