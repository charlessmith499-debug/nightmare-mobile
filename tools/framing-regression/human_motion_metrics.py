"""Additional CPU-only diagnostics; not Android or release validation."""
import math
import numpy as np

# Angle measurements in actual pixel coordinates, not anisotropic normalized coordinates.
JOINTS = {
    "left_elbow": (11, 13, 15),
    "right_elbow": (12, 14, 16),
    "left_knee": (23, 25, 27),
    "right_knee": (24, 26, 28),
}


def camera_transform_metrics(matrix, width, height):
    """Summarize similarity motion from prior-background pixels to current pixels."""
    mat = np.asarray(matrix, dtype=float)
    if mat.shape != (2, 3) or not np.isfinite(mat).all() or min(width, height) <= 0:
        raise ValueError("Invalid background transform or image dimensions")
    size = np.array([width, height], dtype=float)
    center = size / 2
    points = np.array([[0, 0], [width, 0], [0, height], [width, height], center])
    shifts = (points @ mat[:, :2].T + mat[:, 2] - points) / size
    return {
        "center_shift": shifts[-1].tolist(),
        "shift_magnitude": float(np.linalg.norm(shifts[-1])),
        "scale": float(np.hypot(mat[0, 0], mat[1, 0])),
        "roll_degrees": float(math.degrees(math.atan2(mat[1, 0], mat[0, 0]))),
        "max_frame_displacement": float(np.linalg.norm(shifts, axis=1).max()),
    }


def joint_angles(pose, width, height, visibility=.5):
    """Projected elbow/knee angles; similarity transforms preserve these angles."""
    if pose is None or not np.isfinite(pose).all() or min(width, height) <= 0:
        return {}
    pixels = np.asarray(pose[:, :2], dtype=float) * [width, height]
    out = {}
    for name, (i, j, k) in JOINTS.items():
        if min(pose[i, 2], pose[j, 2], pose[k, 2]) < visibility:
            continue
        a, b = pixels[i] - pixels[j], pixels[k] - pixels[j]
        norm = np.linalg.norm(a) * np.linalg.norm(b)
        if norm <= 1e-8:
            continue
        out[name] = float(np.degrees(np.arccos(np.clip(np.dot(a, b) / norm, -1, 1))))
    return out


def joint_angle_changes(prior, current, width, height):
    a, b = joint_angles(prior, width, height), joint_angles(current, width, height)
    return {name: abs(b[name] - angle) for name, angle in a.items() if name in b}


def expanded_camera_diagnostic(baseline, corrected, scenario):
    """Separate provisional camera-only result; cannot prove human action."""
    for result in (baseline, corrected):
        if (result["decoded_frames"] != result["expected_frames"]
                or result["camera_coverage"] < .7
                or result["endpoint_camera"] is None
                or result.get("peak_frame_displacement") is None):
            return "INCONCLUSIVE: insufficient background transform coverage"
    b, c = baseline, corrected
    if scenario == "fixed":
        # A center-only estimate misses centered zoom and roll.
        if b["peak_frame_displacement"] < .04:
            return "INCONCLUSIVE: baseline did not demonstrate frame-wide camera drift"
        if c["peak_frame_displacement"] > .8 * b["peak_frame_displacement"]:
            return "FAIL: no meaningful frame-wide camera-drift reduction"
        return "CANDIDATE: frame-wide camera displacement reduced"
    if scenario == "zoom":
        bs, cs = b["endpoint_camera"]["scale"], c["endpoint_camera"]["scale"]
        if not 1.05 <= bs <= 1.20:
            return "INCONCLUSIVE: baseline does not demonstrate the approximately ten-percent zoom"
        if not 1.05 <= cs <= 1.20 or cs - 1 < .75 * (bs - 1):
            return "FAIL: corrected clip suppresses or overshoots intended zoom"
        return "CANDIDATE: intended zoom retained; review translation and roll separately"
    raise ValueError("Unknown camera scenario")
