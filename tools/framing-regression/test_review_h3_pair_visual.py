import tempfile
import unittest
from pathlib import Path
from PIL import Image
from review_h3_pair_visual import exact_archived_inputs, sha, mean_absolute_difference, pages


class Tests(unittest.TestCase):
    def test_exact_images_not_just_matching_pair(self):
        with tempfile.TemporaryDirectory() as tmp:
            prior,ref=Path(tmp)/"prior.png",Path(tmp)/"ref.png"
            prior.write_bytes(b"actual prior")
            ref.write_bytes(b"actual reference")
            records=[{"kind":"start","sha256":sha(prior)},{"kind":"reference","sha256":sha(ref)}]
            info={"command_fingerprint":{"input_images":records}}
            audit={"clips":{"baseline":info,"corrected":info}}
            self.assertTrue(exact_archived_inputs(audit,prior,ref))
            prior.write_bytes(b"wrong prior")
            self.assertFalse(exact_archived_inputs(audit,prior,ref))
            audit["clips"]["corrected"]={}
            self.assertFalse(exact_archived_inputs(audit,prior,ref))

    def test_mae_not_similarity_claim(self):
        a=Image.new("RGB",(4,4),(0,0,0))
        b=Image.new("RGB",(4,4),(30,60,90))
        self.assertEqual(mean_absolute_difference(a,b),60)
        self.assertEqual(mean_absolute_difference(b,b),0)

    def test_every_frame_once_and_tail_page(self):
        with tempfile.TemporaryDirectory() as tmp:
            root=Path(tmp)
            paths=[]
            for ix in range(5):
                p=root/(str(ix)+".png")
                Image.new("RGB",(32,48),(ix,0,0)).save(p)
                paths.append(p)
            with Image.open(paths[0]) as image:
                prior=image.copy()
            names=pages(root,[("Baseline",paths),("Corrected",paths)],prior,24)
            self.assertEqual(names,["frames-001-004.png","frames-005-005.png"])
            self.assertTrue(all((root/n).is_file() for n in names))
            with self.assertRaises(ValueError):
                pages(root,[("Baseline",paths),("Corrected",paths[:-1])],prior,24)

if __name__=="__main__":
    unittest.main()
