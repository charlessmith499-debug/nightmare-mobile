extends RefCounted
# An identity reference is independent of per-pose clothing intent. This
# does not claim photo projection, cloth simulation, or a native render.
const Fit=preload("res://character_fit.gd")
const WARDROBE_FIELDS=["top","bottom","footwear","accessories"]
const WARDROBE_LABELS={"top":"top","bottom":"bottom","footwear":"footwear","accessories":"accessories"}

static func valid_reference(value: Variant) -> bool:
    return value is String and value.length()<=2048 and not value.contains("\n") and not value.contains("\r")

const PHOTO_VIEWS=["front","left","right","back","face"]

static func valid_photo_views(value: Variant,primary: String) -> bool:
    if not value is Dictionary or value.size()>PHOTO_VIEWS.size():return false
    if value.is_empty():return true
    if primary.is_empty() or value.get("front","")!=primary:return false
    for role in value:
        if role not in PHOTO_VIEWS or not valid_reference(value[role]) or value[role].is_empty() or value[role].get_extension().to_lower() not in ["png","jpg","jpeg","webp"]:return false
    return true

static func valid_scan(path: Variant,views: Variant,primary: String) -> bool:
    if not valid_reference(path) or path.is_empty() or path.get_extension().to_lower()!="glb" or not valid_photo_views(views,primary):return false
    var used={}
    for role in ["front","left","right","back"]:
        if not views.has(role) or used.has(views[role]):return false
        used[views[role]]=true
    return true

static func face_photo(item: Dictionary) -> String:
    return item.get("photo_views",{}).get("face",item.get("reference",""))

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
        if item.has("appearance_fit") and (item.get("kind")!="actor" or not Fit.valid(item.appearance_fit)):return false
        if item.has("appearance_mode") and (item.get("kind")!="actor" or item.appearance_mode not in Fit.MODES):return false
        if item.has("manual_face_fit") and (item.get("kind")!="actor" or not item.manual_face_fit is bool or (item.manual_face_fit and item.get("reference","")=="")):return false
        if item.has("photo_views"):
            var primary=item.get("reference","")
            if not primary is String or not item.get("kind") in ["actor","prop"] or not valid_photo_views(item.photo_views,primary):return false
            if item.kind=="prop" and item.photo_views.has("face"):return false
        if item.has("scan_asset") and (item.get("kind")!="actor" or not valid_scan(item.scan_asset,item.get("photo_views",{}),item.get("reference",""))):return false
        if item.has("photo_points") and (item.get("kind")!="actor" or item.get("reference","")=="" or not preload("res://face_registration.gd").valid(item.photo_points)):return false
        if item.has("wardrobe_from_prompt") and (item.get("kind")!="actor" or not item.wardrobe_from_prompt is bool):return false
        if item.has("wardrobe") and (item.get("kind")!="actor" or not valid_wardrobe(item.wardrobe)):return false
        if item.get("kind")=="actor" and item.get("asset","")!="" and (not valid_reference(item.asset) or item.asset.get_extension().to_lower()!="png" or item.get("reference","").is_empty()):return false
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

# These meshes already have bind poses for the imported Mixamo skeleton.
# The exposed skin around the sleeves differs for each cut. Showing every
# variant at once causes overlapping fabric and hands in the guide PNG.
static func apply_garments(root: Node3D, wardrobe: Dictionary, observed: Variant=null) -> void:
    var parts={}
    for mesh in root.find_children("*","MeshInstance3D",true,false):
        if mesh.skin!=null:parts[str(mesh.name)]=mesh
    if not parts.has("Outfit_original") or not parts.has("Skin_original"):return
    var top=str(wardrobe.get("top","")).to_lower()
    var bottom=str(wardrobe.get("bottom","")).to_lower()
    var shoes=str(wardrobe.get("footwear","")).to_lower()
    var cut="original"
    if parts.has("Outfit_formal") and ("formal" in top or "suit" in top or "blazer" in top):
        cut="formal"
    elif "tee" in top or "t-shirt" in top or "t shirt" in top or "tshirt" in top:
        cut="tee"
    elif "shirt" in top or "trouser" in bottom or "jeans" in bottom or "pants" in bottom or shoes!="":
        cut="shirt"
    var separates=cut in ["tee","shirt"]
    var partial=false
    var visible_slots=[]
    if observed is Dictionary and cut!="formal":
        var has_top=observed.get("top",false) or top!=""
        var has_bottom=observed.get("bottom",false) or bottom!=""
        var has_shoes=observed.get("footwear",false) or shoes!=""
        # The atlas may describe only a face, trousers, or shoes. Never
        # invent a shirt, trousers or shoes just to fill a complete outfit.
        # The anatomical base supplies unobserved regions in neutral form.
        partial=not (has_top and has_bottom and has_shoes)
        if has_top:
            if cut=="original":cut="shirt"
            visible_slots.append("Top_"+cut)
        if has_bottom:visible_slots.append("Trousers")
        if has_shoes:visible_slots.append("Shoes")
        if not partial and cut=="original":cut="shirt"
        separates=true
    var anatomical=parts.has("AnatomyBody") and (partial or wardrobe.is_empty())
    if parts.has("AnatomyBody"):parts.AnatomyBody.visible=anatomical
    if parts.has("Hair"):
        var head=root.find_child("Body",true,false) as MeshInstance3D
        parts.Hair.visible=not anatomical or (head!=null and head.has_meta("neutral_mesh") and head.mesh!=head.get_meta("neutral_mesh"))
    var visible=visible_slots if partial else ([] if anatomical else ["Skin_"+cut])
    if not anatomical and not partial:
        if separates:visible.append_array(["Top_"+cut,"Trousers","Shoes"])
        else:visible.append("Outfit_"+cut)
    for key in parts:
        var part: MeshInstance3D=parts[key]
        if key not in ["Outfit_formal","Outfit_original","Skin_formal","Skin_original","Skin_tee","Skin_shirt","Top_tee","Top_shirt","Trousers","Shoes"]:continue
        part.visible=key in visible
        if not part.has_meta("slate"):
            part.set_meta("slate",part.material_override)
            part.set_meta("wire",part.material_overlay)
        part.material_override=part.get_meta("slate")
        part.material_overlay=part.get_meta("wire")
        if not part.visible or key.begins_with("Skin_") or cut=="original":continue
        var fabric=StandardMaterial3D.new()
        fabric.roughness=0.87
        if key=="Trousers":fabric.albedo_color=_cloth_color(bottom,Color("#344560"))
        elif key=="Shoes":fabric.albedo_color=_cloth_color(shoes,Color("#242328"))
        else:fabric.albedo_color=_cloth_color(top,Color("#343848") if cut=="formal" else Color("#bbc4cc"))
        part.material_override=fabric
        part.material_overlay=null

static func _cloth_color(text: String,fallback: Color) -> Color:
    for word in text.replace(","," ").split(" ",false):
        if word in ["black","white","gray","grey","brown","navy","red","blue","green","yellow","pink","purple","orange","teal","beige","tan","silver","gold","maroon","olive"]:
            return Color.from_string(word,fallback)
    if "dark" in text.split(" "):return fallback.darkened(.35)
    if "light" in text.split(" "):return fallback.lightened(.35)
    return fallback

