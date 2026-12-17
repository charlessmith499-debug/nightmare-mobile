import unittest
import numpy as np
from scipy import ndimage
from h3_camera_patch_audit import estimate, luminance, mask_from_boxes, fit_matches

class CameraTests(unittest.TestCase):
    def setUp(self):
        self.shape=(192,192)
        rng=np.random.default_rng(873)
        self.image=ndimage.gaussian_filter(rng.normal(128,55,self.shape),.8)
        self.mask=mask_from_boxes(self.shape,[(0,0,76,192),(116,0,192,192)])
    def motion(self, scale, shift):
        center=np.array(self.shape)/2
        offset=center-(center+np.array(shift)[::-1])/scale
        frame=ndimage.affine_transform(self.image,np.eye(2)/scale,offset=offset,order=1,mode='reflect')
        frame[:,77:115]=17 # foreground changed
        return estimate(luminance(self.image),luminance(frame),self.mask,self.mask)
    def test_static(self):
        r=self.motion(1,(0,0))
        self.assertIsNone(r["failure"],r)
        self.assertAlmostEqual(r["transform"]["scale"],1,delta=.015)
        self.assertLess(r["transform"]["max_frame_displacement"],.01)
    def test_translation(self):
        r=self.motion(1,(8,-5))
        self.assertIsNone(r["failure"],r)
        np.testing.assert_allclose(r["transform"]["center_shift"],[8/192,-5/192],atol=.01)
        self.assertAlmostEqual(r["transform"]["scale"],1,delta=.015)
    def test_zoom(self):
        r=self.motion(1.10,(0,0))
        self.assertIsNone(r["failure"],r)
        self.assertAlmostEqual(r["transform"]["scale"],1.10,delta=.02)
        self.assertLess(np.linalg.norm(r["transform"]["center_shift"]),.015)
    def test_different_background(self):
        rng=np.random.default_rng(879)
        target=ndimage.gaussian_filter(rng.normal(128,55,self.shape),.8)
        out=estimate(luminance(self.image),luminance(target),self.mask,self.mask)
        self.assertIsNone(out["transform"])
    def test_one_side_not_evidence(self):
        a=np.array([[12,12],[24,18],[35,35],[41,65],[46,80],[60,125],[65,150]])
        self.assertIsNone(fit_matches(a,a+5,self.shape)[0])
    def test_non_global_motion_rejected(self):
        a=np.array([[15,15],[30,70],[40,130],[140,20],[150,70],[160,130],[25,170],[175,175]])
        b=a.copy(); b[:4]+=[-10,20]; b[4:]+=[20,-10]
        self.assertIsNone(fit_matches(a,b,self.shape)[0])

if __name__=="__main__": unittest.main()
