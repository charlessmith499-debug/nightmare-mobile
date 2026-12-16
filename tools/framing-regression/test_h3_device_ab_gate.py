import copy
import unittest
from h3_device_ab_gate import check, HASHES

class Comparability(unittest.TestCase):
    def fixture(self):
        row = dict.fromkeys(HASHES, "a"*64)
        row.update(seed=1234, seed_strategy="fixed",width=640,height=384,frames=56,fps=24,steps=4,
                   schedule="fusion-lite-4",bridge_roles="phone diffusion/tablet encode",
                   source="physical_device",raw_first_attempt=True,cache_hit=False,resumed=False,
                   cropped=False,retry=False,raw_sha256="b"*64,native_log_sha256="c"*64,
                   cache_key="baseline",sampler="euler",anchor_updates=0)
        on=copy.deepcopy(row)
        on.update(cache_key="experimental",sampler="h3_anchor_euler_v1",anchor_updates=4,anchor_admitted=True)
        return dict(off=row,on=on)

    def test_complete_synthetic_manifest(self):
        self.assertEqual(check(self.fixture()), [])

    def test_mismatched_inputs(self):
        for key in HASHES:
            with self.subTest(key=key):
                f=self.fixture();f["on"][key]="d"*64
                self.assertTrue(check(f))

    def test_incomparable_runs(self):
        for key,value in dict(cache_hit=True,resumed=True,cropped=True,retry=True,
                              anchor_updates=3,anchor_admitted=False,cache_key="baseline",
                              sampler="euler",source="synthetic",steps=5).items():
            with self.subTest(key=key):
                f=self.fixture();f["on"][key]=value
                self.assertTrue(check(f))

    def test_missing_evidence(self):
        for key in ("raw_sha256","native_log_sha256","seed","start_frame_sha256"):
            with self.subTest(key=key):
                f=self.fixture();del f["on"][key]
                self.assertTrue(check(f))
        self.assertTrue(check({}))

if __name__=="__main__":
    unittest.main()
