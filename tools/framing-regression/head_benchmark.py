"""Offline TinyLens benchmark; no APK integration. Linux memory measurements only."""
import argparse, json, math, resource, statistics, time, hashlib
from pathlib import Path

# Approximate hand-reviewed centers in the displayed 412x247 contact panels.
# None = occluded/borderline; report detections but do not score those panels.
LABELS = {
 'white_attempt1': [(173,28,224,31),(170,28,222,31),(165,29,219,32),(163,29,218,31),(163,29,211,31),(161,29,210,32),None,(162,32,202,33),(163,32,200,34),(160,33,193,34),(161,33,190,34),(154,33,175,34)],
 'white_attempt2': [(173,28,224,31),(170,28,222,31),(165,29,219,32),(163,29,218,31),(165,29,217,31),None,(173,34,210,34),(176,34,205,34),(177,34,200,34),None,None,None],
 'blue_drift': [(158,29,214,34),(144,29,198,34),(128,31,184,35),(112,32,170,37),(98,32,153,37),None,(67,36,116,42),(46,36,94,42),(29,37,72,42),None,None,None],
}

def score(points, boxes):
    """Maximum one-to-one center match. Coordinates normalized to original panel."""
    links = [[j for j,(x,y) in enumerate(boxes) if abs(px-x)<=.04 and abs(py-y)<=.065] for px,py in points]
    assigned = {}
    def visit(i,seen):
        for j in links[i]:
            if j in seen: continue
            seen.add(j)
            if j not in assigned or visit(assigned[j],seen):
                assigned[j]=i; return True
        return False
    tp=sum(visit(i,set()) for i in range(len(points)))
    return dict(tp=tp, fp=len(boxes)-tp, fn=len(points)-tp)

def fixtures(root):
    from PIL import Image
    for name, labels in LABELS.items():
        for i,label in enumerate(labels):
            p=root/'frames'/f'{name}_{i*5:02d}.png'
            points=None if label is None else [(label[0]/412,label[1]/247),(label[2]/412,label[3]/247)]
            yield p.stem,Image.open(p).convert('RGB'),points
    im=Image.open(root/'frames'/'white_attempt1_00.png').convert('RGB'); w,h=im.size
    for name,a,b,points in [('empty_right',.65,1,[]),('single_male',.30,.49,[((173/412-.30)/.19,28/247)])]:
        yield name, im.crop((round(a*w),0,round(b*w),h)), points

def bench(root,model,threshold,threads):
    import numpy as np
    import onnxruntime as ort
    from PIL import Image
    baseline=resource.getrusage(resource.RUSAGE_SELF).ru_maxrss
    opts=ort.SessionOptions(); opts.intra_op_num_threads=threads; opts.inter_op_num_threads=1
    opts.execution_mode=ort.ExecutionMode.ORT_SEQUENTIAL
    t=time.perf_counter(); session=ort.InferenceSession(str(model),sess_options=opts,providers=['CPUExecutionProvider']); cold=(time.perf_counter()-t)*1000
    records=[]
    for name,im,points in fixtures(root):
        t=time.perf_counter(); x=np.asarray(im.resize((640,640),Image.Resampling.BILINEAR),dtype=np.float32)/255.; x=np.ascontiguousarray(x.transpose(2,0,1)[None]);
        scores,boxes=session.run(['scores','boxes'],{'pixel_values':x}); ms=(time.perf_counter()-t)*1000
        if scores.shape!=(1,300,1) or boxes.shape!=(1,300,4): raise ValueError('unexpected model outputs')
        selected=[(float(b[0]),float(b[1])) for b,s in zip(boxes[0],scores[0,:,0]) if s>threshold and np.isfinite(b).all() and b[2]>0 and b[3]>0]
        records.append(dict(frame=name,ms=ms,heads=selected,expected=points,metrics=None if points is None else score(points,selected)))
    peak=resource.getrusage(resource.RUSAGE_SELF).ru_maxrss
    total={k:sum(r['metrics'][k] for r in records if r['metrics'] is not None) for k in ('tp','fp','fn')}
    return dict(model_sha256=hashlib.sha256(model.read_bytes()).hexdigest(),threshold=threshold,threads=threads,cold_ms=cold,first_ms=records[0]['ms'],warm_median_ms=statistics.median(r['ms'] for r in records[1:]),process_peak_rss_kib=peak,highwater_increase_kib=max(0,peak-baseline),metrics=total,frames=records,warning='Linux peak RSS includes runtime; high-water increase is not Android memory cost. Labels are approximate; excluded panels require review. Head counts never override edge safety.')

def selftest():
    p=[(.3,.1),(.4,.1)]
    assert score(p,p)==dict(tp=2,fp=0,fn=0)
    assert score(p,[(.3,.1),(.3,.1)])==dict(tp=1,fp=1,fn=1)
    assert score(p,[])==dict(tp=0,fp=0,fn=2)
    assert score([],[(.3,.1)])==dict(tp=0,fp=1,fn=0)
    assert score([],[])==dict(tp=0,fp=0,fn=0)
    assert score([(.3,.1),(.35,.1)],[(.33,.1),(.28,.1)])==dict(tp=2,fp=0,fn=0)
    assert score(p,[(.3,.7),(.4,.7)])==dict(tp=0,fp=2,fn=2)
    print('7/7 matching unit checks passed')

if __name__=='__main__':
    p=argparse.ArgumentParser(); p.add_argument('--selftest',action='store_true'); p.add_argument('--root',type=Path); p.add_argument('--model',type=Path); p.add_argument('--threshold',type=float,default=.4); p.add_argument('--threads',type=int,default=1); args=p.parse_args()
    if args.selftest: selftest()
    else:
        if not args.root or not args.model or not args.model.is_file(): p.error('local archive directory and candidate model required')
        print(json.dumps(bench(args.root,args.model,args.threshold,args.threads),indent=2))
