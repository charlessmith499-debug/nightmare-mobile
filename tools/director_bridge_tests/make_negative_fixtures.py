import json, pathlib, zipfile, shutil, sys
d=pathlib.Path(sys.argv[1])
valid=d/"director_8.zip"
def mutate(name, edit):
    with zipfile.ZipFile(valid) as z:
        files={i.filename:z.read(i) for i in z.infolist()}
    edit(files)
    with zipfile.ZipFile(d/name, "w", compression=zipfile.ZIP_DEFLATED) as z:
        for p,b in files.items(): z.writestr(p,b)
def mutate_json(f,p,fn):
    o=json.loads(f[p]);fn(o);f[p]=json.dumps(o).encode()
def tamper(f):
    p=next(p for p in f if p.startswith("Assets/") and p.endswith(".png"))
    b=bytearray(f[p]);b[-1]^=1;f[p]=bytes(b)
mutate("tampered.zip",tamper)
mutate("traversal.zip",lambda f:f.update({"../evil.txt":b"test"}))
def duplicate(f):
    mutate_json(f,"Workflow/timeline.json",lambda t:t["shots"][0]["keyframes"].__setitem__(1,t["shots"][0]["keyframes"][0]))
mutate("duplicate-keyframe.zip",duplicate)
def wrong_number(f):
    p=f["Workflow/prompt.txt"].decode().replace("[Shot 3]","[Shot 9]",1)
    f["Workflow/prompt.txt"]=p.encode()
    def change(g):
        for n in g["nodes"]:
            if n["id"]=="description":n["params"]["prompt"]=p
    mutate_json(f,"Workflow/shot.json",change)
mutate("wrong-number.zip",wrong_number)
def wrong_cont(f):
    mutate_json(f,"Workflow/timeline.json",lambda t:t["shots"][1]["start"]["camera"].__setitem__("yaw",999.0))
mutate("wrong-continuation.zip",wrong_cont)
def wrong_size(f):
    mutate_json(f,"Metadata/manifest.json",lambda m:next(iter(m["assets"].values())).__setitem__("bytes",42))
mutate("wrong-size.zip",wrong_size)
shutil.copyfile(pathlib.Path(sys.argv[2]),d/"missing.zip")
