import unittest
from render_h3_human_case import plan_case, CAMERA_PROMPTS, resolve_native_frames
from audit_h3_paired_evidence import command_fingerprint


class PlanTests(unittest.TestCase):
    def test_prior(self):
        name,n,argv=plan_case("prior","sd-cli",256,384)
        self.assertEqual((name,n),("human-probe",9))
        self.assertNotIn("-i",argv)
        self.assertEqual(command_fingerprint(argv)["anchor_option_count"],0)

    def test_pair_is_matched(self):
        for scenario in ("fixed","zoom"):
            _,n,a=plan_case(scenario+"-baseline","sd-cli",256,384)
            _,k,b=plan_case(scenario+"-corrected","sd-cli",256,384)
            self.assertEqual((n,k),(17,17))
            ac,bc=command_fingerprint(a),command_fingerprint(b)
            self.assertEqual(ac["normalized_argv_sha256"],bc["normalized_argv_sha256"])
            self.assertEqual((ac["anchor_option_count"],bc["anchor_option_count"]),(0,1))
            self.assertIn("cpu-evidence/human-prior.png",a)
            self.assertIn(CAMERA_PROMPTS[scenario],a[a.index("-p")+1])

    def test_scenarios_differ_by_camera_intent(self):
        _,_,a=plan_case("fixed-baseline","sd-cli",384,256)
        _,_,b=plan_case("zoom-baseline","sd-cli",384,256)
        self.assertNotEqual(command_fingerprint(a)["normalized_argv_sha256"],
                            command_fingerprint(b)["normalized_argv_sha256"])
        self.assertEqual(a[a.index("-W")+1],"384")
        self.assertEqual(a[a.index("-H")+1],"256")

    def test_observed_alignment(self):
        log = "align video frames from 9 to 22 for MiniMax-H3\ngenerate_video 256x384x22"
        self.assertEqual(resolve_native_frames(log,256,384,9),22)

    def test_unaligned(self):
        self.assertEqual(resolve_native_frames("generate_video 256x384x5",256,384,5),5)

    def test_reject_unexplained_or_ambiguous_alignment(self):
        for log in ("generate_video 256x384x22",
                    "align video frames from 9 to 21 for MiniMax-H3\ngenerate_video 256x384x22",
                    "align video frames from 8 to 22 for MiniMax-H3\ngenerate_video 256x384x22",
                    "align video frames from 9 to 22 for MiniMax-H3\n"*2+"generate_video 256x384x22",
                    "generate_video 256x384x9\ngenerate_video 256x384x9",
                    "generate_video 384x256x9",
                    "generate_video 256x384x5"):
            with self.subTest(log=log), self.assertRaises(ValueError):
                resolve_native_frames(log,256,384,9)

    def test_bad_dimensions(self):
        with self.assertRaises(ValueError):
            plan_case("prior","sd-cli",256,256)


if __name__=="__main__":
    unittest.main()
