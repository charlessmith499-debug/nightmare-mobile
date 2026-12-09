import unittest
import numpy as np
import cv2
from deformable_core import PersistentAtlas,fuse

class AtlasTests(unittest.TestCase):
    def setUp(self):
        self.h,self.w=100,160
        self.image=np.zeros((self.h,self.w,3),np.uint8)
        self.mask=np.zeros((2,self.h,self.w),np.float32)
        self.mask[0,20:80,20:45]=1;self.mask[1,20:80,100:125]=1
        self.image[self.mask[0]>0]=(30,90,220);self.image[self.mask[1]>0]=(220,90,30)
        self.poses=np.zeros((2,17,3),np.float32)
        for i,x in enumerate((32,112)):
            for k,y in ((0,25),(5,38),(6,38),(11,58),(12,58),(13,69),(15,78)):
                self.poses[i,k]=[x,y,.9]
    def test_translation_reference_immutable(self):
        atlas=PersistentAtlas(self.image,self.mask,self.poses)
        m=np.float32([[1,0,4],[0,1,3]])
        frame=cv2.warpAffine(self.image,m,(self.w,self.h))
        f=np.zeros((self.h,self.w,2),np.float32);f[:]=[4,3]
        latent,v,c=atlas.step(frame,f,-f)
        expected=np.stack([cv2.warpAffine(x,m,(self.w,self.h))>0 for x in self.mask])
        self.assertTrue(np.array_equal(atlas.reference_masks,self.mask))
        self.assertTrue(all(not p.alpha.flags.writeable for group in atlas.parts for p in group))
        self.assertGreater((latent&expected).sum()/(latent|expected).sum(),.95)
        self.assertGreater(((v>.43)&expected).sum()/expected.sum(),.95)
        self.assertFalse(((v[0]>.43)&(v[1]>.43)).any())
    def test_conflicting_ownership_abstains(self):
        a=np.zeros((2,3,3),np.float32);b=a.copy();a[0,1,1]=1;b[1,1,1]=1
        v,conflict=fuse(a,b,a,b)
        self.assertTrue(conflict[1,1]);self.assertFalse(v[:,1,1].any())
    def test_hidden_region_kept_not_visible(self):
        atlas=PersistentAtlas(self.image,self.mask,self.poses)
        frame=self.image.copy();frame[self.mask[0]>0]=0
        f=np.zeros((self.h,self.w,2),np.float32)
        latent,v,c=atlas.step(frame,f,f,background=self.mask[0]>0)
        self.assertGreater(latent[0].sum(),0);self.assertEqual((v[0]>.43).sum(),0)
        self.assertTrue(np.array_equal(atlas.reference_masks,self.mask))
if __name__=='__main__':unittest.main()
