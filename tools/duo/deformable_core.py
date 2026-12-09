"""Experimental reference-mask tracker; no detector or video I/O in the core.
Each reference atlas remains immutable. Transforming individual body parts
maintains a latent shape separately from independently verified visible pixels.
OpenCV/Numpy desktop prototype, not yet an Android implementation.
"""
from dataclasses import dataclass
import cv2
import numpy as np

@dataclass
class Part:
    alpha: np.ndarray
    matrix: np.ndarray
    support: int = 0

# COCO-17 skeletal segments. Use a torso line between shoulder and hip midpoints.
def make_atlas(mask, pose):
    h,w=mask.shape; yy,xx=np.indices((h,w),dtype=np.float32); grid=np.stack([xx,yy],axis=-1)
    p=np.asarray(pose,dtype=np.float32); valid=(p[:,2]>=.35)&np.isfinite(p).all(axis=1)
    segments=[]
    def midpoint(keys):
        q=[p[k,:2] for k in keys if valid[k]];return np.mean(q,axis=0) if q else None
    sh=midpoint([5,6]);hip=midpoint([11,12]);head=midpoint([0,1,2,3,4])
    for a,b in [(head,sh),(sh,hip)]+[(p[a,:2] if valid[a] else None,p[b,:2] if valid[b] else None) for a,b in [(5,7),(7,9),(6,8),(8,10),(11,13),(13,15),(12,14),(14,16)]]:
        if a is None or b is None or np.linalg.norm(b-a)<3:continue
        d=b-a;t=np.clip(np.sum((grid-a)*d,axis=2)/np.dot(d,d),0,1);dist=np.linalg.norm(grid-a-t[:,:,None]*d,axis=2);segments.append(dist)
    if not segments: raise ValueError('Reference requires at least one reliable anatomical segment')
    assignment=np.argmin(segments,axis=0)
    parts=[]
    for k in range(len(segments)):
        a=((mask>.5)&(assignment==k)).astype(np.uint8)
        if a.sum()<30:continue
        a.setflags(write=False);parts.append(Part(a,np.eye(2,3,dtype=np.float32)))
    return parts

def remap(a,m,interp=cv2.INTER_LINEAR):
    return cv2.remap(a,m[:,:,0],m[:,:,1],interp,borderMode=cv2.BORDER_CONSTANT)

def render(part,w,h):
    return cv2.warpAffine(part.alpha,part.matrix,(w,h),flags=cv2.INTER_NEAREST)>0

def compose(A,B):
    return (np.vstack([A,[0,0,1]])@np.vstack([B,[0,0,1]]))[:2].astype(np.float32)

