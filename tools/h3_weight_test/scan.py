"""Exact early rejection in the standalone decode corruption check."""
from pathlib import Path
import sys

def patch(s):
    anchor='                int clipped = 0;'
    if s.count(anchor)!=1 or 'const int64_t cell = 16;' not in s or \
       'clipped * 100 > 85 * cell * cell && jump > 0.25f * cell * (cell - 1)' not in s:
        raise ValueError('Unexpected corruption check')
    return s.replace(anchor,'''                // Even if every remaining pixel clips, 39 interior samples
                // already put this 16x16 cell below the required 218 clips.
                int interior = 0;
                for (int64_t y = y0; y < y0 + 3; ++y) {
                    const float* probe = plane + y * W + x0;
                    for (int64_t x = 0; x < cell; ++x)
                        interior += probe[x] > 0.f && probe[x] < 1.f;
                }
                if ((cell * cell - interior) * 100 <= 85 * cell * cell) continue;
'''+anchor)

if __name__=='__main__':
    p=Path(sys.argv[1])/'src/pipeline/decode_check.hpp'
    p.write_text(patch(p.read_text()))
