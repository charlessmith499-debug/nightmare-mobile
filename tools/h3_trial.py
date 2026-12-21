"""Run from tools against a disposable SD tree staged through h3_encoder_cache.
No workflow or package changes. Dry-run by default.
"""
import argparse
from pathlib import Path
import subprocess
import sys
import tempfile
import shutil

TOOLS=Path(__file__).resolve().parent
FILES=('src/conditioning/conditioner.hpp','src/pipeline/video.cpp',
       'src/model/diffusion/minimax_h3.hpp','src/model_manager.cpp',
       'src/pipeline/decode_check.hpp','ggml/src/ggml-hexagon/ggml-hexagon.cpp')
STAGES=('h3_identity_test/stage','h3_identity_test/move','h3_identity_test/buffers',
        'h3_weight_test/stage','h3_weight_test/scan','h3_attention_test/stage')
HEADERS=('src/conditioning/identity.hpp','ggml/src/ggml-hexagon/attention.hpp')

def stage(tree, apply=False):
    if any((tree/name).exists() for name in HEADERS):
        raise ValueError('Expected a fresh native trial tree')
    with tempfile.TemporaryDirectory() as d:
        temp=Path(d)
        for name in FILES:
            (temp/name).parent.mkdir(exist_ok=True,parents=True)
            shutil.copyfile(tree/name,temp/name)
        for name in STAGES:
            target=temp/'ggml' if name.startswith('h3_attention') else temp
            subprocess.run([sys.executable,'-B',TOOLS/(name+'.py'),target],check=True)
            print('Staged',name,flush=True)
        for name in FILES+HEADERS:
            if not (temp/name).stat().st_size:
                raise ValueError(name)
        if apply:
            for name in FILES+HEADERS:
                shutil.copyfile(temp/name,tree/name)

if __name__=='__main__':
    parser=argparse.ArgumentParser()
    parser.add_argument('tree',type=Path)
    parser.add_argument('--apply',action='store_true')
    args=parser.parse_args()
    stage(args.tree,args.apply)