class PersistentAtlas:
    def __init__(self, image, masks, poses):
        if len(masks)!=len(poses) or len(masks)<1:raise ValueError('identity references must align')
        self.h,self.w=image.shape[:2];self.parts=[make_atlas(m,p) for m,p in zip(masks,poses)]
        self.visible=np.asarray(masks,dtype=np.float32).copy();self.confidence=self.visible.copy()
        self.reference_image=np.asarray(image).copy();self.reference_image.setflags(write=False)
        self.reference_masks=np.asarray(masks).copy();self.reference_masks.setflags(write=False)
        self.prev_lab=cv2.cvtColor(image,cv2.COLOR_BGR2LAB).astype(np.float32)
        yy,xx=np.indices((self.h,self.w),dtype=np.float32);self.grid=np.stack([xx,yy],axis=-1)
        self.last_unknown=np.zeros((self.h,self.w),bool)
        self.resolve()
    def resolve(self):
        v=self.visible>.43;both=v.sum(axis=0)>1
        ranked=np.sort(self.confidence,axis=0)
        if len(self.visible)>1:
            margin=ranked[-1]-ranked[-2];best=np.argmax(self.confidence,axis=0)
            self.last_unknown=both&(margin<.15)
            for j in range(len(self.visible)):
                lose=both&((best!=j)|(margin<.15));self.visible[j,lose]=0;self.confidence[j,lose]=0
    def step(self,image,forward,backward,background=None):
        if image.shape[:2]!=(self.h,self.w) or forward.shape!=self.grid.shape or backward.shape!=self.grid.shape:raise ValueError('flow and frame dimensions must agree')
        h,w=self.h,self.w;lab=cv2.cvtColor(image,cv2.COLOR_BGR2LAB).astype(np.float32);p=self.grid+backward;q=self.grid+forward
        fb=np.linalg.norm(backward+remap(forward,p),axis=2)
        photo=np.linalg.norm((lab-remap(self.prev_lab,p))*np.array([.6,1,1]),axis=2)
        trust=np.exp(-.5*((fb/3.5)**2+(photo/32)**2)).astype(np.float32)
        ffb=np.linalg.norm(forward+remap(backward,q),axis=2)
        fphoto=np.linalg.norm((self.prev_lab-remap(lab,q))*np.array([.6,1,1]),axis=2)
        source_good=(ffb<2.5)&(fphoto<32)
        if background is not None:source_good&=remap(np.asarray(background,dtype=np.uint8),q,cv2.INTER_NEAREST)==0
        newv=[];newc=[];latent=[]
        for j,parts in enumerate(self.parts):
            # All transforms refer back to the original part mask: no recursive
            # union, erosion or resizing of the stored reference itself.
            prev_v=self.visible[j];prev_c=self.confidence[j]
            subject_motion=source_good&(prev_v>.60)&(prev_c>.25)
            movement=np.median(forward[subject_motion],axis=0) if subject_motion.sum()>=12 else np.zeros(2,np.float32)
            for part in parts:
                old=render(part,w,h);ok=old&subject_motion
                coords=np.column_stack(np.where(ok)[::-1])[::5].astype(np.float32)
                A=None;part.support=0
                if len(coords)>=8:
                    xy=coords.astype(int);dst=coords+forward[xy[:,1],xy[:,0]];good=np.linalg.norm(dst-coords,axis=1)<45
                    coords=coords[good];dst=dst[good]
                    if len(coords)>=8:
                        A,inliers=cv2.estimateAffinePartial2D(coords,dst,method=cv2.RANSAC,ransacReprojThreshold=2.5,maxIters=80)
                        if A is not None:
                            s=np.hypot(A[0,0],A[1,0]);theta=abs(np.arctan2(A[1,0],A[0,0]));combined=compose(A,part.matrix);cs=np.hypot(combined[0,0],combined[1,0])
                            if inliers.sum()<6 or inliers.mean()<.45 or not .90<=s<=1.10 or not .65<=cs<=1.45 or theta>.43:A=None
                            else:part.support=int(inliers.sum())
                if A is None:
                    # Hidden region persists as a hypothesis carried by observed
                    # subject motion. It is not promoted to measured visibility.
                    move=np.median(dst-coords,axis=0) if len(coords)>=8 else movement if subject_motion.sum()>=12 else np.zeros(2,np.float32)
                    A=np.array([[1,0,move[0]],[0,1,move[1]]],np.float32)
                part.matrix=compose(A,part.matrix)
            union=np.any([render(part,w,h) for part in parts],axis=0);latent.append(union)
            gate=cv2.dilate(union.astype(np.uint8),np.ones((19,19),np.uint8))>0
            v=remap(prev_v,p);c=np.minimum(1,.88*remap(prev_c,p)+.12)*trust
            good=(v>.43)&(c>.13)&gate
            if background is not None:good&=~background
            v=np.where(good,np.minimum(1,v*1.12),0).astype(np.float32)
            newv.append(v);newc.append(c*v)
        self.visible=np.stack(newv);self.confidence=np.stack(newc);self.prev_lab=lab;self.resolve()
        return np.stack(latent),self.visible.copy(),self.confidence.copy()

def fuse(a,b,confidence_a,confidence_b):
    """Use agreement when both directions have evidence. Conflicting IDs stay unknown."""
    a=np.asarray(a);b=np.asarray(b);ca=np.asarray(confidence_a);cb=np.asarray(confidence_b)
    va=a>.43;vb=b>.43;pa=va.any(axis=0);pb=vb.any(axis=0)
    same=np.argmax(a,axis=0)==np.argmax(b,axis=0); conflict=pa&pb&~same
    # A one-sided observation may be retained only when confidence is sufficient.
    v=(va&vb)|(va&~pb[None]&(ca>.30))|(vb&~pa[None]&(cb>.30));v[:,conflict]=False
    return v,conflict
