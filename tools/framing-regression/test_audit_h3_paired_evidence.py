import unittest
import tempfile
from pathlib import Path
from audit_h3_paired_evidence import audit_log, command_fingerprint, reference_fingerprints, matching_input_files, ANCHOR

BASE = """Version: MiniMax-H3
running in MiniMax H3 AV FLOW mode
sampling using Euler method
generate_video 256x384x17
| 1/4 - 2s
| 2/4 - 2s
| 3/4 - 2s
| 4/4 - 2s
generate_video completed in 12s
save result video to 'clip.avi'
"""
ON = ANCHOR+" enabled, strength 0.25, first video slice only; 6144 values"
DONE = ANCHOR+" valid comparison, updates=4/4"
CORRECTED = BASE.replace("| 1/4", ON+"\n| 1/4").replace("generate_video completed",DONE+"\ngenerate_video completed")


class AuditTest(unittest.TestCase):
    def check(self, data, corrected=True):
        return audit_log(data,corrected,(256,384,17))["failures"]

    def test_real_shape_of_logs(self):
        self.assertEqual(self.check(BASE,False),[])
        self.assertEqual(self.check(CORRECTED),[])

    def test_missing_and_invalid_anchor(self):
        self.assertTrue(self.check(BASE))
        self.assertTrue(self.check(CORRECTED.replace("valid comparison","invalid comparison")))
        self.assertTrue(self.check(CORRECTED.replace("updates=4/4","updates=3/4")))

    def test_duplicate_and_leaked_baseline_anchor(self):
        self.assertTrue(self.check(CORRECTED+"\n"+DONE))
        self.assertTrue(self.check(CORRECTED,False))

    def test_wrong_media_and_progress(self):
        self.assertTrue(self.check(CORRECTED.replace("256x384x17","256x384x9")))
        self.assertTrue(self.check(CORRECTED.replace("| 3/4","| 1/4")))
        self.assertTrue(self.check(CORRECTED.replace("save result video to","failed to write")))

    def test_reference_bytes_not_just_filename(self):
        with tempfile.TemporaryDirectory() as d:
            p=Path(d)/"start.png"
            r=Path(d)/"ref.png"
            p.write_bytes(b"start")
            r.write_bytes(b"ref")
            args=["sd-cli","-i",str(p),"-r",str(r)]
            old={"input_images":reference_fingerprints(args)}
            self.assertTrue(matching_input_files(old,{"input_images":reference_fingerprints(args)}))
            p.write_bytes(b"changed")
            self.assertFalse(matching_input_files(old,{"input_images":reference_fingerprints(args)}))
            p.unlink()
            self.assertFalse(matching_input_files(old,{"input_images":reference_fingerprints(args)}))

    def test_command_parity(self):
        original=["sd-cli","--seed","1234","-p","public fixture","-i","prior.png","-o","baseline.avi"]
        corrected=original[:-1]+["corrected.avi","--extra-sample-args","nm_h3_continuation_anchor=1"]
        a,b=command_fingerprint(original),command_fingerprint(corrected)
        self.assertEqual(a["normalized_argv_sha256"],b["normalized_argv_sha256"])
        self.assertEqual((a["anchor_option_count"],b["anchor_option_count"]),(0,1))
        changed=corrected.copy()
        changed[2]="5678"
        self.assertNotEqual(a["normalized_argv_sha256"],command_fingerprint(changed)["normalized_argv_sha256"])
        self.assertNotIn("public fixture",str(a))


if __name__=="__main__":
    unittest.main()
