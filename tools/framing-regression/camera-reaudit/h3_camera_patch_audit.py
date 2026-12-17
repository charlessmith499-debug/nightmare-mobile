"""Offline, reviewer-annotated background-only camera audit.

Not an automatic foreground detector, framing gate, or release decision.
Patches must be explicitly identified as stationary background by a reviewer.
Fit a robust similarity from unique local correlations; measure translation,
scale and rotation independently. Never fill missing frames or use identity
as a fallback.
"""
import itertools
import math
import numpy as np
from scipy import ndimage, signal

# Predeclared settings for short CPU clips; units are pixels unless stated.
RADIUS = 10
SEARCH_SCALES = np.arange(.80, 1.351, .05)
MIN_NCC = .68
MIN_UNIQUENESS = .045
MAX_ERROR = 2.5
MIN_POINTS = 6

def luminance(rgb):
    a = np.asarray(rgb, dtype=float)
    if a.ndim == 3 and a.shape[2] == 3:
        a = a @ np.array([.299, .587, .114])
    if a.ndim != 2 or not np.isfinite(a).all():
        raise ValueError("invalid image")
    # Local high-pass reduces bias due to model-generated illumination variation.
    return ndimage.gaussian_filter(a, .7) - ndimage.gaussian_filter(a, 3.0)

def mask_from_boxes(shape, boxes):
    h,w=shape
    mask=np.zeros(shape,bool)
    for x0,y0,x1,y1 in boxes:
        if not 0 <= x0 < x1 <= w or not 0 <= y0 < y1 <= h:
            raise ValueError("bad rectangle")
        mask[y0:y1,x0:x1]=True
    return mask

def points(image, mask):
    """Spatially distributed, non-overlapping, textured source patches."""
    h,w=image.shape
    out=[]
    for y in range(RADIUS+1,h-RADIUS,24):
        for x in range(RADIUS+1,w-RADIUS,24):
            sl=np.s_[y-RADIUS:y+RADIUS+1,x-RADIUS:x+RADIUS+1]
            patch=image[sl]
            if mask[sl].all() and patch.std() >= 3:
                out.append((x,y))
    return out

def ncc_map(target, patch, valid):
    p=patch-patch.mean()
    norm=np.linalg.norm(p)
    if norm < 1e-6: return None
    s=patch.shape[0]
    area=s*s
    sums=ndimage.uniform_filter(target,size=s,mode="constant")*area
    squares=ndimage.uniform_filter(target*target,size=s,mode="constant")*area
    denom=np.sqrt(np.maximum(squares-sums*sums/area,0))*norm
    corr=signal.fftconvolve(target,p[::-1,::-1],mode="same")
    result=np.full(target.shape,-np.inf)
    eligible=(ndimage.minimum_filter(valid.astype(np.uint8),size=s,mode="constant")>0)&(denom>1e-6)
    np.divide(corr,denom,out=result,where=eligible)
    return result

