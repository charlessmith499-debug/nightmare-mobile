"""Offline association, with observed and estimated poses kept separate."""
import numpy as np
from scipy.optimize import linear_sum_assignment
CORE=np.array([0,5,6,9,10,11,12,15,16])
def pose(p): return np.asarray(p['kps_2d'],float)
def depth(p): return float(p['pred_cam_t'][2])
def scale(p): return max(float(p['bbox'][3]-p['bbox'][1]),1)
def cost(hist,p,t):
    t0,a=hist[-1]; dt=t-t0; h=scale(a); pred=pose(a)
    if len(hist)>1:
        t1,b=hist[-2]; v=(pose(a)-pose(b))/max(t0-t1,1e-6)
        pred=pred+np.clip(v*dt,-.4*h,.4*h)
    diff=np.linalg.norm((pred-pose(p))[CORE],axis=1)
    d=float(np.median(diff))/h
    z=abs(depth(p)-np.median([depth(x) for _,x in hist[-5:]]))/max(abs(depth(a)),1e-6)
    return d+3*z if d<.40 else 1e4
def associate(rows,max_gap=.8):
    tracks={}; next_id=1; output=[]
    for row in rows:
        t=row['source_seconds']; people=row['people']; active=[k for k,h in tracks.items() if t-h[-1][0]<=max_gap]
        c=np.array([[cost(tracks[k],p,t) for p in people] for k in active]).reshape(len(active),len(people)); used=set(); obs={}
        if c.size:
            ri,ci=linear_sum_assignment(c)
            for i,j in zip(ri,ci):
                if c[i,j]>.47: continue
                k=active[i]; tracks[k].append((t,people[j])); obs[k]=int(j); used.add(j)
        for j,p in enumerate(people):
            if j in used: continue
            k=next_id; next_id+=1; tracks[k]=[(t,p)]; obs[k]=j
        output.append({'time':t,'observed':obs,'missing':[k for k in active if k not in obs]})
    return output,tracks
def estimate_at(hist,t,max_span=.65):
    before=[(s,p) for s,p in hist if s<t-1e-6]; after=[(s,p) for s,p in hist if s>t+1e-6]
    if not before or not after: return None
    l,a=before[-1]; r,b=after[0]
    if r-l>max_span: return None
    w=(t-l)/(r-l)
    return (1-w)*pose(a)+w*pose(b)
if __name__=='__main__':
    import json,sys
    rows=list(map(json.loads,open(sys.argv[1]))); out,tracks=associate(rows)
    for row in out:
        row['estimated']={k:p.tolist() for k in row['missing'] if (p:=estimate_at(tracks[k],row['time'])) is not None}
        print(json.dumps(row))
