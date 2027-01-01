extends Node3D
## Working studio geometry is separate from the shot guide. The optional
## mirror renders only the shared world, without editor gizmos/recursion.
const FLOOR_LAYER=1<<17
const GUIDE_LAYER=1<<18
const EDITOR_LAYER=1<<19
const WALL_Z=-5.5
# A real shared-world set, unlike the default editor-only studio wall.
const SET_LAYER=1<<16
const SETTINGS={"studio":"Dance studio","bedroom":"Bedroom","dining_room":"Dining room","living_room":"Living room","park":"Park","park_night":"Park at night","snowy_park":"Snowy park","snowy_park_night":"Snowy park at night"}
const WOOD_SHADER=preload("res://studio_oak.gdshader")
const MIRROR_SHADER=preload("res://studio_mirror.gdshader")
var oak_floor: MeshInstance3D
var guide_floor: MeshInstance3D
var grid: Node3D
var walls: Node3D
var mirror: MeshInstance3D
var mirror_viewport: SubViewport
var mirror_camera: Camera3D
var edit_camera: Camera3D
var shot_camera: Camera3D
var options: Dictionary
var photo_active=false
var location_set: Node3D
var location_floor: Node3D
var built_setting="studio"

static func defaults(has_photo: bool=false) -> Dictionary:
    return {"floor":not has_photo,"grid":false,"mirror":false,"offset":[0.0,0.0],"zoom":1.0,"rotation":0.0}

static func _number(v: Variant,minimum: float,maximum: float) -> bool:
    return (v is int or v is float) and is_finite(float(v)) and float(v)>=minimum and float(v)<=maximum

static func valid_options(v: Variant) -> bool:
    if not v is Dictionary:return false
    for key in ["floor","grid","mirror"]:
        if not v.get(key) is bool:return false
    if not v.get("setting","studio") is String or not SETTINGS.has(v.get("setting","studio")):return false
    var offset=v.get("offset")
    return offset is Array and offset.size()==2 and _number(offset[0],-1.0,1.0) and _number(offset[1],-1.0,1.0) and _number(v.get("zoom"),.25,4.0) and _number(v.get("rotation"),-180.0,180.0)

static func valid_scene(scene: Variant) -> bool:
    if not scene is Dictionary or not scene.get("background","") is String:return false
    return not scene.has("studio") or valid_options(scene.studio)

# Only recognized location words produce a set. Reference photographs always
# take precedence. No invented image, arbitrary generated geometry or guessing
# a new location from a character's name.
static func infer_setting(text: String) -> String:
    var location=RegEx.new()
    location.compile("(?i)\\b(bedroom|dining room|dining area|living room|sitting room|park)\\b")
    var negative=RegEx.new()
    negative.compile("(?i)\\b(?:not|no|without|instead of)\\s+(?:in |at )?(?:a |the )?$")
    for match in location.search_all(text):
        var nearby=text.substr(maxi(0,match.get_start()-64),mini(64,match.get_start()))
        if negative.search(nearby)!=null:continue
        var name=match.get_string().to_lower()
        if name=="bedroom":return "bedroom"
        if name in ["dining room","dining area"]:return "dining_room"
        if name in ["living room","sitting room"]:return "living_room"
        # A park is a place, not an instruction to park a vehicle.
        var prefix=text.substr(maxi(0,match.get_start()-48),mini(48,match.get_start())).to_lower()
        var suffix=text.substr(match.get_end(),50).to_lower()
        if suffix.strip_edges().begins_with("bench"):continue
        var place=RegEx.new()
        place.compile("(?i)(?:\\b(?:the|a|in|at|victorian|snowy|snow-covered|snow covered|city|public|garden)\\s+$|^\\s+(?:at night|in winter|path|setting|with|bench|scene)\\b)")
        if place.search(prefix)==null and place.search(suffix)==null and text.strip_edges().to_lower()!="park":continue
        var lower=text.to_lower()
        var snow_pattern=RegEx.new()
        snow_pattern.compile("(?i)\\b(snow|snowy|snowfall|snowing|snow-covered|snow covered)\\b")
        var night_pattern=RegEx.new()
        night_pattern.compile("(?i)\\b(night|nighttime|moonlit)\\b")
        var snow=snow_pattern.search(lower)!=null
        var night=night_pattern.search(lower)!=null
        return ("snowy_" if snow else "")+"park"+("_night" if night else "")
    return ""

