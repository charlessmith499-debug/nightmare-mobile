import unittest
from compare_h3_background_evidence import compare


def synthetic(frames=5,peak=.005,missing=(),overlap=2,agreement=2):
    return {"frames":frames,"overlapping_frames":overlap,"agreement_frames":agreement,
            "frame_diagnostics":[{"frame":i,"supplemental_background":None if i in missing else
                                 {"max_frame_displacement":peak if i==1 else peak/2}}
                                for i in range(1,frames+1)]}


class Tests(unittest.TestCase):
    def test_stable_baseline_not_success(self):
        r=compare(synthetic(),synthetic(peak=.001),5)
        self.assertTrue(r["diagnostic_verdict"].startswith("NO DRIFT CHALLENGE"))
        self.assertFalse(r["release_approved"])

    def test_common_indices_not_independent_peaks(self):
        r=compare(synthetic(peak=.09,missing=(2,)),synthetic(peak=.001,missing=(1,)),5)
        self.assertEqual(r["matched_frame_indices"],[3,4,5])
        self.assertEqual(r["baseline"]["common_peak_frame_displacement"],.045)
        self.assertTrue(r["diagnostic_verdict"].startswith("INCONCLUSIVE"))

    def test_candidate_and_agreement(self):
        r=compare(synthetic(peak=.08),synthetic(peak=.02),5)
        self.assertTrue(r["diagnostic_verdict"].startswith("SUPPLEMENTAL CANDIDATE"))
        r=compare(synthetic(peak=.08),synthetic(peak=.02,agreement=1),5)
        self.assertTrue(r["diagnostic_verdict"].startswith("INCONCLUSIVE"))

    def test_missing_endpoint_and_bad_order(self):
        self.assertTrue(compare(synthetic(),synthetic(missing=(5,)),5)["diagnostic_verdict"].startswith("INCONCLUSIVE"))
        b=synthetic()
        b["frame_diagnostics"].reverse()
        with self.assertRaises(ValueError):
            compare(b,synthetic(),5)

if __name__=="__main__":
    unittest.main()
