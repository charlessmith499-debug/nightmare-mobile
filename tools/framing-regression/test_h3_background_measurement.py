import unittest
import numpy as np
from h3_background_measurement import background_mask, estimate_background, agreement


class MaskTests(unittest.TestCase):
    def setUp(self):
        self.p=np.tile([.48,.5,.9],(33,1))
        self.p[27]=[.55,.8,.9]
        self.p[30]=[.60,.9,.2]
        self.seg=np.zeros((200,200),float)
        self.seg[35:175,86:110]=.9
        self.seg[90:100,20:25]=.7

    def test_excludes_low_confidence_heel_and_external_foreground(self):
        m=background_mask(self.p,self.seg,(200,200))
        self.assertIsNotNone(m)
        self.assertFalse(m[:,96].any())
        self.assertFalse(m[:,120].any())
        self.assertEqual(m[94,22],0)
        self.assertEqual(m[15,15],255)

    def test_uncertain_torso_or_empty_silhouette_rejected(self):
        self.p[11,2]=.2
        self.assertIsNone(background_mask(self.p,self.seg,(200,200)))
        self.p[11,2]=.9
        self.assertIsNone(background_mask(self.p,np.zeros_like(self.seg),(200,200)))

    def test_camera_measurement_not_framing_verdict(self):
        self.p[30,2]=.01
        self.assertIsNotNone(background_mask(self.p,self.seg,(200,200)))
        self.assertIsNone(estimate_background(None,None,None,None))

    def test_agreement_fails_when_transforms_differ(self):
        a={"center_shift":[0,0],"scale":1,"roll_degrees":0}
        self.assertTrue(agreement(a,a))
        self.assertFalse(agreement(a,{**a,"scale":1.05}))
        self.assertIsNone(agreement(None,a))


class TransformTests(unittest.TestCase):
    def setUp(self):
        try:
            import cv2
        except ImportError:
            self.skipTest("OpenCV synthetic transform tests run in CI")
        self.cv=cv2
        rng=np.random.default_rng(7)
        im=rng.integers(0,256,(320,320),dtype=np.uint8)
        self.im=cv2.cvtColor(im,cv2.COLOR_GRAY2BGR)
        self.mask=np.ones((320,320),np.uint8)*255
        self.mask[:,112:208]=0

    def test_known_translation_and_moving_excluded_center(self):
        moved=self.cv.warpAffine(self.im,np.float32([[1,0,6],[0,1,-4]]),(320,320))
        moved[:,112:208]=120
        r=estimate_background(self.im,moved,self.mask,self.mask)
        self.assertIsNotNone(r)
        np.testing.assert_allclose(r["center_shift"],[6/320,-4/320],atol=.004)
        self.assertAlmostEqual(r["scale"],1,delta=.015)

    def test_one_sided_background_rejected(self):
        mask=self.mask.copy()
        mask[:,160:]=0
        self.assertIsNone(estimate_background(self.im,self.im,mask,mask))


if __name__=="__main__":
    unittest.main()