static func sky_color(setting: String) -> Color:
    if setting.ends_with("_night"):return Color("#202e44")
    if setting.begins_with("park") or setting.begins_with("snowy_park"):return Color("#9eb4bf")
    return Color("#36383d")

static func layout_photo(rect: TextureRect,viewport_size: Vector2,settings: Dictionary) -> void:
    if rect.texture==null or viewport_size.x<=0 or viewport_size.y<=0:return
    var source=rect.texture.get_size()
    if source.x<=0 or source.y<=0:return
    var cover=maxf(viewport_size.x/source.x,viewport_size.y/source.y)
    var size=source*cover*float(settings.zoom)
    rect.set_anchors_and_offsets_preset(Control.PRESET_TOP_LEFT)
    rect.size=size
    rect.pivot_offset=size*.5
    rect.position=(viewport_size-size)*.5+viewport_size*Vector2(settings.offset[0],settings.offset[1])
    rect.rotation_degrees=float(settings.rotation)

func _mat(color: Color,rough: float=.72,unshaded: bool=false) -> StandardMaterial3D:
    var m=StandardMaterial3D.new()
    m.albedo_color=color
    m.roughness=rough
    if unshaded:m.shading_mode=BaseMaterial3D.SHADING_MODE_UNSHADED
    return m

func _mesh(parent: Node3D,label: String,primitive: Mesh,pos: Vector3,mat: Material,layer: int) -> MeshInstance3D:
    var item=MeshInstance3D.new()
    item.name=label
    item.mesh=primitive
    item.position=pos
    item.material_override=mat
    item.layers=layer
    item.cast_shadow=GeometryInstance3D.SHADOW_CASTING_SETTING_OFF
    parent.add_child(item)
    return item

func _box(parent: Node3D,label: String,size: Vector3,pos: Vector3,mat: Material,layer: int) -> MeshInstance3D:
    var mesh=BoxMesh.new()
    mesh.size=size
    return _mesh(parent,label,mesh,pos,mat,layer)

func _plane(label: String,mat: Material,layer: int) -> MeshInstance3D:
    var mesh=PlaneMesh.new()
    mesh.size=Vector2(30,30)
    return _mesh(self,label,mesh,Vector3.ZERO,mat,layer)

func _set_quad(parent: Node3D,label: String,size: Vector2,pos: Vector3,mat: Material) -> MeshInstance3D:
    var mesh=QuadMesh.new()
    mesh.size=size
    return _mesh(parent,label,mesh,pos,mat,SET_LAYER)

func _set_tree(parent: Node3D,x: float,z: float,height: float,snow: bool) -> void:
    var bark=_mat(Color("#534846"))
    var foliage=_mat(Color("#a7b4bc") if snow else Color("#497259"))
    var trunk=CylinderMesh.new()
    trunk.height=height*.78
    trunk.top_radius=.065
    trunk.bottom_radius=.17
    trunk.radial_segments=8
    _mesh(parent,"TreeTrunk",trunk,Vector3(x,height*.39,z),bark,SET_LAYER)
    # Low-poly evergreen silhouettes: bounded geometry, visible from either
    # camera, without costly particles or a remote asset dependency.
    for i in range(3):
        var leaves=CylinderMesh.new()
        leaves.height=height*.46
        leaves.top_radius=0
        leaves.bottom_radius=height*(.29-float(i)*.055)
        leaves.radial_segments=10
        _mesh(parent,"TreeCanopy",leaves,Vector3(x,height*(.52+.17*i),z),foliage,SET_LAYER)

