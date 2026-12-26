extends RefCounted
## Face intent is independent of body joints. Preview only named, real blend
## shapes in the imported mesh; never fake a jaw/tongue displacement on an
## unrigged mannequin. Unsupported channels still become timed H3 instructions.
const EXPRESSIONS=["neutral","smile","fear","anger","surprise"]
const DEFAULT={"expression":"neutral","strength":0.0,"jaw_open":0.0,"tongue_out":0.0}
const NATIVE={
    "smile":["smile","happy","happiness"],
    "fear":["fear","fearful","scared"],
    "anger":["anger","angry"],
    "surprise":["surprise","surprised"]
}
const COMPONENTS={
    "smile":["mouthsmile","mouthsmileleft","mouthsmileright","mouthsmilel","mouthsmiler","cheeksquintleft","cheeksquintright"],
    "fear":["browinnerup","browouterupleft","browouterupright","eyewideleft","eyewideright","mouthstretchleft","mouthstretchright"],
    "anger":["browdownleft","browdownright","eyesquintleft","eyesquintright","mouthpressleft","mouthpressright","nosesneerleft","nosesneerright"],
    "surprise":["browinnerup","browouterupleft","browouterupright","eyewideleft","eyewideright"]
}
const JAW=["jawopen","mouthopen","openjaw"]
const TONGUE=["tongueout","tongueextend","tongueextension"]

static func _unit(value: Variant) -> bool:
    return (value is float or value is int) and is_finite(float(value)) and float(value)>=0.0 and float(value)<=1.0

static func valid(value: Variant) -> bool:
    if not value is Dictionary:return false
    if value.is_empty():return true
    return value.size()==4 and value.get("expression") is String and value.expression in EXPRESSIONS and _unit(value.get("strength")) and _unit(value.get("jaw_open")) and _unit(value.get("tongue_out"))

static func expanded(value: Dictionary) -> Dictionary:
    if not valid(value) or value.is_empty():return DEFAULT.duplicate(true)
    var expression: String=value.expression
    var strength=float(value.strength)
    if expression=="neutral" or strength==0.0:
        expression="neutral"
        strength=0.0
    return {"expression":expression,"strength":strength,"jaw_open":float(value.jaw_open),"tongue_out":float(value.tongue_out)}

static func packed(value: Dictionary) -> Dictionary:
    var state=expanded(value)
    return {} if state==DEFAULT else state

static func valid_scene(scene: Variant) -> bool:
    if not scene is Dictionary or not scene.get("items") is Array:return false
    for item in scene.items:
        if not item is Dictionary:return false
        if item.has("face") and (item.get("kind")!="actor" or not valid(item.face)):return false
    return true

static func describe(value: Dictionary) -> String:
    var pose=expanded(value)
    var expression="neutral expression" if pose.expression=="neutral" else "%s expression at %d%% intensity" % [pose.expression,roundi(pose.strength*100)]
    var mouth="jaw closed" if pose.jaw_open==0.0 else "jaw open %d%%" % roundi(pose.jaw_open*100)
    var tongue="tongue inside mouth" if pose.tongue_out==0.0 else "tongue extended %d%%" % roundi(pose.tongue_out*100)
    return "%s; %s; %s" % [expression,mouth,tongue]

static func _shape_name(raw: String) -> String:
    # FBX/GLTF converters may namespace an otherwise standard morph name.
    var path=raw.replace(":",".").replace("/",".")
    var leaf=path.get_slice(".",path.get_slice_count(".")-1)
    return leaf.to_lower().replace("_","").replace("-","").replace(" ","")

static func _known(name: String) -> bool:
    if name in JAW or name in TONGUE:return true
    for expression in NATIVE:
        if name in NATIVE[expression] or name in COMPONENTS[expression]:return true
    return false

## Index -> weight, only for the supported named blend shapes. Unrelated
## morphs (body, clothing, identity) are left untouched, including at reset.
static func weights(names: Array, value: Dictionary) -> Dictionary:
    var pose=expanded(value)
    var expression: String=pose.expression
    var native_present=false
    if expression!="neutral":
        for raw in names:
            if _shape_name(str(raw)) in NATIVE[expression]:
                native_present=true
                break
    var out={}
    for index in range(names.size()):
        var name=_shape_name(str(names[index]))
        if not _known(name):continue
        var amount=0.0
        if name in JAW:amount=pose.jaw_open
        elif name in TONGUE:amount=pose.tongue_out
        elif expression!="neutral" and (name in NATIVE[expression] if native_present else name in COMPONENTS[expression]):
            amount=pose.strength
        out[index]=amount
    return out

static func _names(instance: MeshInstance3D) -> Array:
    var names=[]
    if not instance.mesh is ArrayMesh:return names
    for i in range(instance.mesh.get_blend_shape_count()):
        names.append(instance.mesh.get_blend_shape_name(i))
    return names

static func capabilities(root: Node3D) -> Array[String]:
    var known={}
    for instance in root.find_children("*","MeshInstance3D",true,false):
        for raw in _names(instance):
            var name=_shape_name(str(raw))
            if name in JAW:known["jaw"]=true
            if name in TONGUE:known["tongue"]=true
            for expression in NATIVE:
                if name in NATIVE[expression] or name in COMPONENTS[expression]:known[expression]=true
    var out: Array[String]=[]
    for channel in ["smile","fear","anger","surprise","jaw","tongue"]:
        if known.has(channel):out.append(channel)
    return out

## A cancelled preview restores exact incoming morph values, not a
## synthetic neutral pose; imported rigs can have authored default weights.
static func capture_managed(root: Node3D) -> Array[Dictionary]:
    var captured: Array[Dictionary]=[]
    for instance in root.find_children("*","MeshInstance3D",true,false):
        var names=_names(instance)
        var values={}
        for index in range(names.size()):
            if _known(_shape_name(str(names[index]))):
                values[index]=instance.get_blend_shape_value(index)
        if not values.is_empty():captured.append({"instance":instance,"mesh":instance.mesh,"values":values})
    return captured

static func restore_managed(captured: Array[Dictionary]) -> void:
    for entry in captured:
        var instance=entry.instance
        if not is_instance_valid(instance) or instance.mesh!=entry.mesh:continue
        for index in entry.values:
            instance.set_blend_shape_value(index,entry.values[index])

static func apply(root: Node3D, value: Dictionary) -> int:
    if not valid(value):return 0
    var count=0
    for instance in root.find_children("*","MeshInstance3D",true,false):
        var mapped=weights(_names(instance),value)
        for index in mapped:
            instance.set_blend_shape_value(index,mapped[index])
            count+=1
    return count
