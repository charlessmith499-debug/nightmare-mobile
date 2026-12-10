"""Offline missing-track candidate recovery. No private media or results included."""
import numpy as np
CORE=np.array([0,5,6,9,10,11,12,13,14,69])
SWAP=np.array([0,2,1,4,3,6,5,8,7,10,9,12,11,14,13,18,19,20,15,16,17,*range(42,63),*range(21,42),64,63,66,65,68,67,69])
def unmirror(raw,width):
    """Input is native model output from the mirrored image."""
    k=np.asarray(raw['kps_2d'],float)[SWAP].copy()
    k[:,0]=width-1-k[:,0]
    return k
def select_candidate(expected,visible,candidates,height):
    """Gate on distance to track prior and separation from visible tracks.
    Candidates must have already been unmirrored and anatomically relabeled.
    Returns unverified observed candidate, never a confirmed identity.
    """
    if not np.isfinite(height) or height<=0: return None
    expected=np.asarray(expected,float)[CORE]
    visible=[np.asarray(p,float)[CORE] for p in visible]
    if not np.isfinite(expected).all() or any(not np.isfinite(p).all() for p in visible): return None
    def dist(a,b): return float(np.median(np.linalg.norm(a-b,axis=1)))/height
    scores=[]
    for i,k in enumerate(candidates):
        k=np.asarray(k,float)[CORE]
        if not np.isfinite(k).all(): continue
        prior=dist(k,expected)
        other=min((dist(k,p) for p in visible),default=float('inf'))
        if prior<.035 and other>.06 and prior<other*.55:
            scores.append((prior,i,other))
    scores.sort()
    if not scores: return None
    if len(scores)>1 and scores[1][0]-scores[0][0]<.015: return None
    prior,i,other=scores[0]
    return {'candidate_index':i,'prior_distance_normalized':prior,'other_distance_normalized':other,'status':'observed_candidate_identity_unverified'}
if __name__=='__main__':
    assert len(SWAP)==70 and np.array_equal(SWAP[SWAP],np.arange(70))
    p=np.zeros((70,2)); p[:,0]=np.arange(70)
    q=unmirror({'kps_2d':p.tolist()},100)
    assert np.array_equal(unmirror({'kps_2d':q},100),p)
    observed=p+np.array([65,0]); expected=p
    assert select_candidate(expected,[observed],[observed,p+5],600)['candidate_index']==1
    assert select_candidate(expected,[observed],[observed],600) is None
    print('Synthetic mirror mapping and duplicate rejection tests passed')
