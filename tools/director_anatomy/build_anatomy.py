"""Create a pose-compatible anatomy display from CC0 MakeHuman core assets.
Input is pinned at a8bc2d54ff0ac92e78ff71431b1023eda42bf482.
rig.json contains rest coordinates from Director's existing imported skeletons.
No copyrighted reference image or garment geometry is reconstructed.
"""
import numpy as np, json, re, math, struct, zlib, base64
from pathlib import Path
from collections import defaultdict
from scipy.spatial.transform import Rotation
from scipy.spatial import cKDTree
HERE=Path(__file__).resolve().parent
SRC=HERE/'mh-src'
OUT=HERE.parent.parent/'NightmareDirector'/'assets'/'anatomy'
OUT.mkdir(parents=True,exist_ok=True)
rigs=json.load(open(HERE/'rig.json'))
rig=json.load(open(SRC/'default.mhskel'))
weights=json.load(open(SRC/'default_weights.mhw'))['weights']
V=[]; Q=[]; group=''
for l in open(SRC/'base.obj'):
    if l.startswith('v '): V.append([float(x) for x in l.split()[1:4]])
    elif l.startswith('g '): group=l.split()[1]
    elif l.startswith('f ') and group=='body': Q.append([int(x.split('/')[0])-1 for x in l.split()[1:]])
V=np.array(V,dtype=float)
def target(name):
    a=np.zeros_like(V)
    for l in open(SRC/(name+'.target')):
        if l.startswith('#') or not l.strip(): continue
        t=l.split()
        if len(t)==4: a[int(t[0])]=[float(x) for x in t[1:]]
    return a
