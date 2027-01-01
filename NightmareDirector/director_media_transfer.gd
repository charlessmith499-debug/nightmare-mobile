extends RefCounted
## Immutable, content-addressed tablet media snapshots. Remote requests never
## supply a filesystem path. This is transport only, not a rendering capability.
const CHUNK_BYTES=32768
const MAX_ASSET_BYTES=200*1024*1024
const MAX_TOTAL_BYTES=256*1024*1024
const MAX_ASSETS=64
const EXTENSIONS=["png","jpg","jpeg","webp","glb","wav","mp3","ogg","m4a"]
const ROOTS=["user://director_assets_v3/","user://shot_exchange_queue/assets/"]
const PACKAGE_ROOT="user://shot_exchange_queue/assets/packages/"
const MAX_PACKAGE_BYTES=8*1024*1024
const HEX="0123456789abcdef"

# Validate the non-fragmented MP4 layout emitted by MediaMuxer without
# buffering a whole movie. A file-type signature alone is not a video.
static func _boxes(stream: FileAccess, start: int, end: int, level: int, state: Dictionary) -> bool:
    var pos=start
    while pos<end:
        if end-pos<8 or state.remaining<=0:return false
        state.remaining-=1
        stream.seek(pos)
        var size=stream.get_32()
        var kind=stream.get_buffer(4).get_string_from_ascii()
        var header=8
        if size==1:
            if end-pos<16:return false
            size=stream.get_64()
            header=16
        elif size==0:size=end-pos
        if size<header or size>end-pos:return false
        var body=pos+header
        if level==0:
            if pos==0 and kind!="ftyp":return false
            if kind=="ftyp" and size-header<8:return false
            if kind=="mdat" and size>header:state.media=true
        if (level==0 and kind=="moov") or (level==1 and kind=="trak") or (level==2 and kind=="mdia"):
            if not _boxes(stream,body,pos+size,level+1,state):return false
        if level==3 and kind=="hdlr" and size-header>=12:
            stream.seek(body+8)
            if stream.get_buffer(4).get_string_from_ascii()=="vide":state.video=true
        pos+=size
    return pos==end

static func valid_video(path: String, expected: int) -> bool:
    var stream=FileAccess.open(path,FileAccess.READ)
    if stream==null or stream.get_length()!=expected or expected>MAX_ASSET_BYTES:return false
    stream.big_endian=true
    var state={"video":false,"media":false,"remaining":4096}
    return _boxes(stream,0,expected,0,state) and state.video and state.media

static func integer(value: Variant, minimum: int, maximum: int) -> bool:
    return (value is int or value is float) and is_finite(float(value)) and float(value)==floor(float(value)) and value>=minimum and value<=maximum

static func sha_valid(value: Variant) -> bool:
    if not value is String or value.length()!=64:return false
    for c in value:
        if not HEX.contains(c):return false
    return true

static func path_valid(value: Variant) -> bool:
    if not value is String or value.length()>512 or value.contains("..") or value.contains("\\"):return false
    if value.get_extension()=="json":return value==PACKAGE_ROOT+value.get_file() and sha_valid(value.get_basename().get_file())
    if not value.get_extension().to_lower() in EXTENSIONS:return false
    for root in ROOTS:
        if value.begins_with(root):
            var relative=value.trim_prefix(root)
            for component in relative.split("/"):
                if component.is_empty() or component=="." or not component.is_valid_filename():return false
            return true
    return false

static func _item_paths(item: Dictionary, paths: Array) -> void:
    for field in ["reference","asset","scan_asset"]:paths.append(item.get(field,""))
    paths.append_array(item.get("photo_views",{}).values())

static func _scene_paths(scene: Dictionary, paths: Array) -> void:
    paths.append(scene.get("background",""))
    for item in scene.get("items",[]):_item_paths(item,paths)

static func _shot_paths(shot: Dictionary, paths: Array) -> void:
    for side in ["start","end"]:
        _scene_paths(shot.get(side,{}),paths)
        paths.append(shot.get(side+"_guide",""))
    for key in shot.get("keyframes",[]):
        _scene_paths(key.get("scene",{}),paths)
        paths.append(key.get("guide",""))

static func stage(payload: Dictionary, cache: String, authored_shot: Dictionary={}) -> Dictionary:
    var paths=[]
    var refs: Dictionary=payload.get("references",{})
    paths.append(refs.get("background",""))
    paths.append(refs.get("soundtrack",""))
    for actor in refs.get("characters",[]):_item_paths(actor,paths)
    _shot_paths(payload.get("shot",{}),paths)
    if not authored_shot.is_empty():_shot_paths(authored_shot,paths)
    paths.append_array(payload.get("previous_ending_frames",[]))
    if DirAccess.make_dir_recursive_absolute(ProjectSettings.globalize_path(cache))!=OK:return {}
    var assets=[]
    var seen={}
    var by_hash={}
    var total=0
    for source in paths:
        if source=="":continue
        if not path_valid(source) or source.get_extension()=="json":return {}
        if seen.has(source):continue
        seen[source]=true
        if seen.size()>MAX_ASSETS*4:return {}
        var input=FileAccess.open(source,FileAccess.READ)
        if input==null:return {}
        var size=input.get_length()
        if size<1 or size>MAX_ASSET_BYTES:return {}
        var hash=FileAccess.get_sha256(source)
        if not sha_valid(hash):return {}
        var ext=source.get_extension().to_lower()
        if by_hash.has(hash):
            var previous=assets[by_hash[hash]]
            if previous.bytes!=size or previous.extension!=ext:return {}
            previous.sources.append(source)
            continue
        total+=size
        if total>MAX_TOTAL_BYTES or assets.size()>=MAX_ASSETS:return {}
        var target=cache.path_join(hash+"."+ext)
        if not FileAccess.file_exists(target):
            var temp=target+".part"
            var output=FileAccess.open(temp,FileAccess.WRITE)
            if output==null:return {}
            var remaining=size
            while remaining>0:
                var chunk=input.get_buffer(mini(CHUNK_BYTES,remaining))
                if chunk.is_empty():break
                output.store_buffer(chunk)
                remaining-=chunk.size()
            output.close()
            if remaining!=0 or FileAccess.get_sha256(temp)!=hash or DirAccess.rename_absolute(ProjectSettings.globalize_path(temp),ProjectSettings.globalize_path(target))!=OK:
                DirAccess.remove_absolute(ProjectSettings.globalize_path(temp))
                return {}
        if FileAccess.get_sha256(target)!=hash:return {}
        by_hash[hash]=assets.size()
        assets.append({"sha256":hash,"bytes":size,"extension":ext,"sources":[source]})
    return {"version":1,"assets":assets}

