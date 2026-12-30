"""Run the exact pinned photo-analysis ONNX models on real, packaged photos.
This is a CPU model-contract test, not an Android hardware test."""
import hashlib
import pathlib
import re
import tempfile
import urllib.request
import numpy as np
import onnxruntime as ort
from PIL import Image
from skimage import data

SOURCE = pathlib.Path("NightmareDirector/android_wifi_direct_plugin/src/main/java/org/nightmare/director/DirectorPhotoInference.kt")
MODELS = dict((name, (url, digest, int(limit.replace("_", ""))))
              for name, url, digest, limit in re.findall(
                  r'val (DEPTH|MASK|CLOTHES) = Model\("[^"]+",\s*"([^"]+)",\s*"([0-9a-f]{64})",\s*([0-9_]+)\)',
                  SOURCE.read_text()))
assert set(MODELS) == {"DEPTH", "MASK", "CLOTHES"}

def run(directory, key, rgb, edge):
    url, expected, limit = MODELS[key]
    path = directory / (key + ".onnx")
    with urllib.request.urlopen(urllib.request.Request(url, headers={"User-Agent":"Director-model-verification"}), timeout=90) as source, path.open("wb") as target:
        total = 0
        while block := source.read(65536):
            total += len(block)
            assert total <= limit
            target.write(block)
    assert hashlib.sha256(path.read_bytes()).hexdigest() == expected, key + " model digest mismatch"
    arr = np.asarray(Image.fromarray(rgb).resize((edge,edge), Image.Resampling.BILINEAR), dtype=np.float32)
    arr /= max(float(arr.max()), 1.) if key == "MASK" else 255.
    arr = (arr - np.array([.485,.456,.406], np.float32)) / np.array([.229,.224,.225], np.float32)
    tensor = np.transpose(arr,(2,0,1))[None].copy()
    options = ort.SessionOptions()
    options.intra_op_num_threads = 4
    session = ort.InferenceSession(str(path), sess_options=options, providers=["CPUExecutionProvider"])
    out = session.run(None, {session.get_inputs()[0].name: tensor})[0]
    assert np.isfinite(out).all(), key
    print(key, out.shape, float(out.min()), float(out.max()), flush=True)
    return out

with tempfile.TemporaryDirectory() as temp:
    directory = pathlib.Path(temp)
    photo = data.coffee()  # real coffee cup photograph from the scikit-image data package
    mask = run(directory,"MASK",photo,320).squeeze()
    assert mask.ndim == 2 and float(np.ptp(mask)) > 1e-5
    mask = (mask-mask.min())/np.ptp(mask)
    assert .01 < np.mean(mask>=.5) < .98
    depth = run(directory,"DEPTH",photo,518).squeeze()
    assert depth.ndim == 2 and float(np.ptp(depth)) > 1e-5
    astronaut = data.astronaut()  # public domain NASA single-person photo
    clothes = run(directory,"CLOTHES",astronaut,512)
    assert clothes.ndim == 4 and clothes.shape[0:2] == (1,18)
    ids = clothes[0].argmax(axis=0)
    assert np.isin(ids,[4,7,17]).sum() > 20, "No usable upper-clothing region on real photo"
print("DIRECTOR_PINNED_REAL_PHOTO_MODELS_PASSED")
