import unittest
import numpy as np
from human_motion_metrics import (camera_transform_metrics, joint_angle_changes,
                                  expanded_camera_diagnostic)

W, H = 256, 384


def similarity(scale=1, roll=0, shift=(0, 0)):
    angle = np.deg2rad(roll)
    a = scale * np.array([[np.cos(angle), -np.sin(angle)],
                          [np.sin(angle), np.cos(angle)]])
    center = np.array([W, H]) / 2
    return np.column_stack((a, center + shift - a @ center))


def pose():
    p = np.zeros((33, 3))
    p[:, 2] = 1
    # Four independently measurable right-angle projected joints.
    xy = {11:(65,110),13:(45,150),15:(85,170),
          12:(160,110),14:(190,150),16:(150,180),
          23:(95,220),25:(70,264),27:(115,290),
          24:(150,220),26:(180,264),28:(135,295)}
    for k, (x, y) in xy.items():
        p[k, :2] = [x/W, y/H]
    return p


def stats(matrix, coverage=1):
    cam = camera_transform_metrics(matrix, W, H)
    return {"decoded_frames":17,"expected_frames":17,"camera_coverage":coverage,
            "endpoint_camera":cam,"peak_frame_displacement":cam["max_frame_displacement"]}


class MotionTests(unittest.TestCase):
    def test_static(self):
        m = camera_transform_metrics(similarity(), W, H)
        self.assertAlmostEqual(m["max_frame_displacement"],0)
        self.assertAlmostEqual(m["scale"],1)

    def test_translation(self):
        m = camera_transform_metrics(similarity(shift=(25.6,0)), W,H)
        self.assertAlmostEqual(m["shift_magnitude"],.1)
        self.assertAlmostEqual(m["max_frame_displacement"],.1)

    def test_centered_zoom_not_static(self):
        m = camera_transform_metrics(similarity(scale=1.10),W,H)
        self.assertAlmostEqual(m["shift_magnitude"],0)
        self.assertAlmostEqual(m["scale"],1.1)
        self.assertGreater(m["max_frame_displacement"],.04)

    def test_centered_roll_not_static(self):
        m = camera_transform_metrics(similarity(roll=12),W,H)
        self.assertAlmostEqual(m["shift_magnitude"],0)
        self.assertAlmostEqual(m["roll_degrees"],12)
        self.assertGreater(m["max_frame_displacement"],.04)

    def test_joint_angles_invariant_to_camera(self):
        p = pose()
        mat = similarity(scale=1.1,roll=12,shift=(8,-7))
        q = p.copy()
        q[:,:2] = ((p[:,:2]*[W,H])@mat[:,:2].T+mat[:,2])/[W,H]
        changes = joint_angle_changes(p,q,W,H)
        self.assertEqual(len(changes),4)
        self.assertLess(max(changes.values()),1e-9)

    def test_actual_elbow_motion(self):
        p = pose()
        q = p.copy()
        q[15,:2] = [45/W,100/H]
        changes = joint_angle_changes(p,q,W,H)
        self.assertGreater(changes["left_elbow"],20)
        self.assertAlmostEqual(changes["right_elbow"],0)
        q[15,2] = .1
        self.assertNotIn("left_elbow",joint_angle_changes(p,q,W,H))

    def test_camera_verdicts(self):
        static, zoom, roll = stats(similarity()),stats(similarity(scale=1.1)),stats(similarity(roll=12))
        self.assertTrue(expanded_camera_diagnostic(zoom,static,"fixed").startswith("CANDIDATE"))
        self.assertTrue(expanded_camera_diagnostic(roll,roll,"fixed").startswith("FAIL"))
        self.assertTrue(expanded_camera_diagnostic(zoom,static,"zoom").startswith("FAIL"))
        self.assertTrue(expanded_camera_diagnostic(zoom,zoom,"zoom").startswith("CANDIDATE"))
        self.assertTrue(expanded_camera_diagnostic(zoom,stats(similarity(),.2),"fixed").startswith("INCONCLUSIVE"))


if __name__ == "__main__":
    unittest.main()
