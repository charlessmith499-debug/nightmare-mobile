"""Apply only to an isolated native benchmark after patch 145."""
from pathlib import Path
import sys

def patch(s):
    inc='#include "htp/flash-attn-ops.h"'
    call='int ret = hmx_fa_find_chunk_size(&Br, &Bc, G, DK_pad, DV_pad, neq1, nek1, sess->vtcm_size, sess->n_threads, kparams->is_q_fp32 != 0,'
    if s.count(inc)!=1 or s.count(call)!=1 or 'mask != nullptr, &keep);' not in s:
        raise ValueError('Expected pinned Hexagon dispatcher after 145')
    return s.replace(inc,inc+'\n#include "attention.hpp"').replace(call,call.replace('hmx_fa_find_chunk_size','h3_cached_chunk_size'))

if __name__=='__main__':
    f=Path(sys.argv[1])/'src/ggml-hexagon/ggml-hexagon.cpp'
    data=patch(f.read_text())
    dest=f.with_name('attention.hpp')
    if dest.exists():raise FileExistsError(dest)
    dest.write_bytes(Path(__file__).with_name('attention.hpp').read_bytes())
    f.write_text(data)
