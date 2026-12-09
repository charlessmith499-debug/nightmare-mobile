"""Shot-local evidence fusion. Identity assignment is upstream (MoveNet/OSNet).
DWPose proposals from different masks are correlated, not independent models.
Measured, reference-supported and predicted joints remain separate.
"""
from dataclasses import dataclass, field
import numpy as np

@dataclass(frozen=True)
class Proposal:
    xy: tuple
    score: float
    source: str
    pair_valid: bool = False

@dataclass
class SubjectFrame:
    identity: int
    present: bool
    joints: np.ndarray
    provenance: list = field(default_factory=lambda: ['unknown']*17)
    predicted: np.ndarray = field(default_factory=lambda: np.full((17,2),np.nan,np.float32))

BONES=((5,7),(7,9),(6,8),(8,10),(5,11),(6,12),(11,13),(13,15),(12,14),(14,16),(5,6),(11,12))
def visible(p):
    return (p[:,2]>=.45)&np.isfinite(p).all(axis=1)
def reliable(p):
    v=visible(p);return v.sum()>=8 and v[[5,6,11,12]].sum()>=2

def fuse_shot(base, proposals, fps=24, width=960,height=540):
    # base: already assigned, ownership-checked observations, not reconstructed poses.
    base=np.asarray(base,np.float32);n,ids,_,_=base.shape
    out=base.copy(); scale=height/540; horizon=2*fps
    provenance=np.full((n,ids,17),'unknown',dtype=object)
    for i in range(n):
        for s in range(ids):provenance[i,s,visible(base[i,s])]='existing'
    anchors=[np.flatnonzero([reliable(base[i,s]) for i in range(n)]) for s in range(ids)]
    present=np.zeros((n,ids),bool)
    for s,a in enumerate(anchors):
        # Look both ways, but only within the shot and bounded by real anchors.
        if len(a)>=3:
            for f in a:present[max(0,f-horizon):min(n,f+horizon+1),s]=True
        present[:,s]|=np.array([visible(base[i,s]).any() for i in range(n)])
    def valid(p):
        x,y=p.xy;return np.isfinite([x,y,p.score]).all() and p.score>=.45 and 0<=x<width and 0<=y<height
    candidates={}
    for (i,s,k),ps in proposals.items():
        if not (0<=i<n and 0<=s<ids and 0<=k<17 and present[i,s]) or visible(base[i,s])[k]:continue
        # Hair/face landmarks on turned or occluded heads are not reliably observed.
        if k<5:continue
        ps=[p for p in ps if valid(p)]
        edge=[p for p in ps if p.source=='edgetam'];atlas=[p for p in ps if p.source=='atlas']
        pairs=[(a,b) for a in edge for b in atlas if np.linalg.norm(np.subtract(a.xy,b.xy))<=14*scale]
        if pairs:
            a,b=min(pairs,key=lambda t:np.linalg.norm(np.subtract(t[0].xy,t[1].xy)))
            # Keep actual proposed coordinate, not averaged synthetic point.
            p=max((a,b),key=lambda v:v.score);candidates[i,s,k]=(p,'mask_agreement')
        elif any(p.pair_valid for p in edge):
            p=max((p for p in edge if p.pair_valid),key=lambda p:p.score);candidates[i,s,k]=(p,'paired_mask')
    for (i,s,k),(p,tag) in candidates.items():
        xy=np.asarray(p.xy);neighbor=False
        for d in (-2,-1,1,2):
            j=i+d
            if not 0<=j<n:continue
            q=candidates.get((j,s,k))
            if q is not None and np.linalg.norm(xy-q[0].xy)<=18*scale*abs(d):neighbor=True
            if visible(base[j,s])[k] and np.linalg.norm(xy-base[j,s,k,:2])<=18*scale*abs(d):neighbor=True
        if not neighbor:continue
        # Don't duplicate a rival's measured joint on either anatomical side.
        check=(k, k+1 if k%2 else k-1) if 5<=k<=16 else (k,)
        if any(np.linalg.norm(xy-base[i,r,j,:2])<12*scale for r in range(ids) if r!=s for j in check if visible(base[i,r])[j]):continue
        # A candidate may not stretch an already observed connected bone far
        # beyond the same subject's measured length in this shot.
        rejected=False
        for a,b in BONES:
            other=b if a==k else a if b==k else -1
            if other<0 or not visible(base[i,s])[other]:continue
            lengths=[np.linalg.norm(base[t,s,k,:2]-base[t,s,other,:2]) for t in anchors[s] if visible(base[t,s])[k] and visible(base[t,s])[other] and abs(t-i)<=horizon]
            if len(lengths)>=3 and np.linalg.norm(xy-base[i,s,other,:2])>1.65*np.median(lengths)+8*scale:rejected=True
        if not rejected:out[i,s,k]=[xy[0],xy[1],.48];provenance[i,s,k]=tag
    # Two new candidates cannot claim the same body landmark. Remove both.
    for i in range(n):
        for s in range(ids):
            for r in range(s+1,ids):
                for k in range(17):
                    if provenance[i,s,k] not in ('mask_agreement','paired_mask') or provenance[i,r,k] not in ('mask_agreement','paired_mask'):continue
                    if np.linalg.norm(out[i,s,k,:2]-out[i,r,k,:2])<12*scale:
                        out[i,s,k]=base[i,s,k];out[i,r,k]=base[i,r,k];provenance[i,s,k]=provenance[i,r,k]='unknown'
    # Hidden position hypotheses only, never observations or identity updates.
    predicted=np.full((n,ids,17,2),np.nan,np.float32)
    for s in range(ids):
        for k in range(17):
            known=np.flatnonzero([visible(out[i,s])[k] for i in range(n)])
            for a,b in zip(known,known[1:]):
                if b-a>horizon or b-a<2:continue
                for i in range(a+1,b):
                    if present[i,s]:predicted[i,s,k]=out[a,s,k,:2]*(b-i)/(b-a)+out[b,s,k,:2]*(i-a)/(b-a)
    return out,provenance,present,predicted
