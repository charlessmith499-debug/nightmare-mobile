"""Conservative agreement across independently processed image views; no identity ground truth."""
import numpy as np
CORE=np.array([0,5,6,9,10,11,12,13,14,69])
def recover(prior,visible,passes,height):
    if not np.isfinite(height) or height<=0: return None
    prior=np.asarray(prior,float); visible=[np.asarray(p,float) for p in visible]
    def d(a,b): return float(np.median(np.linalg.norm(a[CORE]-b[CORE],axis=1)))/height
    candidates=[]
    for tag,poses in passes.items():
        for i,p in enumerate(poses):
            p=np.asarray(p,float)
            if p.shape!=(70,2) or not np.isfinite(p).all(): continue
            near=d(p,prior); other=min((d(p,q) for q in visible),default=float('inf'))
            if near<.035 and other>.06 and near<other*.55:
                candidates.append((tag,i,p,near,other))
    groups=[]
    for a in candidates:
        hits={}
        for b in candidates:
            if a[0]==b[0]:continue
            delta=d(a[2],b[2])
            if delta<.025 and (b[0] not in hits or delta<hits[b[0]][0]):hits[b[0]]=(delta,b)
        if hits: groups.append((a,hits))
    if not groups:return None
    groups.sort(key=lambda g:(-len(g[1]),g[0][3]))
    a,hits=groups[0]
    if any(len(h)==len(hits) and d(a[2],b[2])>.025 for b,h in groups[1:]):return None
    return {'pose':a[2].tolist(),'selected_pass':a[0],'supporting_passes':sorted(hits),'agreement_px':float(np.median([v[0]*height for v in hits.values()])),'prior_px':a[3]*height,'visible_separation_px':a[4]*height,'status':'multi_pass_observation_candidate_identity_unverified'}
if __name__=='__main__':
    a=np.zeros((70,2));b=a+100
    assert recover(a,[b],{'one':[a],'two':[a+2]},600)
    assert recover(a,[b],{'one':[a]},600) is None
    assert recover(a,[b],{'one':[b],'two':[b]},600) is None
    assert recover(a,[b],{'one':[a],'two':[a+30]},600) is None
    print('4 consensus tests passed')
