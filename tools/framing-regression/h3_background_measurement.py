"""Supplemental, single-subject CPU background audit. Never qualifies framing or release."""
import numpy as np
from human_motion_metrics import camera_transform_metrics

BODY = (0, 11, 12, 13, 14, 15, 16, 23, 24, 25, 26, 27, 28, 29, 30, 31, 32)
TORSO = (11, 12, 23, 24)


def background_mask(landmarks, segmentation, shape, margin=.08):
    """Conservatively exclude the predicted body, vertical prop envelope and segmentation.
    Low limb visibility is never counted as a framing pass; it is only used to expand exclusion.
    No pose, unreliable torso, missing silhouette or too little background => no estimate.
    """
    h, w = shape
    if landmarks is None or segmentation is None:
        return None
    lm, seg = np.asarray(landmarks), np.asarray(segmentation)
    if lm.shape != (33, 3) or seg.shape != (h,w) or not np.isfinite(lm).all() or not np.isfinite(seg).all():
        return None
    if np.any(lm[list(TORSO), 2] < .5):
        return None
    if (seg < 0).any() or (seg > 1).any() or not (.02 <= (seg >= .5).mean() <= .8):
        return None
    # Even low-confidence limb predictions contribute to enlarged exclusion.
    # Mask the entire vertical band (including a held object above the head or feet).
    pts = lm[list(BODY), :2]
    x0 = max(0,int(np.floor((pts[:,0].min()-margin)*w)))
    x1 = min(w,int(np.ceil((pts[:,0].max()+margin)*w)))
    if x0 >= x1:
        return None
    # Dilate the low-threshold foreground via a portable padded box dilation.
    # This excludes any additional foreground outside the vertical envelope.
    fg = seg >= .05
    radius = max(3, round(.04*min(h,w)))
    padded = np.pad(fg,((0,0),(radius,radius)))
    fg = np.logical_or.reduce([padded[:,x:x+w] for x in range(2*radius+1)])
    padded = np.pad(fg,((radius,radius),(0,0)))
    fg = np.logical_or.reduce([padded[y:y+h,:] for y in range(2*radius+1)])
    bg = ~fg
    bg[:,x0:x1] = False
    if bg.mean() < .15:
        return None
    return (bg.astype(np.uint8)*255)


def estimate_background(frame0, frame1, mask0, mask1):
    """Independent conservative feature fit; reject poor/one-sided support."""
    if mask0 is None or mask1 is None or frame0.shape != frame1.shape:
        return None
    import cv2
    h,w = frame0.shape[:2]
    a,b = [cv2.cvtColor(f,cv2.COLOR_BGR2GRAY) for f in (frame0,frame1)]
    orb=cv2.ORB_create(nfeatures=1400,edgeThreshold=12,fastThreshold=8)
    ka,da=orb.detectAndCompute(a,mask0)
    kb,db=orb.detectAndCompute(b,mask1)
    if da is None or db is None or min(len(ka),len(kb)) < 12:
        return None
    matcher=cv2.BFMatcher(cv2.NORM_HAMMING)
    # Mutual nearest ratio test makes relying on one repeated texture less likely.
    def matches(x,y):
        return {p[0].queryIdx:p[0].trainIdx for p in matcher.knnMatch(x,y,k=2)
                if len(p)==2 and p[0].distance < .75*p[1].distance}
    xy,yx=matches(da,db),matches(db,da)
    keep=[(i,j) for i,j in xy.items() if yx.get(j)==i]
    if len(keep)<12:
        return None
    x=np.float32([ka[i].pt for i,j in keep])
    y=np.float32([kb[j].pt for i,j in keep])
    mat,inliers=cv2.estimateAffinePartial2D(x,y,method=cv2.RANSAC,ransacReprojThreshold=2.5)
    if mat is None or inliers is None or inliers.sum()<12 or inliers.mean()<.6:
        return None
    ok=inliers.ravel().astype(bool)
    sx,sy=x[ok],y[ok]
    # Require broad spatial support and multiple image sides, not a local moving patch.
    if any(np.ptp(t[:,0]) < .35*w or np.ptp(t[:,1]) < .25*h
           or (t[:,0]<.4*w).sum()<4 or (t[:,0]>.6*w).sum()<4 for t in (sx,sy)):
        return None
    resid=np.linalg.norm(sx@mat[:,:2].T+mat[:,2]-sy,axis=1)
    return {**camera_transform_metrics(mat,w,h),"inliers":int(ok.sum()),
            "match_count":len(keep),"median_reprojection_error_pixels":float(np.median(resid))}


def agreement(strict,supplemental):
    """Where both independent masks work, demand compatible transforms. Diagnostic only."""
    if strict is None or supplemental is None:
        return None
    return bool(np.linalg.norm(np.array(strict["center_shift"])-supplemental["center_shift"]) <= .01
            and abs(strict["scale"]-supplemental["scale"]) <= .02
            and abs(strict["roll_degrees"]-supplemental["roll_degrees"]) <= 1.0)