func _rebuild_location(setting: String) -> void:
    if setting==built_setting:return
    if is_instance_valid(location_set):
        remove_child(location_set)
        location_set.queue_free()
    location_set=Node3D.new()
    location_set.name="LocationSet"
    add_child(location_set)
    location_floor=Node3D.new()
    location_floor.name="LocationFloor"
    location_set.add_child(location_floor)
    built_setting=setting
    if setting=="studio":return
    var ground=PlaneMesh.new()
    ground.size=Vector2(40,40)
    if setting.begins_with("park") or setting.begins_with("snowy_park"):
        var snow=setting.begins_with("snowy_")
        var night=setting.ends_with("_night")
        var ground_color=Color("#a5b5c4") if snow else Color("#687c61")
        var path_color=Color("#8798aa") if snow else Color("#97917b")
        if night:
            ground_color=ground_color.darkened(.26)
            path_color=path_color.darkened(.22)
        _mesh(location_floor,"ParkGround",ground,Vector3.ZERO,_mat(ground_color),SET_LAYER)
        # The path follows the full stage depth; actors remain at y=0.
        _box(location_floor,"ParkPath",Vector3(4.2,.018,28),Vector3(0,-.006,0),_mat(path_color),SET_LAYER)
        for row in range(3):
            for side in [-1,1]:
                for column in range(2):
                    var x=side*(3.5+float(column)*2.4+float(row%2)*.5)
                    _set_tree(location_set,x,-4.5-float(row)*3.1,3.1+float((row+column)%2)*.6,snow)
        return
    var palette={
        "bedroom":[Color("#aa8a71"),Color("#b7aba5"),Color("#e0d6c7")],
        "dining_room":[Color("#80674f"),Color("#a4b3a2"),Color("#e0d4bd")],
        "living_room":[Color("#987e65"),Color("#afaaa1"),Color("#d2c4af")]
    }
    var colors=palette[setting]
    _mesh(location_floor,"RoomFloor",ground,Vector3.ZERO,_mat(colors[0]),SET_LAYER)
    # Open-front room avoids enclosing the editor camera. A single-sided
    # back wall does not obstruct orbiting behind the set.
    var back=-5.2
    _set_quad(location_set,"RoomBackWall",Vector2(24,4.5),Vector3(0,2.25,back),_mat(colors[1]))
    _set_quad(location_set,"RoomBaseboard",Vector2(24,.14),Vector3(0,.07,back+.014),_mat(colors[2]))
    _set_quad(location_set,"RoomCrown",Vector2(24,.2),Vector3(0,4.38,back+.014),_mat(colors[2]))
    # Window and trim provide real perspective cues. They are set geometry,
    # not a generated photograph and not actor/prop identities.
    var window_x=-2.8 if setting=="bedroom" else 2.9
    _set_quad(location_set,"WindowFrame",Vector2(2.04,1.68),Vector3(window_x,2.26,back+.025),_mat(colors[2]))
    _set_quad(location_set,"WindowGlass",Vector2(1.86,1.5),Vector3(window_x,2.26,back+.035),_mat(Color("#95adbf"),.7,true))
    _set_quad(location_set,"WindowVertical",Vector2(.075,1.5),Vector3(window_x,2.26,back+.045),_mat(colors[2]))
    _set_quad(location_set,"WindowHorizontal",Vector2(1.86,.075),Vector3(window_x,2.26,back+.045),_mat(colors[2]))