# Authoring data is separate from the legacy H3 wire shot. Its content hash
# binds the exact render request, every asset alias and the unmodified pose
# graph, including local scan geometry. Future shots remain independently editable.
static func stage_package(payload: Dictionary, authored_shot: Dictionary, actor_order: Array, cache: String) -> bool:
    if authored_shot.is_empty() or payload.has("scene_package"):return false
    var manifest=stage(payload,cache,authored_shot)
    if manifest.is_empty():return false
    var request=payload.duplicate(true)
    request.media_manifest=manifest
    var package={"version":1,"request":request,"authored_shot":authored_shot,"actor_order":actor_order}
    var bytes=JSON.stringify(package).to_utf8_buffer()
    if bytes.is_empty() or bytes.size()>MAX_PACKAGE_BYTES:return false
    var hash=JSON.stringify(package).sha256_text()
    var source=PACKAGE_ROOT+hash+".json"
    var complete=manifest.duplicate(true)
    complete.assets.append({"sha256":hash,"bytes":bytes.size(),"extension":"json","sources":[source]})
    if not valid_manifest(complete):return false
    var target=cache.path_join(hash+".json")
    if not FileAccess.file_exists(target):
        var output=FileAccess.open(target+".part",FileAccess.WRITE)
        if output==null:return false
        output.store_buffer(bytes)
        output.flush()
        var written=output.get_error()==OK and output.get_length()==bytes.size()
        output.close()
        if not written or FileAccess.get_sha256(target+".part")!=hash or DirAccess.rename_absolute(ProjectSettings.globalize_path(target+".part"),ProjectSettings.globalize_path(target))!=OK:
            DirAccess.remove_absolute(ProjectSettings.globalize_path(target+".part"))
            return false
    if FileAccess.get_sha256(target)!=hash:return false
    payload.media_manifest=complete
    payload.scene_package={"version":1,"sha256":hash,"source":source}
    return true

static func package_hash(payload: Dictionary) -> String:
    var descriptor=payload.get("scene_package")
    if not descriptor is Dictionary or not integer(descriptor.get("version"),1,1) or not sha_valid(descriptor.get("sha256")) or descriptor.get("source")!=PACKAGE_ROOT+descriptor.sha256+".json":return ""
    var manifest=payload.get("media_manifest")
    if not valid_manifest(manifest):return ""
    for asset in manifest.assets:
        if asset.sha256==descriptor.sha256 and asset.extension=="json" and asset.sources==[descriptor.source]:return descriptor.sha256
    return ""

static func valid_manifest(manifest: Variant) -> bool:
    if not manifest is Dictionary or not integer(manifest.get("version"),1,1) or not manifest.get("assets") is Array or manifest.assets.size()>MAX_ASSETS:return false
    var hashes={}
    var sources={}
    var total=0
    for asset in manifest.assets:
        if not asset is Dictionary or not sha_valid(asset.get("sha256")) or hashes.has(asset.sha256) or not integer(asset.get("bytes"),1,MAX_ASSET_BYTES) or asset.get("extension") not in (EXTENSIONS+["json"]) or not asset.get("sources") is Array or asset.sources.is_empty():return false
        if asset.extension=="json" and (asset.bytes>MAX_PACKAGE_BYTES or asset.sources!=[PACKAGE_ROOT+asset.sha256+".json"]):return false
        hashes[asset.sha256]=true
        total+=int(asset.bytes)
        if total>MAX_TOTAL_BYTES:return false
        for source in asset.sources:
            if not path_valid(source) or source.get_extension().to_lower()!=asset.extension or sources.has(source):return false
            sources[source]=true
            if sources.size()>MAX_ASSETS*4:return false
    return true

static func chunk(manifest: Variant, hash: Variant, offset: Variant, cache: String) -> Dictionary:
    if not valid_manifest(manifest) or not sha_valid(hash) or not integer(offset,0,MAX_ASSET_BYTES) or int(offset)%CHUNK_BYTES!=0:return {}
    for asset in manifest.assets:
        if asset.sha256!=hash:continue
        var size=int(asset.bytes)
        if offset>=size:return {}
        var file=FileAccess.open(cache.path_join(hash+"."+asset.extension),FileAccess.READ)
        if file==null or file.get_length()!=size:return {}
        file.seek(int(offset))
        var count=mini(CHUNK_BYTES,size-int(offset))
        var bytes=file.get_buffer(count)
        if bytes.size()!=count:return {}
        return {"sha256":hash,"bytes":size,"offset":int(offset),"base64":Marshalls.raw_to_base64(bytes),"eof":int(offset)+count==size}
    return {}