def match(source, target, source_mask, target_mask, xy):
    x,y=xy
    patch=source[y-RADIUS:y+RADIUS+1,x-RADIUS:x+RADIUS+1]
    if patch.shape!=(2*RADIUS+1,)*2 or not source_mask[y-RADIUS:y+RADIUS+1,x-RADIUS:x+RADIUS+1].all():
        return None
    best=np.full(target.shape,-np.inf)
    best_radius=np.zeros(target.shape,int)
    for r in sorted({max(3,round(RADIUS*scale)) for scale in SEARCH_SCALES}):
        coords=np.linspace(-RADIUS,RADIUS,2*r+1)+RADIUS
        a,b=np.meshgrid(coords,coords,indexing="ij")
        tpl=ndimage.map_coordinates(patch,[a,b],order=1)
        score=ncc_map(target,tpl,target_mask)
        if score is None: continue
        improve=score>best
        best[improve]=score[improve]
        best_radius[improve]=r
    iy,ix=np.unravel_index(np.argmax(best),best.shape)
    peak=best[iy,ix]
    if peak < MIN_NCC: return None
    # The alternative must be spatially distinct, not a neighbouring scale/position.
    r=max(5,best_radius[iy,ix]//2)
    best[max(0,iy-r):iy+r+1,max(0,ix-r):ix+r+1]=-np.inf
    second=best.max()
    if peak-second < MIN_UNIQUENESS: return None
    return (float(ix),float(iy)),float(peak)

def two_point_fit(src,dst):
    v=complex(*(src[1]-src[0]))
    if abs(v)<24: return None
    u=complex(*(dst[1]-dst[0]))/v
    t=complex(*dst[0])-u*complex(*src[0])
    return np.array([[u.real,-u.imag,t.real],[u.imag,u.real,t.imag]])

def residual(mat,a,b):
    return np.linalg.norm(a@mat[:,:2].T+mat[:,2]-b,axis=1)

def support(p,w,h):
    return (len(p)>=MIN_POINTS and np.ptp(p[:,0])>=.4*w and np.ptp(p[:,1])>=.23*h
            and sum(p[:,0]<.4*w)>=2 and sum(p[:,0]>.6*w)>=2
            and sum(p[:,1]<.30*h)>=2 and sum(p[:,1]>.30*h)>=2)

def refine(a,b):
    # x' = u*x - v*y + tx; y' = v*x + u*y + ty.
    e=np.zeros((2*len(a),4))
    e[::2,0],e[::2,1],e[::2,2]=a[:,0],-a[:,1],1
    e[1::2,0],e[1::2,1],e[1::2,3]=a[:,1],a[:,0],1
    u,v,tx,ty=np.linalg.lstsq(e,b.ravel(),rcond=None)[0]
    return np.array([[u,-v,tx],[v,u,ty]])

def model_metrics(mat,w,h):
    p=np.array([[0,0],[w,0],[0,h],[w,h],[w/2,h/2]])
    shift=(p@mat[:,:2].T+mat[:,2]-p)/[w,h]
    return dict(scale=float(np.hypot(mat[0,0],mat[1,0])),
                roll_degrees=float(np.degrees(np.arctan2(mat[1,0],mat[0,0]))),
                center_shift=shift[-1].tolist(),
                max_frame_displacement=float(np.linalg.norm(shift,axis=1).max()))

def fit_matches(a,b,shape):
    a,b=np.asarray(a,dtype=float).reshape(-1,2),np.asarray(b,dtype=float).reshape(-1,2)
    h,w=shape
    if len(a)<MIN_POINTS: return None,"too_few_unique_matches"
    best=None
    for i,j in itertools.combinations(range(len(a)),2):
        mat=two_point_fit(a[[i,j]],b[[i,j]])
        if mat is None: continue
        scale=np.hypot(mat[0,0],mat[1,0])
        if not .75<=scale<=1.4: continue
        r=residual(mat,a,b)
        ok=r<=MAX_ERROR
        if ok.sum()<MIN_POINTS or not support(a[ok],w,h) or not support(b[ok],w,h): continue
        score=(int(ok.sum()),-float(np.median(r[ok])))
        if best is None or score>best[0]: best=(score,ok)
    if best is None: return None,"insufficient_distributed_consensus"
    ok=best[1]
    mat=refine(a[ok],b[ok])
    r=residual(mat,a,b)
    ok=r<=MAX_ERROR
    if ok.mean()<.65 or not support(a[ok],w,h) or not support(b[ok],w,h):
        return None,"weak_consensus"
    mat=refine(a[ok],b[ok])
    r=residual(mat,a[ok],b[ok])
    if r.max()>MAX_ERROR: return None,"unstable_refinement"
    return {**model_metrics(mat,w,h),"matches":len(a),"inliers":int(ok.sum()),
            "median_error_px":float(np.median(r)),"matrix":mat.tolist(),
            "inlier_pairs":np.c_[a[ok],b[ok]].tolist()},None

def estimate(source,target,source_mask,target_mask):
    if source.shape!=target.shape or source_mask.shape!=source.shape or target_mask.shape!=target.shape:
        raise ValueError("incompatible image/mask dimensions")
    pts=points(source,source_mask)
    a=[];b=[]
    for xy in pts:
        m=match(source,target,source_mask,target_mask,xy)
        if m is None: continue
        # Verify in the reverse direction; reject patches that only match one way.
        dest=tuple(map(int,m[0]))
        back=match(target,source,target_mask,source_mask,dest)
        if back is None or np.linalg.norm(np.array(back[0])-xy)>3: continue
        a.append(xy);b.append(dest)
    result,reason=fit_matches(a,b,source.shape)
    return {"source_patches":len(pts),"reciprocal_matches":len(a),
            "failure":reason,"transform":result}