func build(editor: Camera3D,shot: Camera3D,world: World3D) -> void:
    edit_camera=editor
    shot_camera=shot
    editor.cull_mask &= ~GUIDE_LAYER
    var oak=ShaderMaterial.new()
    oak.shader=WOOD_SHADER
    oak_floor=_plane("OakDanceFloor",oak,FLOOR_LAYER)
    guide_floor=_plane("NeutralGuideFloor",_mat(Color("#494b50")),GUIDE_LAYER)
    grid=Node3D.new()
    grid.name="MeterGrid"
    add_child(grid)
    var line=_mat(Color(.35,.36,.36,.6),.9,true)
    line.transparency=BaseMaterial3D.TRANSPARENCY_ALPHA
    for i in range(-7,8):
        _box(grid,"GridX",Vector3(14,.002,.008),Vector3(0,.004,i),line,EDITOR_LAYER)
        _box(grid,"GridZ",Vector3(.008,.002,14),Vector3(i,.004,0),line,EDITOR_LAYER)
    walls=Node3D.new()
    walls.name="StudioBackWall"
    add_child(walls)
    var charcoal=_mat(Color("#36383d"))
    var timber=_mat(Color("#604b3c"))
    var trim=_mat(Color("#27292b"))
    _box(walls,"CharcoalWall",Vector3(16,3.7,.14),Vector3(0,1.85,WALL_Z-.1),charcoal,EDITOR_LAYER)
    _box(walls,"Baseboard",Vector3(16,.13,.07),Vector3(0,.065,WALL_Z+.012),trim,EDITOR_LAYER)
    _box(walls,"UpperTrim",Vector3(16,.16,.07),Vector3(0,3.56,WALL_Z+.012),trim,EDITOR_LAYER)
    # Recessed warm light strip and wood acoustic slats frame the dance area.
    _box(walls,"WarmLightStrip",Vector3(15.9,.045,.045),Vector3(0,3.42,WALL_Z+.035),_mat(Color("#d7c29c"),.6,true),EDITOR_LAYER)
    for side in [-1,1]:
        for i in range(11):
            var x=side*(5.65+i*.205)
            _box(walls,"AcousticSlat",Vector3(.105,3.22,.095),Vector3(x,1.79,WALL_Z+.025),timber,EDITOR_LAYER)
    # Bounded, on-demand planar reflection. Reflect the editor camera
    # across the wall, reverse its horizontal projection, and sample it
    # at the mirror's screen coordinates. The shot camera never sees it.
    mirror_viewport=SubViewport.new()
    mirror_viewport.name="StudioMirrorViewport"
    mirror_viewport.size=Vector2i(480,320)
    mirror_viewport.world_3d=world
    mirror_viewport.gui_disable_input=true
    mirror_viewport.render_target_update_mode=SubViewport.UPDATE_DISABLED
    add_child(mirror_viewport)
    mirror_camera=Camera3D.new()
    mirror_camera.cull_mask=editor.cull_mask & ~EDITOR_LAYER
    mirror_viewport.add_child(mirror_camera)
    mirror_camera.current=true
    var mirror_mat=ShaderMaterial.new()
    mirror_mat.shader=MIRROR_SHADER
    mirror_mat.set_shader_parameter("reflection_image",mirror_viewport.get_texture())
    var quad=QuadMesh.new()
    quad.size=Vector2(10.8,2.66)
    mirror=_mesh(walls,"FullLengthMirror",quad,Vector3(0,1.48,WALL_Z+.06),mirror_mat,EDITOR_LAYER)
    mirror.hide()
    options=defaults()
    apply(options,false)

func apply(settings: Dictionary,with_photo: bool) -> void:
    options=settings.duplicate(true)
    photo_active=with_photo
    var setting=str(options.get("setting","studio"))
    _rebuild_location(setting)
    var use_set=setting!="studio" and not with_photo
    if is_instance_valid(location_set):
        location_set.visible=use_set
        location_floor.visible=use_set and options.floor
    oak_floor.visible=options.floor and not use_set
    guide_floor.visible=options.floor and not with_photo and not use_set
    grid.visible=options.grid
    # Default room is an editing aid, not a generated dance-studio
    # prompt. With an imported image + floor, the oak floor is deliberate.
    if with_photo and options.floor:shot_camera.cull_mask|=FLOOR_LAYER
    else:shot_camera.cull_mask &= ~FLOOR_LAYER
    update_view()

func update_view() -> void:
    if not is_instance_valid(edit_camera):return
    var in_front=edit_camera.global_position.z>WALL_Z+.12
    # The wall is a decoration, not an obstruction to editing. Hide it
    # when the orbit looks beyond it (otherwise distant items are occluded).
    var orbit_target: Vector3=edit_camera.get_meta("director_orbit_target",Vector3.ZERO)
    walls.visible=not photo_active and options.get("setting","studio")=="studio" and in_front and orbit_target.z>WALL_Z+.12
    var show_mirror=walls.visible and options.mirror
    mirror.visible=show_mirror
    mirror_viewport.render_target_update_mode=SubViewport.UPDATE_ALWAYS if show_mirror else SubViewport.UPDATE_DISABLED
    if not show_mirror:return
    var size=edit_camera.get_viewport().get_visible_rect().size
    if size.x<1 or size.y<1:return
    var factor=minf(1.0,512.0/maxf(size.x,size.y))
    var target=Vector2i(maxi(2,roundi(size.x*factor)),maxi(2,roundi(size.y*factor)))
    if mirror_viewport.size!=target:mirror_viewport.size=target
    var orig=edit_camera.global_transform
    var reflect=Basis(Vector3.RIGHT,Vector3.UP,Vector3(0,0,-1))
    var basis=reflect*orig.basis
    basis.x=-basis.x
    var pos=orig.origin
    pos.z=2.0*mirror.global_position.z-pos.z
    mirror_camera.global_transform=Transform3D(basis,pos)
    mirror_camera.fov=edit_camera.fov
    mirror_camera.keep_aspect=edit_camera.keep_aspect
    mirror_camera.near=edit_camera.near
    mirror_camera.far=edit_camera.far
