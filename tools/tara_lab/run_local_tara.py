"""Local-only launcher for an authorized H3/TARA standalone inference test.

This prepares a synchronized reference frame directory and calls the existing
native sd-cli. It does not fetch models, upload media, modify an APK, or assume
that a successful graph probe is a successful model render.
"""
import argparse
import json
import os
from pathlib import Path
import subprocess
import tempfile

def existing(value):
    p=Path(value).expanduser().resolve(strict=True)
    if not p.is_file(): raise argparse.ArgumentTypeError("Expected file: "+str(p))
    return p

def run():
    p=argparse.ArgumentParser(description=__doc__)
    for name in ('engine','model','vae','audio-vae','llm','adapter','identity1','identity2','guide','prompt-file'):
        p.add_argument('--'+name,required=True,type=existing)
    p.add_argument('--backend',required=True)
    p.add_argument('--params-backend',help='Optional native parameter placement, e.g. disk or diffusion=disk')
    p.add_argument('--mmap',action='store_true',help='Enable memory-mapped model weights')
    p.add_argument('--width',type=int,default=640)
    p.add_argument('--height',type=int,default=384)
    p.add_argument('--guide-width',type=int,default=320)
    p.add_argument('--guide-height',type=int,default=192)
    p.add_argument('--frames',type=int,default=107)
    p.add_argument('--start',type=float,default=0.)
    p.add_argument('--steps',type=int,required=True)
    p.add_argument('--cfg',type=float,required=True)
    p.add_argument('--sampler',required=True)
    p.add_argument('--scheduler',required=True)
    p.add_argument('--strength',type=float,required=True)
    p.add_argument('--seed',type=int,default=42)
    p.add_argument('--output',type=Path,required=True)
    p.add_argument('--execute',action='store_true',help='Actually run local inference; otherwise validate inputs and print a redacted plan')
    a=p.parse_args()
    if a.frames<5 or (a.frames-5)%17 or a.frames>209:
        p.error('Use aligned frame count 5+17*k, with a maximum of 209 for this 64-latent-frame lab')
    if any(x<=0 or x%32 for x in (a.width,a.height,a.guide_width,a.guide_height)):
        p.error('Canvas dimensions must be positive multiples of 32')
    if a.steps<1 or a.start<0 or not 0<a.strength<=2:
        p.error('Invalid steps, start or adapter strength')
    if a.adapter.suffix.lower()!='.safetensors' or any(x in a.adapter.stem for x in ':<>'):
        p.error('Use a safetensors adapter with a CLI-safe basename')
    out=a.output.expanduser().resolve()
    if out.suffix.lower() not in ('.avi','.webm'):
        p.error('Native H3 video output must be AVI or WebM; transcode to MP4 separately')
    if out.exists():p.error('Refusing to overwrite output')
    if not out.parent.is_dir():p.error('Output directory must already exist')
    prompt=a.prompt_file.read_text(encoding='utf-8').strip()
    if not prompt or '<lora:' in prompt:p.error('Supply a nonempty motion prompt without extra LoRA tags')
    print(json.dumps({'mode':'compact','backend':a.backend,'frames':a.frames,'fps':24,
                      'canvas':[a.width,a.height],'guide':[a.guide_width,a.guide_height],
                      'references':2,'steps':a.steps,'execute':a.execute,
                      'params_backend':a.params_backend,'mmap':a.mmap},indent=2))
    if not a.execute:return
    with tempfile.TemporaryDirectory(prefix='tara-local-') as tmp:
        frames=Path(tmp)/'guide';frames.mkdir()
        vf=f'fps=24,scale={a.guide_width}:{a.guide_height}:force_original_aspect_ratio=decrease,pad={a.guide_width}:{a.guide_height}:(ow-iw)/2:(oh-ih)/2'
        subprocess.run(['ffmpeg','-nostdin','-v','error','-ss',str(a.start),'-i',str(a.guide),
                        '-an','-vf',vf,'-frames:v',str(a.frames),str(frames/'%06d.png')],check=True)
        if len(list(frames.glob('*.png')))!=a.frames:
            raise RuntimeError('Reference clip is too short for the requested aligned interval')
        command=[str(a.engine),'--mode','vid_gen','--diffusion-model',str(a.model),
                 '--vae',str(a.vae),'--audio-vae',str(a.audio_vae),'--llm',str(a.llm),
                 '--lora-model-dir',str(a.adapter.parent),'--lora-apply-mode','at_runtime',
                 '--backend',a.backend,'--diffusion-fa',
                 '--ref-image',str(a.identity1),'--ref-image',str(a.identity2),'--ref-video',str(frames),
                 '--width',str(a.width),'--height',str(a.height),'--video-frames',str(a.frames),'--fps','24',
                 '--steps',str(a.steps),'--cfg-scale',str(a.cfg),'--sampling-method',a.sampler,
                 '--scheduler',a.scheduler,'--seed',str(a.seed),
                 '-p',prompt+f' <lora:{a.adapter.stem}:{a.strength}>','--output',str(out)]
        if a.params_backend:command+=['--params-backend',a.params_backend]
        if a.mmap:command+=['--mmap']
        env=os.environ.copy();env['NM_H3_TARA_LAB']='compact'
        subprocess.run(command,env=env,check=True)
        if not out.is_file() or out.stat().st_size==0:
            raise RuntimeError('Native CLI exited but requested output is absent; inspect output format and logs')
        probe=subprocess.run(['ffprobe','-v','error','-select_streams','v:0','-count_frames',
                              '-show_entries','stream=nb_read_frames,width,height,r_frame_rate',
                              '-of','json',str(out)],check=True,capture_output=True,text=True)
        streams=json.loads(probe.stdout).get('streams',[])
        if len(streams)!=1 or int(streams[0].get('nb_read_frames',0))!=a.frames:
            raise RuntimeError('Native output does not contain the requested frame count')
        if [streams[0].get('width'),streams[0].get('height')]!=[a.width,a.height]:
            raise RuntimeError('Native output canvas does not match requested dimensions')
        from fractions import Fraction
        if Fraction(streams[0]['r_frame_rate'])!=24:
            raise RuntimeError('Native output FPS does not match the reference clock')
        print('Native CLI produced the expected decoded frame count, canvas and FPS. Visual motion transfer and device execution still require validation.')

if __name__=='__main__':run()
