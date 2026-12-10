"""Decode pinned LibreYOLO9t v1.2.0 raw corner boxes, before NMS."""
import numpy as np
def decode(raw, width, height, size=640, threshold=.18, iou=.65):
    raw=np.asarray(raw)
    if raw.ndim!=3 or raw.shape[0]!=1 or raw.shape[1]!=84:
        raise ValueError("Expected pinned LibreYOLO [1,84,N] detection output")
    if min(width,height,size)<=0: raise ValueError("Invalid image dimensions")
    scale=min(size/width,size/height)
    px=(size-round(width*scale))//2; py=(size-round(height*scale))//2
    r=raw[0].T
    r=r[np.isfinite(r).all(1)&(r[:,4]>=threshold)&(np.argmax(r[:,4:],axis=1)==0)]
    b=(r[:,:4]-[px,py,px,py])/scale
    b=np.clip(b,[0,0,0,0],[width,height,width,height])
    good=(b[:,2]-b[:,0]>10)&(b[:,3]-b[:,1]>20)
    b=b[good]; scores=r[good,4]
    order=np.argsort(-scores,kind='stable'); out=[]
    while len(order):
        i=order[0];out.append({'box':b[i].tolist(),'score':float(scores[i])})
        j=order[1:]; wh=np.maximum(0,np.minimum(b[i,2:],b[j,2:])-np.maximum(b[i,:2],b[j,:2]))
        intersection=wh.prod(1);area=(b[:,2:]-b[:,:2]).prod(1)
        order=j[intersection/np.maximum(area[i]+area[j]-intersection,1e-8)<=iou]
    return out
if __name__=='__main__':
    raw=np.zeros((1,84,3),np.float32)
    raw[0,:5,0]=[271,163,402,479,.9]
    raw[0,:5,1]=[272,164,403,478,.8]
    raw[0,:5,2]=[400,150,500,470,.7]
    d=decode(raw,1280,720)
    assert len(d)==2 and np.allclose(d[0]['box'],[542,46,804,678])
    print('Corner decoding, letterbox reversal, and duplicate suppression passed')
