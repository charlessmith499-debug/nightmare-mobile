import unittest
from run_h3_challenge import plan_challenge,REQUESTED,ACTION,CAMERA
from audit_h3_paired_evidence import command_fingerprint
from h3_challenge_policy import baseline_gate,zoom_pair_result


class ChallengeTests(unittest.TestCase):
    def setUp(self):
        self.strict={"decoded_frames":39,"expected_frames":39,"prior_geometry":{"full_body":True,"edge":False},
                     "articulation_coverage":1.,"peak_articulation":.3}
        self.bg={"frames":39,"supplemental_camera_frames":34,"supplemental_endpoint":{"scale":1.10},
                 "overlapping_frames":8,"agreement_frames":8,"supplemental_peak_frame_displacement":.07}

    def test_preregistered_commands(self):
        for scenario in ("fixed","zoom"):
            na,a=plan_challenge(scenario,"baseline","sd-cli")
            nb,b=plan_challenge(scenario,"corrected","sd-cli")
            x,y=command_fingerprint(a),command_fingerprint(b)
            self.assertEqual(x["normalized_argv_sha256"],y["normalized_argv_sha256"])
            self.assertEqual((x["anchor_option_count"],y["anchor_option_count"]),(0,1))
            self.assertEqual(a[a.index("--video-frames")+1],str(REQUESTED))
            self.assertIn(ACTION+CAMERA[scenario],a[a.index("-p")+1])
            self.assertEqual(a[a.index("--seed")+1],"1234")
            self.assertNotEqual(na,nb)

    def test_fixed_gate_requires_actual_drift(self):
        self.assertTrue(baseline_gate("fixed",self.strict,self.bg,39)["run_corrected"])
        self.assertFalse(baseline_gate("fixed",self.strict,{**self.bg,"supplemental_peak_frame_displacement":.002},39)["run_corrected"])

    def test_zoom_gate_requires_actual_zoom(self):
        self.assertTrue(baseline_gate("zoom",self.strict,self.bg,39)["run_corrected"])
        self.assertFalse(baseline_gate("zoom",self.strict,{**self.bg,"supplemental_endpoint":{"scale":1.01}},39)["run_corrected"])

    def test_missing_data_never_qualifies(self):
        for bg in ({**self.bg,"supplemental_camera_frames":20},{**self.bg,"agreement_frames":7},
                   {**self.bg,"supplemental_endpoint":None}):
            self.assertFalse(baseline_gate("fixed",self.strict,bg,39)["run_corrected"])
        self.assertFalse(baseline_gate("zoom",{**self.strict,"peak_articulation":.01},self.bg,39)["run_corrected"])

    def test_zoom_pair_rejects_camera_lock(self):
        common={"common_coverage":.85,"endpoint_measured_in_both":True}
        r=zoom_pair_result(self.bg,self.bg,common,39)
        self.assertTrue(r["background_diagnostic"].startswith("CANDIDATE"))
        self.assertFalse(r["release_approved"])
        r=zoom_pair_result(self.bg,{**self.bg,"supplemental_endpoint":{"scale":1.01}},common,39)
        self.assertTrue(r["background_diagnostic"].startswith("FAIL"))

if __name__=="__main__":
    unittest.main()
