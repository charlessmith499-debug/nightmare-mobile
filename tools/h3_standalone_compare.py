"""Compare complete, isolated phone render logs and media. No uploads or model access."""
import argparse
import hashlib
import json
from pathlib import Path
import re
import subprocess


def counters(log):
    """Keep independent scopes separate. An absent signal is never treated as zero."""
    result = {}
    for line in log.splitlines():
        if 'Studio graph timing ' in line:
            for field in ('total_ms', 'weight_wait_ms', 'execution_with_preload_ms', 'capture_ms'):
                value = re.search(r'\b' + field + r'=([0-9.]+)', line)
                if value:
                    key = 'graph_' + field
                    result[key] = result.get(key, 0) + float(value[1])
        elif 'H3PERF' in line:
            for name, value in re.findall(r'(\w+)=(-?\d+(?:\.\d+)?)\b', line):
                if name in ('compute_us','preload_us','upload_us','alloc_scope_us','thermal_wait_us',
                            'scheduler_cpu_nodes','assigned','clip_ms'):
                    result[name] = result.get(name, 0) + int(value)
                elif name in ('start_c','end_c','peak_c','battery_delta_nwh'):
                    result.setdefault(name, []).append(float(value))
    return result


def media(path):
    def run(*args):
        return subprocess.check_output(args, text=True)
    metadata = json.loads(run('ffprobe','-v','error','-count_frames','-show_entries',
                              'stream=codec_type,width,height,avg_frame_rate,nb_read_frames,sample_rate,channels',
                              '-of','json',path))['streams']
    if sorted(s['codec_type'] for s in metadata) != ['audio','video']:
        raise ValueError('Expected one video and one soundtrack')
    hashes = {}
    for stream in ('v','a'):
        # Compare decoded samples, timestamps and durations without container metadata.
        lines = run('ffmpeg','-nostdin','-xerror','-v','error','-i',path,'-map','0:'+stream+':0',
                    '-vsync','0','-f','framehash','-hash','sha256','-')
        hashes[stream] = hashlib.sha256(lines.encode()).hexdigest()
    return metadata, hashes


def compare(a, b):
    # One record per successful render. Input fingerprint is supplied by the operator.
    if not re.fullmatch('[a-f0-9]{64}', a['inputs_sha256']) or a['inputs_sha256'] != b['inputs_sha256']:
        raise ValueError('Different input/settings fingerprint')
    if (a['package'], b['package']) != (698,699):
        raise ValueError('Expected 698 and 699 in order')
    for trial in (a,b):
        if (trial['completed'] is not True or trial['standalone'] is not True or
                trial['steps'] != 4 or not 0 < trial['wall_ms'] or
                not 0 < trial['start_c'] < 45 or not trial['phone']):
            raise ValueError('Invalid standalone trial')
    if a['phone'] != b['phone'] or abs(a['start_c'] - b['start_c']) > 1:
        raise ValueError('Require the same phone and starting temperature within 1 C')
    am, ah = media(a['video'])
    bm, bh = media(b['video'])
    if am != bm:
        raise ValueError('Different frame count, geometry, rate or audio configuration')
    ratio = b['wall_ms']/a['wall_ms']
    return {'wall_ms':[a['wall_ms'], b['wall_ms']], 'wall_reduction_percent':100*(1-ratio),
            'decoded_video_and_timing_identical':ah['v']==bh['v'],
            'decoded_audio_and_timing_identical':ah['a']==bh['a'],
            'review_required':ah!=bh,
            'observed_scopes':[counters(Path(t['log']).read_text(errors='replace')) for t in (a,b)]}


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('trials', type=Path, nargs=2)
    args = parser.parse_args()
    print(json.dumps(compare(*(json.loads(t.read_text()) for t in args.trials)), indent=2))
