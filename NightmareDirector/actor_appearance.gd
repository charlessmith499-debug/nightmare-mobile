extends RefCounted
# An identity reference is independent of per-pose clothing intent. This
# does not claim photo projection, cloth simulation, or a native render.
const WARDROBE_FIELDS=["top","bottom","footwear","accessories"]
const WARDROBE_LABELS={"top":"top","bottom":"bottom","footwear":"footwear","accessories":"accessories"}

static func valid_reference(value: Variant) -> bool:
    return value is String and value.length()<=2048 and not value.contains("\n") and not value.contains("\r")

static func valid_wardrobe(value: Variant) -> bool:
    if not value is Dictionary or value.size()>WARDROBE_FIELDS.size():return false
    for key in value:
        if key not in WARDROBE_FIELDS:return false
        var field=value[key]
        if not field is String or field.length()>160:return false
        for code in field:
            if code.unicode_at(0)<32 or code.unicode_at(0)==127:return false
    return true

static func packed_wardrobe(value: Dictionary) -> Dictionary:
    var packed={}
    for key in WARDROBE_FIELDS:
        var text=str(value.get(key,"")).strip_edges()
        if not text.is_empty():packed[key]=text
    return packed

static func valid_scene(scene: Variant) -> bool:
    if not scene is Dictionary or not scene.get("items") is Array:return false
    for item in scene.items:
        if not item is Dictionary:return false
        if item.has("wardrobe") and (item.get("kind")!="actor" or not valid_wardrobe(item.wardrobe)):return false
        if item.get("kind")=="actor" and (not valid_reference(item.get("reference","")) or (item.has("preset") and not item.preset is String)):return false
    return true

static func describe(value: Dictionary) -> String:
    var packed=packed_wardrobe(value)
    if packed.is_empty():return "return to the clothing defined by this actor's identity reference; preserve face, hair and body proportions"
    var parts=[]
    for key in WARDROBE_FIELDS:
        if packed.has(key):parts.append(WARDROBE_LABELS[key]+": "+packed[key].replace("[","(").replace("]",")"))
        else:parts.append(WARDROBE_LABELS[key]+": preserve reference clothing")
    return "; ".join(parts)+"; change clothing only, preserve face, hair and body proportions"
