import unittest
from audit_h3_fixed_baseline import baseline_interpretation


class TestBaselineInterpretation(unittest.TestCase):
    def setUp(self):
        self.m={"decoded_frames":22,"expected_frames":22,
                "prior_geometry":{"full_body":True,"edge":False},
                "camera_coverage":1.,"endpoint_camera":{"scale":1.},
                "peak_frame_displacement":.005}

    def test_stable_baseline_not_proof_of_anchor(self):
        self.assertTrue(baseline_interpretation(self.m).startswith("NO DRIFT CHALLENGE"))

    def test_drift_eligible_for_comparison(self):
        self.m["peak_frame_displacement"]=.04
        self.assertTrue(baseline_interpretation(self.m).startswith("DRIFT CHALLENGE OBSERVED"))

    def test_missing_evidence_remains_inconclusive(self):
        for update in ({"camera_coverage":.69},{"endpoint_camera":None},{"decoded_frames":21},
                       {"peak_frame_displacement":None},{"prior_geometry":{"full_body":False,"edge":False}}):
            with self.subTest(update=update):
                self.assertTrue(baseline_interpretation({**self.m,**update}).startswith("INCONCLUSIVE"))

if __name__=="__main__":
    unittest.main()
