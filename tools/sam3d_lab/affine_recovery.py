"""Pure affine remapping for transformed-view pose recovery. No private video or predictions."""
import numpy as np
from recover_mirror import SWAP

def restore_keypoints(points, affine, width, offset=(0,0), mirrored=False):
    """Undo a source-to-view 2x3 affine followed by optional horizontal mirror.
    Return anatomical keypoints in original-image pixel coordinates.
    """
    p=np.asarray(points,dtype=float)
    a=np.asarray(affine,dtype=float)
    if p.shape!=(70,2) or a.shape!=(2,3) or not np.isfinite(p).all() or not np.isfinite(a).all():
        raise ValueError("Invalid pose or affine transform")
    if width<=0:raise ValueError("Invalid image width")
    p=p.copy()
    if mirrored:
        p=p[SWAP]
        p[:,0]=width-1-p[:,0]
    return (p-a[:,2])@np.linalg.inv(a[:,:2]).T+np.asarray(offset,float)

def valid_detector_box(box,width,height,margin=.12):
    """Reject grossly out-of-frame boxes, not ordinary clipped people."""
    x1,y1,x2,y2=np.asarray(box,float)
    if not np.isfinite([x1,y1,x2,y2]).all() or width<=0 or height<=0:return False
    return bool(x2>x1 and y2>y1 and x1>=-margin*width and x2<=(1+margin)*width and y1>=-margin*height and y2<=(1+margin)*height)

if __name__=='__main__':
    r=np.random.default_rng(17);p=r.uniform(50,500,(70,2))
    angle=np.deg2rad(12);a=np.array([[np.cos(angle),-np.sin(angle),5],[np.sin(angle),np.cos(angle),-11]])
    off=np.array([60,30]);q=(p-off)@a[:,:2].T+a[:,2]
    assert np.allclose(restore_keypoints(q,a,640,off),p)
    q=q[SWAP].copy();q[:,0]=639-q[:,0]
    assert np.allclose(restore_keypoints(q,a,640,off,True),p)
    assert valid_detector_box([30,-20,200,600],1280,720)
    assert not valid_detector_box([140,-432,944,526],1280,720)
    assert not valid_detector_box([50,50,20,80],1280,720)
    print("Affine and detector-box regression tests passed")