def fit(preset):
    female=preset=='slim_woman'
    gender='female' if female else 'male'
    # Blend the three adult morphs equally; they are shape inputs only, never pigmentation.
    v=V+sum(target(a+'-'+gender+'-young') for a in ['african','asian','caucasian'])/3
    v+=target('universal-'+gender+'-young-maxmuscle-averageweight')*(.24 if female else .72 if preset=='muscular_man' else .67)
    v+=target('universal-'+gender+'-young-averagemuscle-minweight')*(.10 if female else .13)
    def J(n,end='head'):
        return v[rig['joints'][rig['bones'][n][end]]].mean(0)
    target_b={k.removeprefix('mixamorig_'):np.array(x) for k,x in rigs[preset]['bones'].items() if k.startswith('mixamorig_')}
    # Actual anatomical surface is retained from its source; rest fit aligns
    # landmarks to the existing touch-pose joint centers.
    s=(target_b['Neck'][1]-target_b['Hips'][1])/(J('neck01')[1]-J('root','tail')[1])
    s=float(np.clip(s,.091,.115))
    M={}; srcmap={}
    def align(a,b,c,d,radial=None):
        u=b-a; t=d-c
        u0=u/np.linalg.norm(u); t0=t/np.linalg.norm(t)
        cross=np.cross(u0,t0); dot=np.clip(u0@t0,-1,1)
        if np.linalg.norm(cross)<1e-9:
            R=np.eye(3) if dot>0 else Rotation.from_rotvec(np.pi*np.array([1.,0,0])).as_matrix()
        else:R=Rotation.from_rotvec(np.arccos(dot)*cross/np.linalg.norm(cross)).as_matrix()
        stretch=np.linalg.norm(t)/np.linalg.norm(u)
        perp=s if radial is None else radial
        B=R@(np.eye(3)*perp+(stretch-perp)*np.outer(u0,u0))
        return B,c-B@a
    def seg(n,a,b,x,y,radial=None):
        M[n]=align(a,b,target_b[x],target_b[y],radial)
    def torso(n,source,targetname):
        # Torso axial translation maps vertical levels, leaving true contour widths.
        M[n]=(np.diag([s,s,s]),target_b[targetname]-s*source)
    torso('Hips',J('root','tail'),'Hips')
    torso('Spine',J('spine04'),'Spine')
    torso('Spine1',J('spine03'),'Spine1')
    torso('Spine2',J('spine01'),'Spine2')
    torso('Neck',J('neck01'),'Neck')
    torso('Head',J('head'),'Head')
    for n in rig['bones']:
        if n.startswith('spine'):
            srcmap[n]={'spine01':'Spine2','spine02':'Spine1','spine03':'Spine','spine04':'Hips','spine05':'Hips'}[n]
        elif n.startswith('neck'):srcmap[n]='Neck'
        elif n.startswith('breast'):srcmap[n]='Spine2'
        elif n=='root' or n.startswith('pelvis'):srcmap[n]='Hips'
        elif n=='head':srcmap[n]='Head'
        elif n=='jaw':srcmap[n]='Head'
        elif n.endswith(('.L','.R')):
            prefix=n[:-2]; side='Left' if n.endswith('.L') else 'Right'
            if prefix.startswith(('clavicle','shoulder')): srcmap[n]=side+'Shoulder'
            elif prefix.startswith('upperarm'):srcmap[n]=side+'Arm'
            elif prefix.startswith('lowerarm'):srcmap[n]=side+'ForeArm'
            elif prefix.startswith(('wrist','metacarpal')):srcmap[n]=side+'Hand'
            elif prefix.startswith('finger'):
                f,k=map(int,re.findall(r'\d+',prefix))
                srcmap[n]=side+'Hand'+['Thumb','Index','Middle','Ring','Pinky'][f-1]+str(k)
            elif prefix.startswith('upperleg'):srcmap[n]=side+'UpLeg'
            elif prefix.startswith('lowerleg'):srcmap[n]=side+'Leg'
            elif prefix.startswith('foot'):srcmap[n]=side+'Foot'
            elif prefix.startswith('toe'):srcmap[n]=side+'ToeBase'
            else:srcmap[n]='Head'
        else:srcmap[n]='Head'
    for axis,side in [('L','Left'),('R','Right')]:
        j=lambda name,end='head':J(name+'.'+axis,end)
        # Fit single bones using anatomical joint-center landmarks. Arms,
        # legs and hands are fitted independently, then blended with skin weights.
        seg(side+'Shoulder',j('clavicle'),j('upperarm01'),side+'Shoulder',side+'Arm')
        seg(side+'Arm',j('upperarm01'),j('lowerarm01'),side+'Arm',side+'ForeArm')
        seg(side+'ForeArm',j('lowerarm01'),j('wrist'),side+'ForeArm',side+'Hand')
        seg(side+'Hand',j('wrist'),j('finger3-1'),side+'Hand',side+'HandMiddle1')
        for fi,f in enumerate(['Thumb','Index','Middle','Ring','Pinky'],1):
            for k in [1,2,3]:
                a=j(f'finger{fi}-{k}')
                b=j(f'finger{fi}-{k}','tail')
                x=side+'Hand'+f+str(k)
                if k<3: seg(x,a,j(f'finger{fi}-{k+1}'),x,side+'Hand'+f+str(k+1),s*.84)
                else:
                    corr=target_b[x]-target_b[side+'Hand'+f+'2']
                    d=target_b[x]+corr*.7
                    M[x]=align(a,b,target_b[x],d,s*.84)
        seg(side+'UpLeg',j('upperleg01'),j('lowerleg01'),side+'UpLeg',side+'Leg',s*.94)
        seg(side+'Leg',j('lowerleg01'),j('foot'),side+'Leg',side+'Foot',s*.94)
        toe=(j('toe2-1')+j('toe3-1'))*.5
        # Keep sole horizontal; yaw feet around target vertical axis.
        a=j('foot'); c=target_b[side+'Foot']; d=target_b[side+'ToeBase']
        u=toe-a; t=d-c
        yaw=np.arctan2(t[0],t[2])-np.arctan2(u[0],u[2])
        R=Rotation.from_rotvec([0,yaw,0]).as_matrix()
        ls=np.linalg.norm(t[[0,2]])/max(np.linalg.norm(u[[0,2]]),1e-6)
        B=R@np.diag([s,s,ls])
        M[side+'Foot']=(B,c-B@a)
        M[side+'ToeBase']=M[side+'Foot']
    # Map source skin influences to the Director bone names and preserve four
    # strongest normalized weights. Actual face rig stays on the original head.
    W=[defaultdict(float) for _ in range(len(v))]
    for key,entries in weights.items():
        n=srcmap[key]
        for idx,w in entries: W[idx][n]+=w
    skin=[]; posed=np.zeros_like(v)
    # A single uniform torso fit keeps all actual sculpted body contours
    # intact. Using skin weights to warp the rest shape at the pelvis creates
    # an artificial belt crease, so rest-fitting is independent of posing.
    origin=J('root','tail')
    warped=v*s+target_b['Hips']-origin*s
    vy=v[:,1]
    u=np.clip((vy-origin[1])/(J('neck01')[1]-origin[1]),0,1)
    dz=target_b['Neck'][2]-(J('neck01')[2]*s+target_b['Hips'][2]-origin[2]*s)
    warped[:,2]+=dz*u
    central={'Hips','Spine','Spine1','Spine2','Neck','Head'}
    for i,w in enumerate(W):
        if not w:w={'Hips':1.}
        pairs=sorted(w.items(),key=lambda x:-x[1])[:4]
        total=sum(x[1] for x in pairs)
        pairs=[(n,float(w/total)) for n,w in pairs]
        skin.append(pairs)
        for n,f in pairs:
            A,b=M[n]
            fit=warped[i] if n in central else A@v[i]+b
            posed[i]+=f*fit
    # Continuous, spatial rest fitting for legs, using the same bone
    # landmarks but not the skin-weight texture. This avoids pinched hips,
    # knees and ankles while preserving muscle contours.
    def smooth(u):
        u=np.clip(u,0,1)
        return u*u*(3-2*u)
    for axis,side in [('L','Left'),('R','Right')]:
        hip=J('upperleg01.'+axis)[1]
        knee=J('lowerleg01.'+axis)[1]
        ankle=J('foot.'+axis)[1]
        select=(v[:,0]*(1 if axis=='L' else -1)>=0)&(v[:,1]<hip+.35)&(np.abs(v[:,0])<3.1)
        q=v[select]; yy=q[:,1]
        def apply(n):
            A,b=M[side+n]
            return q@A.T+b
        thigh=apply('UpLeg'); calf=apply('Leg'); foot=apply('Foot')
        k=smooth((knee+.52-yy)/1.04)[:,None]
        leg=thigh*(1-k)+calf*k
        f=smooth((ankle+.42-yy)/.84)[:,None]
        leg=leg*(1-f)+foot*f
        hipblend=smooth((hip+.35-yy)/1.9)[:,None]
        posed[select]=warped[select]*(1-hipblend)+leg*hipblend
    # Subtle modeled abdominal/pectoral relief on the actual front surface.
    # Small smooth displacements preserve contours and the pose rig.
    y=posed[:,1]; ax=np.abs(posed[:,0]); z=posed[:,2]
    h=target_b['Hips'][1]; n=target_b['Neck'][1]; t=(y-h)/(n-h)
    front=np.clip((z-.035)/.07,0,1)*np.clip((.16-ax)/.045,0,1)
    if not female:
        relief=np.zeros(len(v))
        for center in [.29,.43,.56]:
            relief+=.0055*np.exp(-((t-center)/.066)**2-((ax-.042)/.035)**2)
        relief+=.0028*np.exp(-((t-.73)/.11)**2-((ax-.095)/.055)**2)
        posed[:,2]+=front*relief*np.clip((t-.12)/.10,0,1)*np.clip((.86-t)/.10,0,1)
    # Keep the original, already rigged facial head. Match the upper neck's
    # width and depth to its actual lower collar; hidden overlap avoids a seam.
    cut=J('neck02')[1]+.09
    included=[q for q in Q if max(v[i,1] for i in q)<=cut]
    used=sorted(set(sum(included,[]))); ids={x:i for i,x in enumerate(used)}
    P=posed[used].copy()
    # Align sole to floor without shifting the hip/knee position.
    for sign in [-1,1]:
        sel=(P[:,0]*sign>0)&(P[:,1]<.16)
        floor=np.min(P[sel,1])
        P[sel,1]-=floor*np.clip((.16-P[sel,1])/.12,0,1)
    # Smooth geometry normals from the original quad topology.
    N=np.zeros_like(P); triangles=[]; edges=set(); neighbors=defaultdict(set); adjacent=defaultdict(set)
    for q in included:
        q=[ids[x] for x in q]
        for k in range(1,len(q)-1):
            a,b,c=q[0],q[k],q[k+1]
            n=np.cross(P[b]-P[a],P[c]-P[a])
            for i in [a,b,c]:N[i]+=n
            # Godot uses clockwise triangle front faces.
            triangles.extend([a,c,b])
        for a,b in zip(q,q[1:]+q[:1]):
            edges.add(tuple(sorted((a,b))));neighbors[a].add(b);neighbors[b].add(a)
        for i,a in enumerate(q):
            prev=q[(i-1)%len(q)];nxt=q[(i+1)%len(q)]
            adjacent[(a,prev)].add(nxt);adjacent[(a,nxt)].add(prev)
    N/=np.maximum(np.linalg.norm(N,axis=1)[:,None],1e-12)
    # Select continuous original quad edge loops at useful spacing. This is
    # genuinely a subset of source topology, not a dense triangulated overlay.
    E=set(edges); loops=[]
    while E:
        a,b=min(E);E.remove((a,b));chain=[a,b]
        for rev in [False,True]:
            if rev:chain.reverse()
            for _ in range(300):
                x,y=chain[-2:]
                candidates=[z for z in neighbors[y] if z!=x and tuple(sorted((y,z))) in E and z not in adjacent[(y,x)]]
                if not candidates:break
                u=P[y]-P[x]
                z=max(candidates,key=lambda z:np.dot(u,P[z]-P[y])/(max(1e-9,np.linalg.norm(u)*np.linalg.norm(P[z]-P[y]))))
                E.remove(tuple(sorted((y,z))));chain.append(z)
        length=np.linalg.norm(np.diff(P[chain],axis=0),axis=1).sum()
        if length>.07 and len(chain)>=4:loops.append((length,chain))
    selected=[]; covered=[]
    # Prioritize long contour loops. Reject overly dense parallel neighbors
    # but permit crossing edges. Use tangent-aware coverage.
    for length,seq in sorted(loops,key=lambda l:-l[0]):
        mid=(P[seq[:-1]]+P[seq[1:]])*.5
        dv=P[seq[1:]]-P[seq[:-1]]; dv/=np.maximum(np.linalg.norm(dv,axis=1)[:,None],1e-9)
        if covered:
            C=np.concatenate([x[0] for x in covered]); D=np.concatenate([x[1] for x in covered])
            dist,ix=cKDTree(C).query(mid,k=min(6,len(C)))
            if dist.ndim==1:dist=dist[:,None];ix=ix[:,None]
            parallel=np.abs((dv[:,None,:]*D[ix]).sum(2))>.75
            close=((dist<.026)&parallel).any(1)
            if close.mean()>.47:continue
        selected.extend([i for pair in zip(seq,seq[1:]) for i in pair]);covered.append((mid,dv))
        if len(selected)>3000:break
    # Under the imported original neck, ensure a slight overlap rather than
    # an open gap. Source geometry and real weights otherwise unchanged.
    names=sorted({n for i in used for n,w in skin[i]})
    name_i={name:i for i,name in enumerate(names)}
    packed=bytearray()
    packed.extend(struct.pack('<III',len(used),len(triangles),len(selected)))
    for i,pos in enumerate(P):
        packed.extend(struct.pack('<3h',*np.round(pos*10000).astype(int)))
        packed.extend(struct.pack('<3b',*np.clip(np.round(N[i]*127),-127,127).astype(int)))
        pair=skin[used[i]]; ws=[int(round(w*255)) for n,w in pair]
        ws[0]+=255-sum(ws)
        b=[name_i[n] for n,w in pair]
        while len(b)<4:b.append(0);ws.append(0)
        packed.extend(bytes(b+ws))
    packed.extend(np.array(triangles,dtype='<u2').tobytes())
    packed.extend(np.array(selected,dtype='<u2').tobytes())
    b64=base64.b64encode(zlib.compress(packed,9)).decode('ascii')
    content='# Generated from CC0 MakeHuman mesh and adult targets, fitted to Director rest rig.\nextends RefCounted\nconst SIZE = '+str(len(packed))+'\nconst BONES = '+json.dumps(names)+'\nconst DATA = (\n'+ '\n'.join('    "'+b64[i:i+4096]+'" +' for i in range(0,len(b64),4096))[:-2]+'\n)\n'
    (OUT/(preset+'.gd')).write_text(content)
    np.savez(HERE/(preset+'.npz'),vertices=P,normals=N,triangles=np.array(triangles).reshape(-1,3),lines=np.array(selected).reshape(-1,2))
    print(preset,len(P),len(triangles)//3,len(selected)//2,'compressed',len(b64),'bounds',P.min(0),P.max(0),'neck',s,cut)
for p in rigs:fit(p)
