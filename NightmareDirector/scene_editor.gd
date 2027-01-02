extends Node3D
## Isolated scene editor prototype. Keeps independent actors/props in an editable scene graph.
const PRESETS = {"Slim woman":"slim_woman", "Slim man":"slim_man", "Muscular man":"muscular_man"}
const PROP_NAMES = ["Chair","Table","Box","Ball","Baseball bat","Spatula","Floor lamp","Bed","Couch","Nightstand","Candle","Cap","Necklace","Cup","Phone","Gas streetlamp","Park bench"]
const MAX_ITEMS = 32
const MIN_PROP_SCALE = .005
const MAX_ITEM_SCALE = 3.0
const MIN_ACTOR_SCALE = .25
# A dedicated visual layer keeps editor-only gizmos out of the shot image,
# without hiding them from the editor during preview or guide capture.
const EDITOR_GIZMO_LAYER = 1 << 19
const SHOT_GUIDE_MAX_EDGE = 768
const SAVE_FILE = "user://director_project_v3.json"
const ASSET_DIR = "user://director_assets_v3"
const Timeline = preload("res://shot_timeline.gd")
const FacePose = preload("res://facial_pose.gd")
const ContactPose = preload("res://contact_pose.gd")
const TouchPose = preload("res://touch_pose.gd")
const TouchOverlay = preload("res://touch_pose_overlay.gd")
const PhotoProp = preload("res://photo_prop.gd")
const Studio = preload("res://studio_environment.gd")
const FaceRegistration=preload("res://face_registration.gd")
const Appearance = preload("res://actor_appearance.gd")
const CharacterFit = preload("res://character_fit.gd")
const PhotoCharacter=preload("res://photo_character.gd")
const PhotoReconstruction=preload("res://photo_reconstruction.gd")
const MultiViewObject=preload("res://multiview_object.gd")
const CharacterVolume=preload("res://character_volume.gd")
const AnatomyDisplay=preload("res://anatomy_display.gd")
const PoseText = preload("res://pose_text_scope.gd")
const ShotTextParser = preload("res://shot_text_parser.gd")
const ChoreographyPlan = preload("res://choreography_plan.gd")
const MovementPlan = preload("res://movement_plan.gd")
var staging_movement=false
const H3PromptImport = preload("res://h3_prompt_import.gd")
const PhoneWorkflow=preload("res://phone_workflow.gd")
const ShotScheduler = preload("res://shot_scheduler.gd")
const ShotExchange = preload("res://shot_exchange.gd")
const DirectorTCPBridge = preload("res://director_tcp_bridge.gd")
const EXCHANGE_MANIFEST = "user://director_shot_manifest.json"
const EXCHANGE_OUTBOX = "user://director_shot_outbox.json"
const EXCHANGE_INBOX = "user://director_shot_inbox.json"
const EXCHANGE_QUEUE = "user://shot_exchange_queue"
const EXCHANGE_INCOMING = EXCHANGE_QUEUE + "/incoming"
const EXCHANGE_OUTGOING = EXCHANGE_QUEUE + "/outgoing"
const EXCHANGE_PROCESSED = EXCHANGE_QUEUE + "/processed"
const EXCHANGE_ASSETS = EXCHANGE_QUEUE + "/assets"
var exchange_poll: Timer
var director_bridge = DirectorTCPBridge.new()
var bridge_token = ""
var bridge_pairing_requested = false
var android_pick_role = ""
var android_pick_target = ""
var android_pick_project = ""
var android_pick_actor_instance = 0
var photo_analysis_job: Dictionary={}
var imported_actor_photo_queue: Array[Dictionary]=[]
var object_volume_thread: Thread
var character_volume_thread: Thread
var character_volume_bind: Dictionary={}
var scan_cache: Dictionary={}
var android_save_pending = false
var wifi_direct: Object
var wifi_direct_address = ""
var wifi_direct_ready = false
var wifi_direct_wanted = false
var bridge_wanted = false
var render_phone_ready = false
var bridge_retry: Timer
var exchange_manifest: Dictionary = {}
var project_id: String = ""

func _new_project_id() -> String:
    return "director_" + Crypto.new().generate_random_bytes(16).hex_encode()

func _project_manifest_path() -> String:
    return "user://director_manifest_%s.json" % project_id

func _project_save_path() -> String:
    return "user://director_project_%s.json" % project_id
var timeline=Timeline.new()
var background_path=""
var soundtrack_path=""
var imported_pose_overlay: TextureRect
var imported_pose_node=""
var background_rect: TextureRect
var background_backing: ColorRect
var render_background_backing: ColorRect
var stage_env: Environment
var studio_room
var studio_options: Dictionary=Studio.defaults()
var ui_layer: CanvasLayer
var shot_menu: OptionButton
var quick_shot_menu: OptionButton
var quick_render_status: Label
var quick_shot_updating=false
var action_field: TextEdit
var camera_field: LineEdit
var dialogue_field: LineEdit
var sound_field: LineEdit
var music_field: LineEdit
var name_field: LineEdit
var support_menu: OptionButton
var joint_menu: OptionButton
var joint_rotation: Array[SpinBox] = []
var joint_lock_button: Button
var joint_controls_updating = false
var scene_controls: VBoxContainer
var actor_controls: VBoxContainer
var object_controls: VBoxContainer
var camera_controls: VBoxContainer
var transform_controls: VBoxContainer
var photo_settings_button: Button
var release_attachment_button: Button
var shot_controls: VBoxContainer
var shot_index=-1
var pose_frame: SpinBox
var spin_out_count: SpinBox
var spin_return_count: SpinBox
var spin_preview_base: Dictionary = {}
var spin_preview_context = ""
var pose_note: LineEdit
var key_menu: OptionButton
var capturing=false

var items: Array[Dictionary] = []
var selected_id = ""
var next_id = 1
var camera: Camera3D
var render_camera: Camera3D
var render_viewport: SubViewport
var render_background_rect: TextureRect
var render_preview_panel: PanelContainer
var render_preview_image: TextureRect
var render_preview_label: Label
var render_camera_marker: MeshInstance3D
var render_preview = false
var tracked_subjects: Array=[]
var shot_camera_fields: Array[SpinBox] = []
var shot_camera_fields_updating = false
var camera_yaw = 0.12
var camera_pitch = 0.19
var camera_distance = 6.0
var camera_target = Vector3(0,0.85,0)
var actor_menu: OptionButton
var prop_menu: OptionButton
var item_menu: OptionButton
var status: Label
var bridge_status_label: Label
var bridge_status_snapshot = ""
var positions: Array[SpinBox] = []
var rotation_boxes: Array[SpinBox] = []
var scale_box: SpinBox
var updating = false
var moving = false
var orbiting = false
var dragging_render_camera = false
var dragging_joint = false
var touch_pose_drag: Dictionary={}
var touch_overlay
var touch_points: Dictionary={}
var primary_touch=-1
var pinch_distance=0.0
var pinch_camera_distance=0.0
var pinch_item_id=""
var pinch_item_instance=0
var pinch_item_scale=1.0
var pinch_item_turn=0.0
var pinch_start_angle=0.0
var pinch_center=Vector2.ZERO
var pinch_changed=false
var pinch_indices: Array[int]=[]
var pointer_start=Vector2.ZERO
var pointer_started_at=0
var pointer_moved=false
var pointer_joint=-1
var last_tap_time=0
var last_tap_position=Vector2.ZERO
var drop_candidate: Dictionary={}
var drag_actor_id=""
var actor_move_handle: Variant=null
var drag_offset = Vector3.ZERO
var top_panel: PanelContainer
var bottom_panel: PanelContainer
var controls_expanded = false
var tools_expanded = true
var tools_tabs: OptionButton
var tool_groups: Array[VBoxContainer]=[]
var tool_headings: Array[Label]=[]
var tools_scroll: ScrollContainer
var tools_toggle: Button
var inspector_tabs: OptionButton
var status_scroll: ScrollContainer
var floor_drag: Dictionary={}
var inspector_scroll: ScrollContainer
var inspector_toggle: Button
var size_readout: Label
var slider_grabber: ImageTexture
var touch_slider_styles: Dictionary={}
var camera_pick_body: StaticBody3D
var selection_marker: MeshInstance3D
var support_marker_preview: Node3D
var actor_reference_thumbnails: Dictionary={}
var loaded_assets: Dictionary = {}
# Tests can request a clean first-run scene without changing Android recovery.
var skip_project_restore = false
var stage: Node3D
var mat_cache: Dictionary = {}

func _android_file_saved():
    if not android_save_pending:return
    android_save_pending=false
    _message("File saved using Android Files.")

func _ready():
    _install_touch_slider_theme()
    DirAccess.make_dir_recursive_absolute(ProjectSettings.globalize_path(ASSET_DIR))
    stage = Node3D.new()
    stage.name = "EditableItems"
    add_child(stage)
    project_id=_new_project_id()
    _create_stage()
    var touch_layer=CanvasLayer.new()
    touch_layer.layer=0
    add_child(touch_layer)
    touch_overlay=TouchOverlay.new()
    touch_overlay.name="TouchJointTargets"
    touch_layer.add_child(touch_overlay)
    _create_ui()
    # Restore the real saved project and its shot calendar on launch. The
    # sample scene is only a first-run fallback, never a replacement for a
    # render interrupted by Android process death.
    var restored=false
    # A test-provided rig fixture must not be replaced by a persisted project,
    # whether Godot uses a headless or graphical display. Ordinary launches
    # (including headless integration of the real assets) still restore work.
    if not skip_project_restore and loaded_assets.is_empty():
        var saved=_read_saved_project(SAVE_FILE)
        var from_backup=false
        if saved.is_empty():
            saved=_read_saved_project(SAVE_FILE+".bak")
            from_backup=true
        if not saved.is_empty():
            restored=_apply_loaded_project(saved,from_backup)
    if not restored:
        add_actor("slim_man",Vector3(-0.65,0,0))
        add_actor("slim_woman",Vector3(0.65,0,0))
        add_prop("Chair",Vector3(1.65,0,-0.4))
        if not items.is_empty():
            _select(items[0].id)
    _update_camera()
    _wifi_direct_initialize()
    bridge_retry=Timer.new()
    bridge_retry.wait_time=5.0
    bridge_retry.autostart=true
    add_child(bridge_retry)
    # The Bluetooth listener automatically accepts the selected bonded
    # phone again; no Wi-Fi group or IP retry is needed.
    bridge_retry.stop()
    _exchange_start_polling()
    set_process(true)

func _process(_delta):
    _poll_object_volume()
    _poll_character_volume()
    _advance_imported_actor_photos()
    if is_instance_valid(studio_room):studio_room.update_view()
    _update_touch_targets()
    _check_long_press()
    if not capturing:_update_tracking()
    director_bridge.poll()
    # Authentication and H3 settings arrive asynchronously after the Wi-Fi
    # Direct socket opens. A recovered running calendar must resume at that
    # transition, not only when a project happens to be loaded.
    var phone_ready = _render_block_reason().is_empty()
    if phone_ready and not render_phone_ready and exchange_manifest.get("schedule")=="running":
        call_deferred("_resume_loaded_schedule",project_id)
    render_phone_ready = phone_ready
    _refresh_bridge_status()
    if render_preview and not capturing:_refresh_render_viewport_size()

func _refresh_bridge_status() -> void:
    if bridge_status_label==null:return
    var lines=[]
    if director_bridge.compatibility_error!="":lines.append(director_bridge.compatibility_error)
    var h3=director_bridge.phone_settings()
    if not h3.is_empty():
        var prefix="Phone H3" if director_bridge.is_control_live("H3_SETTINGS") else "Last phone H3"
        lines.append("%s: %sx%s, %s frames @ %s fps" % [prefix,str(h3.width),str(h3.height),str(h3.frames),str(h3.fps)])
    elif director_bridge.phone_settings_unavailable():
        var prefix="Phone H3" if director_bridge.is_control_live("H3_SETTINGS") else "Last phone H3"
        lines.append(prefix+": select one H3 node and activate the verified phone runtime")
    var render=director_bridge.matching_render_status(project_id,exchange_manifest)
    if not render.is_empty():
        var prefix="Phone report" if director_bridge.is_control_live("RENDER_STATUS",project_id) else "Last phone report"
        var stage_names={"receiving":"Receiving media","media_ready":"Media verified",
            "loading_model":"Loading H3 model","generating":"Rendering","rendering":"Rendering",
            "cooling":"Cooling battery","battery_hold":"Battery hold","completed":"Shot delivered"}
        var stage=str(stage_names.get(render.status,str(render.status).replace("_"," ").capitalize()))
        var shot_position=0
        var records=exchange_manifest.get("shots",[])
        for i in range(records.size()):
            if records[i].get("shot_id")==render.shot_id:
                shot_position=i+1
                break
        lines.append("%s: %s | Shot %d of %d r%d | %d%%" % [prefix,stage,shot_position,records.size(),int(render.revision),int(render.progress_percent)])
    elif not director_bridge.render_status_for(project_id).is_empty():
        lines.append("Phone status: report does not match this project's current shot revision")
    if lines.is_empty():lines.append("Phone status: awaiting Bluetooth updates")
    var snapshot="\n".join(lines)
    if snapshot!=bridge_status_snapshot:
        bridge_status_snapshot=snapshot
        bridge_status_label.text=snapshot

func _exit_tree():
    if object_volume_thread!=null and object_volume_thread.is_started():object_volume_thread.wait_to_finish()
    if character_volume_thread!=null and character_volume_thread.is_started():character_volume_thread.wait_to_finish()
    director_bridge.stop()
    if wifi_direct!=null and OS.get_name()=="Android":wifi_direct.stop_bluetooth_bridge()

func _wifi_direct_initialize() -> void:
    if not OS.has_feature("android"):
        _message("Bluetooth requires an Android build with the native plugin")
        return
    if not Engine.has_singleton("NightmareWifiDirect"):
        _message("Native Bluetooth plugin missing; bridge disabled")
        return
    wifi_direct=Engine.get_singleton("NightmareWifiDirect")
    wifi_direct.android_file_selected.connect(_android_file_selected)
    if wifi_direct.has_signal("android_character_photos_selected"):
        wifi_direct.android_character_photos_selected.connect(_android_character_photos_selected)
    wifi_direct.android_file_cancelled.connect(_android_file_cancelled)
    wifi_direct.android_file_saved.connect(_android_file_saved)
    wifi_direct.android_file_error.connect(_android_file_error)
    if wifi_direct.has_signal("photo_analysis_progress") and wifi_direct.has_signal("photo_analysis_complete"):
        wifi_direct.photo_analysis_progress.connect(_photo_analysis_progress)
        wifi_direct.photo_analysis_complete.connect(_photo_analysis_complete)
    wifi_direct.bluetooth_ready.connect(_bluetooth_ready)
    wifi_direct.bluetooth_status.connect(_bluetooth_status)
    wifi_direct.bluetooth_error.connect(_bluetooth_error)
    # An opened tablet is ready to receive from the phone, without a
    # second Connect or chooser action. Android requests permission once.
    _start_bluetooth_listener(false)

func _wifi_direct_permissions_ready() -> void:
    _message("Wi-Fi Direct permission granted; create group to connect")
    if wifi_direct_wanted: wifi_direct.create_group()

func _wifi_direct_request_permissions() -> void:
    if wifi_direct==null:
        _message("Wi-Fi Direct native plugin unavailable")
        return
    wifi_direct.request_permissions()

func _wifi_direct_error(message: String) -> void:
    _message("Wi-Fi Direct: " + message)

func _wifi_direct_group_ready(owner_address: String, is_owner: bool) -> void:
    if not bridge_wanted or not wifi_direct_wanted:return
    wifi_direct_ready=is_owner and not owner_address.is_empty()
    if wifi_direct_address!=owner_address:director_bridge.stop()
    wifi_direct_address=owner_address if wifi_direct_ready else ""
    if not is_owner:
        _message("Wi-Fi Direct connected, but Director must be group owner to receive shots")
        return
    _message("Wi-Fi Direct ready: " + owner_address)
    if bridge_wanted: _wifi_direct_retry_bridge()

func _wifi_direct_group_lost() -> void:
    wifi_direct_ready=false
    wifi_direct_address=""
    director_bridge.stop()
    if bridge_wanted:_message("Wi-Fi Direct disconnected; saved shots are preserved. Waiting for recovery")

func _wifi_direct_create_group() -> void:
    if wifi_direct==null:
        _message("Install Android build with NightmareWifiDirect plugin")
        return
    wifi_direct_wanted=true
    wifi_direct.create_group()

func _wifi_direct_retry_bridge() -> void:
    if not bridge_wanted or not wifi_direct_ready:return
    if director_bridge.server.is_listening():
        if bridge_pairing_requested:_wifi_direct_copy_pairing()
        return
    # The phone accepts URL-safe ASCII tokens; standard Base64 may contain
    # '+' or '/'. Hex preserves all 192 random bits without incompatible chars.
    if bridge_token.is_empty():bridge_token=Crypto.new().generate_random_bytes(24).hex_encode()
    var error=director_bridge.start(bridge_token,EXCHANGE_INCOMING,EXCHANGE_OUTGOING,wifi_direct_address,EXCHANGE_PROCESSED)
    if error!=OK:
        _message("Wi-Fi Direct bridge retry failed: " + str(error))
    else:
        _message("Wi-Fi Direct shot bridge listening on " + wifi_direct_address + ":47651")
        if bridge_pairing_requested:_wifi_direct_copy_pairing()

func _wifi_direct_copy_pairing() -> void:
    if not wifi_direct_ready or not director_bridge.server.is_listening():
        _message("Start the Wi-Fi Direct group and shot bridge before copying pairing details")
        return
    var pairing=JSON.stringify({"bridge_version":DirectorTCPBridge.PROTOCOL_VERSION,"host":wifi_direct_address,"port":47651,"token":bridge_token,"transport":"wifi_direct"})
    bridge_pairing_requested=false
    DisplayServer.clipboard_set(pairing)
    _message("Wi-Fi Direct pairing details copied. Share only with your trusted Nightmare Mobile device")

func _exchange_toggle_bridge() -> void:
    if bridge_wanted:_disconnect_bridge()
    else:_connect_bridge()

func material(color: Color, rough = 0.6) -> StandardMaterial3D:
    var key = str(color) + str(rough)
    if mat_cache.has(key): return mat_cache[key]
    var m = StandardMaterial3D.new()
    m.albedo_color = color
    m.roughness = rough
    mat_cache[key] = m
    return m

func box(parent: Node3D, size: Vector3, at: Vector3, color: Color) -> MeshInstance3D:
    var inst = MeshInstance3D.new()
    var m = BoxMesh.new()
    m.size = size
    inst.mesh = m
    inst.material_override = material(color)
    parent.add_child(inst)
    inst.position = at
    return inst

func cylinder(parent: Node3D, height: float, radius_top: float, radius_bottom: float, at: Vector3, color: Color) -> MeshInstance3D:
    var inst = MeshInstance3D.new()
    var m = CylinderMesh.new()
    m.height = height
    m.top_radius = radius_top
    m.bottom_radius = radius_bottom
    m.radial_segments = 32
    inst.mesh = m
    inst.material_override = material(color,0.38)
    parent.add_child(inst)
    inst.position = at
    return inst

func _create_stage():
    var env = WorldEnvironment.new()
    var e = Environment.new()
    e.background_mode = Environment.BG_COLOR
    e.background_color = Color("#36383d")
    e.ambient_light_source = Environment.AMBIENT_SOURCE_COLOR
    e.ambient_light_color = Color("#e4e2df")
    e.ambient_light_energy = .34
    stage_env=e
    var bg_layer=CanvasLayer.new()
    bg_layer.layer=-1
    add_child(bg_layer)
    background_backing=_background_backing(bg_layer)
    background_rect=TextureRect.new()
    bg_layer.add_child(background_rect)
    background_rect.set_anchors_and_offsets_preset(Control.PRESET_FULL_RECT)
    background_rect.expand_mode=TextureRect.EXPAND_IGNORE_SIZE
    background_rect.stretch_mode=TextureRect.STRETCH_SCALE
    background_rect.mouse_filter=Control.MOUSE_FILTER_IGNORE
    background_rect.hide()
    env.environment = e
    add_child(env)
    # Warm, diffuse key with a soft fill; no highly overexposed white floor.
    for entry in [[Vector3(-3,5,4),1.12,Color("#fff1dd"),true],[Vector3(3,4,-4),.22,Color("#e2e9f2"),false]]:
        var light = DirectionalLight3D.new()
        light.light_energy = entry[1]
        light.light_color = entry[2]
        light.shadow_enabled = entry[3]
        add_child(light)
        light.position = entry[0]
        light.look_at(Vector3.ZERO)
    camera = Camera3D.new()
    camera.fov = 39
    camera.current = true
    add_child(camera)
    # The authoritative shot camera lives in its own viewport, sharing the
    # actual scene world. The editor camera always remains the main camera.
    render_viewport=SubViewport.new()
    render_viewport.name="ShotImageViewport"
    render_viewport.size=Vector2i(640,384)
    render_viewport.world_3d=get_world_3d()
    render_viewport.gui_disable_input=true
    render_viewport.render_target_update_mode=SubViewport.UPDATE_DISABLED
    add_child(render_viewport)
    var shot_background=CanvasLayer.new()
    shot_background.layer=-1
    render_viewport.add_child(shot_background)
    render_background_backing=_background_backing(shot_background)
    render_background_rect=TextureRect.new()
    shot_background.add_child(render_background_rect)
    render_background_rect.set_anchors_and_offsets_preset(Control.PRESET_FULL_RECT)
    render_background_rect.expand_mode=TextureRect.EXPAND_IGNORE_SIZE
    render_background_rect.stretch_mode=TextureRect.STRETCH_SCALE
    render_background_rect.mouse_filter=Control.MOUSE_FILTER_IGNORE
    render_background_rect.hide()
    render_camera = Camera3D.new()
    render_camera.name = "ShotRenderCamera"
    render_camera.fov = 39
    render_camera.cull_mask &= ~EDITOR_GIZMO_LAYER
    render_viewport.add_child(render_camera)
    render_camera.current=true
    render_camera.position = Vector3(0, 2.0, 5.0)
    render_camera.look_at(Vector3(0, 1.0, 0))
    studio_room=Studio.new()
    studio_room.name="DanceStudio"
    add_child(studio_room)
    studio_room.build(camera,render_camera,get_world_3d())
    get_viewport().size_changed.connect(_layout_backgrounds)
    render_viewport.size_changed.connect(_layout_backgrounds)
    render_camera_marker = MeshInstance3D.new()
    render_camera_marker.name = "RenderCameraMarker"
    var marker_mesh = BoxMesh.new()
    marker_mesh.size = Vector3(0.25, 0.18, 0.35)
    render_camera_marker.mesh = marker_mesh
    render_camera_marker.material_override = material(Color("#86c5ed"))
    render_camera_marker.layers=EDITOR_GIZMO_LAYER
    add_child(render_camera_marker)
    # Camera local -Z is forward. A contrasting lens and ray make that
    # direction visible rather than just showing a rectangular marker.
    var lens=box(render_camera_marker,Vector3(.13,.13,.12),Vector3(0,0,-.21),Color("#c0e6f9"))
    lens.layers=EDITOR_GIZMO_LAYER
    var aim=box(render_camera_marker,Vector3(.025,.025,.7),Vector3(0,0,-.62),Color("#86c5ed"))
    aim.layers=EDITOR_GIZMO_LAYER
    render_camera_marker.global_transform = render_camera.global_transform
    camera_pick_body = StaticBody3D.new()
    camera_pick_body.set_meta("director_camera_marker",true)
    render_camera_marker.add_child(camera_pick_body)
    var camera_pick_shape = CollisionShape3D.new()
    var camera_pick_box = BoxShape3D.new()
    camera_pick_box.size = Vector3(0.55,0.55,0.55)
    camera_pick_shape.shape = camera_pick_box
    camera_pick_body.add_child(camera_pick_shape)
    render_camera_marker.hide()
    camera_pick_body.collision_layer=0
    camera_pick_body.collision_mask=0
    selection_marker = MeshInstance3D.new()
    var tor = TorusMesh.new()
    tor.inner_radius = 0.37
    tor.outer_radius = 0.39
    selection_marker.mesh = tor
    var sm = material(Color("#f4d631"))
    sm.shading_mode = BaseMaterial3D.SHADING_MODE_UNSHADED
    selection_marker.material_override = sm
    selection_marker.layers=EDITOR_GIZMO_LAYER
    add_child(selection_marker)

func _create_ui():
    var layer = CanvasLayer.new()
    ui_layer=layer
    add_child(layer)
    var ui = Control.new()
    layer.add_child(ui)
    ui.set_anchors_and_offsets_preset(Control.PRESET_FULL_RECT)
    ui.mouse_filter = Control.MOUSE_FILTER_IGNORE
    # Editor-only translucent source guide, deliberately outside the shot
    # capture viewport. Touch passes through for mannequin positioning.
    imported_pose_overlay=TextureRect.new()
    imported_pose_overlay.name="ImportedPoseGuide"
    ui.add_child(imported_pose_overlay)
    imported_pose_overlay.set_anchors_and_offsets_preset(Control.PRESET_FULL_RECT)
    imported_pose_overlay.expand_mode=TextureRect.EXPAND_IGNORE_SIZE
    imported_pose_overlay.stretch_mode=TextureRect.STRETCH_KEEP_ASPECT_CENTERED
    imported_pose_overlay.mouse_filter=Control.MOUSE_FILTER_IGNORE
    imported_pose_overlay.modulate.a=.32
    imported_pose_overlay.hide()
    top_panel = PanelContainer.new()
    ui.add_child(top_panel)
    top_panel.set_anchors_and_offsets_preset(Control.PRESET_TOP_LEFT)
    var top_layout=VBoxContainer.new()
    top_panel.add_child(top_layout)
    var tool_header=HBoxContainer.new()
    top_layout.add_child(tool_header)
    tools_toggle=_button(tool_header,"Hide",_toggle_tools)
    tools_tabs=_category_selector(tool_header,"ToolCategory",["All tools","Project","Scene","Bluetooth","Shots","Imports"])
    tools_tabs.item_selected.connect(_show_tool_group)
    tools_scroll=ScrollContainer.new()
    tools_scroll.horizontal_scroll_mode=ScrollContainer.SCROLL_MODE_DISABLED
    tools_scroll.vertical_scroll_mode=ScrollContainer.SCROLL_MODE_AUTO
    tools_scroll.size_flags_vertical=Control.SIZE_EXPAND_FILL
    top_layout.add_child(tools_scroll)
    var top = VBoxContainer.new()
    top.size_flags_horizontal=Control.SIZE_EXPAND_FILL
    tools_scroll.add_child(top)
    var project_row=VBoxContainer.new()
    project_row.name="ProjectTools"
    var scene_row=VBoxContainer.new()
    scene_row.name="SceneTools"
    var connection_row=VBoxContainer.new()
    connection_row.name="ConnectionTools"
    var quick_row=VBoxContainer.new()
    quick_row.name="ShotTools"
    var extra_tools=VBoxContainer.new()
    extra_tools.name="AdditionalEditorTools"
    tool_groups.assign([project_row,scene_row,connection_row,quick_row,extra_tools])
    for i in range(tool_groups.size()):
        var group=tool_groups[i]
        top.add_child(group)
        var heading=Label.new()
        heading.text=tools_tabs.get_item_text(i+1)
        heading.add_theme_color_override("font_color",Color("#f5db82"))
        group.add_child(heading)
        tool_headings.append(heading)
    _button(project_row,"New",_new_project_from_toolbar)
    _button(project_row,"Open",func(): _pick_file("project"))
    _button(project_row,"Save",_save_project_as)
    _button(project_row,"Recover",load_scene)
    _button(project_row,"Backup ZIP",_save_editable_backup)
    _button(scene_row,"Add scene",_add_scene_from_toolbar)
    _button(scene_row,"Props",_choose_prop_from_toolbar)
    _button(scene_row,"Camera",_toggle_render_camera_preview)
    _button(scene_row,"Lock joint",_choose_joint_lock_from_toolbar)
    _button(scene_row,"Reset view",_reset_view_from_toolbar)
    _button(connection_row,"Connect",_connect_bridge)
    _button(connection_row,"Disconnect",_disconnect_bridge)
    _button(connection_row,"Transmit",_render_project)
    _button(connection_row,"Receive",_receive_from_phone)
    _button(extra_tools,"Quick start",_quick_start_prototype)
    _button(extra_tools,"Character image",func(): _pick_file("character"))
    _button(extra_tools,"Import text",_paste_shot_text)
    _button(extra_tools,"H3 prompts",_open_prompt_workspace)
    _button(extra_tools,"Soundtrack",func(): _pick_file("soundtrack"))
    _button(extra_tools,"Background",_background_menu)
    _button(extra_tools,"Workflow photos",_workflow_photos_menu)
    quick_shot_menu=OptionButton.new()
    quick_shot_menu.custom_minimum_size=Vector2(0,44)
    quick_shot_menu.fit_to_longest_item=false
    quick_shot_menu.clip_text=true
    quick_shot_menu.tooltip_text="Choose the active shot"
    quick_row.add_child(quick_shot_menu)
    quick_shot_menu.item_selected.connect(_quick_select_shot)
    _button(quick_row,"New shot",func():_new_shot(false))
    _button(quick_row,"Set start",func():_capture_boundary("start"))
    _button(quick_row,"Set end",func():_capture_boundary("end"))
    _button(quick_row,"Dialogue",_map_dialogue_speakers)
    _button(quick_row,"Pause",_pause_schedule)
    quick_render_status=Label.new()
    quick_render_status.text="No shots"
    quick_row.add_child(quick_render_status)
    var addrow = VBoxContainer.new()
    addrow.add_theme_constant_override("separation",4)
    scene_row.add_child(addrow)
    actor_menu = OptionButton.new()
    actor_menu.custom_minimum_size = Vector2(0,48)
    actor_menu.fit_to_longest_item=false
    actor_menu.clip_text=true
    for label in PRESETS: actor_menu.add_item(label)
    addrow.add_child(actor_menu)
    _button(addrow,"Add actor",_add_actor_from_toolbar)
    prop_menu = OptionButton.new()
    prop_menu.custom_minimum_size = Vector2(0,48)
    prop_menu.fit_to_longest_item=false
    prop_menu.clip_text=true
    for label in PROP_NAMES: prop_menu.add_item(label)
    addrow.add_child(prop_menu)
    _button(addrow,"Add object",_add_selected_object)
    _button(extra_tools,"Import GLB",func(): _pick_file("object"))
    _button(extra_tools,"Import Object",func(): _pick_file("object_image"))
    bottom_panel = PanelContainer.new()
    ui.add_child(bottom_panel)
    bottom_panel.set_anchors_and_offsets_preset(Control.PRESET_TOP_RIGHT)
    var bottom = VBoxContainer.new()
    bottom_panel.add_child(bottom)
    var inspector_header=HBoxContainer.new()
    bottom.add_child(inspector_header)
    inspector_toggle=_button(inspector_header,"Hide",_toggle_controls)
    inspector_tabs=_category_selector(inspector_header,"InspectorCategory",["Scene / pose","Shots / audio"])
    inspector_tabs.item_selected.connect(func(i): _show_panel(i==1))
    scene_controls=VBoxContainer.new()
    var controls_scroll = ScrollContainer.new()
    controls_scroll.horizontal_scroll_mode=ScrollContainer.SCROLL_MODE_DISABLED
    controls_scroll.vertical_scroll_mode=ScrollContainer.SCROLL_MODE_AUTO
    inspector_scroll=controls_scroll
    controls_scroll.custom_minimum_size = Vector2(0, 150)
    controls_scroll.size_flags_vertical = Control.SIZE_EXPAND_FILL
    bottom.add_child(controls_scroll)
    var panel_stack = VBoxContainer.new()
    panel_stack.size_flags_horizontal = Control.SIZE_EXPAND_FILL
    controls_scroll.add_child(panel_stack)
    panel_stack.add_child(scene_controls)
    shot_controls=VBoxContainer.new()
    panel_stack.add_child(shot_controls)
    shot_controls.hide()
    var itemrow = VBoxContainer.new()
    scene_controls.add_child(itemrow)
    item_menu = OptionButton.new()
    item_menu.custom_minimum_size = Vector2(0,48)
    item_menu.fit_to_longest_item=false
    item_menu.clip_text=true
    itemrow.add_child(item_menu)
    item_menu.item_selected.connect(func(i): if i>=0 and i<items.size(): _select(items[i].id))
    _button(itemrow,"Reset view",_reset_view_from_toolbar)
    _button(itemrow,"Select shot camera",_toggle_render_camera_preview)
    camera_controls=VBoxContainer.new()
    scene_controls.add_child(camera_controls)
    _button(camera_controls,"Move shot camera",_place_render_camera_at_editor)
    _button(camera_controls,"Camera up",func(): _nudge_render_camera(Vector3(0,0.1,0)))
    _button(camera_controls,"Camera down",func(): _nudge_render_camera(Vector3(0,-0.1,0)))
    _button(camera_controls,"Camera left",func(): _nudge_render_camera(Vector3(-0.1,0,0)))
    _button(camera_controls,"Camera right",func(): _nudge_render_camera(Vector3(0.1,0,0)))
    _button(camera_controls,"Track group",func(): _track_subjects(true))
    _button(camera_controls,"Stop tracking",_stop_tracking)
    var camera_row=VBoxContainer.new()
    camera_controls.add_child(camera_row)
    for camera_field in ["Shot pitch","Shot yaw","Shot roll","Shot FOV"]:
        var field=_spin(camera_row,camera_field,10.0 if camera_field=="Shot FOV" else -180.0,120.0 if camera_field=="Shot FOV" else 180.0,1.0)
        var index=shot_camera_fields.size()
        shot_camera_fields.append(field)
        field.value_changed.connect(func(_v): _apply_shot_camera_fields(index))
    _refresh_shot_camera_fields()
    transform_controls=VBoxContainer.new()
    scene_controls.add_child(transform_controls)
    scale_box = _spin(transform_controls,"Size (scale)",MIN_ACTOR_SCALE,MAX_ITEM_SCALE,.005,true)
    scale_box.value_changed.connect(func(_v): _apply_fields("scale"))
    size_readout=Label.new()
    size_readout.autowrap_mode=TextServer.AUTOWRAP_WORD_SMART
    transform_controls.add_child(size_readout)
    var precise=VBoxContainer.new()
    _button(transform_controls,"Precise placement",func(): precise.visible=not precise.visible)
    transform_controls.add_child(precise)
    precise.hide()
    var transform_row = VBoxContainer.new()
    precise.add_child(transform_row)
    for labelled in ["X","Height","Depth"]:
        var sp = _spin(transform_row,labelled,-12,12,0.05)
        var axis=positions.size()
        positions.append(sp)
        sp.value_changed.connect(func(_v): _apply_fields("position",axis))
    for labelled in ["Pitch","Turn","Roll"]:
        var rot = _spin(transform_row,labelled,-360,360,5)
        var axis=rotation_boxes.size()
        rotation_boxes.append(rot)
        rot.value_changed.connect(func(_v): _apply_fields("rotation",axis))
    _button(transform_controls,"Duplicate",duplicate_selected)
    _button(transform_controls,"Remove",remove_selected)
    object_controls=VBoxContainer.new()
    scene_controls.add_child(object_controls)
    _button(object_controls,"Place on floor",_place_selected_on_floor)
    photo_settings_button=_button(object_controls,"Photo object settings",_edit_photo_prop)
    _button(object_controls,"Edit support marker",_edit_support_marker)
    _button(object_controls,"Object settings & attach",_edit_object_contact)
    release_attachment_button=_button(object_controls,"Release hand grip",_release_grip)
    actor_controls=VBoxContainer.new()
    scene_controls.add_child(actor_controls)
    name_field=LineEdit.new()
    name_field.placeholder_text="Character name"
    name_field.custom_minimum_size=Vector2(0,44)
    actor_controls.add_child(name_field)
    name_field.text_submitted.connect(func(_v): _set_name())
    _button(actor_controls,"Set name",_set_name)
    _button(actor_controls,"Character photo",func(): _pick_file("character"))
    _button(actor_controls,"Fit face",_fit_photo)
    _button(actor_controls,"Appearance & body fit",_edit_actor_personalization)
    _button(actor_controls,"Character wardrobe",_edit_wardrobe)
    _button(actor_controls,"Track actor",func(): _track_subjects(false))
    support_menu=OptionButton.new()
    support_menu.custom_minimum_size=Vector2(0,44)
    support_menu.fit_to_longest_item=false
    support_menu.clip_text=true
    actor_controls.add_child(support_menu)
    _button(actor_controls,"Pose on object",_pose_on_object)
    _button(actor_controls,"Release support",_release_support)
    _button(actor_controls,"Attach hand grip",_edit_grip)
    _button(actor_controls,"Reset pose",_reset_pose)
    _button(actor_controls,"Pose from shot text",_pose_from_shot_text)
    _button(actor_controls,"Paste pose instruction",_paste_pose_instruction)
    _button(actor_controls,"Facial expression",_edit_actor_face)
    # Joint selection is independent of the optional numeric adjustments.
    var joint_controls=VBoxContainer.new()
    actor_controls.add_child(joint_controls)
    joint_menu=OptionButton.new()
    joint_menu.custom_minimum_size=Vector2(0,44)
    joint_menu.fit_to_longest_item=false
    joint_menu.clip_text=true
    joint_controls.add_child(joint_menu)
    joint_menu.item_selected.connect(func(_index): _refresh_joint_controls())
    joint_lock_button=_button(joint_controls,"Lock joint",_toggle_joint_lock)
    var precise_joint=VBoxContainer.new()
    _button(joint_controls,"Joint angles",func(): precise_joint.visible=not precise_joint.visible)
    joint_controls.add_child(precise_joint)
    precise_joint.hide()
    for axis in ["Joint X","Joint Y","Joint Z"]:
        var joint_spin=_spin(precise_joint,axis,-180,180,1)
        var axis_index=joint_rotation.size()
        joint_rotation.append(joint_spin)
        joint_spin.value_changed.connect(func(_value): _apply_joint_rotation(axis_index))
    _refresh_context_controls()
    _build_shot_ui()
    status = Label.new()
    status.text = "Select an actor or object to edit its position."
    status.autowrap_mode = TextServer.AUTOWRAP_WORD_SMART
    status.add_theme_font_size_override("font_size",15)
    # Long save/bridge messages must never expand the rail and hide actions.
    status_scroll=ScrollContainer.new()
    status_scroll.horizontal_scroll_mode=ScrollContainer.SCROLL_MODE_DISABLED
    status_scroll.custom_minimum_size.y=52
    status_scroll.size_flags_vertical=Control.SIZE_SHRINK_END
    bottom.add_child(status_scroll)
    var status_layout=VBoxContainer.new()
    status_layout.size_flags_horizontal=Control.SIZE_EXPAND_FILL
    status_scroll.add_child(status_layout)
    status_layout.add_child(status)
    bridge_status_label=Label.new()
    bridge_status_label.autowrap_mode=TextServer.AUTOWRAP_WORD_SMART
    bridge_status_label.add_theme_font_size_override("font_size",13)
    status_layout.add_child(bridge_status_label)
    for scroller in [tools_scroll,inspector_scroll,status_scroll]:
        _configure_touch_scroll(scroller)
    controls_expanded=true
    controls_scroll.visible = true
    _create_render_preview(ui)
    get_viewport().size_changed.connect(_fit_ui)
    call_deferred("_fit_ui")

func _create_render_preview(ui: Control) -> void:
    render_preview_panel=PanelContainer.new()
    render_preview_panel.name="ShotCameraPreview"
    ui.add_child(render_preview_panel)
    render_preview_panel.set_anchors_and_offsets_preset(Control.PRESET_TOP_LEFT)
    var layout=VBoxContainer.new()
    render_preview_panel.add_child(layout)
    var header=HFlowContainer.new()
    layout.add_child(header)
    render_preview_label=Label.new()
    render_preview_label.name="ShotPreviewAspect"
    render_preview_label.autowrap_mode=TextServer.AUTOWRAP_WORD_SMART
    render_preview_label.size_flags_horizontal=Control.SIZE_EXPAND_FILL
    render_preview_label.add_theme_font_size_override("font_size",12)
    header.add_child(render_preview_label)
    var close=Button.new()
    close.name="CloseShotPreview"
    close.text="Close"
    close.custom_minimum_size=Vector2(56,36)
    close.pressed.connect(func(): _set_render_camera_selected(false))
    header.add_child(close)
    render_preview_image=TextureRect.new()
    render_preview_image.name="ShotPreviewImage"
    render_preview_image.texture=render_viewport.get_texture()
    render_preview_image.expand_mode=TextureRect.EXPAND_IGNORE_SIZE
    render_preview_image.stretch_mode=TextureRect.STRETCH_KEEP_ASPECT_CENTERED
    render_preview_image.size_flags_horizontal=Control.SIZE_EXPAND_FILL
    render_preview_image.size_flags_vertical=Control.SIZE_EXPAND_FILL
    render_preview_image.mouse_filter=Control.MOUSE_FILTER_IGNORE
    layout.add_child(render_preview_image)
    render_preview_panel.hide()

# Render buffers are bounded for a tablet guide, preserving the phone's
# aspect ratio when known. This is not a phone sampling-size restriction.
func _render_viewport_spec() -> Dictionary:
    var phone=director_bridge.phone_settings()
    var viewport_size=get_viewport().get_visible_rect().size
    var source=Vector2(maxf(2,viewport_size.x),maxf(2,viewport_size.y))
    var title="Shot preview · editor aspect"
    # Preserve a visible warning for a malformed phone settings report.
    # phone_settings() intentionally filters invalid dimensions to {}.
    var reported=director_bridge.control_state.get("H3_SETTINGS",{})
    if reported is Dictionary and not reported.is_empty() and phone.is_empty() and not director_bridge.phone_settings_unavailable():
        title="Shot preview · editor aspect (invalid phone aspect)"
    if not phone.is_empty():
        var ratio=float(phone.width)/float(phone.height)
        # A corrupted or impractically extreme report cannot cause unsafe
        # texture allocation; use the editor aspect with an explicit label.
        if ratio>=0.0625 and ratio<=16.0:
            source=Vector2(float(phone.width),float(phone.height))
            title="Shot preview · "+("phone " if director_bridge.is_control_live("H3_SETTINGS") else "last phone ")+str(phone.width)+"×"+str(phone.height)
        else:title="Shot preview · editor aspect (invalid phone aspect)"
    var scale=minf(1.0,float(SHOT_GUIDE_MAX_EDGE)/maxf(source.x,source.y))
    return {"size":Vector2i(maxi(2,roundi(source.x*scale)),maxi(2,roundi(source.y*scale))),"title":title}

func _refresh_render_viewport_size() -> void:
    if not is_instance_valid(render_viewport):return
    var spec=_render_viewport_spec()
    if render_viewport.size!=spec.size:
        render_viewport.size=spec.size
        _layout_backgrounds()
    if is_instance_valid(render_preview_label) and render_preview_label.text!=spec.title:render_preview_label.text=spec.title

func _edge_layout(safe: Rect2,expanded: bool) -> Dictionary:
    var margin=8.0
    var width=maxf(1.0,safe.size.x-2.0*margin)
    var height=maxf(1.0,safe.size.y-2.0*margin)
    var leading: Rect2
    var trailing: Rect2
    var stage_rect: Rect2
    if safe.size.y>safe.size.x:
        # In portrait, use top and bottom strips. Two side rails otherwise
        # consume most of the narrow dimension and obstruct joint dragging.
        var top_height=minf(150.0,height*.17) if tools_expanded else 52.0
        var bottom_height=minf(230.0,height*.27) if expanded else 52.0
        leading=Rect2(safe.position+Vector2(margin,margin),Vector2(width,top_height))
        trailing=Rect2(Vector2(leading.position.x,safe.end.y-margin-bottom_height),Vector2(width,bottom_height))
        stage_rect=Rect2(Vector2(leading.position.x,leading.end.y+margin),Vector2(width,maxf(1.0,trailing.position.y-leading.end.y-2.0*margin)))
    else:
        var rail_width=minf(230.0,maxf(1.0,(safe.size.x-4.0*margin)*.23))
        var tools_width=rail_width if tools_expanded else minf(104,rail_width)
        var inspector_width=rail_width if expanded else minf(104,rail_width)
        leading=Rect2(safe.position+Vector2(margin,margin),Vector2(tools_width,height if tools_expanded else 52.0))
        trailing=Rect2(Vector2(safe.end.x-margin-inspector_width,leading.position.y),Vector2(inspector_width,height if expanded else 52.0))
        stage_rect=Rect2(Vector2(leading.end.x+margin,leading.position.y),Vector2(maxf(1.0,trailing.position.x-leading.end.x-2.0*margin),height))
    var preview_size=Vector2(minf(340.0,stage_rect.size.x),minf(240.0,stage_rect.size.y*.4))
    var preview=Rect2(Vector2(stage_rect.get_center().x-preview_size.x*.5,stage_rect.end.y-preview_size.y),preview_size)
    return {"leading":leading,"trailing":trailing,"stage":stage_rect,"preview":preview}

func _editor_safe_rect() -> Rect2:
    # Keep actual controls within the Android safe area and retain a majority
    # of the screen for the 3D stage in either orientation.
    var size=get_viewport().get_visible_rect().size
    var safe=Rect2(Vector2.ZERO,size)
    if OS.has_feature("android"):
        var pixel_safe=DisplayServer.get_display_safe_area()
        var screen=DisplayServer.screen_get_size()
        if screen.x>0 and screen.y>0 and pixel_safe.size.x>0 and pixel_safe.size.y>0:
            safe=Rect2(Vector2(pixel_safe.position.x*size.x/screen.x,pixel_safe.position.y*size.y/screen.y),Vector2(pixel_safe.size.x*size.x/screen.x,pixel_safe.size.y*size.y/screen.y))
    return safe

func _fit_ui():
    var safe=_editor_safe_rect()
    var layout=_edge_layout(safe,controls_expanded)
    top_panel.set_anchors_and_offsets_preset(Control.PRESET_TOP_LEFT)
    bottom_panel.set_anchors_and_offsets_preset(Control.PRESET_TOP_LEFT)
    top_panel.custom_minimum_size=Vector2.ZERO
    bottom_panel.custom_minimum_size=Vector2.ZERO
    tools_scroll.custom_minimum_size=Vector2.ZERO
    inspector_scroll.custom_minimum_size=Vector2.ZERO
    tools_tabs.visible=tools_expanded
    tools_scroll.visible=tools_expanded
    inspector_tabs.visible=controls_expanded
    inspector_scroll.visible=controls_expanded
    status_scroll.visible=controls_expanded
    top_panel.position=layout.leading.position
    top_panel.size=layout.leading.size
    bottom_panel.position=layout.trailing.position
    bottom_panel.size=layout.trailing.size
    if is_instance_valid(render_preview_panel):
        render_preview_panel.position=layout.preview.position
        render_preview_panel.size=layout.preview.size
        if not capturing:_refresh_render_viewport_size()

func _choose_joint_lock_from_toolbar() -> void:
    # The edge action selects the joint and toggles its lock without making
    # the user locate the secondary pose inspector first.
    var item=_find(selected_id)
    if item.is_empty() or item.get("kind")!="actor":
        _message("Select a mannequin before locking a joint.")
        return
    var rig=_rig(item)
    if rig==null:
        _message("Selected mannequin has no poseable skeleton.")
        return
    var picker=PopupMenu.new()
    picker.name="JointLockPicker"
    add_child(picker)
    var locks=item.get("locked_joints",{})
    for i in range(rig.get_bone_count()):
        var name=rig.get_bone_name(i)
        picker.add_check_item(name,i)
        picker.set_item_checked(i,locks.has(name))
    picker.id_pressed.connect(func(id: int):
        if id<0 or id>=rig.get_bone_count():
            return
        # The selected actor may change while the popup is open.
        if _find(selected_id).get("node")!=item.node:
            return
        var name=rig.get_bone_name(id)
        var updated=item.get("locked_joints",{}).duplicate()
        if updated.has(name):
            updated.erase(name)
            if item.has("joint_pins"):item.joint_pins.erase(name)
        else:
            updated[name]=true
        item["locked_joints"]=updated
        _refresh_joint_controls()
        _message(name+(" locked." if updated.has(name) else " unlocked."))
        if not save_scene():
            _message("Joint changed, but project autosave failed.")
    )
    picker.popup_hide.connect(picker.queue_free)
    picker.popup(Rect2i(Vector2i(get_viewport().get_visible_rect().size/2.0)-Vector2i(130,180),Vector2i(260,360)))

func _choose_prop_from_toolbar() -> void:
    # Choose and place a scene prop without hunting for the secondary
    # inspector's object selector.
    var picker=PopupMenu.new()
    picker.name="AddScenePropPicker"
    add_child(picker)
    for i in range(PROP_NAMES.size()):
        picker.add_item(str(PROP_NAMES[i]),i)
    picker.add_separator()
    picker.add_item("Import Object",PROP_NAMES.size())
    picker.id_pressed.connect(func(id: int):
        if id==PROP_NAMES.size():
            _pick_file("object_image")
            return
        if id<0 or id>=PROP_NAMES.size():
            return
        var object_id=add_prop(str(PROP_NAMES[id]))
        if object_id.is_empty():
            _message("Unable to add object. Check the scene item limit.")
            return
        _select(object_id)
        _show_panel(false)
        if not save_scene():
            _message("Object added, but project autosave failed.")
            return
        _message(str(PROP_NAMES[id])+" added and selected.")
    )
    picker.popup_hide.connect(picker.queue_free)
    picker.popup(Rect2i(Vector2i(get_viewport().get_visible_rect().size/2.0)-Vector2i(120,150),Vector2i(240,300)))

func _add_selected_object() -> void:
    if prop_menu.selected<0:
        _message("Select an object type first.")
        return
    var kind=prop_menu.get_item_text(prop_menu.selected)
    var object_id=add_prop(kind)
    if object_id.is_empty():
        _message("Unable to add "+kind+". Check the scene item limit.")
        return
    _select(object_id)
    if not controls_expanded:_toggle_controls()
    _show_panel(false)
    _message(kind+" added and selected. Drag to move or use position controls.")

func _add_actor_from_toolbar() -> void:
    # The toolbar creates the actor currently selected in the existing
    # preset selector. Keep this immediate action compatible with the
    # editor's established Add Actor workflow.
    if actor_menu==null or actor_menu.selected<0:
        _message("Select an actor preset first.")
        return
    var preset_name=actor_menu.get_item_text(actor_menu.selected)
    if not PRESETS.has(preset_name):
        _message("Unknown actor preset: "+preset_name)
        return
    _insert_actor_preset(str(PRESETS[preset_name]))

func _insert_actor_preset(preset: String) -> void:
    var actor_id=add_actor(preset)
    if actor_id.is_empty():
        return
    _select(actor_id)
    _show_panel(false)
    if not save_scene():
        _message("Actor added, but project autosave failed.")
        return
    _message("Actor added. Select and pose the new model.")

func _new_project_from_toolbar() -> void:
    if _native_picker_busy():
        _message("Finish or cancel the active file selection first.")
        return
    if exchange_manifest.get("schedule","")=="running":
        _message("Pause the active render before starting another project.")
        return
    if capturing or guide_batch_active:
        _message("Finish capturing the current pose first.")
        return
    var dialog=ConfirmationDialog.new()
    dialog.title="New project"
    dialog.dialog_text="Save the current project to recovery, then create a new project and choose where to save it."
    dialog.ok_button_text="Create project"
    add_child(dialog)
    dialog.confirmed.connect(func():
        if exchange_manifest.get("schedule","")=="running" or capturing or guide_batch_active:
            _message("Finish or pause the current render before creating a project.")
        elif save_scene():
            _new_project()
            _save_project_as()
        dialog.queue_free()
    )
    dialog.canceled.connect(dialog.queue_free)
    dialog.popup_centered_ratio(.8)

func _new_project() -> void:
    _set_render_camera_selected(false)
    for entry in items.duplicate():
        if is_instance_valid(entry.node):
            entry.node.get_parent().remove_child(entry.node)
            entry.node.queue_free()
    items.clear()
    selected_id = ""
    next_id = 1
    timeline = Timeline.new()
    _hide_imported_pose_guide()
    project_id=_new_project_id()
    # Never keep a prior project's active exchange manifest in memory.
    # Durable render records remain on disk for explicit recovery.
    exchange_manifest = {}
    shot_index = -1
    soundtrack_path = ""
    _reset_shot_camera()
    frame_all()
    set_background("")
    _refresh_items()
    _select("")
    _refresh_shots()
    _message("New project created. Save to keep it.")

# One-action prototype scene: two independently poseable actors, a physical
# chair reference, and the first calendar shot. The artist can reposition
# everything and set the end pose before sending it to the phone.
func _quick_start_prototype() -> void:
    if exchange_manifest.get("schedule","")=="running":
        _message("Pause the active render before starting another project.")
        return
    _new_project()
    var first=add_actor("slim_man",Vector3(-0.65,0,0))
    add_actor("slim_woman",Vector3(0.65,0,0))
    add_prop("Chair",Vector3(1.65,0,-0.4))
    if not first.is_empty():_select(first)
    _update_camera()
    _new_shot(true)
    _message("Prototype scene ready: pose both actors, Set end, then Render.")

func _start_bluetooth_listener(choose: bool) -> void:
    bridge_wanted=true
    wifi_direct_wanted=false
    bridge_pairing_requested=false
    if wifi_direct==null or not wifi_direct.has_signal("bluetooth_ready"):
        _message("Bluetooth requires the native Android plugin.")
        return
    # Keep one private data server and token for the lifetime of the
    # connection, whether the phone or tablet initiated it.
    if not director_bridge.server.is_listening():
        wifi_direct_ready=false
        bridge_token=Crypto.new().generate_random_bytes(24).hex_encode()
        var err=director_bridge.start(bridge_token,EXCHANGE_INCOMING,EXCHANGE_OUTGOING,"127.0.0.1",EXCHANGE_PROCESSED)
        if err!=OK:
            _bluetooth_error("Could not start the private shot server: "+str(err))
            return
    if choose:
        wifi_direct.start_bluetooth_bridge(bridge_token)
        _message("Choose the paired phone. Nightmare Mobile will connect automatically.")
    else:
        wifi_direct.start_bluetooth_listener(bridge_token)
        _message("Ready to connect from either device.")

func _connect_bridge() -> void:
    if director_bridge.peer_authenticated:
        _message("Bluetooth already connected. Disconnect before choosing a different phone.")
        return
    _start_bluetooth_listener(true)

func _bluetooth_ready() -> void:
    if not bridge_wanted or not director_bridge.server.is_listening():return
    wifi_direct_ready=true
    _message("Bluetooth ready. Tap Connect on either device.")

func _bluetooth_status(message: String) -> void:
    if bridge_wanted:_message(message)

func _bluetooth_error(message: String) -> void:
    if not bridge_wanted:return
    _disconnect_bridge()
    _message("Bluetooth: "+message)

func _disconnect_bridge() -> void:
    bridge_wanted = false
    wifi_direct_wanted = false
    bridge_pairing_requested = false
    wifi_direct_ready = false
    wifi_direct_address = ""
    bridge_token = ""
    director_bridge.stop()
    if wifi_direct!=null and wifi_direct.has_signal("bluetooth_ready"):wifi_direct.stop_bluetooth_bridge()
    _message("Bridge disconnected. Connect again for fresh pairing details; saved shots are preserved.")

func _toggle_tools() -> void:
    tools_expanded=not tools_expanded
    tools_toggle.text="Hide" if tools_expanded else "Tools"
    _fit_ui()

func _toggle_controls() -> void:
    controls_expanded=not controls_expanded
    inspector_toggle.text="Hide" if controls_expanded else "Edit"
    _fit_ui()

func _add_scrollable_dialog_body(dialog: ConfirmationDialog,layout: Control) -> void:
    var scroll=ScrollContainer.new()
    scroll.name="SettingsScroll"
    scroll.horizontal_scroll_mode=ScrollContainer.SCROLL_MODE_DISABLED
    _configure_touch_scroll(scroll)
    layout.custom_minimum_size=Vector2.ZERO
    layout.size_flags_horizontal=Control.SIZE_EXPAND_FILL
    scroll.add_child(layout)
    dialog.add_child(scroll)
    dialog.add_theme_constant_override("buttons_min_height",52)

func _show_scrollable_dialog(dialog: ConfirmationDialog) -> void:
    var safe=_editor_safe_rect()
    var desired=Vector2i(int(minf(560,safe.size.x-32)),int(minf(640,safe.size.y-64)))
    dialog.popup_centered(desired)
    dialog.set_deferred("size",desired)

func _category_selector(parent: Container,node_name: String,labels: Array) -> OptionButton:
    var picker=OptionButton.new()
    picker.name=node_name
    picker.fit_to_longest_item=false
    picker.clip_text=true
    picker.size_flags_horizontal=Control.SIZE_EXPAND_FILL
    picker.custom_minimum_size.y=48
    for label in labels:picker.add_item(label)
    picker.get_popup().add_theme_constant_override("v_separation",22)
    parent.add_child(picker)
    return picker

func _show_tool_group(index: int) -> void:
    tools_tabs.select(index)
    for i in range(tool_groups.size()):
        tool_groups[i].visible=index==0 or index==i+1
        tool_headings[i].visible=index==0
    tools_scroll.scroll_vertical=0
    call_deferred("_fit_ui")

func _configure_touch_scroll(scroll: ScrollContainer) -> void:
    scroll.scroll_deadzone=8
    scroll.get_v_scroll_bar().custom_minimum_size.x=14

func _button(parent: Container, text: String, action: Callable):
    var b = Button.new()
    b.text = text
    # Keep edge-rail actions compact so the 3D canvas stays usable.
    b.custom_minimum_size = Vector2(0,48)
    b.add_theme_font_size_override("font_size",14)
    b.pressed.connect(action)
    parent.add_child(b)
    return b

func _slider_style(color: Color,vertical: bool=false) -> StyleBoxFlat:
    var style=StyleBoxFlat.new()
    style.bg_color=color
    style.set_corner_radius_all(6)
    if vertical:
        style.content_margin_left=6
        style.content_margin_right=6
    else:
        style.content_margin_top=6
        style.content_margin_bottom=6
    return style

func _make_slider_grabber() -> ImageTexture:
    if slider_grabber==null:
        var knob=Image.create_empty(36,36,false,Image.FORMAT_RGBA8)
        knob.fill(Color.TRANSPARENT)
        for y in range(36):
            for x in range(36):
                var distance=Vector2(x-17.5,y-17.5).length()
                if distance<=17.5:knob.set_pixel(x,y,Color("#f5db82") if distance<=15 else Color("#2c3035"))
        slider_grabber=ImageTexture.create_from_image(knob)
    return slider_grabber

# One app-wide theme, including built-in ColorPicker sliders, popup
# controls and sliders created by future tools. Keep all numeric ranges,
# steps, signals and editing semantics unchanged.
func _install_touch_slider_theme() -> void:
    var handle=_make_slider_grabber()
    var window=get_tree().root
    var theme=window.theme.duplicate() as Theme if window.theme!=null else Theme.new()
    for type in ["HSlider","VSlider"]:
        for icon in ["grabber","grabber_highlight","grabber_disabled"]:
            theme.set_icon(icon,type,handle)
        var vertical=type=="VSlider"
        touch_slider_styles[type]={
            "slider":_slider_style(Color("#545d64"),vertical),
            "grabber_area":_slider_style(Color("#9e8850"),vertical),
            "grabber_area_highlight":_slider_style(Color("#c8aa61"),vertical)
        }
        for style in touch_slider_styles[type]:
            theme.set_stylebox(style,type,touch_slider_styles[type][style])
    # ColorPicker internally overrides some handles from its bar_arrow
    # theme item. Give those controls the same circular thumb too.
    theme.set_icon("bar_arrow","ColorPicker",handle)
    window.theme=theme
    get_tree().node_added.connect(_touch_slider_added)

func _touch_slider_added(node: Node) -> void:
    if node is Slider:
        # Popup and ColorPicker internal controls initialize their own
        # overrides as they enter the tree; normalize after that setup.
        _style_added_slider.call_deferred(node)

func _style_added_slider(node: Node) -> void:
    if not is_instance_valid(node) or not node is Slider or not node.is_inside_tree():return
    var slider=node as Slider
    # Godot 4.4 ColorPicker replaces its internal slider icons when the
    # color mode changes (not only when it creates the controls). Reapply
    # only if the style was changed, rather than polling or resizing every
    # frame. Use a single shared set of StyleBoxes so our own notification
    # does not requeue the same change indefinitely.
    var on_theme_changed=_slider_theme_changed.bind(slider)
    if not slider.theme_changed.is_connected(on_theme_changed):
        slider.theme_changed.connect(on_theme_changed)
    if not _touch_slider_theme_matches(slider):_style_touch_slider(slider)

func _slider_theme_changed(slider: Slider) -> void:
    if is_instance_valid(slider) and slider.is_inside_tree() and not _touch_slider_theme_matches(slider):
        _style_added_slider.call_deferred(slider)

func _touch_slider_theme_matches(slider: Slider) -> bool:
    var vertical=slider is VSlider
    if (slider.custom_minimum_size.x if vertical else slider.custom_minimum_size.y)<48:return false
    for icon in ["grabber","grabber_highlight","grabber_disabled"]:
        if slider.get_theme_icon(icon)!=slider_grabber:return false
    var styles: Dictionary=touch_slider_styles["VSlider" if vertical else "HSlider"]
    for style in styles:
        if slider.get_theme_stylebox(style)!=styles[style]:return false
    return true

func _style_touch_slider(slider: Slider) -> void:
    var vertical=slider is VSlider
    var handle=_make_slider_grabber()
    if vertical:slider.custom_minimum_size.x=maxf(slider.custom_minimum_size.x,48)
    else:slider.custom_minimum_size.y=maxf(slider.custom_minimum_size.y,48)
    for icon in ["grabber","grabber_highlight","grabber_disabled"]:
        if slider.get_theme_icon(icon)!=handle:slider.add_theme_icon_override(icon,handle)
    var styles: Dictionary=touch_slider_styles["VSlider" if vertical else "HSlider"]
    for style in styles:
        if slider.get_theme_stylebox(style)!=styles[style]:slider.add_theme_stylebox_override(style,styles[style])

func _touch_slider() -> HSlider:
    var slider=HSlider.new()
    slider.name="TouchSlider"
    slider.size_flags_horizontal=Control.SIZE_EXPAND_FILL
    _style_touch_slider(slider)
    return slider

# Retain the existing SpinBox API and share its Range with a real,
# full-width touch slider. All programmatic edits update both controls
# without duplicate callbacks or rounded/clamped intermediate values.
func _spin(parent: Container, title: String, mn: float, mx: float, inc: float, logarithmic: bool=false) -> SpinBox:
    var group = VBoxContainer.new()
    group.size_flags_horizontal=Control.SIZE_EXPAND_FILL
    var label = Label.new(); label.text = title
    label.autowrap_mode=TextServer.AUTOWRAP_WORD_SMART
    group.add_child(label)
    var field = SpinBox.new()
    field.min_value = mn; field.max_value = mx; field.step = inc
    field.custom_minimum_size = Vector2(64,48)
    field.size_flags_horizontal=Control.SIZE_EXPAND_FILL
    field.get_line_edit().add_theme_font_size_override("font_size",17)
    var numbers=HBoxContainer.new()
    group.add_child(numbers)
    var minus=_button(numbers,"−",func(): field.value-=field.step)
    minus.name="StepDown"
    minus.custom_minimum_size=Vector2(44,48)
    numbers.add_child(field)
    var plus=_button(numbers,"+",func(): field.value+=field.step)
    plus.name="StepUp"
    plus.custom_minimum_size=Vector2(44,48)
    var slider=_touch_slider()
    group.add_child(slider)
    field.share(slider)
    field.exp_edit=logarithmic
    parent.add_child(group)
    return field

func _set_spin_editable(field: SpinBox,value: bool) -> void:
    field.editable=value
    var row=field.get_parent()
    row.get_node("StepDown").disabled=not value
    row.get_node("StepUp").disabled=not value
    row.get_parent().get_node("TouchSlider").editable=value

func _auto_position() -> Vector3:
    var n = items.size()
    return Vector3((n%4-1.5)*0.9,0,-floor(float(n)/4)*0.8)

func add_actor(preset: String, pos = null, id = "", label = "") -> String:
    if items.size()>=MAX_ITEMS or not PRESETS.values().has(preset): return ""
    if not loaded_assets.has(preset):
        var asset_path = "res://assets/" + preset + ".glb"
        var resource = load(asset_path)
        if not (resource is PackedScene):
            _message("Missing rigged anatomical model: " + asset_path + ". Actor not added.")
            push_error("Nightmare Director requires a rigged GLB: " + asset_path)
            return ""
        loaded_assets[preset] = resource
    var root = Node3D.new()
    stage.add_child(root)
    var actor = loaded_assets[preset].instantiate()
    root.add_child(actor)
    var rigs = actor.find_children("*", "Skeleton3D", true, false)
    if rigs.is_empty():
        _message("Model lacks Skeleton3D: " + preset + ". Actor not added.")
        push_error("Nightmare Director model must have Skeleton3D: " + preset)
        root.queue_free()
        return ""
    _apply_actor_wireframe(actor)
    # Synthetic, in-memory PackedScenes are injected only by headless/desktop
    # editor test fixtures. Real imported assets must always bind the anatomy;
    # there is no production fallback to the old mannequin silhouette.
    var in_memory_test_fixture=OS.has_feature("editor") and loaded_assets[preset].resource_path.is_empty()
    if not in_memory_test_fixture and not AnatomyDisplay.install(actor,preset):
        _message("Anatomical display could not be bound to the actor rig: "+preset)
        push_error("Director anatomy rig mismatch: "+preset)
        root.queue_free()
        return ""
    Appearance.apply_garments(actor,{})
    var title = str(preset).replace("_"," ").capitalize()
    return _register_item(root,"actor",preset,title,pos,id,label,Vector3(.95,1.78,.5),Vector3(0,.87,0))

# Draw the actual imported anatomy as a slate-gray solid with a silver-blue
# topology overlay. Only materials change; GLB geometry, skeleton and skinning stay intact.
func _apply_actor_wireframe(actor: Node3D) -> void:
    var body_material=AnatomyDisplay.body_material()
    var fine_wire=AnatomyDisplay.head_wire()
    for mesh_node in actor.find_children("*","MeshInstance3D",true,false):
        if mesh_node.mesh!=null:
            # Imported/exported Godot scenes can omit the default skeleton
            # NodePath. Bind only to this mesh's existing ancestor rig;
            # never attach a skinned garment or face to a different actor.
            if mesh_node.skin!=null and not mesh_node.get_node_or_null(mesh_node.skeleton) is Skeleton3D:
                var ancestor: Node=mesh_node.get_parent()
                while ancestor!=null and not ancestor is Skeleton3D and ancestor!=actor:
                    ancestor=ancestor.get_parent()
                if ancestor is Skeleton3D:mesh_node.skeleton=mesh_node.get_path_to(ancestor)
            mesh_node.material_override=body_material
            # Only the retained facial mesh uses its own fine original
            # topology. The anatomical body has sparse actual quad edges.
            mesh_node.material_overlay=fine_wire if str(mesh_node.name)=="Body" else null

func _mannequin_segment(parent: Node3D, part_name: String, center: Vector3, radius: float, height: float, color: Color) -> Node3D:
    var pivot = Node3D.new()
    pivot.name = part_name
    pivot.position = center
    parent.add_child(pivot)
    var mesh_node = MeshInstance3D.new()
    var mesh = CapsuleMesh.new()
    mesh.radius = radius
    mesh.height = maxf(height, radius * 2.05)
    mesh_node.mesh = mesh
    var mat = StandardMaterial3D.new()
    mat.albedo_color = color
    mat.roughness = 0.82
    mesh_node.material_override = mat
    pivot.add_child(mesh_node)
    return pivot

func _build_anatomical_mannequin(root: Node3D, preset: String) -> void:
    var female = preset == "slim_woman"
    var muscular = preset == "muscular_man"
    var tone = Color("#b9b9b3") if female else Color("#a5b2bd")
    var shoulder = 0.205 if female else (0.31 if muscular else 0.255)
    var waist = 0.15 if female else (0.22 if muscular else 0.185)
    var hip = 0.245 if female else 0.21
    var pelvis = _mannequin_segment(root, "Pelvis", Vector3(0, 0.94, 0), hip, 0.34, tone)
    var torso = _mannequin_segment(root, "Torso", Vector3(0, 1.27, 0), waist, 0.52, tone)
    torso.scale.x = shoulder / waist
    torso.scale.z = 0.82
    var neck = _mannequin_segment(root, "Neck", Vector3(0, 1.59, 0), 0.062, 0.17, tone)
    var head = _mannequin_segment(root, "Head", Vector3(0, 1.76, 0), 0.123, 0.265, tone)
    head.scale.z = 0.86
    for side in [-1.0, 1.0]:
        var arm_x = side * (shoulder + 0.025)
        var shoulder_joint = Node3D.new()
        shoulder_joint.name = "Shoulder_L" if side < 0 else "Shoulder_R"
        shoulder_joint.position = Vector3(arm_x, 1.49, 0)
        root.add_child(shoulder_joint)
        _mannequin_segment(shoulder_joint, "UpperArm", Vector3(side * 0.035, -0.165, 0), 0.077 if female else 0.088, 0.36, tone)
        var elbow = Node3D.new()
        elbow.name = "Elbow"
        elbow.position = Vector3(side * 0.055, -0.34, 0)
        shoulder_joint.add_child(elbow)
        _mannequin_segment(elbow, "Forearm", Vector3(0, -0.145, 0), 0.063, 0.30, tone)
        _mannequin_segment(elbow, "Hand", Vector3(0, -0.315, 0.01), 0.048, 0.135, tone)
        var hip_joint = Node3D.new()
        hip_joint.name = "Hip_L" if side < 0 else "Hip_R"
        hip_joint.position = Vector3(side * 0.135, 0.84, 0)
        root.add_child(hip_joint)
        _mannequin_segment(hip_joint, "Thigh", Vector3(0, -0.205, 0), 0.103 if female else 0.11, 0.44, tone)
        var knee = Node3D.new()
        knee.name = "Knee"
        knee.position = Vector3(0, -0.425, 0)
        hip_joint.add_child(knee)
        _mannequin_segment(knee, "Shin", Vector3(0, -0.175, 0), 0.073, 0.37, tone)
        var ankle = Node3D.new()
        ankle.name = "Ankle"
        ankle.position = Vector3(0, -0.36, 0)
        knee.add_child(ankle)
        var foot = _mannequin_segment(ankle, "Foot", Vector3(0, -0.045, -0.09), 0.075, 0.20, tone)
        foot.rotation.x = PI / 2.0

func add_prop(kind: String, pos = null, id = "", label = "", custom_asset = "", photo_spec: Dictionary={}) -> String:
    if items.size()>=MAX_ITEMS or (not PROP_NAMES.has(kind) and kind not in ContactPose.CUSTOM_SUPPORTS): return ""
    var root = Node3D.new(); stage.add_child(root)
    var wood = Color("#966649")
    var metal = Color("#abb7bc")
    var size = Vector3(.55,.55,.55)
    var center = Vector3(0,.275,0)
    match kind:
        "Gas streetlamp":
            # Traditional freestanding lantern with warm emissive glass;
            # independently selectable, scalable and moveable like other props.
            var black=Color("#293038")
            cylinder(root,.08,.24,.27,Vector3(0,.04,0),black)
            cylinder(root,.30,.085,.15,Vector3(0,.20,0),black)
            cylinder(root,2.15,.055,.095,Vector3(0,1.38,0),black)
            cylinder(root,.14,.19,.075,Vector3(0,2.47,0),black)
            var glow=box(root,Vector3(.29,.38,.29),Vector3(0,2.72,0),Color("#f8bd62"))
            var amber=material(Color("#ffcc83"))
            amber.emission_enabled=true
            amber.emission=Color("#ffc36a")
            amber.emission_energy_multiplier=1.1
            glow.material_override=amber
            for x in [-.16,.16]:
                for z in [-.16,.16]:
                    box(root,Vector3(.035,.43,.035),Vector3(x,2.72,z),black)
            cylinder(root,.20,0,.26,Vector3(0,3.01,0),black)
            size=Vector3(.54,3.14,.54);center=Vector3(0,1.57,0)
        "Park bench":
            box(root,Vector3(1.45,.075,.48),Vector3(0,.465,0),wood)
            box(root,Vector3(1.45,.35,.07),Vector3(0,.78,-.20),wood)
            for x in [-.59,.59]:
                for z in [-.18,.18]:
                    box(root,Vector3(.055,.44,.055),Vector3(x,.22,z),metal)
            size=Vector3(1.50,.97,.54);center=Vector3(0,.485,0)
        "Nightstand":
            box(root,Vector3(.48,.29,.42),Vector3(0,.175,0),wood)
            box(root,Vector3(.50,.035,.45),Vector3(0,.5925,0),wood)
            for x in [-.227,.227]:box(root,Vector3(.046,.255,.42),Vector3(x,.445,0),wood)
            box(root,Vector3(.41,.255,.035),Vector3(0,.445,-.193),wood)
            var drawer=Node3D.new()
            drawer.name="DrawerSlide"
            root.add_child(drawer)
            box(drawer,Vector3(.43,.025,.37),Vector3(0,.3375,.005),wood)
            for x in [-.20,.20]:box(drawer,Vector3(.025,.20,.37),Vector3(x,.45,.005),wood)
            box(drawer,Vector3(.40,.20,.025),Vector3(0,.45,-.17),wood)
            box(drawer,Vector3(.44,.23,.035),Vector3(0,.455,.205),wood.darkened(.15))
            box(drawer,Vector3(.12,.025,.04),Vector3(0,.46,.245),metal)
            size=Vector3(.50,.61,.50);center=Vector3(0,.305,0)
        "Candle":
            box(root,Vector3(.055,.15,.055),Vector3(0,.075,0),Color("#eee4ce"))
            box(root,Vector3(.005,.015,.005),Vector3(0,.157,0),Color("#302820"))
            size=Vector3(.055,.165,.055);center=Vector3(0,.0825,0)
        "Cap":
            cylinder(root,.09,.09,.10,Vector3(0,.045,0),Color("#3b4858"))
            box(root,Vector3(.17,.015,.13),Vector3(0,.008,.115),Color("#3b4858"))
            size=Vector3(.20,.10,.28);center=Vector3(0,.05,.04)
        "Necklace":
            for i in range(32):
                var angle=TAU*i/32
                cylinder(root,.012,.008,.008,Vector3(cos(angle)*.085,0,sin(angle)*.09),metal)
            size=Vector3(.19,.02,.20);center=Vector3.ZERO
        "Cup":
            cylinder(root,.105,.045,.035,Vector3(0,.0525,0),Color("#c4d6da"))
            size=Vector3(.09,.105,.09);center=Vector3(0,.0525,0)
        "Phone":
            box(root,Vector3(.075,.15,.009),Vector3(0,.075,0),Color("#27313c"))
            size=Vector3(.075,.15,.009);center=Vector3(0,.075,0)
        "Bed":
            box(root,Vector3(1.55,.25,2.05),Vector3(0,.225,0),wood)
            box(root,Vector3(1.49,.19,1.99),Vector3(0,.445,0),Color("#d5d4cd"))
            box(root,Vector3(1.55,.82,.08),Vector3(0,.53,-1.02),wood)
            for x in [-.39,.39]:box(root,Vector3(.56,.09,.39),Vector3(x,.585,-.75),Color("#e6e4de"))
            size=Vector3(1.59,.95,2.13);center=Vector3(0,.475,0)
        "Couch":
            box(root,Vector3(1.91,.22,.78),Vector3(0,.21,0),Color("#566e78"))
            box(root,Vector3(1.50,.16,.64),Vector3(0,.4,.04),Color("#82969a"))
            box(root,Vector3(1.91,.55,.15),Vector3(0,.65,-.35),Color("#566e78"))
            for x in [-.855,.855]:box(root,Vector3(.20,.46,.78),Vector3(x,.42,0),Color("#566e78"))
            size=Vector3(1.96,.95,.84);center=Vector3(0,.475,0)
        PhotoProp.PRESET:
            var image=PhotoProp.load_image(custom_asset)
            if image==null:root.free();return ""
            if photo_spec.is_empty():photo_spec=PhotoProp.default_spec(image)
            var geometry=PhotoProp.geometry(image,photo_spec)
            if geometry==null:root.free();return ""
            root.add_child(geometry)
            size=PhotoProp.dimensions(photo_spec);center=Vector3(0,size.y/2,0)
        "Custom":
            if not FileAccess.file_exists(custom_asset):root.free();return ""
            var doc=GLTFDocument.new()
            var state=GLTFState.new()
            if doc.append_from_file(ProjectSettings.globalize_path(custom_asset),state)!=OK:root.free();return ""
            var model=doc.generate_scene(state)
            if not model:root.free();return ""
            root.add_child(model)
            var bounds=_mesh_bounds(root)
            if bounds.size.length()<.001:root.free();return ""
            size=bounds.size.max(Vector3.ONE*.02);center=bounds.get_center()
        "Chair":
            box(root,Vector3(.47,.07,.47),Vector3(0,.47,0),wood)
            box(root,Vector3(.47,.43,.07),Vector3(0,.78,-.20),wood)
            for x in [-.19,.19]:
                for z in [-.19,.19]:
                    box(root,Vector3(.055,.45,.055),Vector3(x,.225,z),wood)
            size=Vector3(.50,1.0,.50);center=Vector3(0,.5,0)
        "Table":
            box(root,Vector3(1.0,.07,.65),Vector3(0,.76,0),wood)
            for x in [-.43,.43]:
                for z in [-.25,.25]:
                    box(root,Vector3(.07,.72,.07),Vector3(x,.36,z),wood)
            size=Vector3(1.04,.82,.7);center=Vector3(0,.41,0)
        "Box":
            box(root,Vector3(.42,.42,.42),Vector3(0,.21,0),Color("#a47b55"))
            size=Vector3(.43,.43,.43);center=Vector3(0,.215,0)
        "Ball":
            var ball = MeshInstance3D.new(); var mesh = SphereMesh.new()
            mesh.radius=.15; mesh.height=.30;mesh.radial_segments=32;mesh.rings=16
            ball.mesh=mesh;ball.material_override=material(Color("#c99655"));root.add_child(ball);ball.position.y=.15
            size=Vector3(.31,.31,.31);center=Vector3(0,.155,0)
        "Baseball bat":
            # Neutral rehearsal prop, seven tapered segments along height.
            for i in range(7):
                var low = [.023,.022,.024,.028,.035,.044,.057][i]
                var high = [.022,.024,.028,.035,.044,.057,.056][i]
                cylinder(root,.11,high,low,Vector3(0,.055+.11*i,0),wood)
            cylinder(root,.025,.035,.035,Vector3(0,.013,0),metal)
            size=Vector3(.15,.80,.15);center=Vector3(0,.4,0)
        "Spatula":
            cylinder(root,.24,.018,.022,Vector3(0,.12,0),wood)
            box(root,Vector3(.078,.12,.014),Vector3(0,.295,0),metal)
            size=Vector3(.09,.37,.055);center=Vector3(0,.185,0)
        "Floor lamp":
            cylinder(root,.04,.16,.18,Vector3(0,.02,0),metal)
            cylinder(root,1.28,.027,.027,Vector3(0,.66,0),metal)
            cylinder(root,.28,.12,.25,Vector3(0,1.41,0),Color("#d7c1a1"))
            size=Vector3(.52,1.57,.52);center=Vector3(0,.785,0)
    var result=_register_item(root,"prop",kind,kind,pos,id,label,size,center)
    if not result.is_empty() and kind=="Nightstand":
        # Separate cabinet and sliding-tray collision shapes; an open drawer
        # must not leave a solid invisible box across the usable cavity.
        var proxy=root.find_children("*","StaticBody3D",true,false)[0]
        root.remove_child(proxy);proxy.queue_free()
        for mesh in root.find_children("*","MeshInstance3D",true,false):
            var body=StaticBody3D.new()
            body.set_meta("director_id",result)
            mesh.add_child(body)
            var collision=CollisionShape3D.new()
            var shape=BoxShape3D.new()
            var bounds=mesh.get_aabb()
            shape.size=bounds.size.max(Vector3.ONE*.001)
            collision.shape=shape
            body.add_child(collision)
            collision.position=bounds.get_center()
    if not result.is_empty() and kind in ContactPose.CUSTOM_SUPPORTS:
        _find(result)["asset"]=custom_asset
        # A reconstructed asset uses triangles for touch-hit and contact
        # instead of the bounding box spanning holes in its silhouette.
        if kind=="Custom":
            var surface=root.find_child("ReconstructedSurface",true,false) as MeshInstance3D
            if surface!=null and surface.mesh!=null:
                var shape_node=root.find_children("*","CollisionShape3D",true,false)[0] as CollisionShape3D
                shape_node.shape=surface.mesh.create_trimesh_shape()
                shape_node.transform=root.global_transform.affine_inverse()*surface.global_transform
        if kind==PhotoProp.PRESET:_find(result)["photo_prop"]=photo_spec.duplicate(true)
        _refresh_items()
    return result

func _register_item(root: Node3D, kind: String, preset: String, title: String, pos, id: String, label: String, size: Vector3, center: Vector3) -> String:
    var item_id = id if not id.is_empty() else "item_%04d" % next_id
    if id.is_empty():
        while not _find(item_id).is_empty():
            next_id+=1;item_id="item_%04d" % next_id
        next_id+=1
    if not _find(item_id).is_empty(): root.queue_free();return ""
    root.name = item_id
    root.position = _auto_position() if pos==null else pos
    var collider = StaticBody3D.new()
    collider.set_meta("director_id",item_id)
    root.add_child(collider)
    var shape_node = CollisionShape3D.new()
    var shape = BoxShape3D.new();shape.size=size
    shape_node.shape=shape; collider.add_child(shape_node); shape_node.position=center
    var row={"id":item_id,"kind":kind,"preset":preset,"label":label if not label.is_empty() else title+" "+item_id.substr(5),"node":root}
    items.append(row)
    _refresh_items()
    _select(item_id)
    _message(str(items.size())+" scene items · drag an item to move it, drag empty space to orbit.")
    return item_id

func _find(id: String) -> Dictionary:
    for e in items:
        if e.id==id:return e
    return {}

func _refresh_items():
    if not is_instance_valid(item_menu):return
    item_menu.clear()
    for e in items:
        var thumb=_actor_reference_thumbnail(e.get("reference","")) if e.kind=="actor" else (_actor_reference_thumbnail(e.get("asset","")) if e.preset==PhotoProp.PRESET else null)
        if thumb!=null:item_menu.add_icon_item(thumb,e.label)
        else:item_menu.add_item(e.label)
        if e.id==selected_id:item_menu.select(item_menu.item_count-1)
    if is_instance_valid(support_menu):
        var previous=str(support_menu.get_item_metadata(support_menu.selected)) if support_menu.selected>=0 else ""
        support_menu.clear()
        for e in items:
            if not ContactPose.support_mode(e).is_empty():
                support_menu.add_item(e.label)
                support_menu.set_item_metadata(support_menu.item_count-1,e.id)
                if e.id==previous:support_menu.select(support_menu.item_count-1)

func _refresh_context_controls() -> void:
    if not is_instance_valid(camera_controls):return
    var item=_find(selected_id)
    camera_controls.visible=render_preview
    transform_controls.visible=not render_preview and not item.is_empty()
    actor_controls.visible=not render_preview and item.get("kind")=="actor"
    object_controls.visible=not render_preview and item.get("kind")=="prop"
    photo_settings_button.visible=item.get("preset")==PhotoProp.PRESET
    release_attachment_button.text="Release attachment" if item.has("wearable") or item.has("drawer_binding") else "Release hand grip"

func _select(id: String):
    _set_render_camera_selected(false)
    var q=_find(id)
    selected_id=id if not q.is_empty() else ""
    updating=true
    if not q.is_empty():
        for i in range(items.size()):
            if items[i].id==id:item_menu.select(i);break
        if is_instance_valid(name_field):name_field.text=q.get("subject","") if q.kind=="actor" else q.label
        for field in positions:field.step=.001 if q.has("wearable") else .05
        positions[0].value=q.node.position.x
        positions[1].value=q.node.position.y
        positions[2].value=q.node.position.z
        rotation_boxes[0].value=q.node.rotation_degrees.x
        rotation_boxes[1].value=q.node.rotation_degrees.y
        rotation_boxes[2].value=q.node.rotation_degrees.z
        scale_box.min_value=MIN_PROP_SCALE if q.kind=="prop" else MIN_ACTOR_SCALE
        scale_box.value=q.node.scale.x
        _refresh_size_readout(q)
        selection_marker.visible=true
        _position_selection_marker(q)
        _message("Selected: "+q.label+(" · drag to move, pinch to resize, twist to rotate" if q.kind=="prop" else " · drag joints to pose"))
    else:
        selection_marker.visible=false
        item_menu.select(-1)
    updating=false
    _refresh_joint_menu()
    _refresh_support_marker_preview()
    _refresh_context_controls()
    if q.get("kind")=="prop":_message("Selected: "+q.label+" · drag to move, pinch to resize, twist to rotate")

func _apply_fields(component: String,axis: int=-1):
    if updating:return
    var q=_find(selected_id)
    if q.is_empty():return
    var support=q.get("support",{})
    if q.has("drawer_binding"):
        _select(q.id)
        _message("Release this object from the drawer before changing its fit.")
        return
    if _has_world_pin_dependency(q):
        _select(q.id)
        _message("Release pinned joints before moving, rotating or scaling this item.")
        return
    if component=="position" and not ContactPose.bound(q) and not ContactPose.locked_support(support):
        var position: Vector3=q.node.position
        position[axis]=positions[axis].value
        q.node.position=position
    elif component=="position" and q.has("wearable"):
        var position: Vector3=q.node.position
        position[axis]=positions[axis].value
        q.node.position=position
    elif component=="rotation":
        var angles: Vector3=q.node.rotation_degrees
        angles[axis]=rotation_boxes[axis].value
        q.node.rotation_degrees=angles
    var previous_scale: float=q.node.scale.x
    var previous_bounds: AABB=q.node.global_transform*_mesh_bounds(q.node) if q.kind=="prop" else AABB()
    if component=="scale":q.node.scale=Vector3.ONE*scale_box.value
    # Scale changes should retain ground contact instead of shrinking an
    # object in mid-air. Explicit height edits and attached props stay put.
    if q.kind=="prop" and not ContactPose.bound(q) and not is_equal_approx(previous_scale,q.node.scale.x) and absf(previous_bounds.position.y)<.01:
        _ground_prop(q)
    if q.has("grip"):
        var actor=_find(q.grip.actor_id)
        if not actor.is_empty():
            var marker=ContactPose.hand_marker(_rig(actor),q.grip.hand)
            if not marker.is_empty():
                q.grip.rotation=ContactPose.relative_rotation(marker.transform.basis,q.node.global_basis)
                if q.get("interaction",{}).get("region")=="hand":q.interaction.rotation=q.grip.rotation.duplicate()
                elif q.has("interaction"):q.interaction.hand_rotation=q.grip.rotation.duplicate()
    elif q.has("wearable"):
        var w=q.wearable
        var marker=ContactPose.body_marker(_rig(_find(w.actor_id)),w.region)
        if not marker.is_empty():
            w.rotation=ContactPose.relative_rotation(marker.transform.basis,q.node.global_basis)
            if q.get("interaction",{}).get("region")==w.region:q.interaction.rotation=w.rotation.duplicate()
            w.scale_ratio=q.node.scale.x/_find(w.actor_id).node.scale.x
            if component=="position":
                w.offset=ContactPose.point_array(marker.transform.affine_inverse()*q.node.to_global(ContactPose.point(w.anchor)))
                if q.get("interaction",{}).get("region")==w.region:q.interaction.fit_offset=w.offset.duplicate()
    elif ContactPose.locked_support(support):
        var prop=_find(support.id)
        if not prop.is_empty():support.rotation=ContactPose.relative_rotation(prop.node.global_basis,q.node.global_basis)
    _sync_contacts()
    updating=true
    positions[0].value=q.node.position.x
    positions[1].value=q.node.position.y
    positions[2].value=q.node.position.z
    _refresh_size_readout(q)
    _position_selection_marker(q)
    updating=false

func _position_selection_marker(item: Dictionary) -> void:
    if item.get("kind")=="prop":
        var bounds: AABB=item.node.global_transform*_mesh_bounds(item.node)
        var radius=clampf(maxf(bounds.size.x,bounds.size.z)*.7,.045,2.0)
        selection_marker.scale=Vector3.ONE*(radius/.39)
        selection_marker.position=Vector3(bounds.get_center().x,bounds.position.y+.012,bounds.get_center().z)
    else:
        selection_marker.scale=Vector3.ONE
        selection_marker.position=item.node.position+Vector3(0,.012,0)

func _refresh_size_readout(item: Dictionary) -> void:
    if not is_instance_valid(size_readout):return
    size_readout.visible=item.get("kind")=="prop"
    if size_readout.visible:
        var dimensions: Vector3=_mesh_bounds(item.node).size*item.node.scale.abs()
        size_readout.text="Size: %.1f × %.1f × %.1f cm" % [dimensions.x*100,dimensions.y*100,dimensions.z*100]

func _ground_prop(item: Dictionary) -> void:
    var bounds: AABB=item.node.global_transform*_mesh_bounds(item.node)
    if bounds.position.is_finite() and bounds.size.is_finite():
        item.node.position.y-=bounds.position.y

func _place_selected_on_floor() -> void:
    var item=_find(selected_id)
    if item.get("kind")!="prop" or ContactPose.bound(item) or _has_world_pin_dependency(item):return
    _ground_prop(item)
    _sync_contacts()
    _select(item.id)
    save_scene()

func move_item(id: String,pos: Vector3,refresh_selection: bool=true):
    var e=_find(id)
    if e.is_empty():return
    if _has_world_pin_dependency(e):
        _message("Release the pinned contact before moving this item.")
        return
    if ContactPose.bound(e) or ContactPose.locked_support(e.get("support",{})):
        _message("Contact locked. Release it before moving independently.")
        return
    e.node.position=pos
    _sync_contacts()
    if selected_id==id:
        if refresh_selection:_select(id)
        else:
            updating=true
            for i in range(3):positions[i].value=e.node.position[i]
            _position_selection_marker(e)
            updating=false

func remove_selected():
    if selected_id.is_empty():return
    tracked_subjects.erase(selected_id)
    _detach_prop(_find(selected_id))
    for item in items:
        if item.get("support",{}).get("id","")==selected_id:item.erase("support")
        if item.get("grip",{}).get("actor_id","")==selected_id or item.get("wearable",{}).get("actor_id","")==selected_id or item.get("drawer_binding",{}).get("parent_id","")==selected_id:_detach_prop(item)
    for i in range(items.size()):
        if items[i].id==selected_id:
            items[i].node.queue_free();items.remove_at(i);break
    _refresh_items()
    _select(items[0].id if not items.is_empty() else "")

func duplicate_selected():
    var q=_find(selected_id)
    if q.is_empty():return
    var p=q.node.position+Vector3(.6,0,.35)
    var id=add_actor(q.preset,p) if q.kind=="actor" else add_prop(q.preset,p,"",q.label+" copy",q.get("asset",""),q.get("photo_prop",{}))
    if id.is_empty():return
    var new_item=_find(id)
    new_item.node.rotation=q.node.rotation
    new_item.node.scale=q.node.scale
    if q.kind=="actor":
        _apply_bones(new_item,_bone_snapshot(q))
        new_item["locked_joints"]=q.get("locked_joints",{}).duplicate(true)
        if q.has("joint_pins"):
            new_item.joint_pins=q.joint_pins.duplicate(true)
            for pin in new_item.joint_pins.values():pin.position=ContactPose.point_array(ContactPose.point(pin.position)+p-q.node.position)
        new_item["subject"]=q.get("subject","")
        new_item["reference"]=q.get("reference","")
        if q.has("photo_views"):new_item.photo_views=q.photo_views.duplicate(true)
        if q.has("appearance_fit"):new_item.appearance_fit=q.appearance_fit.duplicate(true)
        if q.has("appearance_mode"):new_item.appearance_mode=q.appearance_mode
        if q.has("manual_face_fit"):new_item.manual_face_fit=q.manual_face_fit
        new_item["asset"]=q.get("asset","")
        if q.has("scan_asset"):new_item.scan_asset=q.scan_asset
        if q.has("photo_points"):_restore_photo_points(new_item,q.photo_points)
        _set_actor_wardrobe(id,q.get("wardrobe",{}),q.get("wardrobe_from_prompt",false))
        if q.has("face"):_set_actor_face(new_item,q.face)
    elif q.has("support_marker"):
        new_item.support_marker=q.support_marker.duplicate(true)
        _refresh_items()
    if q.kind=="prop":
        new_item.reference=q.get("reference","")
        if q.has("photo_views"):new_item.photo_views=q.photo_views.duplicate(true)
        for field in ["interaction","drawer","prop_style"]:
            if q.has(field):new_item[field]=q[field].duplicate(true)
        _apply_prop_style(new_item)
        _sync_contacts()
    _select(id)

func _track_subjects(group: bool) -> void:
    var targets=[]
    for actor in items:
        if actor.kind=="actor" and (group or actor.id==selected_id):targets.append(actor.id)
    if targets.is_empty():
        _message("Add an actor and select who the camera should follow.")
        return
    tracked_subjects=targets
    _update_tracking()
    _set_render_camera_selected(true)
    _message("Tracking %d actor(s). Adjust zoom or choose Stop tracking for manual angles." % targets.size())

func _stop_tracking() -> void:
    tracked_subjects.clear()
    _message("Tracking off. Current framing retained.")

func _update_tracking() -> void:
    if tracked_subjects.is_empty():return
    var center=Vector3.ZERO
    var count=0
    for item in items:
        if item.id not in tracked_subjects:continue
        if item.kind=="prop":
            center+=item.node.to_global(_mesh_bounds(item.node).get_center())
            count+=1
            continue
        var rig=_rig(item)
        var chest=ContactPose.bone(rig,"Spine2")
        if chest>=0:
            center+=rig.to_global(rig.get_bone_global_pose(chest).origin)
        else:
            center+=item.node.to_global(Vector3(0,1,0))
        count+=1
    if count==0:return
    var target=center/float(count)
    var direction=render_camera.global_position.direction_to(target)
    if direction.is_zero_approx() or absf(direction.y)>0.9999:return
    if direction.is_equal_approx(-render_camera.global_basis.z):return
    render_camera.look_at(target,Vector3.UP)
    _sync_render_camera_marker()
    _refresh_shot_camera_fields()

func _place_render_camera_at_editor() -> void:
    tracked_subjects.clear()
    render_camera.global_transform = camera.global_transform
    _sync_render_camera_marker()
    _refresh_shot_camera_fields()
    _set_render_camera_selected(true)
    _message("Shot camera placed at the editor viewpoint.")

func _reset_shot_camera() -> void:
    tracked_subjects.clear()
    render_camera.position=Vector3(0,2,5)
    render_camera.look_at(Vector3(0,1,0))
    render_camera.fov=39
    _sync_render_camera_marker()
    _refresh_shot_camera_fields()

# On initial construction only, keep the default angle if it already frames
# the entire cast. Otherwise fit the real actor mesh bounds to the phone
# aspect, including portrait projects. Existing manual cameras are untouched.
func _fit_draft_shot_camera(aspect: float) -> void:
    if aspect<=0.0 or not is_finite(aspect) or not tracked_subjects.is_empty():return
    if not render_camera.position.is_equal_approx(Vector3(0,2,5)) or not render_camera.rotation_degrees.is_equal_approx(Vector3(-rad_to_deg(atan(.2)),0,0)) or not is_equal_approx(render_camera.fov,39.0):return
    var bounds=AABB()
    var first=true
    var has_actors=false
    for item in items:
        if item.kind=="actor":has_actors=true
    for item in items:
        if has_actors and item.kind!="actor":continue
        var b: AABB=item.node.global_transform*_mesh_bounds(item.node)
        if not b.position.is_finite() or not b.size.is_finite() or b.size.length()<.001:continue
        bounds=b if first else bounds.merge(b)
        first=false
    if first:return
    var tangent=tan(deg_to_rad(render_camera.fov*.5))
    var horizontal=tangent*aspect if render_camera.keep_aspect==Camera3D.KEEP_HEIGHT else tangent
    var vertical=tangent if render_camera.keep_aspect==Camera3D.KEEP_HEIGHT else tangent/aspect
    horizontal*=.9
    vertical*=.9
    var inverse=render_camera.global_transform.affine_inverse()
    var basis=render_camera.global_basis.orthonormalized()
    var center=bounds.get_center()
    var distance=5.0
    var fit=true
    for i in range(8):
        var point=bounds.get_endpoint(i)
        var camera_point=inverse*point
        var depth=-camera_point.z
        if depth<=.1 or absf(camera_point.x)>depth*horizontal or absf(camera_point.y)>depth*vertical:fit=false
        var local=basis.inverse()*(point-center)
        distance=maxf(distance,local.z+maxf(absf(local.x)/horizontal,absf(local.y)/vertical)+.15)
    if fit:return
    render_camera.global_position=center+basis.z*minf(90.0,distance)
    _sync_render_camera_marker()
    _refresh_shot_camera_fields()

func _draft_aspect() -> float:
    var size: Vector2i=_render_viewport_spec().size
    return float(size.x)/float(maxi(1,size.y))

# Apply boundary states to the real rig, not to a provisional text-only
# actor dictionary. This is used only for newly constructed imports.
func _apply_draft_pose_states(text: String,ending: bool=false) -> int:
    var actors=[]
    for item in items:
        if item.kind=="actor":
            actors.append({"id":item.id,"code":item.get("subject",""),"subject":item.get("subject",""),"label":item.label,"preset":item.preset})
    var previous_selection=selected_id
    var was_staging=staging_movement
    staging_movement=true
    var count=0
    for state in MovementPlan.boundary_states(text,actors,ending):
        var actor=_find(state.actor_id)
        if actor.is_empty():continue
        var command: String=state.text
        var before=_bone_snapshot(actor)
        var root_before: Transform3D=actor.node.global_transform
        var support_before=actor.get("support",{}).duplicate(true)
        var face_before=actor.get("face",{}).duplicate(true)
        # Normalize static pose descriptions, retaining the independently
        # described limb instructions for the existing rig solver.
        var normalized=command
        var ground=MovementPlan.match_text("^(kneel(?:s|ing)?|stand(?:s|ing)?)(?:\\b)",command)
        if ground!=null and PoseText.planted_foot(command).is_empty():
            if ContactPose.locked_support(actor.get("support",{})):
                actor.erase("support")
                actor.node.global_position.y=0
            _ground_pose(actor,ground.get_string().begins_with("kneel"))
        var furniture=MovementPlan.match_text("^(?:lie(?:s)?|lying|lay(?:s|ing)?|reclin(?:e|es|ing)|sit(?:s|ting)?|rest(?:s|ing)?)[^.;]*?\\b(?:on|in) (?:the |a |an )?(bed|chair|couch|sofa|park bench)\\b",command)
        if furniture!=null:
            var mode="lying" if not command.begins_with("sit") else "seated"
            var name=furniture.get_string(1)
            var preset="Couch" if name=="sofa" else name.capitalize()
            for prop in items:
                if prop.kind!="prop" or prop.preset.to_lower()!=preset.to_lower() or ContactPose.support_mode(prop)!=mode:continue
                if pose_on_support(actor.id,prop.id):
                    # A second person on the same bed receives a separate
                    # realistic contact rather than the same pelvis point.
                    if mode=="lying":
                        var occupants=[]
                        for other in items:
                            if other.id!=actor.id and other.get("support",{}).get("id","")==prop.id:occupants.append(other)
                        if occupants.size()==1:
                            var surface=ContactPose.point(ContactPose.support_surface(prop).surface)
                            var half=minf(.38,_mesh_bounds(prop.node).size.x*.23)
                            place_actor_on_surface(occupants[0].id,prop.id,surface+Vector3(-half,0,0))
                            place_actor_on_surface(actor.id,prop.id,surface+Vector3(half,0,0))
                    normalized=command.substr(furniture.get_end()).strip_edges()
                    break
        # Static relation to an explicitly named actor/furnishing. The
        # solver keeps a floor clearance rather than stacking the bodies.
        var beside=MovementPlan.match_text("\\b(?:beside|next to|to the (?:left|right) of)\\s+(.+)$",command)
        if beside!=null and not ContactPose.locked_support(actor.get("support",{})):
            var target=_movement_target(beside.get_string(1),"",actor.id)
            if not target.is_empty():
                var side=-1.0 if beside.get_string().begins_with("to the left") else 1.0
                if not beside.get_string().begins_with("to the "):
                    side=-1.0 if actor.node.global_position.x<target.node.global_position.x else 1.0
                var bounds: AABB=target.node.global_transform*_mesh_bounds(target.node)
                var distance=maxf(.75,bounds.size.x*.5+.38)
                var position: Vector3=actor.node.global_position
                position.x=bounds.get_center().x+distance*side
                position.z=bounds.get_center().z
                actor.node.global_position=position
        var facing=MovementPlan.match_text("^(?:faces?|facing)\\s+",normalized)
        if facing!=null:
            _actor_movement(actor,"face "+normalized.substr(facing.get_end()))
        elif not normalized.is_empty():
            _apply_pose_instruction(actor,normalized)
        if before!=_bone_snapshot(actor) or not root_before.is_equal_approx(actor.node.global_transform) or support_before!=actor.get("support",{}) or face_before!=actor.get("face",{}):count+=1
    _sync_contacts()
    _select(previous_selection)
    staging_movement=was_staging
    return count

# Independent location cuts are seeded only during new draft creation.
# Opening states precede camera fitting; explicit end states may alter the
# end boundary, but continuous shots always share their previous end.
# No existing authored calendar enters this function.
func _seed_draft_boundaries(candidate,opening: Dictionary,allow_locations: bool) -> void:
    var current=opening.duplicate(true)
    var original=opening.duplicate(true)
    var changed_stage=false
    for i in range(candidate.shots.size()):
        var shot=candidate.shots[i]
        if i>0 and shot.transition=="cut":
            if allow_locations:
                var actions=[shot.action]
                for j in range(i+1,candidate.shots.size()):
                    if candidate.shots[j].transition=="cut":break
                    actions.append(candidate.shots[j].action)
                current=PhoneWorkflow.draft_location_cut(current,"\n".join(actions))
            var rows=current.items.filter(func(row):return row.kind=="actor")
            if not MovementPlan.boundary_states(shot.action,rows).is_empty() and restore_snapshot(current,false):
                changed_stage=true
                _apply_draft_pose_states(shot.action)
                current=snapshot()
        shot.start=current.duplicate(true)
        var actors=current.items.filter(func(row):return row.kind=="actor")
        if not MovementPlan.boundary_states(shot.action,actors,true).is_empty() and restore_snapshot(current,false):
            changed_stage=true
            _apply_draft_pose_states(shot.action,true)
            current=snapshot()
        shot.end=current.duplicate(true)
    if changed_stage:restore_snapshot(original)

func _sync_render_camera_marker() -> void:
    render_camera_marker.global_transform=render_camera.global_transform

func _refresh_shot_camera_fields() -> void:
    if shot_camera_fields.size()!=4 or render_camera==null:return
    shot_camera_fields_updating=true
    var angles=render_camera.rotation_degrees
    var values=[angles.x,angles.y,angles.z,render_camera.fov]
    for i in range(4):shot_camera_fields[i].value=values[i]
    shot_camera_fields_updating=false

func _apply_shot_camera_fields(index: int) -> void:
    if shot_camera_fields_updating or render_camera==null or shot_camera_fields.size()!=4:return
    if index==3:
        render_camera.fov=shot_camera_fields[3].value
    else:
        var angles=render_camera.rotation_degrees
        angles[index]=shot_camera_fields[index].value
        tracked_subjects.clear()
        render_camera.rotation_degrees=angles
    _sync_render_camera_marker()
    _set_render_camera_selected(true)

func _nudge_render_camera(offset: Vector3) -> void:
    render_camera.position += offset
    _sync_render_camera_marker()
    _set_render_camera_selected(true)
    _message("Shot camera position updated.")

func _set_render_camera_selected(value: bool) -> void:
    if not is_instance_valid(render_preview_panel):return
    if value and not selected_id.is_empty():_select("")
    render_preview=value
    render_preview_panel.visible=value
    _refresh_context_controls()
    if value:
        _show_panel(false)
        _refresh_render_viewport_size()
    if not capturing:render_viewport.render_target_update_mode=SubViewport.UPDATE_ALWAYS if value else SubViewport.UPDATE_DISABLED
    render_camera_marker.visible=value
    camera_pick_body.collision_layer=1 if value else 0
    render_camera_marker.material_override=material(Color("#f3c65f") if value else Color("#86c5ed"))
    _refresh_support_marker_preview()
    if value:_message("Shot camera selected. Drag its marker or adjust the controls.")

func _toggle_render_camera_preview() -> void:
    _set_render_camera_selected(not render_preview)

# Editor navigation is independent of the authored shot camera. A stale,
# invalid or below-floor orbit must never make the scene unrecoverable.
func _editor_view_defaults() -> void:
    camera_yaw=.12
    camera_pitch=.25
    camera_distance=6.0
    camera_target=Vector3(0,.85,0)
    camera.fov=39.0

func _update_camera():
    if not camera_target.is_finite() or not is_finite(camera_yaw) or not is_finite(camera_pitch) or not is_finite(camera_distance):
        _editor_view_defaults()
    camera_yaw=wrapf(camera_yaw,-PI,PI)
    camera_pitch=clampf(camera_pitch,-.1,1.1)
    camera_distance=clampf(camera_distance,2.0,180.0)
    # The oak floor is front-facing. A shallow negative pitch at a
    # wide zoom can put the camera below it and blank the viewport.
    camera_target=camera_target.clamp(Vector3(-100,.15,-100),Vector3(100,100,100))
    var minimum_pitch=asin(clampf((.15-camera_target.y)/camera_distance,-1.0,1.0))
    camera_pitch=maxf(camera_pitch,minimum_pitch)
    var offset=Vector3(sin(camera_yaw)*cos(camera_pitch),sin(camera_pitch),cos(camera_yaw)*cos(camera_pitch))*camera_distance
    camera.position=camera_target+offset
    camera.look_at(camera_target)
    camera.set_meta("director_orbit_target",camera_target)
    camera.make_current()

func _reset_view_from_toolbar() -> void:
    frame_all()
    if save_scene():_message("Editor view reset and saved. Shot camera unchanged.")

func frame_all():
    _editor_view_defaults()
    var bounds=AABB()
    var first=true
    for item in items:
        if not is_instance_valid(item.node):continue
        var b: AABB=item.node.global_transform*_mesh_bounds(item.node)
        if not b.position.is_finite() or not b.size.is_finite() or b.size.length()<.001:continue
        bounds=b if first else bounds.merge(b)
        first=false
    if not first:
        camera_target=bounds.get_center()
        # A bounding sphere fits even if the items are turned or tall.
        # Use the narrower visible stage dimension, not the entire viewport.
        var stage_rect=_edge_layout(get_viewport().get_visible_rect(),controls_expanded).stage
        var full_size=get_viewport().get_visible_rect().size
        var fraction=minf(stage_rect.size.x/full_size.x,stage_rect.size.y/full_size.y)
        var aspect=full_size.x/full_size.y
        var half_fov=deg_to_rad(camera.fov*.5)
        var fit_angle=atan(tan(half_fov)*minf(1.0,aspect)*maxf(.25,fraction))
        camera_distance=maxf(4.5,bounds.size.length()*.5/maxf(.05,sin(fit_angle))*1.1)
    _update_camera()
    if is_instance_valid(studio_room):studio_room.update_view()
    _message("Editor view reset. Shot camera unchanged.")

func _restore_editor_view(cam: Variant) -> void:
    # View state is optional, not project content. Recover old saved scenes
    # with broken/missing orbit fields instead of rejecting their poses.
    if not cam is Dictionary:
        frame_all()
        return
    var target=cam.get("target")
    if not target is Array or target.size()!=3:
        frame_all()
        return
    var values=[cam.get("yaw"),cam.get("pitch"),cam.get("distance"),cam.get("fov",39)]
    values.append_array(target)
    for v in values:
        if not (v is int or v is float) or not is_finite(float(v)):
            frame_all()
            return
    var restored_target=Vector3(target[0],target[1],target[2])
    if restored_target.abs().length()>200 or float(cam.distance)<2.0 or float(cam.distance)>180.0 or float(cam.fov if cam.has("fov") else 39)<10 or float(cam.get("fov",39))>120:
        frame_all()
        return
    camera_yaw=float(cam.yaw)
    camera_pitch=float(cam.pitch)
    camera_distance=float(cam.distance)
    camera_target=restored_target
    camera.fov=float(cam.get("fov",39))
    _update_camera()
    _ensure_editor_view_visible()

func _ensure_editor_view_visible() -> void:
    # Avoid a blank view on restore, while preserving close-up views where
    # the item's center may be outside the screen but its face/limb is not.
    if items.is_empty():return
    var viewport=get_viewport().get_visible_rect()
    for item in items:
        var bounds: AABB=item.node.global_transform*_mesh_bounds(item.node)
        if not bounds.position.is_finite() or not bounds.size.is_finite():continue
        if bounds.has_point(camera.global_position):return
        var rect=Rect2()
        var projected=false
        for i in range(8):
            var point=bounds.get_endpoint(i)
            if camera.is_position_behind(point):continue
            var pixel=camera.unproject_position(point)
            rect=rect.expand(pixel) if projected else Rect2(pixel,Vector2.ZERO)
            projected=true
        if projected and viewport.intersects(rect,true):return
    frame_all()

func _ground_at(screen: Vector2, height: float) -> Variant:
    var start=camera.project_ray_origin(screen)
    var ray=camera.project_ray_normal(screen)
    if abs(ray.y)<.0001:return null
    var t=(height-start.y)/ray.y
    return start+ray*t if t>0 else null

func _has_world_pin_dependency(item: Dictionary) -> bool:
    if not item.get("joint_pins",{}).is_empty():return true
    for actor in items:
        if actor.kind=="actor" and actor.get("support",{}).get("id")==item.get("id") and not actor.get("joint_pins",{}).is_empty():return true
    return false

func _update_touch_targets() -> void:
    if not is_instance_valid(touch_overlay):return
    var item=_find(selected_id)
    var rig=_rig(item) if not item.is_empty() else null
    var rows=[]
    var active=-1
    var label=""
    actor_move_handle=null
    if rig!=null and not render_preview:
        rig.force_update_all_bone_transforms()
        var selected=_selected_joint()
        if not selected.is_empty():active=selected.index
        var head=ContactPose.bone(rig,"Head")
        if head>=0 and not camera.is_position_behind(TouchPose.world(rig,head)):
            actor_move_handle=camera.unproject_position(TouchPose.world(rig,head))+Vector2(0,-28)
        for joint in TouchPose.major(rig):
            var p=TouchPose.world(rig,joint.index)
            if camera.is_position_behind(p):continue
            rows.append({"index":joint.index,"screen":camera.unproject_position(p),"locked":item.get("locked_joints",{}).has(rig.get_bone_name(joint.index))})
            if joint.index==active:label=joint.label
    var point: Variant=null
    if not drop_candidate.is_empty():
        var prop=_find(drop_candidate.id)
        if not prop.is_empty():point=camera.unproject_position(prop.node.to_global(drop_candidate.surface))
    touch_overlay.update_points(rows,active,label,point,actor_move_handle)

func _choose_joint(index: int) -> void:
    for menu_index in range(joint_menu.item_count):
        if int(joint_menu.get_item_metadata(menu_index))==index:
            joint_menu.select(menu_index)
            break
    _refresh_joint_controls()
    _update_touch_targets()

func _toggle_touch_pin(item: Dictionary,index: int) -> bool:
    var rig=_rig(item)
    if rig==null or index<0 or index>=rig.get_bone_count():return false
    var name=rig.get_bone_name(index)
    var locks=item.get("locked_joints",{}).duplicate(true)
    var pins=item.get("joint_pins",{}).duplicate(true)
    if locks.has(name):
        locks.erase(name)
        pins.erase(name)
        _message("Joint unlocked.")
    else:
        locks[name]=true
        pins[name]=TouchPose.pin(rig,index)
        _message("Joint pinned in place. Long press again to release.")
    item.locked_joints=locks
    item.joint_pins=pins
    _choose_joint(index)
    save_scene()
    return true

func _pick_touch_joint(item: Dictionary,screen: Vector2,limb: bool) -> Dictionary:
    var rig=_rig(item)
    if rig==null:return {}
    rig.force_update_all_bone_transforms()
    var result={}
    var best=19.0
    var depth=INF
    for entry in TouchPose.major(rig):
        var p=TouchPose.world(rig,entry.index)
        if camera.is_position_behind(p):continue
        var screen_point=camera.unproject_position(p)
        var distance=screen_point.distance_to(screen)
        var d=p.distance_to(camera.global_position)
        if distance<best-.25 or (absf(distance-best)<=.25 and d<depth):
            result={"index":entry.index,"mode":"joint"}
            best=distance;depth=d
    if not limb:return result
    # Double tapping any part of the limb selects its middle or endpoint,
    # not whichever unrelated finger or spine bone happens to be nearby.
    var segment_best=34.0
    var segment={}
    for side in ["Left","Right"]:
        for type in ["Arm","UpLeg"]:
            var upper=ContactPose.bone(rig,side+type)
            if upper<0:continue
            var c=TouchPose.chain(rig,upper)
            if c.is_empty():continue
            for part in ["mid","tip"]:
                var a=TouchPose.world(rig,c.upper if part=="mid" else c.lower)
                var b=TouchPose.world(rig,c.lower if part=="mid" else c.tip)
                if camera.is_position_behind(a) or camera.is_position_behind(b):continue
                var nearest=TouchPose.nearest_point_on_segment(screen,camera.unproject_position(a),camera.unproject_position(b))
                var d=nearest.distance_to(screen)
                if d<segment_best:
                    segment_best=d
                    segment={"index":c.lower if part=="mid" else c.tip,"mode":part}
    return segment if not segment.is_empty() else result

func _start_touch_pose(item: Dictionary,index: int,mode: String,screen: Vector2) -> bool:
    var rig=_rig(item)
    if rig==null:return false
    _choose_joint(index)
    pointer_joint=index
    var name=rig.get_bone_name(index)
    if item.get("locked_joints",{}).has(name):
        _message("Joint locked. Long press to unlock.")
        return true
    var chain=TouchPose.chain(rig,index)
    var target=index
    if mode=="joint" and not chain.is_empty():
        if index==chain.upper:target=chain.lower
        elif index==chain.lower:target=chain.tip
    var origin=TouchPose.world(rig,target)
    var depth=maxf(.05,(origin-camera.global_position).dot(-camera.global_basis.z))
    var pins=item.get("joint_pins",{}).duplicate(true)
    # A double-tapped leg automatically retains a planted opposite foot.
    # This is temporary for the gesture, not a new persistent user lock.
    if mode!="joint" and not chain.is_empty() and chain.leg:
        var other="Right" if chain.side=="Left" else "Left"
        var foot=ContactPose.bone(rig,other+"Foot")
        var toe=ContactPose.bone(rig,other+"ToeBase")
        if foot>=0 and toe>=0 and TouchPose.world(rig,toe).y<=.10 and TouchPose.world(rig,toe).y>=-.04:
            var key=rig.get_bone_name(foot)
            if not pins.has(key):pins[key]=TouchPose.pin(rig,foot)
    touch_pose_drag={"id":item.id,"instance":item.node.get_instance_id(),"index":index,"mode":mode,"chain":chain,"origin":origin,"depth":depth,"screen":screen,"bones":_bone_snapshot(item),"transform":item.node.global_transform,"pins":pins}
    dragging_joint=true
    _message("Drag limb to pose." if mode!="joint" else "Drag joint to pose. Long press to lock.")
    return true

func _try_begin_joint_drag(screen_position: Vector2,limb: bool=false) -> bool:
    var item=_find(selected_id)
    if item.is_empty() or item.kind!="actor":return false
    var found=_pick_touch_joint(item,screen_position,limb)
    return false if found.is_empty() else _start_touch_pose(item,found.index,found.mode,screen_position)

func _touch_pose_attempt(item: Dictionary,context: Dictionary,goal: Vector3,delta: Vector2) -> bool:
    var rig=_rig(item)
    _apply_bones(item,context.bones)
    item.node.global_transform=context.transform
    rig.force_update_all_bone_transforms()
    var index: int=context.index
    var c: Dictionary=context.chain
    var locks=item.get("locked_joints",{})
    var pins: Dictionary=context.pins
    if TouchPose.locked(rig,index,locks):return false
    var local=rig.to_local(goal)
    var changed=false
    if context.mode=="mid" and not c.is_empty():
        if c.leg:
            goal.y=maxf(goal.y,.05)
            local=rig.to_local(goal)
            # Lower the body only as needed to reach a knee target. Restore
            # the opposite planted foot with IK rather than sliding it.
            var hip=TouchPose.position(rig,c.upper)
            var length=hip.distance_to(TouchPose.position(rig,c.lower))
            if local.distance_to(hip)>length+.001 and not ContactPose.locked_support(item.get("support",{})):
                var shift=local-hip
                var needed=shift.normalized()*(shift.length()-length)
                var world_shift=rig.global_basis*needed
                if world_shift.length()>.70:world_shift=world_shift.normalized()*.70
                item.node.global_position+=world_shift
                rig.force_update_all_bone_transforms()
                local=rig.to_local(goal)
        var tip_name=rig.get_bone_name(c.tip)
        if pins.has(tip_name):
            changed=TouchPose.solve_tip(rig,c,rig.to_local(ContactPose.point(pins[tip_name].position)),locks,local)
        else:
            changed=TouchPose.aim_upper(rig,c,local,locks)
            if c.leg and changed and goal.y<.10 and TouchPose.world(rig,c.tip).y<.04:
                var knee=TouchPose.position(rig,c.lower)
                TouchPose.aim_lower(rig,c,knee+Vector3(0,0,-1),locks)
    elif context.mode=="tip" and not c.is_empty():
        changed=TouchPose.solve_tip(rig,c,local,locks)
    elif not c.is_empty() and index==c.upper:
        changed=TouchPose.aim_upper(rig,c,local,locks)
    elif not c.is_empty() and index==c.lower:
        changed=TouchPose.aim_lower(rig,c,local,locks)
    else:
        # Signed, camera-relative joint rotation for spine/head/wrists and
        # ankles where there is no two-segment endpoint.
        var base: Quaternion=rig.get_bone_pose_rotation(index)
        var parent=rig.get_bone_parent(index)
        var parent_world=rig.global_basis.orthonormalized()
        if parent>=0:parent_world=(parent_world*rig.get_bone_global_pose(parent).basis).orthonormalized()
        var x_axis=parent_world.inverse()*camera.global_basis.x
        var y_axis=parent_world.inverse()*camera.global_basis.y
        # Spine controls flex the selected vertebral segment; never rotate
        # the actor root or use camera orbit as a substitute for torso bend.
        # Twist is deliberately narrower than flexion to avoid spinning.
        var spine_joint=rig.get_bone_name(index).to_lower().contains("spine")
        var yaw_limit=.35 if spine_joint else 1.25
        var pitch_limit=.85 if spine_joint else 1.25
        var offset=Quaternion(y_axis.normalized(),clampf(-delta.x*.006,-yaw_limit,yaw_limit))*Quaternion(x_axis.normalized(),clampf(-delta.y*.008,-pitch_limit,pitch_limit))
        var desired=(offset*base).normalized()
        if spine_joint:
            desired=TouchPose.constrained_spine(rig.get_bone_name(index),desired)
        else:
            var rest=rig.get_bone_rest(index).basis.orthonormalized().get_rotation_quaternion()
            var angle=rest.angle_to(desired)
            if angle>deg_to_rad(100):desired=rest.slerp(desired,deg_to_rad(100)/angle)
        rig.set_bone_pose_rotation(index,desired)
        rig.force_update_all_bone_transforms()
        changed=true
    if not changed or not TouchPose.reconcile(rig,locks,pins):return false
    # A persistent explicit rotation lock not associated with a world pin
    # must remain byte-for-byte unchanged in local pose.
    for name in locks:
        if item.get("joint_pins",{}).has(name):continue
        var bone=rig.find_bone(name)
        if bone<0 or not context.bones.has(name):continue
        var b=context.bones[name]
        if not rig.get_bone_pose_rotation(bone).is_equal_approx(Quaternion(b[0],b[1],b[2],b[3])):return false
    _sync_contacts()
    if not TouchPose.pins_match(rig,pins):return false
    return true

func _drag_touch_pose(screen: Vector2) -> bool:
    var context=touch_pose_drag
    if context.is_empty():return false
    var item=_find(context.id)
    if item.is_empty() or item.node.get_instance_id()!=context.instance:return false
    var delta=screen-context.screen
    var offset=camera.project_position(screen,context.depth)-camera.project_position(context.screen,context.depth)
    var goal: Vector3=context.origin+offset
    var previous_bones=_bone_snapshot(item)
    var previous_transform: Transform3D=item.node.global_transform
    if not _touch_pose_attempt(item,context,goal,delta):
        # Stop at the closest feasible pose. Do not drag a pinned contact.
        var low=0.0
        var high=1.0
        var best={}
        var best_transform: Transform3D=context.transform
        for _pass in range(7):
            var factor=(low+high)*.5
            if _touch_pose_attempt(item,context,context.origin.lerp(goal,factor),delta*factor):
                best=_bone_snapshot(item)
                best_transform=item.node.global_transform
                low=factor
            else:high=factor
        item.node.global_transform=best_transform if not best.is_empty() else previous_transform
        _apply_bones(item,best if not best.is_empty() else previous_bones)
        _sync_contacts()
        _message("Movement limited by joint range or pinned contact.")
    _refresh_joint_controls()
    _update_touch_targets()
    return true

func _surface_drop_target(screen: Vector2,actor_id: String,unknown: bool=false) -> Dictionary:
    var ray_origin=camera.project_ray_origin(screen)
    var ray_dir=camera.project_ray_normal(screen)
    var best={}
    var depth=INF
    for prop in items:
        if prop.kind!="prop" or prop.id==actor_id or ContactPose.bound(prop):continue
        var marker=ContactPose.support_surface(prop)
        if marker.is_empty():continue
        var normal=(prop.node.global_basis.orthonormalized()*Basis(ContactPose.rotation(marker.rotation))).y.normalized()
        var plane=Plane(normal,prop.node.to_global(ContactPose.point(marker.surface)))
        var hit=plane.intersects_ray(ray_origin,ray_dir)
        if hit==null:continue
        var local=prop.node.to_local(hit)
        var shifted=marker.duplicate(true)
        shifted.surface=ContactPose.point_array(local)
        if not _mesh_bounds(prop.node).grow(.04).has_point(local) or not _support_surface_matches(prop.node,shifted):continue
        var d=ray_origin.distance_to(hit)
        if d<depth:
            depth=d
            best={"id":prop.id,"surface":local}
    if not best.is_empty() or not unknown:return best
    # An unmarked imported object needs an explicit seated/lying choice,
    # derived from an upward-facing actual triangle beneath the drop.
    for prop in items:
        if prop.kind!="prop" or prop.preset not in ContactPose.CUSTOM_SUPPORTS or prop.has("support_marker") or ContactPose.bound(prop):continue
        for mesh in prop.node.find_children("*","MeshInstance3D",true,false):
            if mesh.mesh==null:continue
            var faces=mesh.mesh.get_faces()
            for k in range(0,faces.size()-2,3):
                var a=mesh.to_global(faces[k]);var b=mesh.to_global(faces[k+1]);var c=mesh.to_global(faces[k+2])
                var n=(b-a).cross(c-a).normalized()
                if absf(n.dot(Vector3.UP))<.8:continue
                var hit=Geometry3D.ray_intersects_triangle(ray_origin,ray_dir,a,b,c)
                if hit==null or ray_origin.distance_to(hit)>=depth:continue
                depth=ray_origin.distance_to(hit)
                var up=prop.node.global_basis.orthonormalized().inverse()*Vector3.UP
                var orientation=Quaternion(Vector3.UP,up.normalized())
                best={"id":prop.id,"surface":prop.node.to_local(hit),"new_marker":[orientation.x,orientation.y,orientation.z,orientation.w]}
    return best

func place_actor_on_surface(actor_id: String,prop_id: String,surface: Vector3) -> bool:
    var actor=_find(actor_id)
    var prop=_find(prop_id)
    if actor.is_empty() or actor.kind!="actor" or prop.is_empty() or not actor.get("joint_pins",{}).is_empty():return false
    var marker=ContactPose.support_surface(prop)
    if marker.is_empty():return false
    var offset=surface-ContactPose.point(marker.surface)
    if absf(offset.dot(Basis(ContactPose.rotation(marker.rotation)).y))>.002:return false
    var shifted=marker.duplicate(true)
    shifted.surface=ContactPose.point_array(surface)
    if not _mesh_bounds(prop.node).grow(.03).has_point(surface) or not _support_surface_matches(prop.node,shifted):return false
    var existing=actor.get("support",{})
    # On the same support, retain the artist's exact authored pose and
    # change only the pelvis contact location within the actual surface.
    if not ContactPose.locked_support(existing) or existing.id!=prop_id or existing.mode!=marker.mode:
        if not pose_on_support(actor_id,prop_id):return false
    actor.support.anchor=ContactPose.point_array(ContactPose.marker_anchor(marker)+offset)
    actor.support.surface_offset=ContactPose.point_array(offset)
    _sync_contacts()
    _select(actor_id)
    return true

# Dropping a handheld object near a palm establishes a persistent grip.
# Choose the nearest unoccupied hand, using the actual prop-local contact.
func _try_drop_hand_grip(prop_id: String,screen: Variant=null) -> bool:
    var prop=_find(prop_id)
    if prop.get("kind")!="prop" or prop.preset not in ContactPose.HANDHELD or ContactPose.bound(prop):return false
    if _support_marker_in_use(prop_id) or _has_world_pin_dependency(prop):return false
    var setup=_hand_setup(prop)
    var anchor=ContactPose.point(setup.anchor)
    var best=1.0
    var best_actor=""
    var best_side=""
    for actor in items:
        if actor.kind!="actor":continue
        for side in ContactPose.HANDS:
            var hand=ContactPose.hand_marker(_rig(actor),side)
            if hand.is_empty():continue
            var occupied=false
            for other in items:
                if other.id!=prop_id and other.has("grip") and ContactPose.hand_used(other.grip,actor.id,side):occupied=true;break
            if occupied:continue
            var distance=prop.node.to_global(anchor).distance_to(hand.transform.origin)/.16
            if screen is Vector2 and not camera.is_position_behind(hand.transform.origin):
                distance=minf(distance,camera.unproject_position(hand.transform.origin).distance_to(screen)/26.0)
            if distance<best:best=distance;best_actor=actor.id;best_side=side
    if best_actor.is_empty():return false
    if not attach_hand_grip(best_actor,prop_id,best_side,setup.anchor,setup.rotation if prop.has("interaction") else []):return false
    _message("Object attached to "+best_side+" hand. Use Release hand grip to detach.")
    return true

# Keep prop placement touch-first. Reuse verified surface triangles;
# never snap to the center of another object's bounding box.
func _drop_prop_on_surface(id: String,screen: Vector2) -> bool:
    var item=_find(id)
    if item.get("kind")!="prop" or item.preset not in ContactPose.HANDHELD or ContactPose.bound(item) or _support_marker_in_use(id) or _has_world_pin_dependency(item):return false
    var target=_surface_drop_target(screen,id,true)
    if target.is_empty():return false
    var support=_find(target.id)
    if support.is_empty():return false
    var marker=ContactPose.support_surface(support)
    var rotation=target.get("new_marker",marker.get("rotation",[]))
    if not ContactPose.valid_rotation(rotation):return false
    var normal=(support.node.global_basis.orthonormalized()*Basis(ContactPose.rotation(rotation))).y.normalized()
    if normal.dot(Vector3.UP)<.95:return false
    var hit: Vector3=support.node.to_global(target.surface)
    var bounds: AABB=item.node.global_transform*_mesh_bounds(item.node)
    if not bounds.position.is_finite() or not bounds.size.is_finite():return false
    var bottom_center=Vector3(bounds.get_center().x,bounds.position.y,bounds.get_center().z)
    move_item(id,item.node.position+hit-bottom_center+Vector3.UP*.002)
    _message("Placed "+item.label+" on "+support.label+".")
    return true

func _confirm_imported_drop(actor_id: String,target: Dictionary) -> void:
    var menu=PopupMenu.new()
    menu.name="ImportedSurfaceDrop"
    add_child(menu)
    menu.add_item("Sit on this surface",0)
    menu.add_item("Lie on this surface",1)
    menu.add_item("Cancel",2)
    var project=project_id
    menu.id_pressed.connect(func(choice: int):
        if choice not in [0,1] or project_id!=project:return
        var actor=_find(actor_id)
        if actor.is_empty() or not actor.get("joint_pins",{}).is_empty():
            _message("Release pinned joints before placing the mannequin on another surface.")
            return
        var marker={"mode":"seated" if choice==0 else "lying","surface":ContactPose.point_array(target.surface),"rotation":target.new_marker,"clearance":.10}
        if set_support_marker(target.id,marker) and place_actor_on_surface(actor_id,target.id,target.surface):
            save_scene()
            _message("Mannequin placed on the imported surface.")
        else:_message("Cannot place the mannequin there. Release pins or choose a usable surface.")
    )
    menu.popup_hide.connect(menu.queue_free)
    menu.popup_centered()

func _stage_touch(screen: Vector2) -> bool:
    if is_instance_valid(top_panel) and top_panel.visible and top_panel.get_global_rect().has_point(screen):return false
    if is_instance_valid(bottom_panel) and bottom_panel.visible and bottom_panel.get_global_rect().has_point(screen):return false
    if is_instance_valid(render_preview_panel) and render_preview_panel.visible and render_preview_panel.get_global_rect().has_point(screen):return false
    return true

func _pointer_begin(screen: Vector2,double_tap: bool=false) -> void:
    pointer_start=screen
    pointer_started_at=Time.get_ticks_msec()
    pointer_moved=false
    pointer_joint=-1
    drop_candidate={}
    drag_actor_id=""
    floor_drag={}
    var selected=_find(selected_id)
    if actor_move_handle is Vector2 and actor_move_handle.distance_to(screen)<18 and selected.get("kind")=="actor":
        drag_actor_id=selected.id
        _start_floor_drag(selected,screen)
        return
    var from=camera.project_ray_origin(screen)
    var to=from+camera.project_ray_normal(screen)*100
    var hit=get_world_3d().direct_space_state.intersect_ray(PhysicsRayQueryParameters3D.create(from,to))
    if hit.has("collider") and hit.collider.has_meta("director_camera_marker"):
        _set_render_camera_selected(true)
        var camera_ground=_ground_at(screen,render_camera.position.y)
        if camera_ground!=null:
            drag_offset=render_camera.position-camera_ground
            dragging_render_camera=true
        return
    if _try_begin_joint_drag(screen,double_tap):return
    if hit.has("collider") and hit.collider.has_meta("director_id"):
        _select(str(hit.collider.get_meta("director_id")))
        if controls_expanded:_show_panel(false)
        var q=_find(selected_id)
        if q.kind=="actor":
            if _try_begin_joint_drag(screen,double_tap):return
            drag_actor_id=q.id
        _start_floor_drag(q,screen)
    else:
        _set_render_camera_selected(false)
        orbiting=true

# Fixed, camera-relative metres per screen pixel for each gesture. A ray
# intersecting the floor near the horizon can otherwise jump many metres.
func _start_floor_drag(item: Dictionary,screen: Vector2) -> void:
    var right: Vector3=camera.global_basis.x
    right.y=0
    right=right.normalized()
    var forward: Vector3=-camera.global_basis.z
    forward.y=0
    forward=forward.normalized()
    if forward.length_squared()<.001:forward=Vector3.UP.cross(right)
    var depth=maxf(.5,camera.global_position.distance_to(item.node.global_position))
    var height=maxf(1.0,get_viewport().get_visible_rect().size.y)
    var gain=clampf(.70*depth*tan(deg_to_rad(camera.fov*.5))/height,.0005,.009)
    # Keep depth movement slower than lateral movement on shallow camera angles.
    # The former .025 cap made imported props jump several metres per swipe.
    var depth_gain=minf(gain*.75,.006)
    floor_drag={"id":item.id,"instance":item.node.get_instance_id(),"screen":screen,"position":item.node.position,"right":right,"forward":forward,"gain":gain,"depth_gain":depth_gain}
    moving=true

func _check_long_press() -> void:
    if pointer_joint<0 or pointer_moved or pointer_started_at<=0 or pinch_distance>0 or capturing or guide_batch_active:return
    if Time.get_ticks_msec()-pointer_started_at<550:return
    var item=_find(selected_id)
    if not item.is_empty() and item.kind=="actor":_toggle_touch_pin(item,pointer_joint)
    pointer_started_at=0
    dragging_joint=false
    touch_pose_drag={}

func _pointer_move(screen: Vector2,relative: Vector2) -> void:
    if screen.distance_to(pointer_start)>7:pointer_moved=true
    if not pointer_moved:return
    if dragging_joint:
        _drag_touch_pose(screen)
    elif dragging_render_camera:
        var camera_ground=_ground_at(screen,render_camera.position.y)
        if camera_ground!=null:
            render_camera.position=camera_ground+drag_offset
            _sync_render_camera_marker()
    elif moving:
        var q=_find(floor_drag.get("id",""))
        if q.is_empty() or q.node.get_instance_id()!=floor_drag.get("instance",0):return
        if not drag_actor_id.is_empty():
            drop_candidate=_surface_drop_target(screen,drag_actor_id)
            # Supported mannequins stay attached while the drop preview
            # moves across their surface; independent floor moves are live.
            if ContactPose.locked_support(q.get("support",{})):return
        var delta: Vector2=screen-floor_drag.screen
        var next_position: Vector3=floor_drag.position+floor_drag.right*delta.x*floor_drag.gain-floor_drag.forward*delta.y*floor_drag.depth_gain
        move_item(q.id,next_position,false)
    elif orbiting:
        camera_yaw-=relative.x*.008
        camera_pitch+=relative.y*.008
        _update_camera()

func _pointer_end(screen: Vector2,allow_drop: bool=true) -> void:
    if allow_drop and pointer_moved and not drag_actor_id.is_empty():
        drop_candidate=_surface_drop_target(screen,drag_actor_id,true)
        if not drop_candidate.is_empty():
            if drop_candidate.has("new_marker"):
                _confirm_imported_drop(drag_actor_id,drop_candidate.duplicate(true))
            elif place_actor_on_surface(drag_actor_id,drop_candidate.id,drop_candidate.surface):
                _message("Mannequin placed on the surface. Drag its body to reposition.")
            else:_message("Surface placement blocked by a pinned contact.")
    if allow_drop and pointer_moved and moving and drag_actor_id.is_empty():
        if not _try_drop_wearable(selected_id,screen) and not _try_drop_hand_grip(selected_id,screen):_drop_prop_on_surface(selected_id,screen)
    if allow_drop and not pointer_moved and pointer_started_at>0:
        last_tap_time=Time.get_ticks_msec()
        last_tap_position=screen
    if pointer_moved and (dragging_joint or moving or dragging_render_camera):save_scene()
    moving=false
    orbiting=false
    dragging_render_camera=false
    dragging_joint=false
    touch_pose_drag={}
    pointer_joint=-1
    pointer_started_at=0
    pointer_moved=false
    drag_actor_id=""
    floor_drag={}
    drop_candidate={}
    _update_touch_targets()

func _input(event):
    if capturing or guide_batch_active:
        get_viewport().set_input_as_handled()
        return
    # A drag beginning in the stage belongs to that gesture until its
    # finger is lifted, even if it crosses an edge control or preview.
    if (event is InputEventScreenDrag or (event is InputEventScreenTouch and not event.pressed)) and touch_points.has(event.index):
        _unhandled_input(event)

func _unhandled_input(event):
    if capturing or guide_batch_active:return
    if event is InputEventScreenTouch:
        if event.pressed:
            if not _stage_touch(event.position):return
            touch_points[event.index]=event.position
            if touch_points.size()==1:
                primary_touch=event.index
                var repeated=event.double_tap or (Time.get_ticks_msec()-last_tap_time<350 and event.position.distance_to(last_tap_position)<32)
                _pointer_begin(event.position,repeated)
            elif touch_points.size()==2:
                # Lock the gesture to the item touched by the FIRST finger.
                # Pinching empty stage still zooms/pans the editor.
                var item=_find(selected_id)
                var object_gesture=moving and item.get("kind")=="prop"
                _pointer_end(event.position,false)
                pinch_indices.assign(touch_points.keys())
                var a: Vector2=touch_points[pinch_indices[0]]
                var b: Vector2=touch_points[pinch_indices[1]]
                pinch_distance=maxf(1.0,a.distance_to(b))
                pinch_camera_distance=camera_distance
                pinch_start_angle=(b-a).angle()
                pinch_center=(a+b)*.5
                pinch_changed=false
                pinch_item_id=item.id if object_gesture else ""
                pinch_item_instance=item.node.get_instance_id() if object_gesture else 0
                if object_gesture:
                    pinch_item_scale=item.node.scale.x
                    pinch_item_turn=item.node.rotation.y
        elif touch_points.has(event.index):
            touch_points.erase(event.index)
            if pinch_distance>0:
                if touch_points.is_empty():
                    if pinch_changed and not pinch_item_id.is_empty():save_scene()
                    pinch_distance=0
                    pinch_item_id=""
                    pinch_indices.clear()
                    primary_touch=-1
            elif event.index==primary_touch:
                _pointer_end(event.position,not event.canceled)
                primary_touch=-1
        get_viewport().set_input_as_handled()
        return
    if event is InputEventScreenDrag:
        if not touch_points.has(event.index):return
        touch_points[event.index]=event.position
        if pinch_distance>0 and pinch_indices.size()==2 and touch_points.has(pinch_indices[0]) and touch_points.has(pinch_indices[1]):
            var a: Vector2=touch_points[pinch_indices[0]]
            var b: Vector2=touch_points[pinch_indices[1]]
            var distance=maxf(1.0,a.distance_to(b))
            var center=(a+b)*.5
            if not pinch_item_id.is_empty():
                var item=_find(pinch_item_id)
                if not item.is_empty() and item.node.get_instance_id()==pinch_item_instance and not _has_world_pin_dependency(item) and not ContactPose.bound(item):
                    var old_bounds: AABB=item.node.global_transform*_mesh_bounds(item.node)
                    item.node.scale=Vector3.ONE*clampf(pinch_item_scale*distance/pinch_distance,MIN_PROP_SCALE,MAX_ITEM_SCALE)
                    item.node.rotation.y=pinch_item_turn+wrapf((b-a).angle()-pinch_start_angle,-PI,PI)
                    if absf(old_bounds.position.y)<.01:_ground_prop(item)
                    _sync_contacts()
                    _select(item.id)
                    pinch_changed=true
            else:
                camera_distance=pinch_camera_distance*pinch_distance/distance
                _update_camera()
                # Pan in the camera image plane using the center motion.
                var pan=camera.project_position(pinch_center,camera_distance)-camera.project_position(center,camera_distance)
                camera_target+=pan
                pinch_center=center
                _update_camera()
        elif pinch_distance==0 and event.index==primary_touch:
            _pointer_move(event.position,event.relative)
        get_viewport().set_input_as_handled()
        return
    # Android mouse emulation is retained for the existing GUI buttons.
    # Ignore emulated copies here so a touch never changes the scene twice.
    if event.device==InputEvent.DEVICE_ID_EMULATION:return
    if event is InputEventMouseButton:
        if event.button_index==MOUSE_BUTTON_WHEEL_UP and event.pressed:camera_distance-=.4;_update_camera()
        elif event.button_index==MOUSE_BUTTON_WHEEL_DOWN and event.pressed:camera_distance+=.4;_update_camera()
        elif event.button_index==MOUSE_BUTTON_LEFT:
            if event.pressed:_pointer_begin(event.position,event.double_click)
            else:_pointer_end(event.position)
    elif event is InputEventMouseMotion:_pointer_move(event.position,event.relative)

func snapshot() -> Dictionary:
    _update_tracking()
    var rows=[]
    for i in items:
        var p=i.node.position
        rows.append({"id":i.id,"kind":i.kind,"preset":i.preset,"label":i.label,
            "position":[p.x,p.y,p.z],"rotation":[i.node.rotation_degrees.x,i.node.rotation_degrees.y,i.node.rotation_degrees.z],"scale":i.node.scale.x,"subject":i.get("subject",""),"reference":i.get("reference",""),"asset":i.get("asset",""),"bones":_bone_snapshot(i),"locked_joints":i.get("locked_joints",{}),"support":i.get("support",{}).duplicate(true)})
        if i.kind=="actor" and i.has("joint_pins") and not i.joint_pins.is_empty():rows.back()["joint_pins"]=i.joint_pins.duplicate(true)
        if i.kind=="actor" and i.has("face"):rows.back()["face"]=i.face.duplicate(true)
        if i.kind=="actor" and i.has("photo_points"):rows.back()["photo_points"]=i.photo_points.duplicate()
        if i.has("photo_views"):rows.back()["photo_views"]=i.photo_views.duplicate(true)
        if i.kind=="actor" and i.has("scan_asset"):rows.back()["scan_asset"]=i.scan_asset
        if i.kind=="actor" and i.has("wardrobe"):rows.back()["wardrobe"]=i.wardrobe.duplicate(true)
        if i.kind=="actor" and i.get("wardrobe_from_prompt",false):rows.back()["wardrobe_from_prompt"]=true
        if i.kind=="actor" and i.has("appearance_fit"):rows.back()["appearance_fit"]=i.appearance_fit.duplicate(true)
        if i.kind=="actor" and i.has("appearance_mode"):rows.back()["appearance_mode"]=i.appearance_mode
        if i.kind=="actor" and i.has("manual_face_fit"):rows.back()["manual_face_fit"]=i.manual_face_fit
        if i.kind=="prop" and i.has("photo_prop"):rows.back()["photo_prop"]=i.photo_prop.duplicate(true)
        if i.kind=="prop" and i.has("grip"):rows.back()["grip"]=i.grip.duplicate(true)
        if i.kind=="prop" and i.has("support_marker"):rows.back()["support_marker"]=i.support_marker.duplicate(true)
        if i.kind=="prop":
            for field in ContactPose.OBJECT_FIELDS:
                if i.has(field):rows.back()[field]=i[field].duplicate(true)
    var scene={"schema":1,"items":rows,"next_id":next_id,"selected":selected_id,"background":background_path,"camera":{"yaw":camera_yaw,"pitch":camera_pitch,"distance":camera_distance,"target":[camera_target.x,camera_target.y,camera_target.z],"fov":camera.fov},"shot_camera":{"position":[render_camera.position.x,render_camera.position.y,render_camera.position.z],"rotation":[render_camera.rotation_degrees.x,render_camera.rotation_degrees.y,render_camera.rotation_degrees.z],"fov":render_camera.fov}}
    scene.studio=studio_options.duplicate(true)
    if not tracked_subjects.is_empty():scene.shot_camera.track=tracked_subjects.duplicate()
    return scene

func restore_snapshot(data: Dictionary, restore_editor_view: bool=true) -> bool:
    if data.get("schema",0)!=1 or not FacePose.valid_scene(data) or not ContactPose.valid_scene(data) or not Appearance.valid_scene(data) or not Timeline.valid_shot_camera(data) or not Studio.valid_scene(data) or data.items.size()>MAX_ITEMS:return false
    var ids={}
    for row in data.items:
        if not row is Dictionary:return false
        var id=str(row.get("id",""));var kind=str(row.get("kind","")); var preset=str(row.get("preset",""))
        if id.is_empty() or ids.has(id) or not row.get("label") is String or not row.get("position") is Array or row.position.size()!=3:return false
        if (kind=="actor" and not PRESETS.values().has(preset)) or (kind=="prop" and not PROP_NAMES.has(preset) and preset not in ContactPose.CUSTOM_SUPPORTS) or not ["actor","prop"].has(kind):return false
        for v in row.position:
            if not v is float and not v is int:return false
            if not is_finite(float(v)) or abs(float(v))>100:return false
        var scale=float(row.get("scale",1))
        var angles=row.get("rotation",[0,row.get("rotation_y",0),0])
        if not angles is Array or angles.size()!=3:return false
        for a in angles:
            if (not a is int and not a is float) or not is_finite(float(a)):return false
        if not is_finite(scale) or scale<(MIN_PROP_SCALE if kind=="prop" else MIN_ACTOR_SCALE) or scale>MAX_ITEM_SCALE:return false
        if preset=="Custom" and not FileAccess.file_exists(row.get("asset","")):return false
        if preset==PhotoProp.PRESET and PhotoProp.load_image(row.get("asset",""))==null:return false
        if row.get("reference","")!="" and not FileAccess.file_exists(row.reference):return false
        for path in row.get("photo_views",{}).values():
            if not FileAccess.file_exists(path):return false
        if kind=="actor" and row.get("asset","")!="" and not PhotoCharacter.valid_atlas(Image.load_from_file(row.asset)):return false
        if row.has("scan_asset") and _scan_data(row.scan_asset,preset).is_empty():return false
        if not row.get("bones",{}) is Dictionary:return false
        if not row.get("locked_joints",{}) is Dictionary:return false
        ids[id]=true
    # Validate the photo before replacing any objects in the current scene.
    var restored_background: String=data.get("background","")
    var background_image: Image=null
    if not restored_background.is_empty():
        background_image=_read_background_image(restored_background)
        if background_image==null:return false
    for i in items:
        i.node.get_parent().remove_child(i.node)
        i.node.queue_free()
    items.clear()
    for row in data.items:
        var pos=Vector3(row.position[0],row.position[1],row.position[2])
        var id=add_actor(row.preset,pos,row.id,row.label) if row.kind=="actor" else add_prop(row.preset,pos,row.id,row.label,row.get("asset",""),row.get("photo_prop",{}))
        if id.is_empty():return false
        var q=_find(id)
        var angles=row.get("rotation",[0,row.get("rotation_y",0),0])
        q.node.rotation_degrees=Vector3(angles[0],angles[1],angles[2]);q.node.scale=Vector3.ONE*float(row.get("scale",1))
        q["subject"]=row.get("subject","");q["reference"]=row.get("reference","");q["support"]=row.get("support",{}).duplicate(true);q["locked_joints"]=row.get("locked_joints",{})
        _apply_bones(q,row.get("bones",{}))
        if row.has("joint_pins"):q.joint_pins=row.joint_pins.duplicate(true)
        if row.has("face"):_set_actor_face(q,row.face)
        if row.has("photo_views"):q.photo_views=row.photo_views.duplicate(true)
        if q.kind=="actor":
            q["asset"]=row.get("asset","")
            if row.has("appearance_fit"):q.appearance_fit=row.appearance_fit.duplicate(true)
            if row.has("appearance_mode"):q.appearance_mode=row.appearance_mode
            if row.has("manual_face_fit"):q.manual_face_fit=row.manual_face_fit
            if row.has("scan_asset"):q.scan_asset=row.scan_asset
            if row.has("photo_points"):_restore_photo_points(q,row.photo_points)
            _set_actor_wardrobe(id,row.get("wardrobe",{}),row.get("wardrobe_from_prompt",false))
        if row.has("grip"):q.grip=row.grip.duplicate(true)
        if row.has("support_marker"):q.support_marker=row.support_marker.duplicate(true)
        if q.kind=="prop":
            for field in ContactPose.OBJECT_FIELDS:
                if row.has(field):q[field]=row[field].duplicate(true)
            _apply_prop_style(q)
    _refresh_items()
    _sync_contacts()
    next_id=max(next_id,int(data.get("next_id",next_id)))
    for i in items:
        if i.id.begins_with("item_") and i.id.substr(5).is_valid_int():
            next_id=max(next_id,int(i.id.substr(5))+1)
    _apply_background(restored_background,background_image,data.get("studio",Studio.defaults(not restored_background.is_empty())))
    if restore_editor_view:_restore_editor_view(data.get("camera",{}))
    else:
        _update_camera()
        _ensure_editor_view_visible()
    # Validate before replacing the editable scene. Legacy scenes lacking a
    # shot camera get a deterministic default instead of inheriting the
    # previous shot's position/FOV.
    if data.has("shot_camera"):
        var shot_cam=data.shot_camera
        tracked_subjects=shot_cam.get("track",[]).duplicate()
        render_camera.position=Vector3(shot_cam.position[0],shot_cam.position[1],shot_cam.position[2])
        render_camera.rotation_degrees=Vector3(shot_cam.rotation[0],shot_cam.rotation[1],shot_cam.rotation[2])
        render_camera.fov=float(shot_cam.fov)
    else:_reset_shot_camera()
    _sync_render_camera_marker()
    _refresh_shot_camera_fields()
    _select(str(data.get("selected","")))
    return true

func save_scene() -> bool:
    if staging_movement:return true
    _commit_fields()
    var payload=JSON.stringify({"schema":3,"project_id":project_id,"scene":snapshot(),"timeline":timeline.to_dict(),"soundtrack":soundtrack_path}, "  ")
    var tmp=SAVE_FILE+".tmp"
    var f=FileAccess.open(tmp,FileAccess.WRITE)
    if f==null:_message("Unable to save project");return false
    f.store_string(payload)
    f.flush()
    f.close()
    if FileAccess.get_file_as_string(tmp)!=payload:
        _message("Project save verification failed")
        return false
    var destination=ProjectSettings.globalize_path(SAVE_FILE)
    var temp_path=ProjectSettings.globalize_path(tmp)
    var backup=destination+".bak"
    if FileAccess.file_exists(SAVE_FILE):
        # A damaged latest-save file must not overwrite a usable backup.
        if not _read_saved_project(SAVE_FILE).is_empty():
            if DirAccess.copy_absolute(destination,backup)!=OK:
                _message("Could not preserve latest-project backup; save aborted")
                return false
    var err=DirAccess.rename_absolute(temp_path,destination)
    if err!=OK:
        _message("Unable to commit project save; backup retained")
        return false
    # Keep an independent recovery copy for each project, rather than relying
    # solely on the most-recent-project slot shared by all projects.
    var project_path=_project_save_path()
    var project_tmp=project_path+".tmp"
    var project_file=FileAccess.open(project_tmp,FileAccess.WRITE)
    if project_file==null:
        _message("Latest project saved, but per-project recovery copy failed")
        return false
    project_file.store_string(payload)
    project_file.flush()
    project_file.close()
    if FileAccess.get_file_as_string(project_tmp)!=payload:
        _message("Latest project saved, but per-project recovery copy failed")
        return false
    var project_destination=ProjectSettings.globalize_path(project_path)
    if FileAccess.file_exists(project_path):
        # Retain the last known-good recovery file if the current copy is corrupt.
        if not _read_saved_project(project_path).is_empty():
            if DirAccess.copy_absolute(project_destination,project_destination+".bak")!=OK:
                _message("Latest project saved, but per-project backup failed")
                return false
    if DirAccess.rename_absolute(ProjectSettings.globalize_path(project_tmp),project_destination)!=OK:
        _message("Latest project saved, but per-project recovery copy failed")
        return false
    _message("Project saved with independent recovery copy and backup")
    return true

func _read_saved_project(path: String) -> Dictionary:
    if not FileAccess.file_exists(path):return {}
    var data=JSON.parse_string(FileAccess.get_file_as_string(path))
    if not data is Dictionary or data.get("schema")!=3:return {}
    if not data.get("scene") is Dictionary or not data.get("timeline") is Dictionary:return {}
    var candidate=Timeline.new()
    if not candidate.from_dict(data.timeline):return {}
    return data

func _native_picker_busy() -> bool:
    return android_save_pending or not android_pick_role.is_empty()

func _native_picker_available() -> bool:
    # Godot 4.4's Android JNISingleton registers Java methods in its own
    # callp map, not ClassDB. Object.has_method() returns false even when
    # the native methods are callable. The registered picker signals are
    # the compatibility contract; never probe Java methods with has_method.
    if not is_instance_valid(wifi_direct):return false
    for callback in ["android_file_selected","android_file_cancelled","android_file_saved","android_file_error"]:
        if not wifi_direct.has_signal(callback):return false
    return true

func _native_save_file(path: String, filename: String) -> bool:
    if _native_picker_busy():
        _message("Finish or cancel the active file selection first.")
        return false
    if not _native_picker_available():
        _message("Native Android file picker unavailable. Local recovery copy retained.")
        return false
    android_save_pending=true
    wifi_direct.save_android_file(ProjectSettings.globalize_path(path),filename)
    return true

func _save_project_as():
    if _native_picker_busy():
        _message("Finish or cancel the active file selection first.")
        return
    if not save_scene():
        _message("Save as cancelled because local project save failed")
        return
    var path=_project_save_path()
    if not FileAccess.file_exists(path):
        _message("Save project locally before exporting")
        return
    if OS.get_name()=="Android":
        if _native_save_file(path,"NightmareDirector-%s.json" % project_id):
            _message("Choose the project location in Android Files.")
    else:
        var dialog=FileDialog.new()
        dialog.title="Save Director project"
        dialog.access=FileDialog.ACCESS_FILESYSTEM
        dialog.file_mode=FileDialog.FILE_MODE_SAVE_FILE
        dialog.filters=PackedStringArray(["*.json ; Director project"])
        dialog.current_file="NightmareDirector-%s.json" % project_id
        add_child(dialog)
        dialog.canceled.connect(dialog.queue_free)
        dialog.file_selected.connect(func(selected_path):
            if DirAccess.copy_absolute(ProjectSettings.globalize_path(path),ProjectSettings.globalize_path(selected_path))==OK:
                _message("Project saved.")
            else:_message("Could not write selected project location; local recovery copy retained.")
            dialog.queue_free()
        )
        dialog.popup_centered_ratio(.9)

func _save_editable_backup() -> void:
    if _native_picker_busy():
        _message("Finish or cancel the active file selection first.")
        return
    if capturing or guide_batch_active:
        _message("Finish capturing poses before creating a backup.")
        return
    if not save_scene():return
    var payload=_read_saved_project(_project_save_path())
    if payload.is_empty():return
    var bundle=preload("res://project_bundle.gd")
    var filename="NightmareDirector-%s-backup.zip" % project_id
    if OS.get_name()=="Android":
        var path="user://"+filename
        var result=bundle.write_backup(path,payload)
        if result!="Editable backup saved.":
            _message(result)
            return
        if _native_save_file(path,filename):
            _message("Choose the editable backup location in Android Files.")
        return
    var dialog=FileDialog.new()
    dialog.title="Save editable project backup"
    dialog.access=FileDialog.ACCESS_FILESYSTEM
    dialog.file_mode=FileDialog.FILE_MODE_SAVE_FILE
    dialog.filters=PackedStringArray(["*.zip ; Director editable backup"])
    dialog.current_file=filename
    add_child(dialog)
    dialog.canceled.connect(dialog.queue_free)
    dialog.file_selected.connect(func(selected_path):
        _message(bundle.write_backup(selected_path,payload))
        dialog.queue_free()
    )
    dialog.popup_centered_ratio(.9)

func _load_project_path(path: String):
    if exchange_manifest.get("schedule","")=="running" or capturing or guide_batch_active:
        _message("Pause the current render and finish capturing before opening a project.")
        return
    if path.get_extension().to_lower()=="zip":
        var data=preload("res://project_bundle.gd").read_backup(path,ASSET_DIR)
        if data.is_empty():
            _message("Invalid editable backup ZIP; current project unchanged.")
            return
        # Portable archives are editable copies, not phone render journals.
        # Assign a new ID to prevent collision with a previous phone lease.
        data.project_id=_new_project_id()
        if _apply_loaded_project(data,false):
            if not save_scene():
                _message("Editable backup opened, but automatic project recovery save failed.")
            else:
                _message("Editable backup opened as a new project copy. Original render checkpoints remain separate.")
        return
    var data=_read_saved_project(path)
    if data.is_empty():
        var file=FileAccess.open(path,FileAccess.READ)
        if file!=null and file.get_length()<=PhoneWorkflow.MAX_GRAPH_BYTES:
            var graph=JSON.parse_string(file.get_as_text())
            file.close()
            if not PhoneWorkflow.describe(graph).is_empty():
                _open_phone_workflow({"name":path.get_file().get_basename(),"graph":graph,"images":[]})
                return
        _message("Selected file is not a valid Director project or supported H3 workflow")
        return
    if _apply_loaded_project(data,false):
        # A project opened through Android Files must become the durable
        # recovery target immediately. Otherwise a process restart silently
        # reopens the previously active project from the shared latest slot.
        if not save_scene():
            _message("Project opened, but automatic project recovery save failed.")

func load_scene():
    if exchange_manifest.get("schedule","")=="running" or capturing or guide_batch_active:
        _message("Pause the current render and finish capturing before recovering a project.")
        return
    var data=_read_saved_project(SAVE_FILE)
    var recovered=false
    if data.is_empty():
        data=_read_saved_project(SAVE_FILE+".bak")
        recovered=true
    if data.is_empty():
        # The shared latest-project slot can be damaged independently of the
        # per-project recovery copies. Never discard a known project simply
        # because its shared slot and backup are both unreadable.
        for candidate_path in [_project_save_path(),_project_save_path()+".bak"]:
            data=_read_saved_project(candidate_path)
            if not data.is_empty():
                recovered=true
                break
    if data.is_empty():
        _message("No valid saved project or backup")
        return
    _apply_loaded_project(data,recovered)

func _apply_loaded_project(data: Dictionary,recovered: bool) -> bool:
    var candidate=Timeline.new()
    if not candidate.from_dict(data.timeline):
        _message("Saved project timeline invalid")
        return false
    var previous=snapshot()
    if not restore_snapshot(data.scene):
        # A damaged GLB may fail after scene replacement has begun. Restore
        # the previous editable scene rather than leaving it half-loaded.
        restore_snapshot(previous)
        _message("Saved project scene invalid")
        return false
    imported_actor_photo_queue.clear()
    _hide_imported_pose_guide()
    timeline=candidate
    soundtrack_path=str(data.get("soundtrack",""))
    # Legacy saves did not have a project identity; allocate a fresh one rather
    # than associating them with another project's render manifest.
    var saved_id=str(data.get("project_id",""))
    project_id=saved_id if saved_id.begins_with("director_") and saved_id.is_valid_filename() else _new_project_id()
    # A loaded project must not inherit another project's active manifest.
    exchange_manifest=ShotExchange.load_manifest(_project_manifest_path())
    if exchange_manifest.get("project_id")!=project_id:exchange_manifest={}
    shot_index=-1
    _refresh_shots()
    _message("Project recovered from backup" if recovered else "Project loaded")
    if exchange_manifest.get("schedule")=="running":call_deferred("_resume_loaded_schedule",project_id)
    return true

func _resume_loaded_schedule(loaded_project: String) -> void:
    if project_id!=loaded_project:return
    _exchange_poll_incoming()
    _advance_schedule(true)

func _message(s: String):
    if is_instance_valid(status):status.text=s

func _mesh_bounds(root: Node3D) -> AABB:
    var bounds=AABB()
    var first=true
    for mesh in root.find_children("*","MeshInstance3D",true,false):
        var b=(root.global_transform.affine_inverse()*mesh.global_transform)*mesh.get_aabb()
        bounds=b if first else bounds.merge(b)
        first=false
    return bounds

func _copy_asset(path: String, ext: String, limit=33554432) -> String:
    var f=FileAccess.open(path,FileAccess.READ)
    if f==null or f.get_length()>limit or f.get_length()==0:return ""
    var bytes=f.get_buffer(f.get_length());f.close()
    return _store_asset(bytes,ext)

func _store_asset(bytes: PackedByteArray, ext: String) -> String:
    var h=HashingContext.new()
    h.start(HashingContext.HASH_SHA256);h.update(bytes)
    var dest=ASSET_DIR+"/"+h.finish().hex_encode()+"."+ext
    if not FileAccess.file_exists(dest):
        var f=FileAccess.open(dest,FileAccess.WRITE)
        if f==null:return ""
        f.store_buffer(bytes);f.close()
    return dest

func import_photo(path: String) -> String:
    var f=FileAccess.open(path,FileAccess.READ)
    if f==null or f.get_length()>33554432:return ""
    f.close()
    var img=Image.load_from_file(path)
    if img==null or img.is_empty():return ""
    if max(img.get_width(),img.get_height())>2048:
        var k=2048.0/max(img.get_width(),img.get_height())
        img.resize(maxi(1,roundi(img.get_width()*k)),maxi(1,roundi(img.get_height()*k)),Image.INTERPOLATE_LANCZOS)
    return _store_asset(img.save_png_to_buffer(),"png")

func _background_backing(layer: CanvasLayer) -> ColorRect:
    var backing=ColorRect.new()
    backing.color=Color("#36383d")
    backing.mouse_filter=Control.MOUSE_FILTER_IGNORE
    layer.add_child(backing)
    backing.set_anchors_and_offsets_preset(Control.PRESET_FULL_RECT)
    # In BG_COLOR mode a CanvasLayer can cover the 3D view. The fill is
    # needed only behind an imported photo, never in the default studio.
    backing.hide()
    return backing

func _read_background_image(path: String) -> Image:
    var file=FileAccess.open(path,FileAccess.READ)
    if file==null or file.get_length()==0 or file.get_length()>33554432:return null
    file.close()
    var image=Image.load_from_file(path)
    if image==null or image.is_empty() or image.get_width()>2048 or image.get_height()>2048:return null
    return image

func set_background(path: String) -> bool:
    var image: Image=null
    if not path.is_empty():
        image=_read_background_image(path)
        if image==null:return false
    _apply_background(path,image,Studio.defaults(not path.is_empty()))
    return true

func _apply_background(path: String,image: Image,settings: Dictionary) -> void:
    background_path=path
    background_rect.texture=ImageTexture.create_from_image(image) if image!=null else null
    render_background_rect.texture=background_rect.texture
    background_rect.visible=not path.is_empty()
    render_background_rect.visible=background_rect.visible
    background_backing.visible=background_rect.visible
    render_background_backing.visible=background_rect.visible
    stage_env.background_mode=Environment.BG_CANVAS if not path.is_empty() else Environment.BG_COLOR
    stage_env.background_canvas_max_layer=-1
    apply_studio_options(settings)

func apply_studio_options(settings: Dictionary) -> bool:
    if not Studio.valid_options(settings):return false
    studio_options=settings.duplicate(true)
    studio_room.apply(studio_options,not background_path.is_empty())
    stage_env.background_color=Studio.sky_color(str(studio_options.get("setting","studio"))) if background_path.is_empty() else Studio.sky_color("studio")
    _layout_backgrounds()
    return true

func _layout_backgrounds() -> void:
    if not is_instance_valid(background_rect) or not is_instance_valid(render_background_rect):return
    Studio.layout_photo(background_rect,get_viewport().get_visible_rect().size,studio_options)
    Studio.layout_photo(render_background_rect,Vector2(render_viewport.size),studio_options)

# Future-scene editing must never change a previously authored shot's
# reference image. The start/end/keyframe captures retain their own framing.
func _shot_dispatch_references(index: int) -> Dictionary:
    var shot=timeline.shots[index]
    return {"characters":timeline.characters(),"background":shot.start.get("background",""),"soundtrack":soundtrack_path}

# Optional imported media remain independent of shot transforms, identities
# and generated guide captures. Removing an entry never deletes shared assets.
func _hide_imported_pose_guide() -> void:
    imported_pose_node=""
    if is_instance_valid(imported_pose_overlay):
        imported_pose_overlay.texture=null
        imported_pose_overlay.hide()

func _show_imported_pose_guide(node: String) -> bool:
    if not is_instance_valid(imported_pose_overlay):return false
    for photo in timeline.source_workflow.get("photos",[]):
        if photo.node!=node:continue
        var image=Image.load_from_file(photo.asset)
        if image==null or image.is_empty():return false
        imported_pose_overlay.texture=ImageTexture.create_from_image(image)
        imported_pose_node=node
        imported_pose_overlay.show()
        return true
    return false

func _forget_reference_detection(node: String) -> void:
    if timeline.source_workflow.get("opening_scene_node","")==node:
        timeline.source_workflow.erase("opening_scene_detection")
        timeline.source_workflow.erase("opening_scene_node")
    if timeline.source_workflow.has("pose_library"):
        timeline.source_workflow.pose_library=timeline.source_workflow.pose_library.filter(func(sheet):return sheet.get("node","")!=node)

func _remove_workflow_photo(node: String) -> bool:
    var photos: Array=timeline.source_workflow.get("photos",[])
    var index=photos.find_custom(func(photo):return photo.node==node)
    if index<0:return false
    var old=timeline.source_workflow.duplicate(true)
    photos.remove_at(index)
    _forget_reference_detection(node)
    if not save_scene():
        timeline.source_workflow=old
        _message("Could not save imported photo removal; nothing changed.")
        return false
    if imported_pose_node==node:_hide_imported_pose_guide()
    return true

func _workflow_photos_menu() -> void:
    var photos: Array=timeline.source_workflow.get("photos",[]).duplicate(true)
    if photos.is_empty():
        _message("No imported workflow photos. Assign character photos independently from Gallery.")
        return
    var dialog=ConfirmationDialog.new()
    dialog.title="Workflow photos"
    dialog.ok_button_text="Close"
    dialog.get_cancel_button().hide()
    var layout=VBoxContainer.new()
    var hint=Label.new()
    hint.text="Show a translucent positioning guide over the editor, or remove a source photo. Character identities and saved poses are independent. To replace an identity use Character photo; to clear one open Character wardrobe and select Clear identity reference."
    hint.autowrap_mode=TextServer.AUTOWRAP_WORD_SMART
    layout.add_child(hint)
    var project=project_id
    _button(layout,"Hide positioning guide",func():_hide_imported_pose_guide();dialog.queue_free())
    for photo in photos:
        var row=VBoxContainer.new()
        layout.add_child(row)
        var heading=Label.new()
        heading.text=PhoneWorkflow.photo_label(timeline.source_workflow.graph,photo.node)
        heading.autowrap_mode=TextServer.AUTOWRAP_WORD_SMART
        row.add_child(heading)
        var thumb=_actor_reference_thumbnail(photo.asset)
        if thumb!=null:
            var preview=TextureRect.new()
            preview.texture=thumb
            preview.custom_minimum_size=Vector2(80,80)
            preview.expand_mode=TextureRect.EXPAND_IGNORE_SIZE
            preview.stretch_mode=TextureRect.STRETCH_KEEP_ASPECT_CENTERED
            row.add_child(preview)
        var node: String=photo.node
        _button(row,"Show as positioning guide",func():
            if project_id==project:_show_imported_pose_guide(node)
            dialog.queue_free()
        )
        var saved_poses=timeline.source_workflow.get("pose_library",[]).filter(func(sheet):return sheet.get("node","")==node)
        if not saved_poses.is_empty():
            _button(row,"Use saved library poses",func():
                if project_id==project:_preview_detected_poses(saved_poses[0].detection)
                dialog.queue_free()
            )
        _button(row,"Detect body poses",func():
            if project_id==project:_start_photo_analysis("pose_reference",photo.asset,"",0)
            dialog.queue_free()
        )
        _button(row,"Replace imported photo",func():
            if project_id==project:_pick_workflow_photo(node)
            dialog.queue_free()
        )
        _button(row,"Remove imported photo",func():
            if project_id==project and _remove_workflow_photo(node):_message("Imported photo removed. Existing mannequin poses and explicit assignments preserved.")
            dialog.queue_free()
        )
    _add_scrollable_dialog_body(dialog,layout)
    add_child(dialog)
    dialog.confirmed.connect(dialog.queue_free)
    dialog.canceled.connect(dialog.queue_free)
    _show_scrollable_dialog(dialog)

func _pick_workflow_photo(node: String) -> void:
    var project=project_id
    if OS.get_name()=="Android":
        # Reuse the single-image native Gallery request; the editor dispatch
        # role remains workflow_photo, never character or background.
        _launch_native_pick("workflow_photo",node,project,0)
        return
    var picker=FileDialog.new()
    picker.access=FileDialog.ACCESS_FILESYSTEM
    picker.file_mode=FileDialog.FILE_MODE_OPEN_FILE
    picker.filters=PackedStringArray(["*.png, *.jpg, *.jpeg, *.webp ; Images"])
    picker.title="Replace positioning reference"
    add_child(picker)
    picker.canceled.connect(picker.queue_free)
    picker.file_selected.connect(func(path):
        _accept_picked_file("workflow_photo",node,path,project)
        picker.queue_free()
    )
    picker.popup_centered_ratio(.9)

func _replace_workflow_photo(node: String,path: String) -> bool:
    var photos: Array=timeline.source_workflow.get("photos",[])
    var index=photos.find_custom(func(photo):return photo.node==node)
    if index<0:return false
    var asset=import_photo(path)
    if asset.is_empty():return false
    var old=timeline.source_workflow.duplicate(true)
    photos[index].asset=asset
    _forget_reference_detection(node)
    if not save_scene():
        timeline.source_workflow=old
        return false
    if imported_pose_node==node:_show_imported_pose_guide(node)
    return true

func _background_menu() -> void:
    if capturing or guide_batch_active:
        _message("Finish the current guide capture before changing the background.")
        return
    var menu=PopupMenu.new()
    menu.name="BackgroundMenu"
    add_child(menu)
    menu.add_item("Import background from Gallery",0)
    menu.add_item("Background and studio settings",1)
    menu.add_item("Reset to dance studio",2)
    menu.id_pressed.connect(func(choice: int):
        match choice:
            0:_pick_file("background")
            1:_edit_studio()
            2:
                set_background("")
                _message("Dance studio restored and saved." if save_scene() else "Dance studio restored; autosave failed.")
    )
    menu.popup_hide.connect(menu.queue_free)
    menu.popup_centered(Vector2i(320,150))

func _edit_studio() -> void:
    if capturing or guide_batch_active:return
    var initial=studio_options.duplicate(true)
    var project: String=project_id
    var image_path: String=background_path
    var dialog=ConfirmationDialog.new()
    dialog.title="Background and studio"
    dialog.ok_button_text="Apply"
    var layout=VBoxContainer.new()
    layout.custom_minimum_size=Vector2(310,220)
    var floor=CheckBox.new()
    floor.name="StudioFloor"
    floor.text="Show floor"
    floor.button_pressed=initial.floor
    layout.add_child(floor)
    var setting=OptionButton.new()
    setting.name="SceneLocation"
    var setting_ids=Studio.SETTINGS.keys()
    for id in setting_ids:setting.add_item(Studio.SETTINGS[id])
    setting.select(setting_ids.find(initial.get("setting","studio")))
    setting.disabled=not image_path.is_empty()
    layout.add_child(setting)
    var grid=CheckBox.new()
    grid.name="StudioGrid"
    grid.text="Meter positioning grid (editor only)"
    grid.button_pressed=initial.grid
    layout.add_child(grid)
    var mirror_option=CheckBox.new()
    mirror_option.name="StudioMirror"
    mirror_option.text="Full-length mirror (editor only)"
    mirror_option.button_pressed=initial.mirror
    mirror_option.disabled=not image_path.is_empty()
    layout.add_child(mirror_option)
    var fields=[]
    var row=VBoxContainer.new()
    layout.add_child(row)
    for i in range(4):
        var field=_spin(row,["Horizontal (%)","Vertical (%)","Zoom (%)","Rotation (°)"][i],[-100,-100,25,-180][i],[100,100,400,180][i],1)
        field.name=["BackgroundX","BackgroundY","BackgroundZoom","BackgroundRotation"][i]
        field.value=[initial.offset[0]*100,initial.offset[1]*100,initial.zoom*100,initial.rotation][i]
        _set_spin_editable(field,not image_path.is_empty())
        fields.append(field)
    var hint=Label.new()
    hint.text="Location sets are visible in editor and shot guides. Imported photos take precedence. Grid and mirror are editor only."
    hint.autowrap_mode=TextServer.AUTOWRAP_WORD_SMART
    layout.add_child(hint)
    var preview=func():
        if project_id!=project or background_path!=image_path or capturing or guide_batch_active:return
        var next=initial.duplicate(true)
        next.merge({"floor":floor.button_pressed,"grid":grid.button_pressed,"mirror":mirror_option.button_pressed,"offset":[fields[0].value/100.0,fields[1].value/100.0],"zoom":fields[2].value/100.0,"rotation":fields[3].value},true)
        var chosen=setting_ids[setting.selected]
        if chosen=="studio":next.erase("setting")
        else:next.setting=chosen
        apply_studio_options(next)
    setting.item_selected.connect(func(_value):preview.call())
    for field in fields:field.value_changed.connect(func(_value):preview.call())
    for toggle in [floor,grid,mirror_option]:toggle.toggled.connect(func(_value):preview.call())
    _add_scrollable_dialog_body(dialog,layout)
    add_child(dialog)
    dialog.canceled.connect(func():
        if project_id==project and background_path==image_path:apply_studio_options(initial)
        dialog.queue_free()
    )
    dialog.confirmed.connect(func():
        if project_id==project and background_path==image_path:
            preview.call()
            _message("Background and studio settings saved." if save_scene() else "Studio settings applied; autosave failed.")
        dialog.queue_free()
    )
    _show_scrollable_dialog(dialog)

func _set_name():
    var item=_find(selected_id)
    if item.is_empty():return
    if item.kind=="prop":
        if not name_field.text.strip_edges().is_empty():item.label=name_field.text.strip_edges()
        _refresh_items();_select(selected_id)
        return
    item["subject"]=name_field.text.strip_edges()
    if not item.subject.is_empty():item.label=item.subject
    _refresh_items();_select(selected_id)

func _pick_file(role: String, gallery_only: bool=false):
    if role in ["character","object_image","object_3d"] and not photo_analysis_job.is_empty():
        _message("Finish the current photo analysis first.")
        return
    var target=selected_id
    if role=="character" and (_find(target).is_empty() or _find(target).kind!="actor"):
        _message("Select an actor first.");return
    var requested_project=project_id
    var target_instance=0
    if role=="character":target_instance=_find(target).node.get_instance_id()
    if not gallery_only and role in ["character","background"] and not timeline.source_workflow.get("photos",[]).is_empty():
        var menu=PopupMenu.new()
        add_child(menu)
        menu.add_item("Samsung Gallery",0)
        var photos=timeline.source_workflow.photos.duplicate(true)
        for i in range(photos.size()):
            var label=PhoneWorkflow.photo_label(timeline.source_workflow.graph,photos[i].node)
            var thumb=_actor_reference_thumbnail(photos[i].asset)
            if thumb!=null:menu.add_icon_item(thumb,label,i+1)
            else:menu.add_item(label,i+1)
        menu.id_pressed.connect(func(choice:int):
            if choice==0:
                _pick_file(role,true)
            elif choice<=photos.size():
                _accept_picked_file(role,target,photos[choice-1].asset,requested_project,target_instance)
        )
        menu.popup_hide.connect(menu.queue_free)
        menu.popup_centered(Vector2i(320,200))
        return
    if OS.get_name()=="Android":
        _launch_native_pick(role,target,requested_project,target_instance)
        return
    var dialog=FileDialog.new()
    dialog.access=FileDialog.ACCESS_FILESYSTEM
    dialog.file_mode=FileDialog.FILE_MODE_OPEN_FILES if role in ["character","object_image","object_3d"] else FileDialog.FILE_MODE_OPEN_FILE
    dialog.title="Select character photographs (1–5)" if role=="character" else ("Select one or four object photographs" if role in ["object_image","object_3d"] else "Select "+role)
    if role=="project":dialog.filters=PackedStringArray(["*.json, *.zip ; Director project or editable backup"])
    elif role=="result":dialog.filters=PackedStringArray(["*.json ; Director JSON"])
    elif role=="object":dialog.filters=PackedStringArray(["*.glb ; Self-contained 3D object"])
    elif role=="soundtrack":dialog.filters=PackedStringArray(["*.wav ; WAV audio","*.mp3 ; MP3 audio"])
    else:dialog.filters=PackedStringArray(["*.png, *.jpg, *.jpeg, *.webp ; Images"])
    add_child(dialog)
    dialog.canceled.connect(dialog.queue_free)
    dialog.file_selected.connect(func(path):
        _accept_picked_file(role,target,path,requested_project,target_instance)
        dialog.queue_free()
    )
    if role in ["character","object_image","object_3d"]:
        dialog.files_selected.connect(func(paths):
            if role=="character":_character_photos_chosen(Array(paths),target,requested_project,target_instance)
            else:_object_photos_chosen(Array(paths),requested_project)
            dialog.queue_free()
        )
    dialog.popup_centered_ratio(.9)

func _launch_native_pick(role: String,target: String,requested_project: String,target_instance: int) -> bool:
    if _native_picker_busy():
        _message("Finish or cancel the active file selection first.")
        return false
    if not _native_picker_available():
        _message("Native Android file picker unavailable. No file was selected.")
        return false
    android_pick_role=role
    android_pick_target=target
    android_pick_project=requested_project
    android_pick_actor_instance=target_instance
    wifi_direct.pick_android_file("background" if role=="workflow_photo" else role)
    return true

func _clear_android_file_request() -> void:
    android_pick_role=""
    android_pick_target=""
    android_pick_project=""
    android_pick_actor_instance=0
    android_save_pending=false

func _android_file_cancelled() -> void:
    if not _native_picker_busy():return
    _clear_android_file_request()
    _message("Android file selection cancelled.")

func _android_file_error(message: String, terminal: bool) -> void:
    if terminal:_clear_android_file_request()
    _message("File picker: "+message)

func _android_file_selected(path: String):
    if android_pick_role.is_empty():return
    var role=android_pick_role
    var target=android_pick_target
    var requested_project=android_pick_project
    var target_instance=android_pick_actor_instance
    _clear_android_file_request()
    if not path.is_empty():_accept_picked_file(role,target,path,requested_project,target_instance)

func _android_character_photos_selected(encoded: String) -> void:
    if android_pick_role not in ["character","object_image","object_3d"]:return
    var role=android_pick_role
    var target=android_pick_target
    var requested_project=android_pick_project
    var target_instance=android_pick_actor_instance
    _clear_android_file_request()
    var paths=JSON.parse_string(encoded)
    if not paths is Array:_message("Could not read selected photographs.");return
    if role=="character":_character_photos_chosen(paths,target,requested_project,target_instance)
    else:_object_photos_chosen(paths,requested_project)

func _open_photo_assignment(dialog: Window,layout: VBoxContainer,error: Label,apply_text: String,apply: Callable) -> void:
    dialog.transient=true
    dialog.exclusive=true
    var panel=PanelContainer.new()
    dialog.add_child(panel)
    panel.set_anchors_and_offsets_preset(Control.PRESET_FULL_RECT)
    var margin=MarginContainer.new()
    for side in ["left","right","top","bottom"]:margin.add_theme_constant_override("margin_"+side,12)
    panel.add_child(margin)
    var body=VBoxContainer.new()
    margin.add_child(body)
    var scroll=ScrollContainer.new()
    scroll.name="PhotoAssignmentScroll"
    scroll.horizontal_scroll_mode=ScrollContainer.SCROLL_MODE_DISABLED
    scroll.size_flags_vertical=Control.SIZE_EXPAND_FILL
    _configure_touch_scroll(scroll)
    layout.size_flags_horizontal=Control.SIZE_EXPAND_FILL
    scroll.add_child(layout)
    body.add_child(scroll)
    error.autowrap_mode=TextServer.AUTOWRAP_WORD_SMART
    error.add_theme_color_override("font_color",Color("#ffb68a"))
    body.add_child(error)
    var footer=HBoxContainer.new()
    body.add_child(footer)
    var cancel=_button(footer,"Cancel",dialog.queue_free)
    cancel.name="CancelPhotos"
    cancel.size_flags_horizontal=Control.SIZE_EXPAND_FILL
    cancel.custom_minimum_size.y=56
    var commit=_button(footer,apply_text,apply)
    commit.name="ApplyPhotos"
    commit.size_flags_horizontal=Control.SIZE_EXPAND_FILL
    commit.custom_minimum_size.y=56
    commit.add_theme_color_override("font_color",Color("#f5db82"))
    dialog.close_requested.connect(dialog.queue_free)
    add_child(dialog)
    _fit_photo_dialog(dialog)
    var resize=func():
        if is_instance_valid(dialog):_fit_photo_dialog(dialog)
    get_viewport().size_changed.connect(resize)
    dialog.tree_exiting.connect(func():get_viewport().size_changed.disconnect(resize))

func _fit_photo_dialog(dialog: Window) -> void:
    var safe=_editor_safe_rect()
    var desired=Vector2i(int(minf(560,safe.size.x-32)),int(minf(640,safe.size.y-64)))
    if not dialog.visible:dialog.popup_centered(desired)
    dialog.size=desired
    dialog.position=Vector2i(safe.get_center()-Vector2(desired)*.5)

func _object_photos_chosen(paths: Array,requested_project: String) -> void:
    if requested_project!=project_id or not photo_analysis_job.is_empty() or capturing or guide_batch_active:return
    if paths.size()==1:
        _accept_picked_file("object_image","",str(paths[0]),requested_project)
        return
    if paths.size()!=4:
        _message("Choose one photo for an estimated shape, or four photos: front, left, right and back.")
        return
    var assets=[]
    for path in paths:
        if not path is String:_message("Invalid object photograph.");return
        var stored=import_photo(path)
        if stored.is_empty() or stored in assets:_message("Choose four different photographs of the same object.");return
        assets.append(stored)
    var dialog=Window.new()
    dialog.name="ObjectPhotoAssignment"
    dialog.title="Object photographs"
    var layout=VBoxContainer.new()
    var help=Label.new()
    help.text="Assign four upright views of the same object: front, left, right and back. Keep the whole object visible and the camera level."
    help.autowrap_mode=TextServer.AUTOWRAP_WORD_SMART
    layout.add_child(help)
    var choices=[]
    for i in range(4):
        var row=HBoxContainer.new()
        var thumbnail=TextureRect.new()
        thumbnail.custom_minimum_size=Vector2(72,72)
        thumbnail.expand_mode=TextureRect.EXPAND_IGNORE_SIZE
        thumbnail.stretch_mode=TextureRect.STRETCH_KEEP_ASPECT_CENTERED
        thumbnail.texture=_actor_reference_thumbnail(assets[i])
        row.add_child(thumbnail)
        var choice=OptionButton.new()
        choice.custom_minimum_size.y=52
        choice.size_flags_horizontal=Control.SIZE_EXPAND_FILL
        choice.fit_to_longest_item=false
        choice.clip_text=true
        for view in ["Front","Left side","Right side","Back"]:choice.add_item(view)
        choice.select(i)
        row.add_child(choice)
        choices.append(choice)
        layout.add_child(row)
    var error=Label.new()
    var apply=func():
        if requested_project!=project_id or not photo_analysis_job.is_empty():
            error.text="The project changed or photo analysis is busy.";return
        var views={}
        for i in range(4):
            var role: String=MultiViewObject.ROLES[choices[i].selected]
            if views.has(role):error.text="Assign a different direction to each photo.";return
            views[role]=assets[i]
        if not _start_multiview_object(views):error.text="Object analysis unavailable.";return
        dialog.queue_free()
    _open_photo_assignment(dialog,layout,error,"Build 3D object",apply)

func _start_multiview_object(views: Dictionary) -> bool:
    if not photo_analysis_job.is_empty() or views.size()!=4 or not is_instance_valid(wifi_direct) or not wifi_direct.has_signal("photo_analysis_complete"):return false
    for role in MultiViewObject.ROLES:
        if not views.has(role) or not FileAccess.file_exists(views[role]):return false
    photo_analysis_job={"role":"object_views","project":project_id,"views":views.duplicate(true),"masks":{},"view_index":0}
    _request_object_view()
    return true

func _request_object_view() -> void:
    if photo_analysis_job.get("role","")!="object_views":return
    if photo_analysis_job.project!=project_id or not is_instance_valid(wifi_direct):
        photo_analysis_job={};return
    var index: int=photo_analysis_job.view_index
    var role: String=MultiViewObject.ROLES[index]
    var ticket=str(Time.get_ticks_usec())
    photo_analysis_job.id=ticket
    _message("Analysing "+role+" object photograph (%d/4)…" % (index+1))
    wifi_direct.analyse_director_photo(ticket,"object_mask",ProjectSettings.globalize_path(photo_analysis_job.views[role]))

func _object_view_complete(job: Dictionary,result: Dictionary) -> void:
    var role: String=MultiViewObject.ROLES[job.view_index]
    var mask=Image.load_from_file(str(result.get("mask","")))
    if mask==null or mask.is_empty():_message("No reliable silhouette for the "+role+" photo.");return
    job.masks[role]=mask
    job.view_index+=1
    if job.view_index<4:
        photo_analysis_job=job
        # Native worker clears busy before completing the next deferred job.
        call_deferred("_request_object_view")
        return
    if capturing or guide_batch_active or items.size()>=MAX_ITEMS:
        _message("Object reconstruction finished analysis, but the scene is busy or full.");return
    var observations={}
    for view in MultiViewObject.ROLES:
        var photo=Image.load_from_file(job.views[view])
        if photo==null or photo.is_empty():_message("Object photo unavailable.");return
        observations[view]={"photo":photo,"mask":job.masks[view]}
    _message("Building a shared 3D volume from four silhouettes…")
    # The worker creates only private resources, never active scene nodes.
    # Poll on the main thread; install and serialize the mesh there.
    photo_analysis_job=job
    object_volume_thread=Thread.new()
    if object_volume_thread.start(func():return MultiViewObject.build(observations))!=OK:
        object_volume_thread=null
        photo_analysis_job={}
        _message("Could not start the local 3D reconstruction.")

func _poll_object_volume() -> void:
    if object_volume_thread==null or object_volume_thread.is_alive():return
    var mesh=object_volume_thread.wait_to_finish() as ArrayMesh
    object_volume_thread=null
    var job=photo_analysis_job
    photo_analysis_job={}
    if job.get("role","")!="object_views" or job.get("project","")!=project_id:return
    if capturing or guide_batch_active or items.size()>=MAX_ITEMS:
        _message("Object reconstruction completed while the scene was busy. Retry import.");return
    var temporary=ProjectSettings.globalize_path("user://director_reconstruction_"+job.id+".glb")
    if not MultiViewObject.save_mesh_glb(mesh,temporary):
        DirAccess.remove_absolute(temporary)
        _message("Cannot align these four silhouettes. Retake level, uncropped photographs of the same object.")
        return
    _install_reconstructed_object(temporary,true,job.views.front,job.views)

func _character_photos_chosen(paths: Array,target: String,requested_project: String,target_instance: int) -> void:
    var item=_find(target)
    if (not requested_project.is_empty() and requested_project!=project_id) or item.is_empty() or item.kind!="actor" or (target_instance!=0 and item.node.get_instance_id()!=target_instance):
        _message("The selected actor or project changed; photos ignored.")
        return
    if not _identity_edit_allowed(target) or not photo_analysis_job.is_empty() or capturing or guide_batch_active:
        _message("Finish the current analysis or unlock the actor first.")
        return
    if paths.is_empty() or paths.size()>5:
        _message("Choose one to five photos of the same person.")
        return
    var existing: Dictionary=item.get("photo_views",{}).duplicate(true)
    if existing.is_empty() and not item.get("reference","").is_empty():existing.front=item.reference
    var assets=[]
    for path in paths:
        if not path is String:_message("Invalid character photograph.");return
        var stored=import_photo(path)
        if stored.is_empty():_message("One of the selected photographs could not be imported.");return
        if stored not in assets:assets.append(stored)
    # The original one-tap workflow stays intact for a new actor.
    if assets.size()==1 and existing.is_empty():
        _apply_character_views(target,{"front":assets[0]},requested_project,target_instance)
        return
    var roles=Appearance.PHOTO_VIEWS
    var dialog=Window.new()
    dialog.name="CharacterPhotoAssignment"
    dialog.title="Character photographs"
    var layout=VBoxContainer.new()
    var tip=Label.new()
    tip.text="Assign each view, then tap Apply photos below to build the character. For a poseable 3D scan: front, left, right and back, full body, same clothing and A-pose (arms slightly out, feet apart). Optional face close-up. One to three views fit the existing poseable rig; unseen geometry is estimated. Left/right are the person's own sides."
    tip.autowrap_mode=TextServer.AUTOWRAP_WORD_SMART
    layout.add_child(tip)
    var retained=CheckBox.new()
    retained.text="Keep previously assigned views"
    retained.button_pressed=true
    retained.visible=not existing.is_empty()
    layout.add_child(retained)
    var choices=[]
    var labels=["Front / full body","Left side","Right side","Back","Face close-up"]
    var default_roles=[]
    for role in roles:
        if not existing.has(role):default_roles.append(role)
    for role in roles:
        if role not in default_roles:default_roles.append(role)
    for i in range(assets.size()):
        var row=HBoxContainer.new()
        var thumb=TextureRect.new()
        thumb.custom_minimum_size=Vector2(72,72)
        thumb.expand_mode=TextureRect.EXPAND_IGNORE_SIZE
        thumb.stretch_mode=TextureRect.STRETCH_KEEP_ASPECT_CENTERED
        thumb.texture=_actor_reference_thumbnail(assets[i])
        row.add_child(thumb)
        var choice=OptionButton.new()
        choice.size_flags_horizontal=Control.SIZE_EXPAND_FILL
        choice.custom_minimum_size.y=52
        choice.fit_to_longest_item=false
        choice.clip_text=true
        for label in labels:choice.add_item(label)
        choice.select(roles.find(default_roles[i]))
        row.add_child(choice)
        choices.append(choice)
        layout.add_child(row)
    var error=Label.new()
    var apply_views=func():
        var mapped=existing.duplicate(true) if retained.button_pressed else {}
        var used={}
        for i in range(assets.size()):
            var role: String=roles[choices[i].selected]
            if used.has(role):
                error.text="Choose a different view for each new photo.";return
            used[role]=true
            mapped[role]=assets[i]
        if not mapped.has("front"):
            error.text="A front reference is required; other views are optional.";return
        if _apply_character_views(target,mapped,requested_project,target_instance):dialog.queue_free()
        else:error.text="The actor changed or could not be updated. See editor status."
    _open_photo_assignment(dialog,layout,error,"Apply photos",apply_views)

func _apply_character_views(target: String,views: Dictionary,requested_project: String,target_instance: int) -> bool:
    var item=_find(target)
    if (not requested_project.is_empty() and requested_project!=project_id) or item.is_empty() or item.kind!="actor" or (target_instance!=0 and item.node.get_instance_id()!=target_instance) or not _identity_edit_allowed(target) or not photo_analysis_job.is_empty():return false
    var primary: String=views.get("front","")
    if not Appearance.valid_photo_views(views,primary) or primary.is_empty():return false
    for path in views.values():
        if _actor_reference_thumbnail(path)==null:return false
    var previous_face=Appearance.face_photo(item)
    var previous_points: Array=item.get("photo_points",[]).duplicate()
    var manual_face: bool=item.get("manual_face_fit",false)
    if not _assign_actor_reference(target,primary):return false
    if previous_face!=views.get("face",primary):
        CharacterFit.clear_fit(item.node)
        PhotoCharacter.reset(item.node)
        FaceRegistration.project(item.node,[],null)
        item.erase("photo_points")
        item.erase("manual_face_fit")
    if item.get("photo_views",{})!=views:
        item.erase("asset")
        _clear_scan(item)
    item.photo_views=views.duplicate(true)
    # Replacing the full-body front while retaining the dedicated face
    # reference must retain its manually authored landmark registration.
    if previous_face==Appearance.face_photo(item):
        if not previous_points.is_empty():item.photo_points=previous_points
        if manual_face:item.manual_face_fit=true
    if item.has("photo_points"):_restore_photo_points(item,item.photo_points)
    timeline.set_actor_reference(target,primary,item.get("photo_points",[]),item.get("asset",""),views,item.get("manual_face_fit",false))
    _apply_actor_appearance(item)
    if not save_scene():
        _message("Character reference photos applied, but autosave failed.")
        return false
    _start_photo_analysis("character",primary,target,target_instance)
    return true

func _start_photo_analysis(role: String,path: String,target: String,instance: int) -> void:
    if not photo_analysis_job.is_empty():
        _message("Finish the current photo analysis first.")
        return
    if not is_instance_valid(wifi_direct) or not wifi_direct.has_signal("photo_analysis_complete"):
        _message("Automatic photo analysis requires the updated Android plugin. No 3D mesh was generated." if role=="object_3d" else "Identity reference saved. Automatic appearance analysis is unavailable; use Fit face manually.")
        return
    var ticket=str(Time.get_ticks_usec())
    photo_analysis_job={"id":ticket,"role":role,"path":path,"project":project_id,"actor":target,"instance":instance}
    _message("Analysing photo on this tablet…")
    if role=="character" and wifi_direct.has_signal("android_character_photos_selected"):
        var views: Dictionary=_find(target).get("photo_views",{"front":path}).duplicate(true)
        photo_analysis_job.views=views.duplicate(true)
        for view in views:views[view]=ProjectSettings.globalize_path(views[view])
        wifi_direct.analyse_director_character_views(ticket,JSON.stringify(views))
    else:
        wifi_direct.analyse_director_photo(ticket,role,ProjectSettings.globalize_path(path))

func _photo_analysis_progress(ticket: String,message: String) -> void:
    if photo_analysis_job.get("id","")==ticket and photo_analysis_job.get("project","")==project_id:
        _message(message)

func _photo_analysis_complete(ticket: String,encoded: String) -> void:
    var result=JSON.parse_string(encoded)
    if not result is Dictionary:
        # A malformed native reply must not permanently lock character and
        # object imports behind an active analysis job. Ignore stale tickets.
        if photo_analysis_job.get("id","")==ticket:
            var failed_job=photo_analysis_job
            photo_analysis_job={}
            if failed_job.get("role","")=="pose_reference" and failed_job.has("reference_kind") and failed_job.get("project","")==project_id:
                _complete_workflow_reference(failed_job,{"error":"Invalid native result"})
            else:_message("Photo analysis returned an invalid result. Retry the import.")
        return
    if photo_analysis_job.get("id","")!=ticket:
        _cleanup_photo_analysis(result)
        return
    var job=photo_analysis_job
    photo_analysis_job={}
    if job.project==project_id:
        if job.role=="pose_reference" and job.has("reference_kind"):
            _complete_workflow_reference(job,result)
        elif result.has("error"):_message(str(result.error))
        elif job.role=="character":_finish_character_analysis(job,result)
        elif job.role=="object_3d":_finish_object_analysis(job,result)
        elif job.role=="object_views":_object_view_complete(job,result)
        elif job.role=="pose_reference":_preview_detected_poses(result)
    _cleanup_photo_analysis(result)

func _preview_opening_scene_detection(job: Dictionary,result: Dictionary) -> void:
    _complete_workflow_reference(job,result)

# Process every distinct sheet. Detections are stored as source-only data;
# automatic fitting is permitted only for the untouched newly imported draft.
func _complete_workflow_reference(job: Dictionary,result: Dictionary) -> void:
    _commit_fields()
    if job.reference_baseline!=snapshot() or job.reference_shots!=timeline.shots:
        job.reference_pristine=false
    var pristine=job.get("reference_pristine",true)
    var library: Array=job.get("reference_library",[])
    var pending: Dictionary=job.get("opening_pending",{})
    library=library.filter(func(sheet):return timeline.source_workflow.get("photos",[]).any(func(photo):return photo.node==sheet.node and photo.asset==sheet.path))
    var source_node: String=job.get("reference_node","")
    var still_present=timeline.source_workflow.get("photos",[]).any(func(photo):return photo.node==source_node and photo.asset==job.path)
    if not result.has("error") and still_present:
        if job.get("reference_kind","")=="opening_scene":
            timeline.source_workflow["opening_scene_detection"]=result.duplicate(true)
            timeline.source_workflow["opening_scene_node"]=source_node
            if pristine:
                var candidates=_reference_candidates(result)
                var cast=_pose_actor_scope()
                var assignments=_opening_subject_assignments(cast,candidates,timeline.summary+"; "+timeline.shots[0].action if not timeline.shots.is_empty() else timeline.summary)
                if not assignments.is_empty():
                    if _register_opening_composition(assignments,candidates,result):
                        _seed_draft_boundaries(timeline,snapshot(),true)
                        _refresh_shots()
                    else:_message("Opening composition could not be positioned reliably; draft retained.")
                elif not candidates.is_empty():
                    pending={"path":job.path,"result":result.duplicate(true)}
                    _message("Opening subjects require identification; identities have not been swapped.")
        else:
            library.append({"node":source_node,"path":job.path,"detection":result.duplicate(true)})
    # Stable graph node IDs survive a portable ZIP backup. Private tablet
    # paths are used only by the transient inference queue, never metadata.
    if not library.is_empty():
        timeline.source_workflow["pose_library"]=library.map(func(sheet):return {"node":sheet.node,"detection":sheet.detection.duplicate(true)})
    if not job.get("reference_queue",[]).is_empty():
        save_scene()
        _start_workflow_reference_job(job.reference_queue,library,pristine,pending)
        return
    if pristine and not pending.is_empty() and timeline.source_workflow.get("photos",[]).any(func(photo):return photo.asset==pending.path):
        save_scene()
        _show_opening_assignment(pending,library)
        return
    if pristine and not library.is_empty():
        var poses: Array=[]
        for sheet in library:
            for points in _reference_candidates(sheet.detection):
                poses.append(points)
        var changed=_apply_reference_library(poses)
        _message("Opening and pose references analysed. "+str(changed)+" unambiguous shot pose assignments; ambiguous poses left editable.")
    elif not pristine:
        _message("Reference analysis saved. Your scene and shot edits were retained.")
    save_scene()

# Only ask for help if two detections cannot be tied to named subjects
# from written evidence. The user assigns each detected person once.
func _show_opening_assignment(pending: Dictionary,library: Array) -> void:
    var candidates=_reference_candidates(pending.result)
    var cast=_pose_actor_scope()
    if candidates.is_empty() or cast.is_empty():return
    var dialog=ConfirmationDialog.new()
    dialog.title="Match opening photo subjects"
    dialog.ok_button_text="Reconstruct opening"
    var layout=VBoxContainer.new()
    var hint=Label.new()
    hint.text="Choose which detected person corresponds to each actor. A person may be used only once. Skip an actor if their body is hidden."
    hint.autowrap_mode=TextServer.AUTOWRAP_WORD_SMART
    layout.add_child(hint)
    var photo=Image.load_from_file(pending.path)
    var width=float(pending.result.get("width",1))
    var height=maxf(1.0,float(pending.result.get("height",1)))
    var choices=[]
    for actor in cast:
        var label=Label.new()
        label.text=actor.label
        layout.add_child(label)
        var choice=OptionButton.new()
        choice.add_item("Skip (keep draft)",-1)
        for i in range(candidates.size()):
            var center: Vector2=(candidates[i][23]+candidates[i][24])*.5
            var caption="Person "+str(i+1)+" · "+str(roundi(center.x*height/width*100))+"% across photo"
            if photo!=null and not photo.is_empty():
                var lo=Vector2(1,1)
                var hi=Vector2.ZERO
                for key in candidates[i]:
                    if key is not int:continue
                    var point: Vector2=candidates[i][key]
                    point.x*=height/width
                    lo=lo.min(point)
                    hi=hi.max(point)
                var origin=Vector2i((lo-Vector2(.04,.04)).clamp(Vector2.ZERO,Vector2.ONE)*Vector2(photo.get_size()))
                var end=Vector2i((hi+Vector2(.04,.04)).clamp(Vector2.ZERO,Vector2.ONE)*Vector2(photo.get_size()))
                if end.x-origin.x>1 and end.y-origin.y>1:
                    var thumbnail=photo.get_region(Rect2i(origin,end-origin))
                    thumbnail.resize(maxi(1,roundi(float(thumbnail.get_width())*72.0/thumbnail.get_height())),72)
                    choice.add_icon_item(ImageTexture.create_from_image(thumbnail),caption,i)
                    continue
            choice.add_item(caption,i)
        choice.select(0)
        layout.add_child(choice)
        choices.append(choice)
    var original=snapshot()
    var original_shots=timeline.shots.duplicate(true)
    var project=project_id
    _add_scrollable_dialog_body(dialog,layout)
    add_child(dialog)
    dialog.confirmed.connect(func():
        _commit_fields()
        if project_id!=project or snapshot()!=original or timeline.shots!=original_shots or not timeline.source_workflow.get("photos",[]).any(func(photo_entry):return photo_entry.asset==pending.path):
            _message("Project edited while matching subjects; your changes were retained.")
            dialog.queue_free()
            return
        var assignments=[]
        var used={}
        for i in range(choices.size()):
            # Option index zero is Skip; each other index maps to a candidate.
            var pose=choices[i].selected-1
            if pose<0:continue
            if used.has(pose):
                _message("Each detected person can be assigned only once. Reopen the project photo analysis to try again.")
                dialog.queue_free()
                return
            used[pose]=true
            assignments.append({"actor":cast[i].id,"pose":pose})
        if not assignments.is_empty() and _register_opening_composition(assignments,candidates,pending.result):
            _seed_draft_boundaries(timeline,snapshot(),true)
            _refresh_shots()
        var poses=[]
        for sheet in library:poses.append_array(_reference_candidates(sheet.detection))
        _apply_reference_library(poses)
        save_scene()
        dialog.queue_free()
    )
    dialog.canceled.connect(dialog.queue_free)
    _show_scrollable_dialog(dialog)

# Metric scale and camera calibration are unknown from one photograph.
# Estimate framing using each known mannequin's shoulder-to-pelvis length,
# then place its pelvis along the corresponding image ray. Ground and
# explicitly authored furniture constraints determine the vertical anchor.
func _register_opening_composition(assignments: Array,candidates: Array,result: Dictionary) -> bool:
    if assignments.is_empty():return false
    var original=snapshot()
    var aspect=float(result.get("width",1))/maxf(1.0,float(result.get("height",1)))
    if not is_finite(aspect) or aspect<0.15 or aspect>6.0:return false
    var tangent=tan(deg_to_rad(render_camera.fov*.5))
    var basis=render_camera.global_basis.orthonormalized()
    var placements=[]
    var depths=[]
    var camera_heights=[]
    for entry in assignments:
        var actor=_find(entry.actor)
        if actor.is_empty() or not actor.get("locked_joints",{}).is_empty() or not actor.get("joint_pins",{}).is_empty():
            restore_snapshot(original,false)
            return false
        var points: Dictionary=candidates[entry.pose]
        for joint in [11,12,23,24]:
            if not points.has(joint):
                restore_snapshot(original,false)
                return false
        var rig=_rig(actor)
        var hip=ContactPose.pelvis(rig) if rig!=null else -1
        var left=ContactPose.bone(rig,"LeftArm") if rig!=null else -1
        var right=ContactPose.bone(rig,"RightArm") if rig!=null else -1
        if min(hip,left,right)<0:
            restore_snapshot(original,false)
            return false
        var pelvis: Vector2=(points[23]+points[24])*.5
        var shoulder: Vector2=(points[11]+points[12])*.5
        var visible_torso=pelvis.distance_to(shoulder)
        if visible_torso<.025:
            restore_snapshot(original,false)
            return false
        _retarget_reference_pose(actor,points,true)
        rig.force_update_all_bone_transforms()
        var hip_world=rig.to_global(rig.get_bone_global_pose(hip).origin)
        var shoulder_world=(rig.to_global(rig.get_bone_global_pose(left).origin)+rig.to_global(rig.get_bone_global_pose(right).origin))*.5
        var real_torso=hip_world.distance_to(shoulder_world)
        if real_torso<.05:
            restore_snapshot(original,false)
            return false
        var support: Dictionary=actor.get("support",{})
        if not ContactPose.locked_support(support):
            var low=INF
            for part in ["LeftLeg","RightLeg","LeftFoot","RightFoot","LeftToeBase","RightToeBase"]:
                var bone=ContactPose.bone(rig,part)
                if bone>=0:low=minf(low,rig.to_global(rig.get_bone_global_pose(bone).origin).y)
            if is_finite(low):
                actor.node.global_position.y+=.025-low
                hip_world=rig.to_global(rig.get_bone_global_pose(hip).origin)
        var depth=clampf(real_torso/(2.0*tangent*visible_torso),1.2,25.0)
        var ray=basis*Vector3((pelvis.x*2.0-aspect)*tangent,(1.0-pelvis.y*2.0)*tangent,-1.0)
        depths.append(depth)
        camera_heights.append(hip_world.y-ray.y*depth)
        placements.append({"actor":actor.id,"ray":ray,"depth":depth,"hip":hip_world,"support":support.duplicate(true)})
    depths.sort()
    camera_heights.sort()
    var distance=float(depths[depths.size()/2])
    var camera_y=clampf(float(camera_heights[camera_heights.size()/2]),.25,12.0)
    render_camera.global_position=Vector3(0,camera_y,distance)
    var prop_offsets={}
    for entry in placements:
        var actor=_find(entry.actor)
        var depth=float(entry.depth)
        if absf(entry.ray.y)>.02:
            var plane_depth=(entry.hip.y-camera_y)/entry.ray.y
            if plane_depth>depth*.55 and plane_depth<depth*1.8:depth=plane_depth
        var target: Vector3=render_camera.global_position+entry.ray*depth
        var shift=Vector3(target.x-entry.hip.x,0,target.z-entry.hip.z)
        if ContactPose.locked_support(entry.support):
            var id=entry.support.id
            if not prop_offsets.has(id):prop_offsets[id]=[]
            prop_offsets[id].append(shift)
        else:actor.node.global_position+=shift
    # Move each supporting object as a unit. Several people on one bed
    # retain their distinct validated surface anchors, rather than tearing
    # the furniture apart to satisfy conflicting monocular estimates.
    for id in prop_offsets:
        var prop=_find(id)
        if prop.is_empty():
            restore_snapshot(original,false)
            return false
        var offset=Vector3.ZERO
        for delta in prop_offsets[id]:offset+=delta
        prop.node.global_position+=offset/float(prop_offsets[id].size())
    _sync_contacts()
    _sync_render_camera_marker()
    _refresh_shot_camera_fields()
    _select(original.selected)
    if not timeline.valid_capture(snapshot()):
        restore_snapshot(original,true)
        return false
    return true

func _opening_subject_assignments(cast: Array,candidates: Array,instruction: String="") -> Array:
    if cast.size()!=candidates.size() or cast.is_empty():return []
    if cast.size()==1:return [{"actor":cast[0].id,"pose":0}]
    var ranked=[]
    for i in range(candidates.size()):
        var points=candidates[i]
        if not points.has(23) or not points.has(24):return []
        ranked.append({"pose":i,"x":(points[23].x+points[24].x)*0.5})
    ranked.sort_custom(func(a,b):return a.x<b.x)
    var distinguishable=true
    for i in range(1,ranked.size()):
        if ranked[i].x-ranked[i-1].x<0.035:distinguishable=false
    var options={}
    var ordinal=RegEx.new()
    ordinal.compile("\\b([1-9][0-9]*)(?:st|nd|rd|th)?\\s+from\\s+(?:the\\s+)?(left|right)\\b")
    var states=MovementPlan.boundary_states(instruction,cast)
    for actor in cast:
        var label=(str(actor.get("subject",""))+" "+str(actor.get("label",""))).to_lower()
        var rank=-1
        var match_order=ordinal.search(label)
        if match_order!=null:
            rank=int(match_order.get_string(1))-1
            if match_order.get_string(2)=="right":rank=ranked.size()-1-rank
        elif label.contains("left") and not label.contains("right"):rank=0
        elif label.contains("right") and not label.contains("left"):rank=ranked.size()-1
        elif (label.contains("center") or label.contains("middle")) and ranked.size()%2==1:rank=ranked.size()/2
        if rank>=0 and rank<ranked.size() and distinguishable:
            options[actor.id]=[ranked[rank].pose]
            continue
        var matches=[]
        for state in states:
            if state.actor_id!=actor.id:continue
            for i in range(candidates.size()):
                if _reference_pose_matches(state.text,candidates[i]) and i not in matches:matches.append(i)
        if matches.is_empty():
            for i in range(candidates.size()):matches.append(i)
        options[actor.id]=matches
    # Constraint propagation: a uniquely identified pose may disambiguate
    # the remaining actors, but an arbitrary detection order never may.
    var assignments=[]
    var used={}
    while assignments.size()<cast.size():
        var progress=false
        for actor in cast:
            if assignments.any(func(a):return a.actor==actor.id):continue
            var remaining=options[actor.id].filter(func(x):return not used.has(x))
            if remaining.is_empty():return []
            if remaining.size()==1:
                used[remaining[0]]=true
                assignments.append({"actor":actor.id,"pose":remaining[0]})
                progress=true
        if not progress:return []
    return assignments

# Reusable library poses can match different actors and many shots. Do not
# apply when more than one candidate fits a given actor/boundary. Preserve
# inherited poses across continuous boundaries and skip any manual captures.
func _apply_reference_library(candidates: Array) -> int:
    if candidates.is_empty() or timeline.shots.is_empty():return 0
    var cast=_pose_actor_scope()
    var matches=_reference_calendar_matches(timeline.shots,cast,candidates)
    var original=snapshot()
    var before=timeline.shots.duplicate(true)
    var staging_before=staging_movement
    staging_movement=true
    var changed=0
    for i in range(timeline.shots.size()):
        var shot=timeline.shots[i]
        if shot.get("end_authored",false) or not shot.keyframes.is_empty() or not shot.start_guide.is_empty() or not shot.end_guide.is_empty() or shot.has("movement_plan"):
            continue
        # A preceding generated boundary remains the next continuous start.
        # Where text-authored end rows did not change, inherit the actual
        # actor pose from the updated start, not the original draft pose.
        for side in ["start","end"]:
            if side=="start" and i>0 and shot.transition=="continuous":continue
            var state: Dictionary=shot[side].duplicate(true)
            if side=="end":
                for j in range(state.items.size()):
                    var row=state.items[j]
                    if row.kind!="actor":continue
                    var previous=before[i].start.items.filter(func(r):return r.id==row.id)
                    var current=shot.start.items.filter(func(r):return r.id==row.id)
                    if previous.size()==1 and current.size()==1 and row==previous[0]:
                        state.items[j]=current[0].duplicate(true)
            if not restore_snapshot(state,false):continue
            for actor_row in cast:
                var choices=matches.filter(func(m):return m.shot==i and m.ending==(side=="end") and m.actor==actor_row.id)
                if choices.size()!=1:continue
                var actor=_find(actor_row.id)
                if _retarget_reference_pose(actor,candidates[choices[0].pose],true):changed+=1
            _sync_contacts()
            var updated=snapshot()
            # Navigation state isn't authored by pose fitting.
            updated.camera=state.camera
            updated.selected=state.selected
            if updated!=shot[side]:
                if side=="end" and i+1<timeline.shots.size() and timeline.shots[i+1].transition=="continuous":
                    var next=timeline.shots[i+1]
                    if next.get("end_authored",false) or not next.keyframes.is_empty() or not next.start_guide.is_empty() or not next.end_guide.is_empty() or next.has("movement_plan"):continue
                if not timeline.set_boundary(i,side,updated):
                    timeline.shots.assign(before)
                    restore_snapshot(original,true)
                    staging_movement=staging_before
                    return 0
    var visible=timeline.shots[0].start
    restore_snapshot(visible,true)
    staging_movement=staging_before
    _refresh_shots()
    return changed

func _reference_candidates(result: Dictionary) -> Array:
    var candidates: Array=[]
    var raw: Array=result.get("pose_candidates",[]).duplicate()
    raw=raw.filter(func(c):return c is Dictionary and c.get("joints",[]) is Array)
    raw.sort_custom(func(a,b):return a.joints.size()>b.joints.size())
    for candidate in raw:
        var points={}
        for joint in candidate.joints:
            if joint is Dictionary and joint.has("type") and joint.has("x") and joint.has("y"):
                if not is_finite(float(joint.x)) or not is_finite(float(joint.y)) or float(joint.x)<0 or float(joint.x)>1 or float(joint.y)<0 or float(joint.y)>1:continue
                points[int(joint.type)]=Vector2(float(joint.x)*float(result.get("width",1))/maxf(1.0,float(result.get("height",1))),float(joint.y))
                if joint.get("z")!=null and float(joint.get("confidence",0))>=0.8 and is_finite(float(joint.z)):
                    points["depth_"+str(int(joint.type))]=float(joint.z)
        if points.keys().filter(func(key):return key is int).size()<12:continue
        if not [11,12,23,24].all(func(k):return points.has(k)):continue
        var center: Vector2=(points[23]+points[24])*.5
        var torso: float=center.distance_to((points[11]+points[12])*.5)
        if torso<.02:continue
        var duplicate=false
        for previous in candidates:
            var distance=0.0
            var shared=0
            for key in points:
                if key is int and previous.has(key):
                    distance+=points[key].distance_to(previous[key])
                    shared+=1
            var other_center: Vector2=(previous[23]+previous[24])*.5
            var other_torso: float=other_center.distance_to((previous[11]+previous[12])*.5)
            if (shared>=10 and distance/float(shared)<0.035) or (center.distance_to(other_center)<minf(torso,other_torso)*.28 and absf(torso-other_torso)<maxf(torso,other_torso)*.35):
                duplicate=true
                break
        if not duplicate:candidates.append(points)
    return candidates

func _preview_detected_poses(result: Dictionary) -> void:
    var candidates=_reference_candidates(result)
    if candidates.is_empty():
        _message("No reliable body pose found.")
        return
    var dialog=ConfirmationDialog.new()
    dialog.title="Assign reference pose"
    dialog.ok_button_text="Apply pose"
    var layout=VBoxContainer.new()
    var pose_choice=OptionButton.new()
    for i in range(candidates.size()):pose_choice.add_item("Detected pose "+str(i+1),i)
    layout.add_child(pose_choice)
    var actor_choice=OptionButton.new()
    var actor_ids: Array[String]=[]
    for item in items:
        if item.kind=="actor":
            actor_ids.append(item.id)
            actor_choice.add_item(item.label)
    if actor_ids.is_empty():
        dialog.free()
        _message("No actor available for reference pose.")
        return
    layout.add_child(actor_choice)
    var boundary=OptionButton.new()
    boundary.add_item("Opening pose")
    boundary.add_item("Ending pose")
    layout.add_child(boundary)
    # Suggest only a unique actor/boundary/candidate match from explicit
    # workflow boundary instructions. Confirmation protects authored poses.
    var shot_choice=OptionButton.new()
    for i in range(timeline.shots.size()):shot_choice.add_item("Shot "+str(i+1),i)
    if shot_index>=0:shot_choice.select(shot_index)
    layout.add_child(shot_choice)
    if not timeline.shots.is_empty():
        var matches=_reference_calendar_matches(timeline.shots,_pose_actor_scope(),candidates)
        if matches.size()==1 and actor_ids.has(matches[0].actor):
            shot_choice.select(matches[0].shot)
            pose_choice.select(matches[0].pose)
            actor_choice.select(actor_ids.find(matches[0].actor))
            boundary.select(1 if matches[0].ending else 0)
            var suggestion=Label.new()
            suggestion.text="Suggested from shot instructions. Confirm before replacing this boundary."
            suggestion.autowrap_mode=TextServer.AUTOWRAP_WORD_SMART
            layout.add_child(suggestion)
    var project=project_id
    var original_shots=timeline.shots.duplicate(true)
    var original_scene=snapshot()
    _add_scrollable_dialog_body(dialog,layout)
    add_child(dialog)
    dialog.confirmed.connect(func():
        var index=shot_choice.selected
        if project==project_id and original_shots==timeline.shots and original_scene==snapshot() and index>=0 and index<timeline.shots.size():
            var side="start" if boundary.selected==0 else "end"
            if side=="start" and index>0 and timeline.shots[index].transition=="continuous":
                _message("Edit the previous shot ending pose for a continuous boundary.")
                dialog.queue_free()
                return
            if not restore_snapshot(timeline.shots[index][side],false):
                _message("Could not restore shot boundary.")
                dialog.queue_free()
                return
            var actor=_find(actor_ids[actor_choice.selected])
            if _retarget_reference_pose(actor,candidates[pose_choice.selected]):
                shot_index=index
                _refresh_shots()
                _capture_boundary(side)
                _message("Reference limb pose applied to "+actor.label+". Refine depth and body orientation manually.")
            else:
                restore_snapshot(original_scene,false)
        else:
            _message("Project changed during reference assignment. Analyse again.")
        dialog.queue_free()
    )
    dialog.canceled.connect(dialog.queue_free)
    _show_scrollable_dialog(dialog)

# ML Kit image-space limb directions are projected into the current camera
# plane. This is a 2D pose fit, not a recovered metric 3D skeleton.
# Match explicit raised-arm and bent-knee states using measured joint
# geometry. Unsupported or ambiguous descriptions are not guessed.
func _reference_calendar_matches(shots: Array,cast: Array,candidates: Array) -> Array:
    var matches=[]
    for index in range(shots.size()):
        for ending in [false,true]:
            var boundary_index=index
            var boundary_ending=ending
            if not ending and index>0 and shots[index].transition=="continuous":
                boundary_index=index-1
                boundary_ending=true
            for state in MovementPlan.boundary_states(shots[index].action,cast,ending):
                for i in range(candidates.size()):
                    if _reference_pose_matches(state.text,candidates[i]):
                        var match_row={"actor":state.actor_id,"pose":i,"ending":boundary_ending,"shot":boundary_index}
                        if not matches.has(match_row):matches.append(match_row)
    return matches

func _reference_pose_matches(instruction: String,points: Dictionary) -> bool:
    var words=instruction.to_lower()
    # Whole-body states require both sides of the torso and legs. Reject
    # incomplete detections rather than classify an occluded body.
    var whole_body=words.contains("kneel") or words.contains("sit") or words.contains("seated") or words.contains("lying") or words.contains("lies") or words.contains("lie down") or words.contains("reclin") or words.contains("stand")
    if whole_body:
        for key in [11,12,23,24,25,26,27,28]:
            if not points.has(key):return false
        var shoulders: Vector2=(points[11]+points[12])*0.5
        var hips: Vector2=(points[23]+points[24])*0.5
        var torso=hips-shoulders
        if torso.length()<0.025:return false
        var knees: Vector2=(points[25]+points[26])*0.5
        var ankles: Vector2=(points[27]+points[28])*0.5
        var thighs=knees-hips
        var shins=ankles-knees
        if thighs.length()<0.015 or shins.length()<0.015:return false
        var horizontal=absf(torso.x)>absf(torso.y)*1.7
        var upright=torso.y>absf(torso.x)*1.7
        var thigh_down=thighs.y>absf(thighs.x)*1.3
        var thigh_level=absf(thighs.x)>absf(thighs.y)*1.3
        var shin_down=shins.y>absf(shins.x)*1.3
        var shin_level=absf(shins.x)>absf(shins.y)*1.3
        if words.contains("lying") or words.contains("lies") or words.contains("lie down") or words.contains("reclin"):
            return horizontal
        if words.contains("kneel"):return upright and thigh_down and shin_level
        if words.contains("sit") or words.contains("seated"):return upright and thigh_level and shin_down
        if words.contains("stand"):return upright and thigh_down and shin_down
    var side=-1
    if words.contains("left"):side=0
    if words.contains("right"):
        if side==0:return false
        side=1
    if side<0:return false
    if words.contains("arm") and (words.contains("rais") or words.contains("lift")):
        var shoulder=11+side
        var wrist=15+side
        if not points.has(shoulder) or not points.has(wrist):return false
        return points[wrist].y<points[shoulder].y-0.04
    if words.contains("knee") and (words.contains("bend") or words.contains("bent") or words.contains("flex")):
        var hip=23+side
        var knee=25+side
        var ankle=27+side
        if not points.has(hip) or not points.has(knee) or not points.has(ankle):return false
        var upper: Vector2=points[hip]-points[knee]
        var lower: Vector2=points[ankle]-points[knee]
        if upper.length()<0.01 or lower.length()<0.01:return false
        return absf(upper.angle_to(lower))<deg_to_rad(140.0)
    return false

func _retarget_reference_pose(actor: Dictionary,points: Dictionary,allow_support: bool=false) -> bool:
    if actor.is_empty() or not actor.get("joint_pins",{}).is_empty() or (not allow_support and not actor.get("support",{}).is_empty()):
        _message("Release support or pinned joints before applying a reference pose.")
        return false
    var rig=_rig(actor)
    if rig==null:return false
    var locks: Dictionary=actor.get("locked_joints",{})
    if not locks.is_empty():
        _message("Release joint locks before applying a reference pose.")
        return false
    var segments=[
        [11,13,"LeftArm","LeftForeArm"],[13,15,"LeftForeArm","LeftHand"],
        [12,14,"RightArm","RightForeArm"],[14,16,"RightForeArm","RightHand"],
        [23,25,"LeftUpLeg","LeftLeg"],[25,27,"LeftLeg","LeftFoot"],
        [24,26,"RightUpLeg","RightLeg"],[26,28,"RightLeg","RightFoot"]]
    var before=_bone_snapshot(actor)
    # Orient the torso before fitting its child limbs. Image-plane tilt is
    # observable; depth rotation is not reliably determined from 2D points.
    if not ContactPose.locked_support(actor.get("support",{})) and points.has(11) and points.has(12) and points.has(23) and points.has(24):
        var torso: Vector2=(points[11]+points[12]-points[23]-points[24])*0.5
        if torso.length()>0.025:
            var torso_world=render_camera.global_basis.x*torso.x-render_camera.global_basis.y*torso.y
            _aim_segment(rig,"Spine","Neck",rig.global_basis.inverse()*torso_world)
    for segment in segments:
        if not points.has(segment[0]) or not points.has(segment[1]):continue
        var delta: Vector2=points[segment[1]]-points[segment[0]]
        if delta.length()<0.005:continue
        var world_direction=render_camera.global_basis.x*delta.x-render_camera.global_basis.y*delta.y
        var depth_a="depth_"+str(segment[0])
        var depth_b="depth_"+str(segment[1])
        if points.has(depth_a) and points.has(depth_b):
            # ML Kit relative z increases away from the camera. Limit its
            # influence because monocular depth is not metric ground truth.
            var depth_delta=clampf(float(points[depth_b])-float(points[depth_a]),-delta.length()*2.0,delta.length()*2.0)
            world_direction-=render_camera.global_basis.z*depth_delta
        var direction=rig.global_basis.inverse()*world_direction
        _aim_segment(rig,segment[2],segment[3],direction)
    return _bone_snapshot(actor)!=before


func _cleanup_photo_analysis(result: Dictionary) -> void:
    # All native temporary images are consumed before the worker starts.
    var paths=[]
    for key in ["atlas","mask","depth","face_mask","face_depth"]:paths.append(result.get(key,""))
    if result.get("body_masks",{}) is Dictionary:paths.append_array(result.body_masks.values() if result.has("body_masks") else [])
    for path in paths:
        var p=str(path)
        if not p.is_empty() and p.get_file().begins_with("director-"):DirAccess.remove_absolute(p)

func _finish_character_analysis(job: Dictionary,result: Dictionary) -> void:
    var item=_find(job.actor)
    if item.is_empty() or item.kind!="actor" or item.get("reference","")!=job.path or not _identity_edit_allowed(job.actor):
        _message("Photo analysis ignored because the actor changed or was locked.")
        return
    if job.instance!=0 and item.node.get_instance_id()!=job.instance:return
    if job.has("views") and item.get("photo_views",{})!=job.views:return
    var changed_face=false
    var points=result.get("points",[])
    var changed_clothes=false
    var path=str(result.get("atlas",""))
    if not path.is_empty() and PhotoCharacter.valid_atlas(Image.load_from_file(path)):
        var stored=_copy_asset(path,"png")
        if not stored.is_empty():
            item.asset=stored
            changed_clothes=true
    # Late or repeated automatic analysis must not overwrite a manually
    # registered face (including an explicit reset to the neutral face).
    if FaceRegistration.valid(points) and not item.get("manual_face_fit",false):
        changed_face=_set_photo_points(item,points,false)
    elif changed_clothes and item.has("photo_points"):
        changed_face=_restore_photo_points(item,item.photo_points)
    timeline.set_actor_reference(item.id,item.reference,item.get("photo_points",[]),item.get("asset",""),item.get("photo_views",{}),item.get("manual_face_fit",false))
    _apply_actor_appearance(item)
    if not save_scene():
        _message("Photo appearance applied, but autosave failed.")
        return
    if _begin_character_volume(job,item,result):return
    var message="Photographic fit on the existing poseable actor saved (not a four-view 3D scan)."
    if item.get("manual_face_fit",false):message+=" Manual face fit retained."
    else:message+=" Face fitted automatically." if changed_face else " Face not confidently detected; use Fit face."
    message+=" Measured photo appearance applied to the rig." if changed_clothes else " Clothing not recovered."
    if result.get("views_used",[]) is Array and not result.get("views_used",[]).is_empty():message+=" %d view(s) analysed." % result.views_used.size()
    if result.get("unsupported_clothes",false):message+=" Skirt/dress shape uses approximate geometry."
    message+=" Unseen regions and body geometry are estimates."
    if result.has("clothing_error"):message+=" "+str(result.clothing_error)
    if result.has("volume_error"):message+=" 3D scan not completed: "+str(result.volume_error)
    _message(message)

func _begin_character_volume(job: Dictionary,item: Dictionary,result: Dictionary) -> bool:
    var masks=result.get("body_masks",{})
    if not masks is Dictionary:return false
    var observations={}
    var used={}
    for role in MultiViewObject.ROLES:
        if not masks.has(role) or not item.get("photo_views",{}).has(role):return false
        if used.has(item.photo_views[role]):
            _message("Assign a different full-body photograph for every direction. Reference preview only.")
            return true
        used[item.photo_views[role]]=true
        var photo=Image.load_from_file(item.photo_views[role])
        var mask=Image.load_from_file(str(masks[role]))
        if photo==null or photo.is_empty() or mask==null or mask.is_empty():return false
        observations[role]={"photo":photo,"mask":mask}
    var bind=CharacterVolume.capture(item.node)
    if bind.is_empty():
        _message("Cannot bind this rig; photo reference preview only.")
        return true
    var detail={"front_points":result.get("front_points",[]),"points":result.get("points",[])}
    if item.get("manual_face_fit",false):
        detail.points=item.get("photo_points",[]).duplicate()
        if Appearance.face_photo(item)==item.reference:detail.front_points=detail.points.duplicate()
    if result.has("face_mask"):
        detail.photo=Image.load_from_file(Appearance.face_photo(item))
        detail.mask=Image.load_from_file(str(result.face_mask))
    if result.has("face_depth"):detail.depth=Image.load_from_file(str(result.face_depth))
    job.role="character_volume"
    job.views=item.photo_views.duplicate(true)
    job.face_points=item.get("photo_points",[]).duplicate()
    job.manual_face=item.get("manual_face_fit",false)
    photo_analysis_job=job
    character_volume_bind=bind
    character_volume_thread=Thread.new()
    _message("Building and rigging the poseable 3D character from four photos…")
    if character_volume_thread.start(func():return CharacterVolume.build(observations,detail,bind))!=OK:
        character_volume_thread=null
        character_volume_bind={}
        photo_analysis_job={}
        _message("Could not start 3D reconstruction; reference preview only.")
    return true

func _poll_character_volume() -> void:
    if character_volume_thread==null or character_volume_thread.is_alive():return
    var result: Dictionary=character_volume_thread.wait_to_finish()
    character_volume_thread=null
    var bind=character_volume_bind
    character_volume_bind={}
    var job=photo_analysis_job
    photo_analysis_job={}
    if job.get("role","")!="character_volume" or job.get("project","")!=project_id:return
    var item=_find(job.actor)
    if item.is_empty() or item.kind!="actor" or item.get("photo_views",{})!=job.views or (job.instance!=0 and item.node.get_instance_id()!=job.instance) or not _identity_edit_allowed(job.actor) or capturing or guide_batch_active:
        _message("3D reconstruction discarded because the actor or project changed, or a shot is busy.")
        return
    if job.get("face_points",[])!=item.get("photo_points",[]) or job.get("manual_face",false)!=item.get("manual_face_fit",false):
        _message("Face fit changed during reconstruction. Kept the edited fitted actor; apply photographs again to rebuild its scan.")
        return
    if not result.has("mesh"):
        _message("3D reconstruction rejected: "+str(result.get("error","Cannot align photo views."))+" Reference preview only.")
        return
    var temporary=ProjectSettings.globalize_path("user://director_character_"+job.id+".glb")
    if not CharacterVolume.save_glb(result.mesh,bind,temporary):
        DirAccess.remove_absolute(temporary)
        _message("The reconstructed rig could not be exported; reference preview only.")
        return
    var stored=_copy_asset(temporary,"glb",CharacterVolume.MAX_FILE_BYTES)
    DirAccess.remove_absolute(temporary)
    var data=_scan_data(stored,item.preset,item.node)
    if data.is_empty():
        _message("The reconstructed rig did not pass saved-asset verification; reference preview only.")
        return
    item.scan_asset=stored
    timeline.set_actor_scan(item.id,stored)
    _apply_actor_appearance(item)
    _refresh_items()
    var description="Poseable four-view 3D character saved. Photo-derived body, clothing and hair silhouette; unseen surfaces estimated."
    if result.get("face_depth",false):description+=" Photo-derived facial relief applied."
    if not item.get("wardrobe",{}).is_empty() and not item.get("wardrobe_from_prompt",false):description+=" Clear the wardrobe override to display the scan."
    _message(description if save_scene() else "3D character installed; autosave failed. Save the project now.")

func _scan_data(path: String,preset: String,actor: Node3D=null) -> Dictionary:
    if path.is_empty() or not FileAccess.file_exists(path):return {}
    var cache_key=preset+"|"+path
    if scan_cache.has(cache_key):return scan_cache[cache_key]
    var detached: Node3D
    if actor==null:
        var asset=loaded_assets.get(preset)
        if asset==null:asset=load("res://assets/"+preset+".glb")
        if not asset is PackedScene:return {}
        detached=asset.instantiate()
        actor=detached
    var rigs=actor.find_children("*","Skeleton3D",true,false)
    var data=CharacterVolume.read_glb(path,rigs[0]) if not rigs.is_empty() else {}
    if detached!=null:detached.free()
    if not data.is_empty():
        if scan_cache.size()>=4:scan_cache.clear()
        scan_cache[cache_key]=data
    return data

func _clear_scan(item: Dictionary) -> void:
    if not item.has("scan_asset"):return
    item.erase("scan_asset")
    CharacterVolume.remove(item.node)
    timeline.set_actor_scan(item.id,"")

func _finish_object_analysis(job: Dictionary,result: Dictionary) -> void:
    if capturing or guide_batch_active or items.size()>=MAX_ITEMS:
        _message("Object analysis finished, but the scene is busy or full. Retry import.")
        return
    var photo=Image.load_from_file(job.path)
    var mask=Image.load_from_file(str(result.get("mask","")))
    var depth=Image.load_from_file(str(result.get("depth","")))
    var temporary=ProjectSettings.globalize_path("user://director_reconstruction_"+job.id+".glb")
    if not PhotoReconstruction.save_glb(photo,mask,depth,temporary):
        _message("No usable 3D shape found. Try a clear single-object photo with visible depth.")
        DirAccess.remove_absolute(temporary)
        return
    _install_reconstructed_object(temporary,false,job.path,{"front":job.path})

func _install_reconstructed_object(temporary: String,multi: bool,reference: String,views: Dictionary) -> void:
    var asset=_copy_asset(temporary,"glb")
    DirAccess.remove_absolute(temporary)
    if asset.is_empty():
        _message("Reconstructed mesh could not be saved.")
        return
    var id=add_prop("Custom",null,"","Reconstructed object",asset)
    if id.is_empty():
        _message("Reconstructed mesh could not be loaded.")
        return
    var imported=_find(id)
    # Keep the original visual identity of the object separate from its GLB.
    # The existing snapshot, asset manifest and backup map retain this path.
    imported.reference=reference
    imported.photo_views=views.duplicate(true)
    imported.node.scale=Vector3.ONE*.5
    _ground_prop(imported)
    _select(id)
    _show_panel(false)
    var description="Four-view 3D object added. Unseen concavities are estimated." if multi else "3D object added. Unseen surfaces are estimated."
    _message(description+" Pinch or twist to resize or rotate." if save_scene() else "3D object added; autosave failed.")

func _identity_edit_allowed(actor_id: String) -> bool:
    var manifest=exchange_manifest
    if manifest.is_empty():manifest=ShotExchange.load_manifest(_project_manifest_path())
    if manifest.is_empty():return true
    if manifest.get("project_id","")!=project_id or manifest.shots.size()!=timeline.shots.size():return false
    for index in range(manifest.shots.size()):
        var record=manifest.shots[index]
        if record.status=="pending" and not FileAccess.file_exists(_exchange_original_request_path(record)):continue
        for speaker in timeline.shot_speakers(index):
            if speaker.actor_id==actor_id:return false
    return true

# Picker thumbnails stay independent of the optional three-point face fit.
func _actor_reference_thumbnail(path: String) -> Texture2D:
    if path.is_empty():return null
    if actor_reference_thumbnails.has(path):return actor_reference_thumbnails[path]
    var file=FileAccess.open(path,FileAccess.READ)
    if file==null or file.get_length()>33554432 or file.get_length()==0:return null
    if path.get_extension().to_lower()=="png" and file.get_buffer(8)!=PackedByteArray([137,80,78,71,13,10,26,10]):return null
    file.close()
    var image=Image.load_from_file(path)
    if image==null or image.is_empty():return null
    var scale=40.0/maxi(image.get_width(),image.get_height())
    image.resize(maxi(1,roundi(image.get_width()*scale)),maxi(1,roundi(image.get_height()*scale)),Image.INTERPOLATE_LANCZOS)
    var texture=ImageTexture.create_from_image(image)
    # Bound the UI cache; source media remain in the content-addressed store.
    if actor_reference_thumbnails.size()>=64:actor_reference_thumbnails.clear()
    actor_reference_thumbnails[path]=texture
    return texture

func _assign_actor_reference(actor_id: String,path: String) -> bool:
    var item=_find(actor_id)
    if item.is_empty() or item.kind!="actor" or not Appearance.valid_reference(path):return false
    if not path.is_empty() and _actor_reference_thumbnail(path)==null:return false
    if not _identity_edit_allowed(actor_id):
        _message("Identity is locked by a preserved render request. Use a new actor or project to avoid changing completed/active shots.")
        return false
    # Update editable scene boundaries/keyframes only. Never mutate a saved
    # immutable request, result, clip or revision history.
    if item.get("reference","")!=path:
        CharacterFit.clear_fit(item.node)
        _clear_scan(item)
        PhotoCharacter.reset(item.node)
        FaceRegistration.project(item.node,[],null)
        item.erase("photo_points")
        item.erase("manual_face_fit")
        item.erase("asset")
        item.erase("photo_views")
        item.reference=path
        _apply_actor_appearance(item)
    timeline.set_actor_reference(actor_id,path,item.get("photo_points",[]),item.get("asset",""),item.get("photo_views",{}),item.get("manual_face_fit",false))
    item.reference=path
    _refresh_items()
    _message("Identity reference cleared for "+item.label if path.is_empty() else "Identity photo assigned to "+item.label+" across its editable shots.")
    return true

func _restore_photo_points(item: Dictionary,points: Array) -> bool:
    var photo=Appearance.face_photo(item)
    CharacterFit.clear_fit(item.node)
    PhotoCharacter.reset(item.node)
    var texture: Texture2D
    if not points.is_empty():
        if not FaceRegistration.valid(points) or not FileAccess.file_exists(photo):return false
        var image=Image.load_from_file(photo)
        if image==null or image.is_empty():return false
        texture=ImageTexture.create_from_image(image)
    var fit={}
    if not str(item.get("asset","")).is_empty():
        fit=PhotoCharacter.face_fit(Image.load_from_file(item.asset))
    if not FaceRegistration.project(item.node,points,texture,fit):return false
    if points.is_empty():item.erase("photo_points")
    else:item.photo_points=points.duplicate()
    return true

func _set_photo_points(item: Dictionary,points: Array,manual: bool=true) -> bool:
    if item.is_empty() or item.kind!="actor" or not _identity_edit_allowed(item.id):return false
    if not _restore_photo_points(item,points):return false
    if manual:item.manual_face_fit=true
    timeline.set_actor_reference(item.id,item.reference,points,null,null,item.get("manual_face_fit",false))
    _apply_actor_appearance(item)
    return true

func _fit_photo() -> void:
    var item=_find(selected_id)
    if item.is_empty() or item.kind!="actor" or not FileAccess.file_exists(Appearance.face_photo(item)):
        _message("Choose an actor and a front-facing character photo first.")
        return
    if item.has("scan_asset"):
        _message("This character has a registered 3D surface. Reimport its photographs to rebuild the face.")
        return
    var image=Image.load_from_file(Appearance.face_photo(item))
    if image==null or image.is_empty():return
    var dialog=ConfirmationDialog.new()
    dialog.title="Fit face to photo"
    dialog.dialog_hide_on_ok=false
    dialog.ok_button_text="Apply"
    dialog.get_ok_button().disabled=true
    var layout=VBoxContainer.new()
    var tip=Label.new()
    layout.add_child(tip)
    var picture=TextureRect.new()
    picture.name="PhotoLandmarks"
    picture.expand_mode=TextureRect.EXPAND_IGNORE_SIZE
    picture.stretch_mode=TextureRect.STRETCH_KEEP_ASPECT_CENTERED
    picture.texture=ImageTexture.create_from_image(image)
    picture.custom_minimum_size=Vector2(260,180)
    picture.size_flags_vertical=Control.SIZE_EXPAND_FILL
    picture.mouse_filter=Control.MOUSE_FILTER_STOP
    layout.add_child(picture)
    var points=[]
    var tips=["Tap the eye on the left of the photo.","Tap the eye on the right.","Tap the middle of the lips.","Apply or tap again to restart."]
    tip.text=tips[0]
    picture.gui_input.connect(func(event):
        if not (event is InputEventMouseButton and event.button_index==MOUSE_BUTTON_LEFT and event.pressed):return
        var ratio=picture.size/Vector2(image.get_size())
        var size=Vector2(image.get_size())*minf(ratio.x,ratio.y)
        var pos=(event.position-(picture.size-size)*0.5)/size
        if not Rect2(0,0,1,1).has_point(pos):return
        if points.size()==6:points.clear()
        points.append_array([pos.x,pos.y])
        tip.text=tips[int(points.size()/2)]
        dialog.get_ok_button().disabled=not FaceRegistration.valid(points)
        if points.size()==6 and dialog.get_ok_button().disabled:tip.text="Check the three points. Tap to retry."
        picture.queue_redraw()
    )
    picture.draw.connect(func():
        var ratio=picture.size/Vector2(image.get_size())
        var size=Vector2(image.get_size())*minf(ratio.x,ratio.y)
        for i in range(0,points.size(),2):
            var p=(picture.size-size)*0.5+Vector2(points[i],points[i+1])*size
            picture.draw_circle(p,6,Color.BLACK,false,3)
            picture.draw_circle(p,6,Color.CYAN,false,1.5)
    )
    var original=item.node
    var path=Appearance.face_photo(item)
    var apply=func(value):
        if not is_instance_valid(original) or _find(item.id).get("node")!=original or Appearance.face_photo(item)!=path or not _set_photo_points(item,value):
            tip.text="Cannot update this actor. Check the render lock."
            return
        if not save_scene():
            tip.text="Face alignment applied, but project recovery save failed."
            return
        dialog.queue_free()
    dialog.confirmed.connect(func():apply.call(points))
    dialog.add_button("Reset face fit",true,"reset")
    dialog.custom_action.connect(func(action):
        if action=="reset":apply.call([])
    )
    dialog.canceled.connect(dialog.queue_free)
    dialog.add_child(layout)
    add_child(dialog)
    dialog.popup_centered_ratio(0.78)

func _set_actor_wardrobe(actor_id: String,value: Dictionary,from_prompt: bool=false) -> bool:
    var item=_find(actor_id)
    if item.is_empty() or item.kind!="actor" or not Appearance.valid_wardrobe(value):return false
    var packed=Appearance.packed_wardrobe(value)
    if packed.is_empty():item.erase("wardrobe")
    else:item.wardrobe=packed
    if from_prompt and not packed.is_empty():item.wardrobe_from_prompt=true
    else:item.erase("wardrobe_from_prompt")
    _apply_actor_appearance(item)
    return true

func _apply_actor_appearance(item: Dictionary) -> void:
    CharacterFit.clear_fit(item.node)
    var wardrobe: Dictionary=item.get("wardrobe",{})
    # Imported descriptions are provisional appearance, not a user-selected
    # wardrobe override. The original H3 text and wardrobe metadata remain
    # intact; real photo observations determine the fitted preview/scan.
    if item.get("wardrobe_from_prompt",false) and (item.has("scan_asset") or not str(item.get("asset","")).is_empty()):
        wardrobe={}
    if wardrobe.is_empty() and item.has("scan_asset"):
        var data=_scan_data(item.scan_asset,item.preset,item.node)
        var previous=item.node.find_child(CharacterVolume.MESH_NAME,true,false)
        if not data.is_empty() and (previous!=null and previous.mesh==data.mesh or CharacterVolume.install(item.node,data)):
            FacePose.apply(item.node,item.get("face",{}))
            CharacterFit.apply(item.node,item.get("appearance_fit",{}))
            CharacterFit.display(item.node,item.get("appearance_mode","photo"))
            return
    CharacterVolume.remove(item.node)
    PhotoCharacter.reset(item.node)
    var display=wardrobe.duplicate(true)
    var atlas: Image=null
    if not str(item.get("asset","")).is_empty():
        atlas=Image.load_from_file(item.asset)
    if PhotoCharacter.valid_atlas(atlas):
        var cut=PhotoCharacter.garment_cut(atlas)
        # A face/body reference does not authorize inventing a shirt.
        # Only a positively identified garment cut may change the outfit.
        if not display.has("top") and not cut.is_empty():
            display.top=cut
    var observed=null
    if PhotoCharacter.detailed(atlas):
        observed={"top":PhotoCharacter.has_slot(atlas,0),"bottom":PhotoCharacter.has_slot(atlas,1),"footwear":PhotoCharacter.has_slot(atlas,2)}
    Appearance.apply_garments(item.node,display,observed)
    if PhotoCharacter.detailed(atlas) and PhotoCharacter.has_slot(atlas,4):
        var hair=item.node.find_child("Hair",true,false) as MeshInstance3D
        if hair!=null:hair.visible=true
    if PhotoCharacter.valid_atlas(atlas):PhotoCharacter.apply(item.node,atlas,wardrobe)
    CharacterFit.apply(item.node,item.get("appearance_fit",{}))
    CharacterFit.display(item.node,item.get("appearance_mode","photo"))

# Stable actor identity adjustments are shared across editable shots.
# Display-only mode changes never recalculate meshes or change guides.
func _set_actor_personalization(actor_id: String,fit: Dictionary,mode: String) -> bool:
    var item=_find(actor_id)
    if item.get("kind")!="actor" or not CharacterFit.valid(fit) or mode not in CharacterFit.MODES or capturing or guide_batch_active:return false
    var packed=CharacterFit.packed(fit)
    var changed=item.get("appearance_fit",{})!=packed
    if changed and not _identity_edit_allowed(actor_id):return false
    if packed.is_empty():item.erase("appearance_fit")
    else:item.appearance_fit=packed
    if mode=="photo":item.erase("appearance_mode")
    else:item.appearance_mode=mode
    if changed:_apply_actor_appearance(item)
    else:CharacterFit.display(item.node,mode)
    timeline.set_actor_personalization(actor_id,packed,mode)
    return true

func _edit_actor_personalization() -> void:
    var item=_find(selected_id)
    if item.get("kind")!="actor":_message("Select an actor first.");return
    var actor_id: String=item.id
    var instance: int=item.node.get_instance_id()
    var project=project_id
    var original: Dictionary=item.get("appearance_fit",{}).duplicate(true)
    var dialog=ConfirmationDialog.new()
    dialog.name="ActorPersonalization"
    dialog.title="Appearance & body fit — "+item.label
    dialog.ok_button_text="Save personalized actor"
    dialog.dialog_hide_on_ok=false
    var layout=VBoxContainer.new()
    var status=Label.new()
    status.autowrap_mode=TextServer.AUTOWRAP_WORD_SMART
    var views: Dictionary=item.get("photo_views",{}).duplicate(true)
    if not views.has("front") and item.get("reference","")!="":views.front=item.reference
    status.text="No identity photo assigned." if views.is_empty() else "Identity photos ("+str(views.size())+"): "+", ".join(views.keys())
    layout.add_child(status)
    var view_row=HBoxContainer.new()
    layout.add_child(view_row)
    for role in Appearance.PHOTO_VIEWS:
        if not views.has(role):continue
        var column=VBoxContainer.new()
        view_row.add_child(column)
        var thumb=TextureRect.new()
        thumb.custom_minimum_size=Vector2(48,64)
        thumb.expand_mode=TextureRect.EXPAND_IGNORE_SIZE
        thumb.stretch_mode=TextureRect.STRETCH_KEEP_ASPECT_CENTERED
        thumb.texture=_actor_reference_thumbnail(views[role])
        column.add_child(thumb)
        var name=Label.new()
        name.text=role.capitalize()
        column.add_child(name)
    var mode=_category_selector(layout,"AppearanceDisplay",["Photographic appearance","Gray fitted actor","Photo + rig wire"])
    mode.select(CharacterFit.MODES.find(item.get("appearance_mode","photo")))
    var tip=Label.new()
    tip.autowrap_mode=TextServer.AUTOWRAP_WORD_SMART
    tip.text="Fit the visible surface without changing joint positions, contacts or the actor's identity. Gray and rig views are for editing; shot guides keep the photographic appearance."
    layout.add_child(tip)
    var ranges={}
    var scanned=item.has("scan_asset")
    for key in CharacterFit.RANGES:
        var label=Label.new()
        label.text={"width":"Torso width","depth":"Torso depth","hair_length":"Hair length"}[key]
        layout.add_child(label)
        var slider=_touch_slider()
        slider.name="Fit_"+key
        slider.min_value=CharacterFit.RANGES[key][0]
        slider.max_value=CharacterFit.RANGES[key][1]
        slider.step=.01
        slider.value=original.get(key,1.0)
        slider.custom_minimum_size.y=48
        slider.editable=not (scanned and key=="hair_length")
        var row=HBoxContainer.new()
        slider.size_flags_horizontal=Control.SIZE_EXPAND_FILL
        var value=Label.new()
        value.text="%d%%" % roundi(slider.value*100)
        slider.value_changed.connect(func(v):value.text="%d%%" % roundi(v*100))
        row.add_child(slider)
        row.add_child(value)
        layout.add_child(row)
        ranges[key]=slider
    var colors={}
    var toggles={}
    for key in ["skin","hair"]:
        var row=HBoxContainer.new()
        layout.add_child(row)
        var check=CheckBox.new()
        check.name="FitUse_"+key
        check.text=key.capitalize()+" color override"
        check.button_pressed=original.has(key)
        check.disabled=scanned
        check.size_flags_horizontal=Control.SIZE_EXPAND_FILL
        row.add_child(check)
        var picker=ColorPickerButton.new()
        picker.name="FitColor_"+key
        picker.edit_alpha=false
        picker.color=Color.html(original[key]) if original.has(key) else (Color("#b78266") if key=="skin" else Color("#49342b"))
        picker.custom_minimum_size=Vector2(64,48)
        picker.disabled=scanned
        row.add_child(picker)
        colors[key]=picker
        toggles[key]=check
    var reset=_button(layout,"Reset manual fit",func():
        for key in ranges:
            if ranges[key].editable:ranges[key].value=1.0
        for key in toggles:
            if not toggles[key].disabled:toggles[key].button_pressed=false
    )
    reset.disabled=not _identity_edit_allowed(actor_id)
    if scanned:
        var note=Label.new()
        note.autowrap_mode=TextServer.AUTOWRAP_WORD_SMART
        note.text="A combined photo scan supports torso fitting. Separate hair and skin edits apply to the fitted template, not the combined scan."
        layout.add_child(note)
    var current_actor=func()->bool:
        var now=_find(actor_id)
        return project_id==project and now.get("kind")=="actor" and now.node.get_instance_id()==instance
    var analyse=_button(layout,"Apply photographic appearance",func():
        if not current_actor.call():return
        var now=_find(actor_id)
        if now.get("reference","")=="" or not _identity_edit_allowed(actor_id) or capturing or guide_batch_active or not photo_analysis_job.is_empty():return
        dialog.queue_free()
        var assigned: Dictionary=now.get("photo_views",{"front":now.reference})
        _apply_character_views(actor_id,assigned,project,instance)
    )
    analyse.disabled=views.is_empty() or not _identity_edit_allowed(actor_id) or not photo_analysis_job.is_empty()
    var error=Label.new()
    error.autowrap_mode=TextServer.AUTOWRAP_WORD_SMART
    layout.add_child(error)
    dialog.confirmed.connect(func():
        if not current_actor.call():error.text="Actor or project changed.";return
        var fit=original.duplicate(true)
        for key in ranges:
            if ranges[key].editable:fit[key]=ranges[key].value
        for key in toggles:
            if toggles[key].disabled:continue
            if toggles[key].button_pressed:fit[key]="#"+colors[key].color.to_html(false)
            else:fit.erase(key)
        if not _set_actor_personalization(actor_id,fit,CharacterFit.MODES[mode.selected]):
            error.text="Cannot change identity fit while a shot is locked or busy.";return
        if not save_scene():error.text="Appearance applied, but autosave failed.";return
        _message("Personalized actor saved. Poses, references and wardrobe retained.")
        dialog.queue_free()
    )
    dialog.canceled.connect(dialog.queue_free)
    _add_scrollable_dialog_body(dialog,layout)
    add_child(dialog)
    _show_scrollable_dialog(dialog)

func _edit_wardrobe() -> void:
    var item=_find(selected_id)
    if item.is_empty() or item.kind!="actor":
        _message("Select an actor to edit clothing.")
        return
    var actor_id: String=item.id
    var actor_node: Node3D=item.node
    var requested_project=project_id
    var dialog=ConfirmationDialog.new()
    dialog.title="Character wardrobe — "+item.label
    dialog.ok_button_text="Save clothing"
    dialog.dialog_hide_on_ok=false
    var layout=VBoxContainer.new()
    layout.custom_minimum_size=Vector2(290,320)
    var info=Label.new()
    info.autowrap_mode=TextServer.AUTOWRAP_WORD_SMART
    info.text="Identity: "+item.label+" / "+item.preset.replace("_"," ")+". Clothing edits affect this pose only; save the shot boundary or keyframe."
    layout.add_child(info)
    var reference=item.get("reference","")
    var thumbnail=TextureRect.new()
    thumbnail.name="ActorIdentityThumbnail"
    thumbnail.custom_minimum_size=Vector2(0,100)
    thumbnail.expand_mode=TextureRect.EXPAND_IGNORE_SIZE
    thumbnail.stretch_mode=TextureRect.STRETCH_KEEP_ASPECT_CENTERED
    if reference!="":
        var image=Image.load_from_file(reference)
        if image!=null and not image.is_empty():thumbnail.texture=ImageTexture.create_from_image(image)
    thumbnail.visible=thumbnail.texture!=null
    layout.add_child(thumbnail)
    var photo_label=Label.new()
    photo_label.autowrap_mode=TextServer.AUTOWRAP_WORD_SMART
    photo_label.text="Identity reference assigned (shared across this actor's shots)." if thumbnail.visible else "No identity image. Use Character photo to choose one."
    layout.add_child(photo_label)
    var fields={}
    for key in Appearance.WARDROBE_FIELDS:
        var field=LineEdit.new()
        field.name="Wardrobe_"+key
        field.placeholder_text=key.capitalize()+" — blank keeps reference"
        field.max_length=160
        field.text=item.get("wardrobe",{}).get(key,"")
        layout.add_child(field)
        fields[key]=field
    var outfits=OptionButton.new()
    outfits.name="OutfitPreset"
    outfits.add_item("Choose a fitted outfit")
    outfits.add_item("Slate mannequin")
    outfits.add_item("T-shirt and trousers")
    outfits.add_item("Shirt and trousers")
    if item.node.find_child("Outfit_formal",true,false)!=null:outfits.add_item("Formal suit")
    outfits.item_selected.connect(func(index):
        if index==0:return
        fields.top.text=["","","T-shirt","Shirt","Formal suit"][index]
        fields.bottom.text="Trousers" if index in [2,3] else ""
        fields.footwear.text="Shoes" if index in [2,3] else ""
    )
    layout.add_child(outfits)
    var clear=CheckBox.new()
    clear.name="ClearIdentityReference"
    clear.text="Clear identity reference across actor's shots"
    clear.visible=reference!=""
    layout.add_child(clear)
    var note=Label.new()
    note.autowrap_mode=TextServer.AUTOWRAP_WORD_SMART
    note.text="Use a fitted outfit and type a color, such as blue shirt. Other clothing details stay in the shot instructions."
    layout.add_child(note)
    _add_scrollable_dialog_body(dialog,layout)
    add_child(dialog)
    dialog.confirmed.connect(func():
        var current=_find(actor_id)
        if project_id!=requested_project or current.is_empty() or current.node!=actor_node:
            note.text="Actor or project changed; edits were not applied."
            return
        var draft={}
        for key in Appearance.WARDROBE_FIELDS:draft[key]=fields[key].text
        if not Appearance.valid_wardrobe(draft):
            note.text="Invalid clothing text. Use a single line per item."
            return
        if clear.button_pressed and not _assign_actor_reference(actor_id,""):
            note.text="Identity is locked by an existing render request."
            return
        if _set_actor_wardrobe(actor_id,draft):
            if not save_scene():
                note.text="Clothing applied, but project recovery save failed."
                return
            _message("Wardrobe saved for "+current.label+". Capture the shot boundary or keyframe to include it in H3.")
            dialog.queue_free()
    )
    dialog.canceled.connect(dialog.queue_free)
    _show_scrollable_dialog(dialog)

func _accept_picked_file(role: String,target: String,path: String,requested_project: String="",target_instance: int=0):
    if not requested_project.is_empty() and requested_project!=project_id:
        _message("Picker belongs to a different project; file ignored.")
        return
    match role:
        "project":
            _load_project_path(path)
        "result":
            _exchange_read_result_path(path)
        "background":
            if capturing or guide_batch_active:
                _message("Finish guide capture before importing a background.")
                return
            var p=import_photo(path)
            if p!="" and set_background(p):
                if save_scene():_message("Background imported and saved. Adjust framing and floor to match.")
                else:_message("Background imported, but project autosave failed.")
                _edit_studio()
            else:_message("Invalid background image.")
        "workflow_photo":
            _message("Imported positioning reference replaced; mannequin identities and poses unchanged." if _replace_workflow_photo(target,path) else "Could not replace imported positioning reference.")
        "character":
            _character_photos_chosen([path],target,requested_project,target_instance)
        "object_image", "object_3d":
            if capturing or guide_batch_active:
                _message("Finish guide capture before reconstructing an object.")
                return
            var p=import_photo(path)
            if p.is_empty():
                _message("Invalid object image.")
                return
            _start_photo_analysis("object_3d",p,"",0)
        "object":
            var p=_copy_asset(path,"glb")
            if p!="" and add_prop("Custom",null,"",path.get_file().get_basename(),p)!="":
                if save_scene():_message("Object imported and saved.")
                else:_message("Object imported, but project autosave failed.")
            else:_message("Could not import GLB object.")
        "soundtrack":
            var ext=path.get_extension().to_lower()
            var p=_copy_asset(path,ext,200000000)
            if p!="":
                soundtrack_path=p
                if save_scene():_message("Continuous soundtrack imported and saved.")
                else:_message("Soundtrack imported, but project autosave failed.")
            else:_message("Soundtrack not imported.")


func _refresh_joint_menu() -> void:
    if joint_menu==null:return
    joint_controls_updating=true
    joint_menu.clear()
    var item=_find(selected_id)
    var rig=_rig(item) if not item.is_empty() else null
    if rig!=null:
        for bone_index in range(rig.get_bone_count()):
            joint_menu.add_item(rig.get_bone_name(bone_index))
            joint_menu.set_item_metadata(joint_menu.item_count-1,bone_index)
    joint_controls_updating=false
    _refresh_joint_controls()

func _selected_joint() -> Dictionary:
    var item=_find(selected_id)
    if item.is_empty() or joint_menu==null or joint_menu.selected<0:return {}
    var rig=_rig(item)
    if rig==null:return {}
    var bone_index=int(joint_menu.get_item_metadata(joint_menu.selected))
    if bone_index<0 or bone_index>=rig.get_bone_count():return {}
    return {"item":item,"rig":rig,"index":bone_index,"name":rig.get_bone_name(bone_index)}

func _refresh_joint_controls() -> void:
    if joint_rotation.is_empty():return
    joint_controls_updating=true
    var joint=_selected_joint()
    var angles=Vector3.ZERO
    var locked=false
    if not joint.is_empty():
        angles=joint.rig.get_bone_pose_rotation(joint.index).get_euler()*180.0/PI
        locked=joint.item.get("locked_joints",{}).has(joint.name)
    for i in range(joint_rotation.size()):
        _set_spin_editable(joint_rotation[i],not joint.is_empty() and not locked)
        joint_rotation[i].value=[angles.x,angles.y,angles.z][i]
    if joint_lock_button!=null:
        joint_lock_button.disabled=joint.is_empty()
        joint_lock_button.text="Unlock joint" if locked else "Lock joint"
    joint_controls_updating=false

func _apply_joint_rotation(axis: int=-1) -> void:
    if joint_controls_updating:return
    var joint=_selected_joint()
    if joint.is_empty() or joint.item.get("locked_joints",{}).has(joint.name):return
    var original=joint.rig.get_bone_pose_rotation(joint.index)
    var root_transform: Transform3D=joint.item.node.global_transform
    var angles: Vector3=original.get_euler()
    if axis<0:angles=Vector3(deg_to_rad(joint_rotation[0].value),deg_to_rad(joint_rotation[1].value),deg_to_rad(joint_rotation[2].value))
    else:angles[axis]=deg_to_rad(joint_rotation[axis].value)
    joint.rig.set_bone_pose_rotation(joint.index,Basis.from_euler(angles).get_rotation_quaternion())
    joint.rig.force_update_all_bone_transforms()
    _sync_contacts()
    if not TouchPose.pins_match(joint.rig,joint.item.get("joint_pins",{})):
        joint.rig.set_bone_pose_rotation(joint.index,original)
        joint.item.node.global_transform=root_transform
        joint.rig.force_update_all_bone_transforms()
        _sync_contacts()
        _refresh_joint_controls()
        _message("This rotation would move a pinned joint.")
        return
    # A manually adjusted joint is project state, not a transient preview.
    # Preserve it before Android can reclaim the editor process.
    if not save_scene():
        _message("Joint pose changed, but project autosave failed.")

func _toggle_joint_lock() -> void:
    var joint=_selected_joint()
    if joint.is_empty():return
    var locks=joint.item.get("locked_joints",{}).duplicate()
    if locks.has(joint.name):
        locks.erase(joint.name)
        if joint.item.has("joint_pins"):joint.item.joint_pins.erase(joint.name)
    else:locks[joint.name]=true
    joint.item["locked_joints"]=locks
    _refresh_joint_controls()
    if not save_scene():
        _message("Joint lock changed, but project autosave failed.")

func _rig(item: Dictionary) -> Skeleton3D:
    if item.get("kind")!="actor":return null
    var rigs=item.node.find_children("*","Skeleton3D",true,false)
    return null if rigs.is_empty() else rigs[0]

func _bone_snapshot(item: Dictionary) -> Dictionary:
    var out={}
    var rig=_rig(item)
    if rig==null:return out
    for i in range(rig.get_bone_count()):
        var q=rig.get_bone_pose_rotation(i)
        var p=rig.get_bone_pose_position(i)
        out[rig.get_bone_name(i)]=[q.x,q.y,q.z,q.w,p.x,p.y,p.z]
    return out

func _apply_bones(item: Dictionary, data: Dictionary):
    var rig=_rig(item)
    if rig==null:return
    for name in data:
        var i=rig.find_bone(name)
        var v=data[name]
        if i>=0 and v is Array and v.size()==7:
            rig.set_bone_pose_rotation(i,Quaternion(v[0],v[1],v[2],v[3]).normalized())
            rig.set_bone_pose_position(i,Vector3(v[4],v[5],v[6]))
    rig.force_update_all_bone_transforms()

func _aim_segment(rig: Skeleton3D, a: String, b: String, direction: Vector3):
    var i=ContactPose.bone(rig,a);var j=ContactPose.bone(rig,b)
    if i<0 or j<0:return
    rig.force_update_all_bone_transforms()
    var old=rig.get_bone_global_pose(i)
    var diff=rig.get_bone_global_pose(j).origin-old.origin
    if diff.length()<.0001:return
    # The target direction is in skeleton coordinates. Godot 4 bone pose
    # rotation is already the local transform relative to its parent
    # (reset_bone_poses initializes it from rest). Do not invert rest again.
    var rotate=Quaternion(diff.normalized(),direction.normalized())
    var wanted=Basis(rotate)*old.basis
    var parent=rig.get_bone_parent(i)
    var parent_basis=rig.get_bone_global_pose(parent).basis if parent>=0 else Basis.IDENTITY
    var local_basis=parent_basis.inverse()*wanted
    rig.set_bone_pose_rotation(i,local_basis.orthonormalized().get_rotation_quaternion())
    rig.force_update_all_bone_transforms()

func pose_on_support(actor_id: String, prop_id: String) -> bool:
    var actor=_find(actor_id);var prop=_find(prop_id)
    if actor.is_empty() or actor.get("kind")!="actor" or prop.is_empty():return false
    var mode=ContactPose.support_mode(prop)
    if mode.is_empty() or not actor.get("joint_pins",{}).is_empty():return false
    if prop.preset in ContactPose.CUSTOM_SUPPORTS and not _support_surface_matches(prop.node,prop.support_marker):return false
    var rig=_rig(actor)
    if rig==null:return false
    var root_bone=ContactPose.pelvis(rig)
    if root_bone<0:
        _message("Cannot pose actor: skeleton has no usable bones.")
        return false
    var locked_poses={}
    var locked=actor.get("locked_joints",{})
    for bone_name in locked:
        var locked_index=rig.find_bone(str(bone_name))
        if locked_index>=0:
            locked_poses[bone_name]=[rig.get_bone_pose_rotation(locked_index),rig.get_bone_pose_position(locked_index)]
    rig.reset_bone_poses()
    rig.force_update_all_bone_transforms()
    var lying=mode=="lying"
    for side in ["Left","Right"]:
        _aim_segment(rig,"mixamorig:"+side+"Arm","mixamorig:"+side+"ForeArm",Vector3(0,-1,0))
        _aim_segment(rig,"mixamorig:"+side+"ForeArm","mixamorig:"+side+"Hand",Vector3(0,-1,0) if lying else Vector3(0,-.25,1))
        if not lying:
            _aim_segment(rig,"mixamorig:"+side+"UpLeg","mixamorig:"+side+"Leg",Vector3(0,0,1))
            _aim_segment(rig,"mixamorig:"+side+"Leg","mixamorig:"+side+"Foot",Vector3(0,-1,0))
            _aim_segment(rig,"mixamorig:"+side+"Foot","mixamorig:"+side+"ToeBase",Vector3(0,-.32,1))
    for bone_name in locked_poses:
        var locked_index=rig.find_bone(str(bone_name))
        if locked_index>=0:
            rig.set_bone_pose_rotation(locked_index,locked_poses[bone_name][0])
            rig.set_bone_pose_position(locked_index,locked_poses[bone_name][1])
    rig.force_update_all_bone_transforms()
    var support_basis=prop.node.global_basis.orthonormalized()
    var marker=ContactPose.support_surface(prop)
    var local_anchor=ContactPose.marker_anchor(marker)
    support_basis*=Basis(ContactPose.rotation(marker.rotation))
    if lying:support_basis*=Basis(Vector3.RIGHT,-PI/2.0)
    actor.node.global_basis=support_basis.scaled(Vector3.ONE*actor.node.scale.x)
    var anchor=prop.node.to_global(local_anchor)
    rig.force_update_all_bone_transforms()
    var pelvis=rig.to_global(rig.get_bone_global_pose(root_bone).origin)
    actor.node.global_position+=anchor-pelvis
    actor["support"]={"id":prop.id,"mode":"lying" if lying else "seated","anchor":ContactPose.point_array(local_anchor),"locked":true,"rotation":ContactPose.relative_rotation(prop.node.global_basis,actor.node.global_basis)}
    _sync_contacts()
    _select(actor_id)
    return true

# Object settings are independent of current ownership. Releasing or copying
# a prop never discards its authored local handle, wearable region or finish.
func _object_interaction(prop: Dictionary) -> Dictionary:
    if prop.has("interaction"):return prop.interaction
    var region="head" if prop.preset=="Cap" else ("neck" if prop.preset=="Necklace" else "hand")
    var anchor=Vector3.ZERO if region!="hand" else ContactPose.default_grip(prop.preset,_mesh_bounds(prop.node))
    return {"region":region,"anchor":ContactPose.point_array(anchor),"rotation":[0,0,0,1]}

func _hand_setup(prop: Dictionary) -> Dictionary:
    var setup=_object_interaction(prop)
    if setup.region=="hand":return setup
    return {"anchor":setup.get("hand_anchor",ContactPose.point_array(ContactPose.default_grip(prop.preset,_mesh_bounds(prop.node)))),"rotation":setup.get("hand_rotation",[0,0,0,1])}

func set_object_interaction(id: String,label: String,setup: Dictionary) -> bool:
    var prop=_find(id)
    if prop.get("kind")!="prop" or label.strip_edges().is_empty() or not ContactPose.valid_interaction(setup):return false
    if not _mesh_bounds(prop.node).grow(.03).has_point(ContactPose.point(setup.anchor)):return false
    if prop.get("grip",{}).has("secondary") and (setup.get("anchor")!=prop.interaction.get("anchor") or setup.get("rotation")!=prop.interaction.get("rotation")):return false
    if setup.has("second_anchor") and not _mesh_bounds(prop.node).grow(.03).has_point(ContactPose.point(setup.second_anchor)):return false
    if setup.has("hand_anchor") and not _mesh_bounds(prop.node).grow(.03).has_point(ContactPose.point(setup.hand_anchor)):return false
    prop.label=label.strip_edges()
    prop.interaction=setup.duplicate(true)
    _refresh_items()
    return true

func _apply_prop_style(prop: Dictionary) -> void:
    if not prop.has("prop_style"):return
    var style=prop.prop_style
    prop.node.visible=style.visible
    for body in prop.node.find_children("*","StaticBody3D",true,false):
        body.collision_layer=1 if style.visible else 0
    for mesh in prop.node.find_children("*","MeshInstance3D",true,false):
        if mesh.mesh==null:continue
        for surface in range(mesh.mesh.get_surface_count()):
            var key="director_original_material_"+str(surface)
            if not mesh.has_meta(key):
                var original=mesh.get_active_material(surface)
                mesh.set_meta(key,original if original!=null else StandardMaterial3D.new())
            var original=mesh.get_meta(key)
            if not original is BaseMaterial3D:continue
            var mat=original.duplicate()
            mat.albedo_color=original.albedo_color*Color(style.color)
            mat.roughness=float(style.roughness)
            mesh.set_surface_override_material(surface,mat)
        mesh.material_override=null

func set_prop_style(id: String,style: Dictionary) -> bool:
    var prop=_find(id)
    if prop.get("kind")!="prop" or not ContactPose.valid_style(style):return false
    if not style.visible and _support_marker_in_use(id):return false
    prop.prop_style=style.duplicate(true)
    _apply_prop_style(prop)
    return true

func _drawer_node(prop: Dictionary) -> Node3D:
    return prop.node.get_node_or_null("DrawerSlide") if prop.get("preset")=="Nightstand" else null

func set_drawer_opening(id: String,opening: float) -> bool:
    var prop=_find(id)
    if _drawer_node(prop)==null or not is_finite(opening) or opening<0 or opening>1:return false
    prop.drawer={"opening":opening}
    _sync_contacts()
    return true

func _sync_drawer(prop: Dictionary) -> void:
    var drawer=_drawer_node(prop)
    if drawer==null:return
    var travel=.30*float(prop.get("drawer",{}).get("opening",0.0))
    if is_equal_approx(drawer.position.z,travel):return
    drawer.position.z=travel

func place_prop_in_drawer(id: String,parent_id: String) -> bool:
    var prop=_find(id)
    var parent=_find(parent_id)
    var drawer=_drawer_node(parent)
    if drawer==null or prop.get("kind")!="prop" or id==parent_id or prop.preset not in ContactPose.HANDHELD or _support_marker_in_use(id) or _has_world_pin_dependency(prop):return false
    if float(parent.get("drawer",{}).get("opening",0.0))<.65:return false
    var size: float=prop.node.scale.x/parent.node.scale.x
    var bounds=AABB(_mesh_bounds(prop.node).position*size,_mesh_bounds(prop.node).size*size)
    var capacity=Vector3(.375,.215,.335)
    if bounds.size.x>capacity.x or bounds.size.y>capacity.y or bounds.size.z>capacity.z:return false
    # Find a non-overlapping tray slot in stable order, rather than stacking
    # multiple objects at the centre of the drawer.
    var location=Vector3.INF
    for z in [0.0,-.08,.08,-.13,.13]:
        for x in [0.0,-.09,.09,-.15,.15]:
            var pos=Vector3(x-bounds.get_center().x,.35-bounds.position.y,z-bounds.get_center().z)
            var occupied=false
            var candidate=AABB(bounds.position+pos,bounds.size)
            if absf(candidate.position.x+candidate.size.x/2)+candidate.size.x/2>.1875 or absf(candidate.position.z+candidate.size.z/2)+candidate.size.z/2>.1675:continue
            for other in items:
                if other.id==id or other.get("drawer_binding",{}).get("parent_id")!=parent_id:continue
                var current=drawer.global_transform.affine_inverse()*other.node.global_transform*_mesh_bounds(other.node)
                if candidate.grow(.004).intersects(current):occupied=true;break
            if not occupied:location=pos;break
        if location.is_finite():break
    if not location.is_finite():return false
    _detach_prop(prop)
    prop.drawer_binding={"parent_id":parent_id,"position":ContactPose.point_array(location),"rotation":[0,0,0,1],"scale":size}
    _refresh_context_controls()
    _sync_contacts()
    return true

func attach_wearable(actor_id: String,id: String,region: String,anchor: Array,offset: Array,rotation: Array) -> bool:
    var prop=_find(id)
    var actor=_find(actor_id)
    if prop.get("kind")!="prop" or prop.preset not in ContactPose.HANDHELD or actor.get("kind")!="actor" or not ContactPose.valid_point(anchor) or not ContactPose.valid_point(offset) or not ContactPose.valid_rotation(rotation):return false
    if not _mesh_bounds(prop.node).grow(.03).has_point(ContactPose.point(anchor)) or _support_marker_in_use(id) or _has_world_pin_dependency(prop):return false
    var marker=ContactPose.body_marker(_rig(actor),region)
    if marker.is_empty():return false
    var setup=_object_interaction(prop).duplicate(true)
    if setup.region=="hand":
        setup.hand_anchor=setup.anchor.duplicate()
        setup.hand_rotation=setup.rotation.duplicate()
    setup.region=region
    setup.anchor=anchor.duplicate()
    setup.rotation=rotation.duplicate()
    setup.fit_offset=offset.duplicate()
    prop.interaction=setup
    _detach_prop(prop)
    prop.wearable={"actor_id":actor_id,"region":region,"anchor":anchor.duplicate(),"offset":offset.duplicate(),"rotation":rotation.duplicate(),"scale_ratio":prop.node.scale.x/actor.node.scale.x}
    _refresh_context_controls()
    _sync_contacts()
    return true

func _detach_prop(prop: Dictionary) -> void:
    if prop.has("grip"):
        var grip=prop.grip
        var actor=_find(grip.actor_id)
        if actor.get("kind")=="actor":
            ContactPose.release_fingers(_rig(actor),grip,actor.get("locked_joints",{}))
            ContactPose.release_fingers(_rig(actor),grip.get("secondary",{}),actor.get("locked_joints",{}))
        prop.erase("grip")
    prop.erase("wearable")
    prop.erase("drawer_binding")
    prop.erase("_two_hand_pose")

func _try_drop_wearable(id: String,screen: Vector2) -> bool:
    var prop=_find(id)
    if prop.get("kind")!="prop" or prop.preset not in ContactPose.HANDHELD or ContactPose.bound(prop):return false
    var setup=_object_interaction(prop)
    if setup.region=="hand":return false
    var best=28.0
    var actor_id=""
    for actor in items:
        if actor.kind!="actor":continue
        var marker=ContactPose.body_marker(_rig(actor),setup.region)
        if marker.is_empty() or camera.is_position_behind(marker.transform.origin):continue
        var distance=camera.unproject_position(marker.transform.origin).distance_to(screen)
        if distance<best:best=distance;actor_id=actor.id
    if actor_id.is_empty():return false
    if not attach_wearable(actor_id,id,setup.region,setup.anchor,setup.get("fit_offset",[0,0,0]),setup.rotation):return false
    _message(prop.label+" attached to "+ContactPose.region_label(setup.region)+".")
    return true

# One object settings dialog for both imported and built-in props.
func _edit_object_contact() -> void:
    var prop=_find(selected_id)
    if prop.get("kind")!="prop":return
    var id: String=prop.id
    var instance: int=prop.node.get_instance_id()
    var project=project_id
    var setup=_object_interaction(prop)
    var dialog=ConfirmationDialog.new()
    dialog.title="Object settings & attachment"
    dialog.ok_button_text="Apply settings"
    dialog.dialog_hide_on_ok=false
    var layout=VBoxContainer.new()
    var title=LineEdit.new()
    title.name="ObjectName";title.text=prop.label;title.placeholder_text="Object name"
    layout.add_child(title)
    var actors=OptionButton.new()
    actors.name="ObjectActor"
    var preferred=str(prop.get("wearable",prop.get("grip",{})).get("actor_id",""))
    for item in items:
        if item.kind=="actor":
            actors.add_item(item.label)
            actors.set_item_metadata(actors.item_count-1,item.id)
            if item.id==preferred:actors.select(actors.item_count-1)
    if prop.preset in ContactPose.HANDHELD:layout.add_child(actors)
    else:actors.queue_free()
    var role=OptionButton.new()
    role.name="AttachmentRegion"
    role.fit_to_longest_item=false
    role.clip_text=true
    var populate=func(wanted: String):
        role.clear()
        var regions=["hand"]+ContactPose.REGIONS
        if is_instance_valid(actors) and actors.selected>=0:
            var actor=_find(str(actors.get_item_metadata(actors.selected)))
            regions.append_array(ContactPose.joint_regions(_rig(actor)))
        for region in regions:
            role.add_item(ContactPose.region_label(region).capitalize())
            role.set_item_metadata(role.item_count-1,region)
        if wanted not in regions:
            role.add_item(ContactPose.region_label(wanted).capitalize()+" (not on selected rig)")
            role.set_item_metadata(role.item_count-1,wanted)
            role.set_item_disabled(role.item_count-1,true)
        for i in range(role.item_count):
            if role.get_item_metadata(i)==wanted:role.select(i);break
    populate.call(setup.region)
    if prop.preset in ContactPose.HANDHELD:
        actors.item_selected.connect(func(_index):populate.call(str(role.get_item_metadata(role.selected))))
    layout.add_child(role)
    var anchor_fields=[]
    var rotation_fields=[]
    var offset_fields=[]
    var local=ContactPose.point(setup.anchor)
    var angles=Basis(ContactPose.rotation(setup.rotation)).get_euler()*180.0/PI
    for i in range(3):
        var field=_spin(layout,"Handle / attachment "+["X","Y","Z"][i],-100,100,.005)
        field.value=local[i];anchor_fields.append(field)
    for i in range(3):
        var field=_spin(layout,"Relative rotation "+["X","Y","Z"][i],-180,180,1)
        field.value=angles[i];rotation_fields.append(field)
    var offset=ContactPose.point(prop.get("wearable",{}).get("offset",setup.get("fit_offset",[0,0,0])))
    for i in range(3):
        var field=_spin(layout,"Wearable fit offset "+["X","Y","Z"][i],-2,2,.001)
        field.value=offset[i];offset_fields.append(field)
    var style=prop.get("prop_style",{"color":"ffffff","roughness":.75,"visible":true})
    var tint=ColorPickerButton.new()
    tint.color=Color(style.color);tint.text="Object tint"
    layout.add_child(tint)
    var roughness=_spin(layout,"Material roughness",0,1,.05);roughness.value=style.roughness
    var visible=CheckButton.new()
    visible.text="Visible";visible.button_pressed=style.visible;layout.add_child(visible)
    var error=Label.new()
    error.autowrap_mode=TextServer.AUTOWRAP_WORD_SMART
    layout.add_child(error)
    var current=func():
        var item=_find(id)
        return item if project_id==project and not item.is_empty() and item.node.get_instance_id()==instance else {}
    var apply=func() -> bool:
        var item=current.call()
        if item.is_empty():error.text="This object is no longer in the current scene.";return false
        var q=Basis.from_euler(Vector3(rotation_fields[0].value,rotation_fields[1].value,rotation_fields[2].value)*PI/180.0).get_rotation_quaternion()
        var spec={"region":str(role.get_item_metadata(role.selected)),"anchor":[anchor_fields[0].value,anchor_fields[1].value,anchor_fields[2].value],"rotation":[q.x,q.y,q.z,q.w]}
        for field in ["second_anchor","hand_anchor","hand_rotation"]:
            if item.get("interaction",{}).has(field):spec[field]=item.interaction[field].duplicate()
        if spec.region!="hand":spec.fit_offset=[offset_fields[0].value,offset_fields[1].value,offset_fields[2].value]
        if not visible.button_pressed and _support_marker_in_use(id):error.text="Release the actor's support before hiding it.";return false
        if not set_object_interaction(id,title.text,spec):error.text="Enter a name and a marker inside the object.";return false
        var revised={"color":tint.color.to_html(false),"roughness":roughness.value,"visible":visible.button_pressed}
        if revised!=style:set_prop_style(id,revised)
        if item.has("grip") and spec.region=="hand" and not item.grip.has("secondary"):
            item.grip.anchor=spec.anchor.duplicate()
            item.grip.rotation=spec.rotation.duplicate()
            _sync_contacts()
        if item.has("wearable") and spec.region==item.wearable.region:
            item.wearable.anchor=spec.anchor.duplicate()
            item.wearable.rotation=spec.rotation.duplicate()
            item.wearable.offset=[offset_fields[0].value,offset_fields[1].value,offset_fields[2].value]
            _sync_contacts()
        return true
    if prop.preset=="Nightstand":
        var opening=_spin(layout,"Drawer opening (%)",0,100,1)
        opening.name="DrawerOpening";opening.value=100*float(prop.get("drawer",{}).get("opening",0.0))
        opening.value_changed.connect(func(value):
            if not current.call().is_empty():set_drawer_opening(id,value/100.0);save_scene()
        )
    elif prop.preset in ContactPose.HANDHELD:
        var side=OptionButton.new()
        side.add_item("Right hand");side.add_item("Left hand")
        layout.add_child(side)
        _button(layout,"Pick up / hand off",func():
            if actors.selected<0 or not apply.call():return
            var actor_id=str(actors.get_item_metadata(actors.selected))
            var spec=_hand_setup(_find(id))
            if not attach_hand_grip(actor_id,id,"right" if side.selected==0 else "left",spec.anchor,spec.rotation,true):
                error.text="Grip blocked: check hand availability, rig or existing support.";return
            save_scene();dialog.queue_free()
        )
        _button(layout,"Wear on selected actor",func():
            if actors.selected<0 or not apply.call():return
            var spec=_object_interaction(_find(id))
            if spec.region=="hand":error.text="Select a body attachment region first.";return
            var actor_id=str(actors.get_item_metadata(actors.selected))
            if not attach_wearable(actor_id,id,spec.region,spec.anchor,spec.get("fit_offset",[0,0,0]),spec.rotation):
                error.text="Attachment blocked: check body landmark and existing support.";return
            save_scene();dialog.queue_free()
        )
        _button(layout,"Attach at current placement",func():
            if actors.selected<0 or not apply.call():return
            var object=_find(id)
            var actor_id=str(actors.get_item_metadata(actors.selected))
            var spec=_object_interaction(object)
            var marker=ContactPose.body_marker(_rig(_find(actor_id)),spec.region)
            if marker.is_empty():error.text="Select a joint on the chosen actor.";return
            var fit_at_position=ContactPose.point_array(marker.transform.affine_inverse()*object.node.to_global(ContactPose.point(spec.anchor)))
            var rotation=ContactPose.relative_rotation(marker.transform.basis,object.node.global_basis)
            if ContactPose.point(fit_at_position).length()>2.0:error.text="Move the object closer to the selected joint first.";return
            if not attach_wearable(actor_id,id,spec.region,spec.anchor,fit_at_position,rotation):error.text="Cannot attach at the current placement.";return
            save_scene();dialog.queue_free()
        )
        if prop.has("grip"):
            var second_fields=[]
            var second=ContactPose.point(prop.get("interaction",{}).get("second_anchor",ContactPose.point_array(_mesh_bounds(prop.node).get_center())))
            for i in range(3):
                var field=_spin(layout,"Second handle "+["X","Y","Z"][i],-100,100,.005)
                field.value=second[i];second_fields.append(field)
            _button(layout,"Release second hand" if prop.grip.has("secondary") else "Grip with second hand",func():
                if current.call().is_empty():return
                var ok=release_secondary_grip(id) if _find(id).grip.has("secondary") else attach_secondary_grip(id,[second_fields[0].value,second_fields[1].value,second_fields[2].value])
                if not ok:error.text="Second grip is unreachable or the hand is occupied.";return
                save_scene();dialog.queue_free()
            )
        var drawers=OptionButton.new()
        for item in items:
            if item.preset=="Nightstand":
                drawers.add_item(item.label+" — Drawer")
                drawers.set_item_metadata(drawers.item_count-1,item.id)
        if drawers.item_count>0:
            layout.add_child(drawers)
            _button(layout,"Place inside drawer",func():
                if drawers.selected<0 or not apply.call():return
                if not place_prop_in_drawer(id,str(drawers.get_item_metadata(drawers.selected))):error.text="Open the drawer and check that the object fits.";return
                save_scene();dialog.queue_free()
            )
    dialog.confirmed.connect(func():
        if apply.call():
            _select(id)
            save_scene()
            dialog.queue_free()
    )
    dialog.canceled.connect(dialog.queue_free)
    _add_scrollable_dialog_body(dialog,layout)
    add_child(dialog)
    _show_scrollable_dialog(dialog)

# Sync support locks before hand grips so a seated actor can also hold a prop.
func _sync_contacts() -> void:
    for prop in items:
        if prop.get("preset")=="Nightstand":_sync_drawer(prop)
    for prop in items:
        if not prop.has("drawer_binding"):continue
        var b=prop.drawer_binding
        var drawer=_drawer_node(_find(b.parent_id))
        if drawer==null:continue
        var basis=(drawer.global_basis.orthonormalized()*Basis(ContactPose.rotation(b.rotation))).scaled(Vector3.ONE*drawer.global_basis.get_scale().x*float(b.scale))
        prop.node.global_transform=Transform3D(basis,drawer.to_global(ContactPose.point(b.position)))
    for actor in items:
        var support=actor.get("support",{})
        if actor.kind!="actor" or not ContactPose.locked_support(support):continue
        var prop=_find(support.id)
        var rig=_rig(actor)
        if prop.is_empty() or rig==null:continue
        var pelvis=ContactPose.pelvis(rig)
        if pelvis<0:continue
        var basis=(prop.node.global_basis.orthonormalized()*Basis(ContactPose.rotation(support.rotation))).scaled(Vector3.ONE*actor.node.scale.x)
        if not actor.node.global_basis.is_equal_approx(basis):actor.node.global_basis=basis
        rig.force_update_all_bone_transforms()
        var delta=prop.node.to_global(ContactPose.point(support.anchor))-rig.to_global(rig.get_bone_global_pose(pelvis).origin)
        if delta.length_squared()>0.0000000001:actor.node.global_position+=delta
    for prop in items:
        if prop.kind!="prop" or not prop.has("grip"):continue
        var grip=prop.grip
        var actor=_find(grip.actor_id)
        if actor.is_empty():continue
        var hand=ContactPose.hand_marker(_rig(actor),grip.hand)
        if hand.is_empty():continue
        var target=ContactPose.anchored(hand.transform,grip.rotation,grip.anchor,prop.node.scale.x)
        if not prop.node.global_transform.is_equal_approx(target):prop.node.global_transform=target
        _sync_secondary_grip(prop,actor)
    for prop in items:
        if not prop.has("wearable"):continue
        var w=prop.wearable
        var actor=_find(w.actor_id)
        var marker=ContactPose.body_marker(_rig(actor),w.region) if not actor.is_empty() else {}
        if marker.is_empty():continue
        var size=prop.node.scale.x if not w.has("scale_ratio") else float(w.scale_ratio)*actor.node.scale.x
        prop.node.global_transform=ContactPose.anchored(ContactPose.offset_frame(marker.transform,w.offset),w.rotation,w.anchor,size)
    var selected=_find(selected_id)
    if not selected.is_empty() and is_instance_valid(selection_marker):
        selection_marker.position=selected.node.position+Vector3(0,.012,0)
    _refresh_support_marker_preview()

func attach_hand_grip(actor_id: String,prop_id: String,side: String,anchor: Array,offset: Array=[],transfer: bool=false) -> bool:
    var actor=_find(actor_id)
    var prop=_find(prop_id)
    if actor.is_empty() or prop.is_empty() or actor.kind!="actor" or prop.kind!="prop" or prop.preset not in ContactPose.HANDHELD or not ContactPose.valid_point(anchor):return false
    if not offset.is_empty() and not ContactPose.valid_rotation(offset):return false
    if not _mesh_bounds(prop.node).grow(.03).has_point(ContactPose.point(anchor)):return false
    if prop.has("drawer_binding") and float(_find(prop.drawer_binding.parent_id).get("drawer",{}).get("opening",0.0))<.65:return false
    var hand=ContactPose.hand_marker(_rig(actor),side)
    if hand.is_empty():return false
    for item in items:
        if item.id!=prop_id and item.has("grip") and ContactPose.hand_used(item.grip,actor_id,side):return false
        if item.get("support",{}).get("id","")==prop_id:return false
    if prop.has("grip") and prop.grip.actor_id!=actor_id and not transfer:return false
    var grip_rotation=ContactPose.relative_rotation(hand.transform.basis,prop.node.global_basis) if offset.is_empty() else offset.duplicate(true)
    _detach_prop(prop)
    var setup=_object_interaction(prop).duplicate(true)
    setup.anchor=anchor.duplicate(true)
    setup.rotation=grip_rotation.duplicate(true)
    # A wearable keeps its authored body anchor/orientation while being
    # briefly held; changing ownership must not overwrite its fit settings.
    if setup.region!="hand":
        # Keep the body marker and fit, recording a separate handheld grip.
        setup=_object_interaction(prop).duplicate(true)
        setup.hand_anchor=anchor.duplicate(true)
        setup.hand_rotation=grip_rotation.duplicate(true)
    prop.interaction=setup
    var original_fingers={} if not actor.get("joint_pins",{}).is_empty() else ContactPose.close_fingers(_rig(actor),side,.65,actor.get("locked_joints",{}))
    prop.grip={"actor_id":actor_id,"hand":side,"anchor":anchor.duplicate(true),"rotation":grip_rotation}
    if not original_fingers.is_empty():
        prop.grip["finger_rest"]=original_fingers
        prop.grip["finger_pose"]=ContactPose.finger_pose(_rig(actor),original_fingers)
    _refresh_items()
    _sync_contacts()
    return true

func attach_secondary_grip(id: String,anchor: Array) -> bool:
    var prop=_find(id)
    if not prop.has("grip") or prop.grip.has("secondary") or not ContactPose.valid_point(anchor) or not _mesh_bounds(prop.node).grow(.03).has_point(ContactPose.point(anchor)):return false
    if ContactPose.point(anchor).distance_to(ContactPose.point(prop.grip.anchor))*prop.node.scale.x<.035:return false
    var actor=_find(prop.grip.actor_id)
    if actor.get("kind")!="actor" or not actor.get("joint_pins",{}).is_empty():return false
    var side="left" if prop.grip.hand=="right" else "right"
    for other in items:
        if other.id!=id and other.has("grip") and ContactPose.hand_used(other.grip,actor.id,side):return false
    var before=_bone_snapshot(actor)
    var rig=_rig(actor)
    var rest=ContactPose.close_fingers(rig,side,.65,actor.get("locked_joints",{}))
    if not _reach_target(actor,side,prop.node.to_global(ContactPose.point(anchor))):
        _apply_bones(actor,before)
        return false
    prop.grip.secondary={"hand":side,"anchor":anchor.duplicate(),"finger_rest":rest,"finger_pose":ContactPose.finger_pose(rig,rest)}
    var spec=_object_interaction(prop).duplicate(true)
    spec.second_anchor=anchor.duplicate()
    prop.interaction=spec
    _remember_two_hand(prop,actor)
    _sync_contacts()
    return true

func release_secondary_grip(id: String) -> bool:
    var prop=_find(id)
    if not prop.get("grip",{}).has("secondary"):return false
    ContactPose.release_fingers(_rig(_find(prop.grip.actor_id)),prop.grip.secondary,_find(prop.grip.actor_id).get("locked_joints",{}))
    prop.grip.erase("secondary")
    prop.erase("_two_hand_pose")
    return true

func _remember_two_hand(prop: Dictionary,actor: Dictionary) -> void:
    prop._two_hand_pose={"bones":_bone_snapshot(actor),"actor_transform":actor.node.global_transform,"rotation":prop.grip.rotation.duplicate(),"scale":prop.node.scale.x}

func _sync_secondary_grip(prop: Dictionary,actor: Dictionary) -> void:
    if not prop.grip.has("secondary"):return
    var second=prop.grip.secondary
    var goal=prop.node.to_global(ContactPose.point(second.anchor))
    var hand=ContactPose.hand_marker(_rig(actor),second.hand)
    if not hand.is_empty() and hand.transform.origin.distance_to(goal)<.003:
        _remember_two_hand(prop,actor)
        return
    if actor.get("joint_pins",{}).is_empty() and _reach_target(actor,second.hand,goal):
        _remember_two_hand(prop,actor)
        return
    # A conflicting edit must not stretch the arm or silently drop the
    # second contact. Restore the last valid pose and reject the edit.
    var previous=prop.get("_two_hand_pose",{})
    if previous.is_empty():
        _message("Two-hand contact is unreachable; adjust the saved pose.")
        return
    _apply_bones(actor,previous.bones)
    actor.node.global_transform=previous.actor_transform
    prop.grip.rotation=previous.rotation.duplicate()
    if prop.get("interaction",{}).get("region")=="hand":prop.interaction.rotation=previous.rotation.duplicate()
    var primary=ContactPose.hand_marker(_rig(actor),prop.grip.hand)
    prop.node.global_transform=ContactPose.anchored(primary.transform,prop.grip.rotation,prop.grip.anchor,previous.scale)
    _message("Two-hand contact would exceed reach or a lock. Release the second hand to make that edit.")

func _release_support() -> void:
    var actor=_find(selected_id)
    if actor.is_empty() or actor.kind!="actor" or actor.get("support",{}).is_empty():
        _message("Select an actor with a support contact.")
        return
    actor.erase("support")
    _message("Support released. Actor stays in place.")

func _release_grip() -> void:
    var prop=_find(selected_id)
    if prop.is_empty() or not ContactPose.bound(prop):
        _message("Select a held, worn or drawer-bound prop to release.")
        return
    _detach_prop(prop)
    _refresh_items()
    _sync_contacts()
    _refresh_context_controls()
    _message("Attachment released. Prop stays in place.")

func _edit_grip() -> void:
    var actor=_find(selected_id)
    if actor.is_empty() or actor.kind!="actor":
        _message("Select the actor who will hold a prop.")
        return
    var actor_id: String=actor.id
    var choices=[]
    for item in items:
        if item.kind=="prop" and item.preset in ContactPose.HANDHELD and (not item.has("grip") or item.grip.actor_id==actor_id):choices.append(item)
    if choices.is_empty():
        _message("Add a ball, bat, spatula, imported GLB or photo object first.")
        return
    var dialog=ConfirmationDialog.new()
    dialog.title="Attach hand grip"
    dialog.ok_button_text="Lock contact"
    dialog.dialog_hide_on_ok=false
    var layout=VBoxContainer.new()
    layout.custom_minimum_size=Vector2(300,240)
    var objects=OptionButton.new()
    objects.name="GripProp"
    for item in choices:objects.add_item(item.label)
    layout.add_child(objects)
    var hand=OptionButton.new()
    hand.name="GripHand"
    hand.add_item("Left hand")
    hand.add_item("Right hand")
    hand.select(1)
    layout.add_child(hand)
    var fields=[]
    var anchor_row=VBoxContainer.new()
    layout.add_child(anchor_row)
    for label in ["Prop-local marker X","Prop-local marker Y","Prop-local marker Z"]:
        fields.append(_spin(anchor_row,label,-100,100,.01))
    var orientation_row=VBoxContainer.new()
    layout.add_child(orientation_row)
    var angles=[]
    for label in ["Grip pitch","Grip yaw","Grip roll"]:
        var spin=_spin(orientation_row,label,-180,180,1)
        spin.name=label.replace(" ","")
        angles.append(spin)
    var refresh_orientation=func():
        var prop=choices[objects.selected]
        var side=ContactPose.HANDS[hand.selected]
        var marker=ContactPose.hand_marker(_rig(_find(actor_id)),side)
        if marker.is_empty():return
        var relative=prop.grip.rotation if prop.has("grip") and prop.grip.hand==side else (_hand_setup(prop).rotation if prop.has("interaction") else ContactPose.relative_rotation(marker.transform.basis,prop.node.global_basis))
        var euler=Basis(ContactPose.rotation(relative)).get_euler()*180.0/PI
        for i in range(3):angles[i].value=euler[i]
    var refresh=func(index: int):
        var prop=choices[index]
        var anchor=ContactPose.point(prop.grip.anchor) if prop.has("grip") else ContactPose.point(_hand_setup(prop).anchor)
        if prop.has("grip"):hand.select(ContactPose.HANDS.find(prop.grip.hand))
        fields[0].value=anchor.x
        fields[1].value=anchor.y
        fields[2].value=anchor.z
        refresh_orientation.call()
    objects.item_selected.connect(refresh)
    hand.item_selected.connect(func(_index):refresh_orientation.call())
    refresh.call(0)
    var message=Label.new()
    message.autowrap_mode=TextServer.AUTOWRAP_WORD_SMART
    message.text="Set a point on the actual handle and its orientation relative to the palm. Select the prop to release it."
    layout.add_child(message)
    _add_scrollable_dialog_body(dialog,layout)
    add_child(dialog)
    dialog.confirmed.connect(func():
        var side=ContactPose.HANDS[hand.selected]
        var q=Basis.from_euler(Vector3(angles[0].value,angles[1].value,angles[2].value)*PI/180.0).get_rotation_quaternion().normalized()
        if not attach_hand_grip(actor_id,choices[objects.selected].id,side,[fields[0].value,fields[1].value,fields[2].value],[q.x,q.y,q.z,q.w]):
            message.text="Could not lock grip. Check hand rig, prop-local bounds and existing contacts."
            return
        var marker=ContactPose.hand_marker(_rig(_find(actor_id)),side)
        _message("Palm contact locked." if marker.palm else "Wrist contact locked; finger landmarks unavailable.")
        dialog.queue_free()
    )
    dialog.canceled.connect(dialog.queue_free)
    _show_scrollable_dialog(dialog)

# Custom furniture cannot be assumed from GLB bounds alone. Require an
# explicit local surface frame. Reject mutation while the contact is locked.
func _support_marker_in_use(id: String) -> bool:
    for row in items:
        if row.kind=="actor" and ContactPose.locked_support(row.get("support",{})) and row.support.id==id:return true
    return false

# A bounds check alone admits holes, hollow interiors and markers on a
# differently oriented face. Verify an actual triangle near the surface along
# the authored normal, in the prop's unscaled local coordinates.
func _support_surface_matches(root: Node3D, marker: Dictionary) -> bool:
    var center=ContactPose.point(marker.surface)
    var normal=Basis(ContactPose.rotation(marker.rotation)).y.normalized()
    var from=center+normal*.035
    var to=center-normal*.035
    for node in root.find_children("*","MeshInstance3D",true,false):
        if node.mesh==null:continue
        var relative=root.global_transform.affine_inverse()*node.global_transform
        var faces=node.mesh.get_faces()
        for i in range(0,faces.size()-2,3):
            var a=relative*faces[i];var b=relative*faces[i+1];var c=relative*faces[i+2]
            var triangle_normal=(b-a).cross(c-a)
            if triangle_normal.length_squared()<0.0000000001 or absf(triangle_normal.normalized().dot(normal))<.75:continue
            if Geometry3D.segment_intersects_triangle(from,to,a,b,c)!=null:return true
    return false

func set_support_marker(prop_id: String, marker: Dictionary) -> bool:
    var prop=_find(prop_id)
    if prop.is_empty() or prop.kind!="prop" or prop.preset not in ContactPose.CUSTOM_SUPPORTS or ContactPose.bound(prop) or _support_marker_in_use(prop_id):return false
    if marker.is_empty():
        prop.erase("support_marker")
    else:
        if not ContactPose.valid_support_marker(marker):return false
        if not _mesh_bounds(prop.node).grow(.03).has_point(ContactPose.point(marker.surface)) or not _support_surface_matches(prop.node,marker):return false
        prop.support_marker=marker.duplicate(true)
    _refresh_items()
    _refresh_support_marker_preview()
    return true

func _refresh_support_marker_preview() -> void:
    if not is_instance_valid(stage):return
    if not is_instance_valid(support_marker_preview):
        support_marker_preview=Node3D.new()
        support_marker_preview.name="SupportSurfaceMarker"
        stage.add_child(support_marker_preview)
        # A surface center, green surface normal and blue forward axis.
        var center=MeshInstance3D.new()
        var dot=SphereMesh.new()
        dot.radius=.045;dot.height=.09
        center.mesh=dot
        center.material_override=material(Color("#f3c65f"))
        support_marker_preview.add_child(center)
        center.layers=EDITOR_GIZMO_LAYER
        box(support_marker_preview,Vector3(.025,.25,.025),Vector3(0,.125,0),Color("#74dd9c")).layers=EDITOR_GIZMO_LAYER
        box(support_marker_preview,Vector3(.025,.025,.30),Vector3(0,0,.15),Color("#86c5ed")).layers=EDITOR_GIZMO_LAYER
    var prop=_find(selected_id)
    support_marker_preview.visible=not render_preview and prop.get("kind")=="prop" and ContactPose.valid_support_marker(prop.get("support_marker"))
    if not support_marker_preview.visible:return
    var marker=prop.support_marker
    support_marker_preview.global_transform=Transform3D(prop.node.global_basis.orthonormalized()*Basis(ContactPose.rotation(marker.rotation)),prop.node.to_global(ContactPose.point(marker.surface)))

# Change the proxy's dimensions without invalidating authored contact anchors.
func set_photo_prop(prop_id: String,spec: Dictionary,label: String) -> bool:
    var prop=_find(prop_id)
    if prop.is_empty() or prop.preset!=PhotoProp.PRESET or not PhotoProp.valid_spec(spec) or label.strip_edges().is_empty():return false
    if prop.photo_prop!=spec:
        if ContactPose.bound(prop) or prop.has("support_marker") or _support_marker_in_use(prop_id):return false
        var image=PhotoProp.load_image(prop.asset)
        var geometry=PhotoProp.geometry(image,spec)
        if geometry==null:return false
        var prior=prop.node.get_node_or_null("PhotoGeometry")
        var collider=prop.node.find_children("*","CollisionShape3D",true,false)
        if prior==null or collider.size()!=1:geometry.free();return false
        prop.node.remove_child(prior)
        prior.queue_free()
        prop.node.add_child(geometry)
        var size=PhotoProp.dimensions(spec)
        var shape=BoxShape3D.new()
        shape.size=size
        collider[0].shape=shape
        collider[0].position=Vector3(0,size.y/2,0)
        prop.photo_prop=spec.duplicate(true)
    prop.label=label.strip_edges().left(80)
    _refresh_items()
    _select(prop_id)
    return true

func _edit_photo_prop() -> void:
    var prop=_find(selected_id)
    if prop.is_empty() or prop.preset!=PhotoProp.PRESET:
        _message("Select an imported photo object first.")
        return
    var prop_id: String=prop.id
    var instance: int=prop.node.get_instance_id()
    var project: String=project_id
    var dialog=ConfirmationDialog.new()
    dialog.title="Photo object settings"
    dialog.ok_button_text="Apply"
    dialog.dialog_hide_on_ok=false
    var layout=VBoxContainer.new()
    layout.custom_minimum_size=Vector2(320,250)
    var caption=Label.new()
    caption.text="Photo on an adjustable 3D proxy. Set real dimensions; use Furniture support or Hand grip to place an actor on or against it."
    caption.autowrap_mode=TextServer.AUTOWRAP_WORD_SMART
    layout.add_child(caption)
    var name_edit=LineEdit.new()
    name_edit.name="PhotoObjectName"
    name_edit.placeholder_text="Object name"
    name_edit.max_length=80
    name_edit.text=prop.label
    layout.add_child(name_edit)
    var face=OptionButton.new()
    face.name="PhotoFace"
    face.add_item("Upright photo (front and back)")
    face.add_item("Horizontal photo (top)")
    face.select(0 if prop.photo_prop.face=="front" else 1)
    layout.add_child(face)
    var fields=[]
    var row=VBoxContainer.new()
    layout.add_child(row)
    for i in range(3):
        var field=_spin(row,["Width (m)","Height (m)","Depth (m)"][i],PhotoProp.MIN_DIM,PhotoProp.MAX_DIM,.005)
        field.name=["PhotoWidth","PhotoHeight","PhotoDepth"][i]
        field.value=prop.photo_prop.dimensions[i]
        fields.append(field)
    _add_scrollable_dialog_body(dialog,layout)
    add_child(dialog)
    dialog.canceled.connect(dialog.queue_free)
    dialog.confirmed.connect(func():
        var current=_find(prop_id)
        if project_id!=project or current.is_empty() or current.node.get_instance_id()!=instance:
            dialog.queue_free()
            return
        var spec={"face":"front" if face.selected==0 else "top","dimensions":[fields[0].value,fields[1].value,fields[2].value]}
        if not set_photo_prop(prop_id,spec,name_edit.text):
            _message("Enter a name and valid dimensions. Release grips and remove the furniture marker before resizing.")
            return
        dialog.queue_free()
        _message("Photo object updated and saved." if save_scene() else "Photo object updated, but project autosave failed.")
    )
    _show_scrollable_dialog(dialog)

func _edit_support_marker() -> void:
    var prop=_find(selected_id)
    if prop.is_empty() or prop.kind!="prop" or prop.preset not in ContactPose.CUSTOM_SUPPORTS:
        _message("Select an imported GLB or photo furniture object.")
        return
    if ContactPose.bound(prop) or _support_marker_in_use(prop.id):
        _message("Release the active support or hand grip before editing its marker.")
        return
    var prop_id: String=prop.id
    var bounds=_mesh_bounds(prop.node)
    var existing=prop.get("support_marker",{})
    var dialog=ConfirmationDialog.new()
    dialog.title="Imported furniture support"
    dialog.ok_button_text="Apply marker"
    dialog.dialog_hide_on_ok=false
    var layout=VBoxContainer.new()
    layout.custom_minimum_size=Vector2(310,360)
    var modes=OptionButton.new()
    modes.name="SupportMode"
    for label in ["No support marker","Sitting surface","Lying surface"]:modes.add_item(label)
    modes.select(2 if existing.get("mode")=="lying" else 1)
    layout.add_child(modes)
    var fields=[]
    var suggested=Vector3(bounds.get_center().x,bounds.end.y,bounds.get_center().z)
    var surface=ContactPose.point(existing.surface) if not existing.is_empty() else suggested
    var angles=Basis(ContactPose.rotation(existing.rotation)).get_euler()*180.0/PI if not existing.is_empty() else Vector3.ZERO
    var surface_row=VBoxContainer.new()
    layout.add_child(surface_row)
    for i in range(3):
        var field=_spin(surface_row,["Surface X","Surface height","Surface depth"][i],-100,100,.01)
        field.name=["SupportX","SupportY","SupportZ"][i];field.value=surface[i];fields.append(field)
    var rotation_row=VBoxContainer.new()
    layout.add_child(rotation_row)
    for i in range(3):
        var field=_spin(rotation_row,["Surface pitch","Surface yaw","Surface roll"][i],-180,180,1)
        field.name=["SupportPitch","SupportYaw","SupportRoll"][i];field.value=angles[i];fields.append(field)
    var clearance=_spin(layout,"Pelvis clearance",0,2,.01)
    clearance.name="SupportClearance";clearance.value=existing.get("clearance",.10)
    var message=Label.new()
    message.autowrap_mode=TextServer.AUTOWRAP_WORD_SMART
    message.text="Position the marker on the real seat or mattress. Green points away from the surface; blue points forward. Adjust clearance and inspect the resulting pose. The marker must align with an actual mesh surface. Collision simulation is not enabled."
    layout.add_child(message)
    _add_scrollable_dialog_body(dialog,layout)
    add_child(dialog)
    dialog.confirmed.connect(func():
        var marker={}
        if modes.selected>0:
            var q=Basis.from_euler(Vector3(fields[3].value,fields[4].value,fields[5].value)*PI/180.0).get_rotation_quaternion().normalized()
            marker={"mode":"seated" if modes.selected==1 else "lying","surface":[fields[0].value,fields[1].value,fields[2].value],"rotation":[q.x,q.y,q.z,q.w],"clearance":clearance.value}
        if not set_support_marker(prop_id,marker):
            message.text="Marker rejected. Align the point and green normal with an actual mesh surface and release existing contacts."
            return
        _message("Support marker removed." if marker.is_empty() else "Support marker saved. Select an actor and Pose on object.")
        dialog.queue_free()
    )
    dialog.canceled.connect(dialog.queue_free)
    _show_scrollable_dialog(dialog)

func _pose_on_object():
    if support_menu.selected<0:_message("Add furniture or define an imported object support marker first.");return
    if pose_on_support(selected_id,str(support_menu.get_item_metadata(support_menu.selected))):_message("Support contact locked. Release to move independently.")
    else:_message("Select an actor, then choose its support object.")

func _pose_actor_scope() -> Array:
    var actors=[]
    var known=timeline.characters()
    var recorded={}
    for i in range(known.size()):
        var previous=known[i]
        var current=_find(previous.id)
        var actor=previous if current.is_empty() else current
        actors.append({"id":actor.id,"code":"S"+str(i+1),"subject":actor.get("subject",""),"label":actor.get("label",""),"preset":actor.get("preset","")})
        recorded[actor.id]=true
    for item in items:
        if item.kind!="actor" or recorded.has(item.id):continue
        actors.append({"id":item.id,"code":"S"+str(actors.size()+1),"subject":item.get("subject",""),"label":item.label,"preset":item.preset})
    return actors

# Movement planning uses the actual editable stage as a temporary workspace.
# It never writes the project during preview, changes the original prompt,
# calls the renderer, or invents movement for unsupported prose.
func _movement_rows() -> Array:
    var rows=_pose_actor_scope()
    var result=[]
    for actor in rows:
        if _find(actor.id).get("kind")=="actor":
            actor.kind="actor";result.append(actor)
    for item in items:
        if item.kind=="prop":result.append({"id":item.id,"kind":"prop","label":item.label,"preset":item.preset})
    return result

func _movement_center(item: Dictionary) -> Vector3:
    if item.kind=="prop":return item.node.to_global(_mesh_bounds(item.node).get_center())
    var rig=_rig(item)
    var chest=ContactPose.bone(rig,"Spine2")
    return rig.to_global(rig.get_bone_global_pose(chest).origin) if chest>=0 else item.node.to_global(Vector3(0,1,0))

func _movement_target(text: String,kind: String="",exclude: String="") -> Dictionary:
    var rows=_movement_rows()
    if not kind.is_empty():rows=rows.filter(func(row):return row.kind==kind)
    return _find(MovementPlan.target(text,rows,exclude))

func _camera_movement(text: String) -> bool:
    var target=_movement_target(text)
    if MovementPlan.match_text("^(?:track|tracks|follow|follows)\\b",text)!=null:
        if target.is_empty() and not (text.contains("both") or text.contains("group")):return false
        tracked_subjects=[]
        if not target.is_empty():tracked_subjects.append(target.id)
        else:
            for actor in items:
                if actor.kind=="actor":tracked_subjects.append(actor.id)
        _update_tracking()
        return not tracked_subjects.is_empty()
    if MovementPlan.match_text("^(?:look at|aim at|frame|point at)\\b",text)!=null and not target.is_empty():
        tracked_subjects.clear()
        if render_camera.global_position.distance_to(_movement_center(target))<.01:return false
        render_camera.look_at(_movement_center(target),Vector3.UP)
        return true
    var angular=MovementPlan.match_text("^(pan|tilt|roll|orbit|zoom)(?:s)?\\s+(left|right|up|down|in|out|clockwise|counterclockwise)(?:\\s+([0-9]+(?:\\.[0-9]+)?)(?:\\s*(?:degrees?|°))?)?",text)
    if angular!=null:
        var op=angular.get_string(1)
        var dir=angular.get_string(2)
        var amount=15.0 if angular.get_string(3).is_empty() else float(angular.get_string(3))
        if amount<=0 or amount>180:return false
        if op=="orbit":
            if target.is_empty() or dir not in ["left","right"]:return false
            var center=_movement_center(target)
            var r=render_camera.global_position-center
            if r.length()<.05:return false
            tracked_subjects.clear()
            render_camera.global_position=center+r.rotated(Vector3.UP,deg_to_rad(amount*(1 if dir=="left" else -1)))
            render_camera.look_at(center,Vector3.UP)
            return true
        if op=="zoom":
            if dir not in ["in","out"]:return false
            render_camera.fov=clampf(render_camera.fov+amount*(1 if dir=="out" else -1),10,120)
            return true
        var axis=Vector3.ZERO
        var sign_value=1.0
        if op=="pan" and dir in ["left","right"]:axis=Vector3.UP;sign_value=1 if dir=="left" else -1
        elif op=="tilt" and dir in ["up","down"]:axis=Vector3.RIGHT;sign_value=1 if dir=="up" else -1
        elif op=="roll" and dir in ["clockwise","counterclockwise","left","right"]:axis=Vector3.FORWARD;sign_value=1 if dir in ["clockwise","right"] else -1
        else:return false
        tracked_subjects.clear()
        render_camera.rotate_object_local(axis,deg_to_rad(amount*sign_value))
        return true
    var linear=MovementPlan.match_text("^(dolly|crane|truck)(?:s)?\\s+(in|out|forward|back|backward|up|down|left|right)(?:\\s+([0-9]+(?:\\.[0-9]+)?)(?:\\s*(?:m|meters?))?)?",text)
    if linear==null:return false
    var dir=linear.get_string(2)
    var distance=.5 if linear.get_string(3).is_empty() else float(linear.get_string(3))
    if distance<=0 or distance>10:return false
    var basis=render_camera.global_basis.orthonormalized()
    var directions={"in":-basis.z,"forward":-basis.z,"out":basis.z,"back":basis.z,"backward":basis.z,"up":Vector3.UP,"down":Vector3.DOWN,"left":-basis.x,"right":basis.x}
    render_camera.global_position+=directions[dir]*distance
    return true

func _movement_region(text: String,actor: Dictionary) -> String:
    var words=PoseText.words(text)
    # Prefer an explicit finger name over wrist/hand shorthand.
    for side in ["left","right"]:
        for finger in ["thumb","index","middle","ring","pinky"]:
            if words.contains(" "+side+" "+finger+" finger "):
                var segment=3 if words.contains(" tip ") else (2 if words.contains(" middle joint ") else 1)
                var region=ContactPose.joint_region(side+"Hand"+finger+str(segment))
                if not ContactPose.body_marker(_rig(actor),region).is_empty():return region
    for region in ContactPose.REGIONS:
        if words.contains(PoseText.words(region)):return region
    for region in ContactPose.joint_regions(_rig(actor)):
        if words.contains(PoseText.words(ContactPose.region_label(region))):return region
    return ""

func _actor_movement(actor: Dictionary,text: String) -> bool:
    var root_locked=ContactPose.locked_support(actor.get("support",{})) or _has_world_pin_dependency(actor)
    var words=PoseText.words(text)
    var target=_movement_target(text,"",actor.id)
    var walk=MovementPlan.match_text("^(?:walk|walks|move|moves|step|steps|approach|approaches|run|runs)\\b",text)
    if walk!=null:
        if root_locked:return false
        var p=actor.node.global_position
        var facing=actor.node.global_basis.orthonormalized()
        var relative=MovementPlan.match_text("\\b(forward|backward|back|left|right)(?:\\s+([0-9]+(?:\\.[0-9]+)?)(?:\\s*(?:m|meters?))?)?\\s*$",text)
        if not target.is_empty():
            var d=_movement_center(target)-p;d.y=0
            var clearance=.65
            if target.kind=="prop":
                var bounds=target.node.global_transform*_mesh_bounds(target.node)
                clearance=maxf(.45,maxf(bounds.size.x,bounds.size.z)*.5+.25)
            if d.length()<=clearance:return false
            actor.node.global_position=p+d.normalized()*(d.length()-clearance)
            actor.node.rotation.y=atan2(d.x,d.z)
        elif relative!=null:
            var dir=relative.get_string(1)
            var distance=.5 if relative.get_string(2).is_empty() else float(relative.get_string(2))
            if distance<=0 or distance>10:return false
            var dirs={"forward":facing.z,"backward":-facing.z,"back":-facing.z,"left":-facing.x,"right":facing.x}
            var d: Vector3=dirs[dir];d.y=0
            actor.node.global_position=p+d.normalized()*distance
        else:return false
        return true
    if MovementPlan.match_text("^(face|faces|turn toward|turns toward|turn to face|turns to face)\\b",text)!=null:
        if root_locked:return false
        var goal=render_camera.global_position if words.contains(" camera ") else (_movement_center(target) if not target.is_empty() else Vector3.INF)
        if not goal.is_finite():return false
        var d=goal-actor.node.global_position;d.y=0
        if d.length()<.02:return false
        actor.node.rotation.y=atan2(d.x,d.z)
        return true
    var turn=MovementPlan.match_text("^(?:turn|turns|rotate|rotates)\\s+(left|right)(?:\\s+([0-9]+(?:\\.[0-9]+)?)(?:\\s*(?:degrees?|°))?)?\\s*$",text)
    if turn!=null:
        if root_locked:return false
        var amount=90.0 if turn.get_string(2).is_empty() else float(turn.get_string(2))
        if amount<=0 or amount>180:return false # intermediate keys needed for full turns
        actor.node.rotation.y+=deg_to_rad(amount*(1 if turn.get_string(1)=="right" else -1))
        return true
    var prop=_movement_target(text,"prop")
    var hand="left" if words.contains(" left hand ") else ("right" if words.contains(" right hand ") else "")
    if MovementPlan.match_text("^(?:reach|reaches|pick up|picks up|grab|grabs|grasp|grasps|hold|holds)\\b",text)!=null:
        if prop.is_empty() or hand.is_empty():return false
        if text.begins_with("hold"):
            var spec=_hand_setup(prop)
            return attach_hand_grip(actor.id,prop.id,hand,spec.anchor,spec.rotation)
        if not actor.get("joint_pins",{}).is_empty():return false
        return _reach_prop(actor,prop,hand,not text.begins_with("reach"))
    if MovementPlan.match_text("^(?:raise|raises|lift|lifts)\\b",text)!=null and not prop.is_empty():
        if prop.get("grip",{}).get("actor_id")!=actor.id or not actor.get("joint_pins",{}).is_empty():return false
        var side: String=prop.grip.hand
        var rig=_rig(actor)
        var marker=ContactPose.hand_marker(rig,side)
        var arm=ContactPose.bone(rig,side.capitalize()+"Arm")
        if marker.is_empty() or arm<0:return false
        var shoulder=rig.to_global(rig.get_bone_global_pose(arm).origin)
        var hand_position: Vector3=marker.transform.origin
        var goal=hand_position+Vector3.UP*.20*actor.node.scale.x
        if words.contains(" above head "):
            var head=ContactPose.bone(rig,"Head")
            if head>=0:goal.y=rig.to_global(rig.get_bone_global_pose(head).origin).y+.08
        elif words.contains(" chest ") or words.contains(" shoulder "):goal.y=shoulder.y
        return _reach_target(actor,side,goal)
    if MovementPlan.match_text("^(?:release|releases|drop|drops|remove|removes)\\b",text)!=null:
        if prop.is_empty():return false
        var owner=prop.get("grip",prop.get("wearable",{})).get("actor_id","")
        if owner!=actor.id:return false
        _detach_prop(prop)
        return true
    if MovementPlan.match_text("^(?:hand off|hands off|hand|hands|give|gives|pass|passes)\\b",text)!=null:
        if prop.is_empty() or prop.get("grip",{}).get("actor_id")!=actor.id or hand.is_empty():return false
        var recipient=_movement_target(text,"actor",actor.id)
        if recipient.is_empty():return false
        var spec=_hand_setup(prop)
        return attach_hand_grip(recipient.id,prop.id,hand,spec.anchor,spec.rotation,true)
    if MovementPlan.match_text("^(?:wear|wears|attach|attaches|put on|puts on)\\b",text)!=null:
        if prop.is_empty():return false
        var spec=_object_interaction(prop)
        var region=_movement_region(text,actor)
        if region.is_empty():region=spec.region
        if region=="hand":return false
        return attach_wearable(actor.id,prop.id,region,spec.anchor,spec.get("fit_offset",[0,0,0]),spec.rotation)
    # Use the already-tested pose authoring controls for body and face.
    # No guessed mechanics for e.g. a drawer, handle, appliance or vehicle.
    if MovementPlan.match_text("^(?:raise|raises|lift|lifts|extend|extends|stretch|spread|bend|bends|flex|straighten|stand|stands|kneel|kneels|sit|sits|lie|lies|smile|smiles|open mouth|close mouth|change facial expression)\\b",text)==null:return false
    if not FacePose.instruction(text,actor.get("face",{})).is_empty():
        return _set_actor_face(actor,FacePose.instruction(text,actor.get("face",{})))
    var before=_bone_snapshot(actor)
    var before_root: Transform3D=actor.node.global_transform
    var before_support=actor.get("support",{}).duplicate(true)
    _apply_pose_instruction(actor,text)
    return before!=_bone_snapshot(actor) or not before_root.is_equal_approx(actor.node.global_transform) or before_support!=actor.get("support",{})

func preview_movement_poses(index: int,default_actor: String="") -> Dictionary:
    if capturing or guide_batch_active or staging_movement or index not in _editable_guide_shots():return {"error":"Select an editable, undelivered shot."}
    if not timeline.can_generate_movement(index):return {"error":"This shot already has authored poses. Load or edit them manually; generation never replaces them."}
    var original=snapshot()
    var shot=timeline.shots[index]
    var states=[]
    var skipped: Array[String]=[]
    var last_prop={}
    staging_movement=true
    if not restore_snapshot(shot.start,false):
        staging_movement=false
        restore_snapshot(original)
        return {"error":"Could not load the shot's authored start."}
    var actor_rows=_movement_rows().filter(func(row):return row.kind=="actor")
    for clause in MovementPlan.clauses(shot.action,shot.camera,actor_rows,default_actor):
        if clause.has("error"):
            skipped.append(clause.raw+" — "+clause.error);continue
        var before=snapshot()
        var ok=false
        if clause.get("camera",false):ok=_camera_movement(clause.text)
        else:
            var actor=_find(clause.actor_id)
            if actor.get("kind")=="actor":
                var command: String=clause.text
                var named=_movement_target(command,"prop")
                if not named.is_empty():last_prop[actor.id]=named.id
                elif last_prop.has(actor.id) and MovementPlan.match_text("\\bit\\b",command)!=null:
                    var remembered=_find(last_prop[actor.id])
                    if not remembered.is_empty():
                        var pronoun=RegEx.new();pronoun.compile("\\bit\\b")
                        if command.begins_with("pick it up") or command.begins_with("picks it up"):
                            command=command.replace("picks it up","pick up it").replace("pick it up","pick up it")
                        command=pronoun.sub(command,str(remembered.label).to_lower(),true)
                ok=_actor_movement(actor,command)
                if ok and last_prop.has(actor.id):
                    var owned=_find(last_prop[actor.id])
                    var owner_id=str(owned.get("grip",owned.get("wearable",{})).get("actor_id",""))
                    if not owner_id.is_empty():last_prop[owner_id]=owned.id
        _sync_contacts()
        var after=snapshot()
        if not ok or not timeline.valid_capture(after) or before.items==after.items and before.get("shot_camera")==after.get("shot_camera"):
            if before.items!=after.items or before.get("shot_camera")!=after.get("shot_camera"):restore_snapshot(before,false)
            skipped.append(clause.raw+" — retained for H3 or manual authoring.")
            continue
        states.append({"scene":after,"note":clause.raw,"framing":_movement_framing_warnings()})
    var restored=restore_snapshot(original)
    staging_movement=false
    if not restored:return {"error":"Could not restore the original editor scene."}
    if states.is_empty():return {"error":"No supported pose changes found. Original text and manual poses are unchanged.","skipped":skipped}
    var samples=MovementPlan.sample(states)
    var framing: Array[String]=[]
    for state in states:
        for issue in state.framing:
            if issue not in framing:framing.append(issue)
    return {"samples":samples,"skipped":skipped,"total":states.size(),"framing":framing}

# User-driven in-between pose preview; does not replace any authored key.
# Reuse the existing preview cancellation / capture path so leaving the
# shot restores the original live editor scene.
func _preview_movement_between(mode: String) -> void:
    if capturing or guide_batch_active or shot_index<0 or shot_index>=timeline.shots.size():return
    if not spin_preview_base.is_empty() and not spin_preview_context.begins_with("movement|"):
        _message("Cancel the spin preview first.");return
    var shot=timeline.shots[shot_index]
    var frame=int(pose_frame.value)
    var left={"frame":0,"scene":shot.start}
    var right={"frame":55,"scene":shot.end}
    for key in shot.keyframes:
        if int(key.frame)<=frame:left=key
        elif int(key.frame)>frame:right=key;break
    var context="movement|"+str(shot_index)
    if spin_preview_base.is_empty():
        spin_preview_base=snapshot()
        spin_preview_context=context
    if spin_preview_context!=context:return
    var t=float(frame-int(left.frame))/float(int(right.frame)-int(left.frame))
    var state=MovementPlan.interpolate_scene(left.scene,right.scene,t,mode)
    if not restore_snapshot(state,false):
        _message("Could not preview the saved poses.");return
    _message("In-between preview only. Save pose to author this key, or Cancel pose preview to return.")

# Check actual rig landmarks at the authored camera, not invented anatomy
# or a forced composition. Cropping is a warning, never an automatic edit.
func _movement_framing_warnings() -> Array[String]:
    var issues: Array[String]=[]
    var spec=_render_viewport_spec()
    var aspect=float(spec.size.x)/maxf(1,float(spec.size.y))
    var half_v=tan(deg_to_rad(render_camera.fov)*.5)
    var half_h=half_v*aspect
    if render_camera.keep_aspect==Camera3D.KEEP_WIDTH:
        half_h=half_v
        half_v=half_h/aspect
    var inverse=render_camera.global_transform.affine_inverse()
    for actor in items:
        if actor.kind!="actor" or (not tracked_subjects.is_empty() and actor.id not in tracked_subjects):continue
        var rig=_rig(actor)
        if rig==null:continue
        var outside=false
        for name in ["Head","LeftHand","RightHand","LeftFoot","RightFoot"]:
            var bone=ContactPose.bone(rig,name)
            if bone<0:continue
            var point=inverse*rig.to_global(rig.get_bone_global_pose(bone).origin)
            if point.z>=-.01 or absf(point.x)>-point.z*half_h or absf(point.y)>-point.z*half_v:
                outside=true;break
        if outside:issues.append(actor.label+" is partly outside the authored camera. Check intended framing.")
    return issues

func _open_movement_planner() -> void:
    if not spin_preview_base.is_empty():
        _message("Cancel or save the current spin preview first.")
        return
    _commit_fields()
    var index=shot_index
    var project=project_id
    var original=timeline.to_dict()
    var planned=preview_movement_poses(index,selected_id)
    if planned.has("error"):
        _message(planned.error)
        return
    var replacement=timeline.plan_generated_movement(index,planned.samples,planned.skipped)
    if replacement.has("error"):
        _message(replacement.error);return
    for affected in replacement.affected:
        if affected not in _editable_guide_shots():
            _message("Movement would change an already delivered continuation. No poses changed.");return
    var dialog=ConfirmationDialog.new()
    dialog.title="Review generated movement poses"
    dialog.ok_button_text="Save editable poses"
    var layout=VBoxContainer.new()
    var details=Label.new()
    details.autowrap_mode=TextServer.AUTOWRAP_WORD_SMART
    var lines: Array[String]=["Approximate pose guides only. H3 renders movement between them."]
    for sample in planned.samples:lines.append(("End" if sample.frame==55 else "Frame "+str(sample.frame))+": "+sample.note)
    if not planned.skipped.is_empty():
        lines.append("Retained in the original H3 instructions (not simulated):")
        lines.append_array(planned.skipped)
    if not planned.framing.is_empty():
        lines.append("Framing review:")
        lines.append_array(planned.framing)
    details.text="\n\n".join(lines)
    layout.add_child(details)
    _add_scrollable_dialog_body(dialog,layout)
    add_child(dialog)
    dialog.confirmed.connect(func():
        _commit_fields()
        if project_id!=project or shot_index!=index or timeline.to_dict()!=original:
            _message("Shot changed while reviewing. Generate the preview again.");dialog.queue_free();return
        for affected in replacement.affected:
            if affected not in _editable_guide_shots():
                _message("Shot became immutable. Nothing changed.");dialog.queue_free();return
        timeline.shots.assign(replacement.shots)
        _refresh_shots()
        _load_boundary("end")
        _message("Saved editable movement poses. Refine any pose, capture updated guides, and keep the original H3 action." if save_scene() else "Poses applied; project save failed.")
        dialog.queue_free()
    )
    dialog.canceled.connect(dialog.queue_free)
    _show_scrollable_dialog(dialog)

func _paste_pose_instruction() -> void:
    var item=_find(selected_id)
    if item.is_empty() or item.kind!="actor":
        _message("Select an actor before pasting a pose.")
        return
    var id: String=item.id
    var actor_node: Node3D=item.node
    var requested_project=project_id
    var dialog=ConfirmationDialog.new()
    dialog.title="Pose instruction — "+item.label
    dialog.ok_button_text="Apply pose"
    var field=TextEdit.new()
    field.name="DirectPoseInstruction"
    field.custom_minimum_size=Vector2(320,130)
    field.placeholder_text="Example: stand on left foot; raise right arm"
    dialog.add_child(field)
    add_child(dialog)
    dialog.confirmed.connect(func():
        var current=_find(id)
        if project_id!=requested_project or current.is_empty() or current.node!=actor_node:
            _message("Actor or project changed; pose not applied.")
        else:
            _select(id)
            _apply_actor_pose_text(field.text,id)
        dialog.queue_free()
    )
    dialog.canceled.connect(dialog.queue_free)
    dialog.popup_centered_ratio(.85)

# Kinematic one-foot stance. Keep an explicit planted-foot floor anchor,
# reject unsupported or locked rigs without silently altering the pose.
# Ground poses change leg joints only. Retain the actor's facing, upper-body
# edits and horizontal pelvis position. Never detach a locked support here.
func _ground_pose(item: Dictionary,kneel: bool) -> bool:
    var rig=_rig(item)
    if rig==null or ContactPose.locked_support(item.get("support",{})):return false
    var joints={}
    for side in ["Left","Right"]:
        for part in ["UpLeg","Leg","Foot","ToeBase"]:
            var index=ContactPose.bone(rig,side+part)
            if index<0 or item.get("locked_joints",{}).has(rig.get_bone_name(index)):return false
            joints[side+part]=index
    var saved=_bone_snapshot(item)
    var original: Transform3D=item.node.global_transform
    item.node.rotation=Vector3(0,item.node.rotation.y,0)
    var floor_points=[]
    for side in ["Left","Right"]:
        _aim_segment(rig,side+"UpLeg",side+"Leg",Vector3.DOWN)
        _aim_segment(rig,side+"Leg",side+"Foot",Vector3(0,.05,-1) if kneel else Vector3.DOWN)
        _aim_segment(rig,side+"Foot",side+"ToeBase",Vector3(0,-.2,-1) if kneel else Vector3(0,-.35,1))
        for part in ["Leg","Foot","ToeBase"] if kneel else ["Foot","ToeBase"]:
            floor_points.append(rig.to_global(rig.get_bone_global_pose(joints[side+part]).origin).y)
    var lowest=floor_points.min()
    if not is_finite(lowest) or (kneel and floor_points.max()-lowest>.12):
        _apply_bones(item,saved)
        item.node.global_transform=original
        return false
    item.node.global_position.y+=(.055 if kneel else .025)-lowest
    _sync_contacts()
    _refresh_joint_controls()
    return true

func _pose_on_one_foot(item: Dictionary,requested_side: String) -> bool:
    var rig=_rig(item)
    if rig==null or ContactPose.locked_support(item.get("support",{})):return false
    var side="right" if requested_side=="right" else "left"
    var lifted="left" if side=="right" else "right"
    var bones={}
    for leg_side in [side,lifted]:
        for part in ["UpLeg","Leg","Foot","ToeBase"]:
            var name=leg_side.capitalize()+part
            var index=ContactPose.bone(rig,name)
            if index<0 or (part!="ToeBase" and item.get("locked_joints",{}).has(rig.get_bone_name(index))):
                print("DIRECTOR_ONE_FOOT_UNAVAILABLE ",item.preset," ",name," index=",index)
                return false
            bones[name]=index
    var pelvis=ContactPose.pelvis(rig)
    if pelvis<0:return false
    var saved=_bone_snapshot(item)
    var saved_transform: Transform3D=item.node.global_transform
    rig.force_update_all_bone_transforms()
    var planted_foot=bones[side.capitalize()+"Foot"]
    var planted_toe=bones[side.capitalize()+"ToeBase"]
    var original=rig.to_global(rig.get_bone_global_pose(planted_foot).origin)
    # Stand upright while retaining the actor's horizontal facing direction.
    var yaw=item.node.rotation.y
    item.node.rotation=Vector3(0,yaw,0)
    rig.force_update_all_bone_transforms()
    var hip=rig.get_bone_global_pose(bones[side.capitalize()+"UpLeg"]).origin
    var center=rig.get_bone_global_pose(pelvis).origin
    var inward=Vector3(center.x-hip.x,0,center.z-hip.z)
    if inward.length()>.001:inward=inward.normalized()*.20
    _aim_segment(rig,side.capitalize()+"UpLeg",side.capitalize()+"Leg",Vector3.DOWN+inward)
    _aim_segment(rig,side.capitalize()+"Leg",side.capitalize()+"Foot",Vector3.DOWN)
    _aim_segment(rig,side.capitalize()+"Foot",side.capitalize()+"ToeBase",Vector3(0,-.12,1))
    _aim_segment(rig,lifted.capitalize()+"UpLeg",lifted.capitalize()+"Leg",Vector3(0,-.35,1))
    _aim_segment(rig,lifted.capitalize()+"Leg",lifted.capitalize()+"Foot",Vector3(0,-.7,-.7))
    _aim_segment(rig,lifted.capitalize()+"Foot",lifted.capitalize()+"ToeBase",Vector3(0,-.12,1))
    rig.force_update_all_bone_transforms()
    var foot_world=rig.to_global(rig.get_bone_global_pose(planted_foot).origin)
    var toe_world=rig.to_global(rig.get_bone_global_pose(planted_toe).origin)
    var raised_foot=rig.to_global(rig.get_bone_global_pose(bones[lifted.capitalize()+"Foot"]).origin)
    var raised_toe=rig.to_global(rig.get_bone_global_pose(bones[lifted.capitalize()+"ToeBase"]).origin)
    var ground=minf(foot_world.y,toe_world.y)
    if minf(raised_foot.y,raised_toe.y)-ground<.05:
        print("DIRECTOR_ONE_FOOT_CLEARANCE_REJECTED ",item.preset," planted=",ground," lifted=",minf(raised_foot.y,raised_toe.y))
        item.node.global_transform=saved_transform
        _apply_bones(item,saved)
        return false
    item.node.global_position+=Vector3(original.x-foot_world.x,.025-ground,original.z-foot_world.z)
    _sync_contacts()
    _refresh_joint_controls()
    return true

func _pose_from_shot_text() -> void:
    if shot_index<0 or shot_index>=timeline.shots.size():
        _message("Select a shot containing pose instructions.")
        return
    var instruction=action_field.text if action_field!=null else str(timeline.shots[shot_index].action)
    _apply_actor_pose_text(instruction,selected_id)

# Route each independently addressed actor, including coordinated clauses in
# one sentence. Count actual changes instead of counting attempted actors.
func _apply_actor_pose_text(instruction: String,default_actor: String) -> int:
    var actors=_pose_actor_scope()
    var mentioned=PoseText.mentions(instruction,actors)
    if mentioned.any(func(id):return str(id).begins_with("unknown:")):
        _message("Shot refers to an unknown subject. Correct S-number assignments first.")
        return 0
    var changed=0
    for actor in actors:
        var scoped=PoseText.selected(instruction,actors,str(actor.id),true)
        if not scoped.explicit and str(actor.id)!=default_actor:continue
        if str(scoped.text).strip_edges().is_empty():continue
        var item=_find(str(actor.id))
        if item.get("kind")!="actor":continue
        var before=_bone_snapshot(item)
        var transform_before: Transform3D=item.node.global_transform
        var face_before=item.get("face",{}).duplicate(true)
        var support_before=item.get("support",{}).duplicate(true)
        for raw in str(scoped.text).split(";",false):
            var command=raw.strip_edges()
            var colon=MovementPlan.match_text("(?i)^s[0-9]+:",command)
            if colon!=null:command=command.left(colon.get_end()-1)+" "+command.substr(colon.get_end()).strip_edges()
            var prefix=MovementPlan._prefix(command,actors)
            if prefix.get("id","")==actor.id:command=prefix.text
            # Body/root movement is scoped to this actor, never UI selection.
            if not _actor_movement(item,command.to_lower()):
                _apply_pose_instruction(item,command)
        if before!=_bone_snapshot(item) or not transform_before.is_equal_approx(item.node.global_transform) or face_before!=item.get("face",{}) or support_before!=item.get("support",{}):changed+=1
    _sync_contacts()
    _message("Changed poses for "+str(changed)+" actor(s). Review and save the pose." if changed>0 else "No supported pose changed. Review the instructions and joint locks.")
    return changed

# A two-link arm solve in skeleton space. The second link ends at the
# measured palm, so bent wrists and each model's hand length are retained.
func _reach_prop(actor: Dictionary,prop: Dictionary,side: String,hold: bool) -> bool:
    if actor.get("kind")!="actor" or prop.get("kind")!="prop" or prop.preset not in ContactPose.HANDHELD or prop.has("grip"):return false
    if side not in ContactPose.HANDS:return false
    for other in items:
        if other.has("grip") and ContactPose.hand_used(other.grip,actor.id,side):return false
    var anchor=ContactPose.point(_hand_setup(prop).anchor)
    var before=_bone_snapshot(actor)
    if not _reach_target(actor,side,prop.node.to_global(anchor)):return false
    if hold and not attach_hand_grip(actor.id,prop.id,side,ContactPose.point_array(anchor)):
        _apply_bones(actor,before)
        return false
    _sync_contacts()
    return true

func _reach_target(actor: Dictionary,side: String,goal: Vector3) -> bool:
    var rig=_rig(actor)
    if rig==null:return false
    var prefix=side.capitalize()
    var upper=ContactPose.bone(rig,prefix+"Arm")
    var lower=ContactPose.bone(rig,prefix+"ForeArm")
    var wrist=ContactPose.bone(rig,prefix+"Hand")
    if upper<0 or lower<0 or wrist<0 or rig.get_bone_parent(lower)!=upper or rig.get_bone_parent(wrist)!=lower:return false
    for locked in actor.get("locked_joints",{}):
        var index=ContactPose.bone(rig,locked)
        while index>=0:
            if index==upper:return false
            index=rig.get_bone_parent(index)
    var hand=ContactPose.hand_marker(rig,side)
    if hand.is_empty():return false
    var shoulder=rig.get_bone_global_pose(upper).origin
    var elbow=rig.get_bone_global_pose(lower).origin
    var palm=rig.to_local(hand.transform.origin)
    var first=elbow.distance_to(shoulder)
    var second=palm.distance_to(elbow)
    var delta=rig.to_local(goal)-shoulder
    var d=delta.length()
    if minf(first,second)<0.01 or d<0.01:return false
    var bend=(d*d-first*first-second*second)/(2.0*first*second)
    if bend<cos(deg_to_rad(148.0)) or bend>1.0:return false
    var axis=delta/d
    var along=(d*d+first*first-second*second)/(2.0*d)
    var pole=Vector3(0.35 if side=="left" else -0.35,-1,-0.45)
    var projected=pole-axis*pole.dot(axis)
    if projected.length()<0.01:return false
    var desired=axis*along+projected.normalized()*sqrt(maxf(0,first*first-along*along))
    var old_upper=rig.get_bone_pose_rotation(upper)
    var old_lower=rig.get_bone_pose_rotation(lower)
    _aim_segment(rig,prefix+"Arm",prefix+"ForeArm",desired)
    var posed=rig.get_bone_global_pose(lower)
    var new_palm=rig.to_local(ContactPose.hand_marker(rig,side).transform.origin)
    var adjust=Quaternion((new_palm-posed.origin).normalized(),(rig.to_local(goal)-posed.origin).normalized())
    var local=rig.get_bone_global_pose(upper).basis.inverse()*Basis(adjust)*posed.basis
    rig.set_bone_pose_rotation(lower,local.orthonormalized().get_rotation_quaternion())
    rig.force_update_all_bone_transforms()
    var reached=ContactPose.hand_marker(rig,side).transform.origin.distance_to(goal)<0.003
    if reached:return true
    rig.set_bone_pose_rotation(upper,old_upper)
    rig.set_bone_pose_rotation(lower,old_lower)
    rig.force_update_all_bone_transforms()
    return false

func _reach_instruction(item: Dictionary,instruction: String) -> bool:
    var words=PoseText.words(instruction)
    var verb=RegEx.new()
    verb.compile("\\b(reach(?:es|ing)? (?:for|toward|towards)|grasp(?:s|ing)?|grab(?:s|bing)?|pick(?:s|ing)? up)\\b")
    var action=verb.search(words)
    if action==null:return false
    var matches=[]
    for prop in items:
        if prop.kind!="prop" or prop.preset not in ContactPose.HANDHELD:continue
        var label=PoseText.words(prop.label)
        if (label.strip_edges()!="" and words.contains(label)) or (prop.preset not in ContactPose.CUSTOM_SUPPORTS and words.contains(PoseText.words(prop.preset))) or (prop.preset=="Baseball bat" and words.contains(" bat ")):
            matches.append(prop)
    var left=words.contains(" left hand ") or words.contains(" left arm ")
    var right=words.contains(" right hand ") or words.contains(" right arm ")
    if matches.size()!=1 or left==right:
        _message("Name one handheld prop and specify the left or right hand.")
        return true
    var hold=not action.get_string().begins_with("reach")
    if not _reach_prop(item,matches[0],"left" if left else "right",hold):
        _message("Cannot reach that grip. Check distance, hand attachments and arm locks.")
    else:
        _message("Hand attached to the grip." if hold else "Palm placed at the grip. Refine the pose or attach the prop.")
    return true

func _apply_pose_instruction(item: Dictionary,text: String) -> void:
    var scoped=PoseText.selected(text,_pose_actor_scope(),item.id)
    var instruction: String=scoped.text.to_lower()
    if instruction.strip_edges().is_empty():
        _message("No unambiguous instruction for the selected actor; nothing changed.")
        return
    # Parse independent clauses separately. A numeric bend angle or facial
    # command in one clause must never be borrowed by another joint/action.
    # Actor scoping is already resolved above; each clause is revalidated.
    if instruction.contains(";"):
        for clause in instruction.split(";",false):
            if not clause.strip_edges().is_empty():
                _apply_pose_instruction(item,clause.strip_edges())
        return
    var facial=FacePose.instruction(instruction,item.get("face",{}))
    if not facial.is_empty():
        if _set_actor_face(item,facial):
            if not save_scene():
                _message("Facial expression changed, but project recovery save failed.")
            else:
                _message("Facial expression changed for "+item.label+" only. Body, wardrobe and identity preserved.")
        return
    if not item.get("joint_pins",{}).is_empty():
        _message("Release world-position locks before applying a new text body pose. Facial expressions remain editable.")
        return
    if _reach_instruction(item,instruction):return
    var ground=RegEx.new()
    ground.compile("\\b(kneel(?:s|ing)?(?: down)?|stand(?:s|ing)? up|rise(?:s)? to (?:her|his|their) feet)\\s*$")
    var match_pose=ground.search(instruction)
    if match_pose!=null:
        var kneel=match_pose.get_string(1).begins_with("kneel")
        if not _ground_pose(item,kneel):
            _message("Ground pose unavailable. Check the leg rig and release furniture or joint locks first.")
            return
        _message(("Kneeling" if kneel else "Standing")+" pose applied. Refine manually. Other instructions were not applied.")
        return
    var stance=PoseText.planted_foot(instruction)
    if not stance.is_empty():
        if not _pose_on_one_foot(item,stance):
            _message("One-foot pose not applied. Release furniture support or leg locks and check the actual rig.")
            return
        _message("One-foot pose applied on "+("right" if stance=="right" else "left")+" foot"+(" (default side)" if stance=="one" else "")+". Refine manually. Other instructions were not automatically applied.")
        return
    var rig=_rig(item)
    if rig==null:return
    # Accept natural phrasing such as "she raises her left arm" rather than
    # requiring the exact imperative "raise left arm". Normalize only the
    # verb/possessive grammar; the selected actor still controls pose target.
    var normalized=instruction
    var verb_forms={
        "raises":"raise", "lifts":"lift", "extends":"extend",
        "stretches":"stretch", "straightens":"straighten",
        "bends":"bend", "flexes":"flex"
    }
    for conjugated in verb_forms:
        normalized=normalized.replace(conjugated+" ",verb_forms[conjugated]+" ")
    for possessive in ["her ","his ","their ","the ","my "]:
        normalized=normalized.replace(possessive,"")
    instruction=normalized
    # Do not silently claim a successful pose when the imported GLB uses
    # an incompatible bone naming scheme. Report it so rig mapping can be
    # corrected before anyone relies on generated pose guides.
    var required_bones=["mixamorig:LeftArm","mixamorig:LeftForeArm","mixamorig:RightArm","mixamorig:RightForeArm","mixamorig:LeftUpLeg","mixamorig:LeftLeg","mixamorig:RightUpLeg","mixamorig:RightLeg"]
    var missing_bones=[]
    for required_name in required_bones:
        if ContactPose.bone(rig,required_name)<0:
            missing_bones.append(required_name)
    if not missing_bones.is_empty():
        _message("Cannot apply text pose: mannequin rig is missing "+", ".join(missing_bones)+".")
        return
    # Support-aware posing: place the selected actor onto the nearest matching
    # furniture rather than leaving a seated or lying pose floating in space.
    var support_type=""
    for phrase in ["lie on bed","lies on bed","lying on bed","lay on bed","lays on bed","recline on bed"]:
        if instruction.contains(phrase):support_type="Bed"
    if support_type.is_empty():
        for phrase in ["sit on chair","sits on chair","sitting on chair","sit in chair","sits in chair","sitting in chair"]:
            if instruction.contains(phrase):support_type="Chair"
    if support_type.is_empty():
        for phrase in ["sit on couch","sits on couch","sitting on couch","sit on sofa","sits on sofa"]:
            if instruction.contains(phrase):support_type="Couch"
    # Explicit imported furniture names take precedence over generic
    # nearest-object matching. A valid authored surface is still required.
    var named_mode=""
    var named_matches=[]
    var support_phrase=RegEx.new()
    support_phrase.compile("\\b(sit|sits|sitting|lie|lies|lying|lay|lays|recline)\\s+(?:on|in)\\s+")
    var support_match=support_phrase.search(instruction)
    if support_match!=null:
        named_mode="seated" if support_match.get_string(1).begins_with("sit") else "lying"
        var target_text=PoseText.words(instruction.substr(support_match.get_end()))
        for candidate in items:
            if candidate.kind=="prop" and not candidate.label.strip_edges().is_empty() and target_text.contains(PoseText.words(candidate.label)):
                named_matches.append(candidate)
    if named_matches.size()>1:
        _message("Multiple named supports match; select the intended object manually.")
        return
    if named_matches.size()==1:
        var named=named_matches[0]
        if ContactPose.support_mode(named)!=named_mode:
            _message("Named object has no matching available sitting/lying surface.")
            return
        if not pose_on_support(item.id,named.id):
            _message("Could not lock the named support.")
            return
        item=_find(item.id)
        rig=_rig(item)
        support_type=named.label
    elif not support_type.is_empty():
        var closest_id=""
        var closest_distance=INF
        for candidate in items:
            if candidate.kind!="prop" or candidate.preset!=support_type:continue
            var distance=item.node.global_position.distance_squared_to(candidate.node.global_position)
            if distance<closest_distance:
                closest_distance=distance
                closest_id=str(candidate.id)
        if closest_id.is_empty():
            _message("Add a "+support_type.to_lower()+" to the scene before applying this pose.")
            return
        # Use the actor scoped by the instruction, not the UI selection:
        # a pasted multi-actor shot may be applied while another actor is selected.
        if not pose_on_support(item.id,closest_id):
            _message("Could not apply the requested furniture pose.")
            return
        item=_find(item.id)
        rig=_rig(item)
        if rig==null:return
    var applied=0
    var limbs=[
        {"name":"left arm","upper":"mixamorig:LeftArm","lower":"mixamorig:LeftForeArm","out":Vector3(-1,0,0),"up":Vector3(0,1,0)},
        {"name":"right arm","upper":"mixamorig:RightArm","lower":"mixamorig:RightForeArm","out":Vector3(1,0,0),"up":Vector3(0,1,0)},
        {"name":"left leg","upper":"mixamorig:LeftUpLeg","lower":"mixamorig:LeftLeg","out":Vector3(-1,-0.25,0),"up":Vector3(0,0,1)},
        {"name":"right leg","upper":"mixamorig:RightUpLeg","lower":"mixamorig:RightLeg","out":Vector3(1,-0.25,0),"up":Vector3(0,0,1)}
    ]
    for limb in limbs:
        var label=str(limb.name)
        var bone_name=str(limb.upper)
        var child_name=str(limb.lower)
        var upper=ContactPose.bone(rig,bone_name)
        if upper<0 or ContactPose.bone(rig,child_name)<0:continue
        if item.get("locked_joints",{}).has(rig.get_bone_name(upper)):continue
        var direction=Vector3.ZERO
        var limb_type="arm" if label.ends_with("arm") else "leg"
        var plural=limb_type+"s"
        var extend_phrases=["extend "+label,"stretch "+label,"straighten "+label,label+" extended",label+" stretched",label+" straight"]
        var raise_phrases=["raise "+label,"lift "+label,label+" raised",label+" lifted"]
        # Phrases such as "both arms raised" and "extend both legs"
        # apply to both sides; individual joint locks still take precedence.
        for phrase in ["extend both "+plural,"stretch both "+plural,"straighten both "+plural,"both "+plural+" extended","both "+plural+" stretched","both "+plural+" straight"]:
            extend_phrases.append(phrase)
        for phrase in ["raise both "+plural,"lift both "+plural,"both "+plural+" raised","both "+plural+" lifted"]:
            raise_phrases.append(phrase)
        for phrase in extend_phrases:
            if instruction.contains(phrase):direction=limb.out
        for phrase in raise_phrases:
            if instruction.contains(phrase):direction=limb.up
        # Interpret "legs spread apart" as outward hip abduction, not as
        # straightening the knees. Existing knee bends are left untouched.
        if limb_type=="leg":
            for phrase in ["spread "+label,"move "+label+" outward",label+" spread",label+" outward","spread both legs","both legs spread","legs spread apart","legs apart","spread legs"]:
                if instruction.contains(phrase):direction=Vector3(-1,0,0) if label.begins_with("left") else Vector3(1,0,0)
        if direction==Vector3.ZERO:continue
        _aim_segment(rig,bone_name,child_name,direction)
        applied+=1
    # Bend an elbow or knee by rotating the corresponding lower limb.
    # Respect locks and retain the remaining bones exactly as positioned.
    var bends=[
        {"label":"left elbow","bone":"mixamorig:LeftForeArm","axis":Vector3(1,0,0)},
        {"label":"right elbow","bone":"mixamorig:RightForeArm","axis":Vector3(1,0,0)},
        {"label":"left knee","bone":"mixamorig:LeftLeg","axis":Vector3(1,0,0)},
        {"label":"right knee","bone":"mixamorig:RightLeg","axis":Vector3(1,0,0)}
    ]
    for bend in bends:
        var label=str(bend.label)
        var bone_name=str(bend.bone)
        var index=ContactPose.bone(rig,bone_name)
        if index<0 or item.get("locked_joints",{}).has(rig.get_bone_name(index)):continue
        var bend_requested=false
        for phrase in ["bend "+label,"flex "+label,label+" bent",label+" flexed",label+" is bent",label+" is flexed"]:
            if instruction.contains(phrase):bend_requested=true
        # Natural multi-joint instructions apply symmetrically while still
        # checking each individual joint lock above.
        var joint_type="knee" if label.ends_with("knee") else "elbow"
        var plural=joint_type+"s"
        for phrase in ["bend both "+plural,"flex both "+plural,"both "+plural+" bent","both "+plural+" flexed","bend "+plural,"flex "+plural,plural+" bent",plural+" flexed"]:
            if instruction.contains(phrase):bend_requested=true
        var straighten_requested=false
        for phrase in ["straighten "+label,"extend "+label,label+" straight",label+" straightened",label+" extended"]:
            if instruction.contains(phrase):straighten_requested=true
        for phrase in ["straighten both "+plural,"extend both "+plural,"both "+plural+" straight","straighten "+plural,"extend "+plural,plural+" straight"]:
            if instruction.contains(phrase):straighten_requested=true
        # A lower-joint extension must not reset the shoulder/hip or any
        # unrelated bone. An ambiguous bend+straighten command is rejected.
        if bend_requested and straighten_requested:continue
        if straighten_requested:
            rig.set_bone_pose_rotation(index,rig.get_bone_rest(index).basis.get_rotation_quaternion())
            applied+=1
            continue
        if not bend_requested:continue
        # Use an explicitly requested bend angle when present, rather than
        # always imposing a fixed 60-degree bend. Limit to anatomical range.
        var bend_degrees=60.0
        # Scope a numeric angle to this joint, rather than borrowing an
        # angle intended for a different elbow or knee in the same shot.
        var angle_pattern=RegEx.new()
        var escaped_label=label.replace(" ","\\s+")
        var angle_suffix="\\s*(?:is\\s+)?(?:bent|flexed)?\\s*(?:at|to|by)?\\s*(\\d{1,3})\\s*(?:degrees|degree|°)"
        angle_pattern.compile(escaped_label+angle_suffix)
        var angle_match=angle_pattern.search(instruction)
        if angle_match==null:
            # Also accept "bend left knee to 90 degrees".
            angle_pattern.compile("(?:bend|flex)\\s+"+escaped_label+angle_suffix)
            angle_match=angle_pattern.search(instruction)
        if angle_match==null and instruction.contains("both "+plural):
            angle_pattern.compile("(?:bend|flex)?\\s*both\\s+"+plural+angle_suffix)
            angle_match=angle_pattern.search(instruction)
        if angle_match==null:
            # A bilateral command can also omit "both": "bend knees to 90 degrees".
            angle_pattern.compile("(?:bend|flex)\\s+"+plural+angle_suffix)
            angle_match=angle_pattern.search(instruction)
        if angle_match!=null:
            bend_degrees=clampf(float(angle_match.get_string(1)),0.0,150.0)
        var rest_rotation=rig.get_bone_rest(index).basis.get_rotation_quaternion()
        rig.set_bone_pose_rotation(index,Quaternion(bend.axis,deg_to_rad(bend_degrees))*rest_rotation)
        applied+=1
    if applied>0 or not support_type.is_empty():
        rig.force_update_all_bone_transforms()
        _sync_contacts()
        _refresh_joint_controls()
        var result="Applied furniture pose and "+str(applied)+" limb directions. Refine and save the pose." if not support_type.is_empty() else "Applied "+str(applied)+" limb directions. Refine and save the pose."
        if scoped.skipped>0:result+=" Skipped "+str(scoped.skipped)+" other/ambiguous clauses."
        _message(result)
    else:
        _message("No supported limb instruction found; pose manually.")

# Face metadata and morphs are independent of body pose, joint locks,
# actor identity and camera. No geometry is fabricated for unsupported rigs.
func _set_actor_face(item: Dictionary,value: Dictionary) -> bool:
    if item.get("kind")!="actor" or not is_instance_valid(item.get("node")) or not FacePose.valid(value):return false
    var state=FacePose.packed(value)
    if state.is_empty():item.erase("face")
    else:item.face=state
    FacePose.apply(item.node,state)
    return true

func _edit_actor_face() -> void:
    var item=_find(selected_id)
    if item.is_empty() or item.kind!="actor":
        _message("Select an actor to edit their facial expression.")
        return
    var actor_id: String=item.id
    var actor_node: Node3D=item.node
    var requested_project=project_id
    var original=FacePose.expanded(item.get("face",{}))
    var before_morphs=FacePose.capture_managed(actor_node)
    var preview_channels=FacePose.capabilities(actor_node)
    var dialog=ConfirmationDialog.new()
    dialog.title="Facial expression · "+str(item.label)
    dialog.ok_button_text="Apply expression"
    dialog.dialog_hide_on_ok=false
    var layout=VBoxContainer.new()
    layout.custom_minimum_size=Vector2(320,240)
    var notice=Label.new()
    notice.autowrap_mode=TextServer.AUTOWRAP_WORD_SMART
    notice.text="This rig supports no recognized facial morphs. The expression will be saved as timed H3 instructions, not a visible mannequin change." if preview_channels.is_empty() else "Recognized facial morph channels: "+", ".join(preview_channels)+". Other choices are saved as H3 instructions."
    layout.add_child(notice)
    var expressions=OptionButton.new()
    expressions.name="FaceExpression"
    for expression in FacePose.EXPRESSIONS:expressions.add_item(str(expression).capitalize())
    expressions.select(FacePose.EXPRESSIONS.find(original.expression))
    layout.add_child(expressions)
    var strength=_spin(layout,"Expression intensity (%)",0,100,1)
    strength.name="FaceStrength"
    strength.value=original.strength*100 if original.expression!="neutral" else 100
    var jaw=_spin(layout,"Jaw open (%)",0,100,1)
    jaw.name="FaceJaw"
    jaw.value=original.jaw_open*100
    var tongue=_spin(layout,"Tongue extension (%)",0,100,1)
    tongue.name="FaceTongue"
    tongue.value=original.tongue_out*100
    var draft=func():
        return {"expression":FacePose.EXPRESSIONS[expressions.selected],"strength":strength.value/100.0,"jaw_open":jaw.value/100.0,"tongue_out":tongue.value/100.0}
    var preview=func():
        if is_instance_valid(actor_node):FacePose.apply(actor_node,draft.call())
    # Preview only supported real morphs; item metadata is committed on Apply.
    expressions.item_selected.connect(func(_i):preview.call())
    strength.value_changed.connect(func(_v):preview.call())
    jaw.value_changed.connect(func(_v):preview.call())
    tongue.value_changed.connect(func(_v):preview.call())
    var reset=_button(layout,"Neutral face",func():
        expressions.select(0)
        strength.value=100
        jaw.value=0
        tongue.value=0
        preview.call()
    )
    reset.name="FaceReset"
    var committed=[false]
    _add_scrollable_dialog_body(dialog,layout)
    add_child(dialog)
    dialog.confirmed.connect(func():
        var current=_find(actor_id)
        if project_id!=requested_project or current.is_empty() or current.node!=actor_node or not _set_actor_face(current,draft.call()):
            _message("Actor changed; face edit was not applied.")
            dialog.queue_free()
            return
        committed[0]=true
        if not save_scene():
            _message("Face applied, but project recovery save failed.")
            dialog.queue_free()
            return
        _message("Face saved. Capture the shot boundary or keyframe to include it in H3." if not preview_channels.is_empty() else "Facial instructions saved for H3; mannequin has no recognized facial morphs. Capture the shot pose.")
        dialog.queue_free()
    )
    dialog.canceled.connect(dialog.queue_free)
    dialog.tree_exiting.connect(func():
        if not committed[0]:FacePose.restore_managed(before_morphs)
    )
    _show_scrollable_dialog(dialog)

func _reset_pose():
    var item=_find(selected_id)
    if item.is_empty():return
    var rig=_rig(item)
    if rig==null:return
    var preserved={}
    for bone_name in item.get("locked_joints",{}):
        var locked_index=rig.find_bone(str(bone_name))
        if locked_index>=0:
            preserved[bone_name]=[rig.get_bone_pose_rotation(locked_index),rig.get_bone_pose_position(locked_index)]
    rig.reset_bone_poses();item.erase("support")
    for bone_name in preserved:
        var locked_index=rig.find_bone(str(bone_name))
        if locked_index>=0:
            rig.set_bone_pose_rotation(locked_index,preserved[bone_name][0])
            rig.set_bone_pose_position(locked_index,preserved[bone_name][1])
    rig.force_update_all_bone_transforms()
    _refresh_joint_controls()
    item.node.rotation=Vector3.ZERO;item.node.position.y=0
    _sync_contacts()
    _select(selected_id)

func _quick_select_shot(index: int) -> void:
    if quick_shot_updating or index<0 or index>=timeline.shots.size():return
    _switch_shot(index)

func _sync_quick_shots() -> void:
    if quick_shot_menu==null:return
    quick_shot_updating=true
    quick_shot_menu.clear()
    for i in range(timeline.shots.size()):
        var name="Shot %d" % (i+1)
        var record=exchange_manifest.get("shots",[])
        if record is Array and i<record.size():
            name+=" — "+str(record[i].get("status","pending"))
        quick_shot_menu.add_item(name)
    if shot_index>=0 and shot_index<quick_shot_menu.item_count:
        quick_shot_menu.select(shot_index)
    quick_shot_updating=false
    if quick_render_status!=null:
        var count=timeline.shots.size()
        var done=0
        for record in exchange_manifest.get("shots",[]):
            if record.get("status","") in ["completed","approved"]:done+=1
        quick_render_status.text="%d/%d shots ready" % [done,count] if count>0 else "No shots"

func _show_panel(shots: bool):
    if not controls_expanded:
        _toggle_controls()
    var changed=shot_controls.visible!=shots
    scene_controls.visible=not shots
    shot_controls.visible=shots
    inspector_tabs.select(1 if shots else 0)
    if changed:inspector_scroll.scroll_vertical=0
    if shots:_commit_fields();_refresh_shots()
    call_deferred("_fit_ui")

func _build_shot_ui():
    var row=VBoxContainer.new()
    shot_controls.add_child(row)
    shot_menu=OptionButton.new()
    shot_menu.custom_minimum_size=Vector2(0,44)
    shot_menu.fit_to_longest_item=false
    shot_menu.clip_text=true
    row.add_child(shot_menu)
    shot_menu.item_selected.connect(_switch_shot)
    _button(row,"Move earlier",func():_move_selected_shot(-1))
    _button(row,"Move later",func():_move_selected_shot(1))
    _button(row,"New shot",func():_new_shot(false))
    _button(row,"New scene shot",func():_new_shot(true))
    _button(row,"Load start",func(): _load_boundary("start"))
    _button(row,"Load end",func(): _load_boundary("end"))
    _button(row,"Set start",func(): _capture_boundary("start"))
    _button(row,"Set end",func(): _capture_boundary("end"))
    var pose_row=VBoxContainer.new()
    _button(shot_controls,"Keyframes & poses",func():pose_row.visible=not pose_row.visible)
    shot_controls.add_child(pose_row)
    pose_row.hide()
    pose_frame=_spin(pose_row,"Pose position",1,54,1)
    pose_frame.tooltip_text="Normalized into the selected phone shot duration (1–54 of the authoring timeline)."
    pose_frame.value=27
    pose_note=_line(pose_row,"Pose action / note")
    key_menu=OptionButton.new()
    key_menu.custom_minimum_size=Vector2(0,44)
    key_menu.fit_to_longest_item=false
    key_menu.clip_text=true
    pose_row.add_child(key_menu)
    key_menu.item_selected.connect(func(i):
        if i>0:pose_frame.value=int(key_menu.get_item_metadata(i));_load_keyframe()
    )
    _button(pose_row,"Apply text pose",_pose_from_shot_text)
    _button(pose_row,"Generate movement poses",_open_movement_planner)
    var easing=OptionButton.new()
    easing.name="PosePreviewEasing"
    for label in ["Linear","Ease in","Ease out","Ease in/out","Hold until next pose"]:easing.add_item(label)
    pose_row.add_child(easing)
    _button(pose_row,"Preview between saved poses",func(): _preview_movement_between(["linear","ease_in","ease_out","ease_in_out","hold"][easing.selected]))
    spin_out_count=_spin(pose_row,"Spin out",1,8,1)
    spin_out_count.value=4
    spin_return_count=_spin(pose_row,"Spin back",1,8,1)
    spin_return_count.value=4
    _button(pose_row,"Preview spin phase",_preview_spin_phase)
    _button(pose_row,"Cancel pose preview",_cancel_spin_preview)
    _button(pose_row,"Plan spin shots",_plan_spin_shots)
    _button(pose_row,"Check pose guides",_check_pose_guides)
    _button(pose_row,"Render missing guides",_render_missing_pose_guides)
    _button(pose_row,"Save pose",_capture_keyframe)
    _button(pose_row,"Load pose",_load_keyframe)
    _button(pose_row,"Remove pose",_remove_keyframe)
    action_field=TextEdit.new()
    action_field.placeholder_text="Only this shot's action"
    action_field.custom_minimum_size=Vector2(100,68)
    shot_controls.add_child(action_field)
    var details=VBoxContainer.new()
    _button(shot_controls,"Dialogue, audio & H3",func():details.visible=not details.visible)
    shot_controls.add_child(details)
    details.hide()
    camera_field=_line(details,"Camera movement")
    dialogue_field=_line(details,"Dialogue notes / pasted text")
    _button(details,"Map dialogue speakers",_map_dialogue_speakers)
    sound_field=_line(details,"Shot-specific sound")
    music_field=_line(details,"Continuous music instructions")
    _button(details,"Soundtrack file",func(): _pick_file("soundtrack"))
    _button(details,"Export project ZIP",_export_project)
    _button(details,"Paste complete H3 prompt",_master_h3_prompt)
    _button(details,"H3 sections",_h3_sections)
    _button(details,"Paste shot text",_paste_shot_text)
    _button(details,"Preview prompt",_preview_prompt)
    var exchange_row=VBoxContainer.new()
    _button(shot_controls,"Render & corrections",func():exchange_row.visible=not exchange_row.visible)
    shot_controls.add_child(exchange_row)
    exchange_row.hide()
    _button(exchange_row,"Render",_render_project)
    _button(exchange_row,"Pause queue",_pause_schedule)
    _button(exchange_row,"Stop shot for correction",_request_shot_correction)
    # Pairing and transfer are handled by the existing Connect/Disconnect
    # edge actions and authenticated bridge. Keep manual file-queue and
    # phone-playback controls out of the tablet's shot-design interface.
    _button(exchange_row,"Revise checkpoint",_exchange_revise_selected)

func _line(parent: Container,hint: String) -> LineEdit:
    var f=LineEdit.new();f.placeholder_text=hint;f.custom_minimum_size=Vector2(0,44)
    parent.add_child(f)
    return f

# Edit ordered dialogue independently of the scene pose/camera. The dropdown
# is populated from actors actually present in this shot's stored snapshots.
func _map_dialogue_speakers() -> void:
    _commit_fields()
    if shot_index<0 or shot_index>=timeline.shots.size():
        _message("Select a shot to map dialogue")
        return
    var index=shot_index
    var options=timeline.shot_speakers(index)
    var draft=timeline.shots[index].get("dialogue_lines",[]).duplicate(true)
    if options.is_empty() and draft.is_empty():
        _message("Capture this shot's actor poses before mapping speakers")
        return
    var dialog=ConfirmationDialog.new()
    dialog.title="Dialogue speakers · Shot "+str(index+1)
    dialog.ok_button_text="Save dialogue"
    dialog.dialog_hide_on_ok=false
    var layout=VBoxContainer.new()
    layout.custom_minimum_size=Vector2(360,300)
    var help=Label.new()
    help.text="Choose the actor and enter their exact words. Lines play in list order. Existing pasted dialogue text stays separate."
    help.autowrap_mode=TextServer.AUTOWRAP_WORD_SMART
    layout.add_child(help)
    var speaker_menu=OptionButton.new()
    speaker_menu.name="DialogueSpeaker"
    var labels={}
    for speaker in options:
        speaker_menu.add_item(speaker.label)
        speaker_menu.set_item_metadata(speaker_menu.item_count-1,speaker.actor_id)
        labels[speaker.actor_id]=speaker.label
    layout.add_child(speaker_menu)
    var words=TextEdit.new()
    words.name="DialogueWords"
    words.placeholder_text="What this actor says"
    words.custom_minimum_size=Vector2(0,80)
    layout.add_child(words)
    var rows=ItemList.new()
    rows.name="DialogueLines"
    rows.custom_minimum_size=Vector2(0,120)
    rows.size_flags_vertical=Control.SIZE_EXPAND_FILL
    layout.add_child(rows)
    var error=Label.new()
    error.autowrap_mode=TextServer.AUTOWRAP_WORD_SMART
    layout.add_child(error)
    var refresh=func():
        rows.clear()
        for line in draft:
            var label=str(labels.get(line.actor_id,"Missing actor: "+line.actor_id))
            rows.add_item(label+": "+line.text.replace("\n"," "))
    var load_line=func(selected: int):
        if selected<0 or selected>=draft.size():return
        var entry=draft[selected]
        words.text=entry.text
        speaker_menu.select(-1)
        for j in range(speaker_menu.item_count):
            if speaker_menu.get_item_metadata(j)==entry.actor_id:
                speaker_menu.select(j)
                break
    rows.item_selected.connect(load_line)
    var buttons=HFlowContainer.new()
    layout.add_child(buttons)
    _button(buttons,"Add line",func():
        if speaker_menu.selected<0 or words.text.strip_edges().is_empty():
            error.text="Choose a speaker and enter their words."
            return
        if draft.size()>=32 or words.text.length()>2048:
            error.text="Maximum 32 lines per shot and 2,048 characters per line."
            return
        draft.append({"actor_id":str(speaker_menu.get_item_metadata(speaker_menu.selected)),"text":words.text.strip_edges()})
        refresh.call()
        rows.select(draft.size()-1)
        error.text=""
    )
    _button(buttons,"Replace line",func():
        var selected=rows.get_selected_items()
        if selected.is_empty() or speaker_menu.selected<0 or words.text.strip_edges().is_empty() or words.text.length()>2048:
            error.text="Select a saved line, choose a speaker, and enter valid words."
            return
        draft[selected[0]]={"actor_id":str(speaker_menu.get_item_metadata(speaker_menu.selected)),"text":words.text.strip_edges()}
        refresh.call()
        rows.select(selected[0])
        error.text=""
    )
    _button(buttons,"Remove line",func():
        var selected=rows.get_selected_items()
        if selected.is_empty():return
        draft.remove_at(selected[0])
        refresh.call()
        words.text=""
        error.text=""
    )
    _button(buttons,"Move up",func():
        var selected=rows.get_selected_items()
        if selected.is_empty() or selected[0]<=0:return
        var at=selected[0]
        var item=draft[at]
        draft[at]=draft[at-1]
        draft[at-1]=item
        refresh.call()
        rows.select(at-1)
    )
    _button(buttons,"Move down",func():
        var selected=rows.get_selected_items()
        if selected.is_empty() or selected[0]>=draft.size()-1:return
        var at=selected[0]
        var item=draft[at]
        draft[at]=draft[at+1]
        draft[at+1]=item
        refresh.call()
        rows.select(at+1)
    )
    refresh.call()
    _add_scrollable_dialog_body(dialog,layout)
    add_child(dialog)
    dialog.confirmed.connect(func():
        var pending=words.text.strip_edges()
        if not pending.is_empty():
            var selected=rows.get_selected_items()
            var actor_id="" if speaker_menu.selected<0 else str(speaker_menu.get_item_metadata(speaker_menu.selected))
            if selected.is_empty() or draft[selected[0]].actor_id!=actor_id or draft[selected[0]].text!=pending:
                error.text="Add or replace the edited line before saving."
                return
        if not timeline.set_dialogue_lines(index,draft):
            error.text="A speaker is no longer present in the shot. Replace or remove that line."
            return
        _message("Saved %d mapped dialogue line(s) for shot %d; poses and camera unchanged." % [draft.size(),index+1])
        dialog.queue_free()
    )
    dialog.canceled.connect(dialog.queue_free)
    _show_scrollable_dialog(dialog)

func _commit_fields():
    if not is_instance_valid(music_field):return
    timeline.music=music_field.text
    if shot_index>=0 and shot_index<timeline.shots.size():
        var shot=timeline.shots[shot_index]
        shot.action=action_field.text
        shot.camera=camera_field.text
        shot.dialogue=dialogue_field.text
        shot.sound=sound_field.text

func _shot_menu_label(i: int) -> String:
    var sh=timeline.shots[i]
    var timed=sh.keyframes.size()+2-(1 if i>0 and sh.transition=="continuous" else 0)
    var label="Shot "+str(i+1)+(" · new scene" if sh.transition=="cut" else "")+" · "+str(sh.keyframes.size()+2)+" poses"+(" · H3 limit exceeded" if timed>4 else "")
    if exchange_manifest.get("project_id","")==project_id and exchange_manifest.get("shots",[]).size()==timeline.shots.size():
        var record=exchange_manifest.shots[i]
        label+=" · r%d %s" % [int(record.revision),str(record.status)]
    return label

# Status updates must not reload the action/dialogue fields: the user may be
# editing a future shot while the phone reports an earlier result.
func _refresh_shot_status_labels() -> void:
    if is_instance_valid(shot_menu) and shot_menu.item_count==timeline.shots.size():
        for i in range(timeline.shots.size()):
            shot_menu.set_item_text(i,_shot_menu_label(i))
    # Phone receipts change the status of a shot without changing the
    # selected shot. Keep the compact editor controls synchronized with the
    # durable checkpoint as soon as a result arrives.
    _sync_quick_shots()

func _refresh_shots():
    if not is_instance_valid(shot_menu):return
    shot_menu.clear()
    for i in range(timeline.shots.size()):
        shot_menu.add_item(_shot_menu_label(i))
    if not timeline.shots.is_empty():
        shot_index=clampi(shot_index,0,timeline.shots.size()-1)
        shot_menu.select(shot_index)
        var shot=timeline.shots[shot_index]
        action_field.text=shot.action;camera_field.text=shot.camera;dialogue_field.text=shot.dialogue;sound_field.text=shot.sound
    else:
        shot_index=-1;action_field.text="";camera_field.text="";dialogue_field.text="";sound_field.text=""
    music_field.text=timeline.music
    _refresh_keys()
    _sync_quick_shots()

func _move_selected_shot(delta: int) -> void:
    if capturing or guide_batch_active or not spin_preview_base.is_empty():
        _message("Finish guide capture or cancel the pose preview before moving shots.")
        return
    var destination=shot_index+delta
    if shot_index<0 or destination<0 or destination>=timeline.shots.size():
        _message("Select a shot with a neighbour in that direction.")
        return
    _commit_fields()
    var ordered=timeline.plan_move(shot_index,destination)
    if ordered.is_empty():
        _message("Move would break a continuous pose or guide. Set the affected transitions to cut in H3 sections first.")
        return
    var saved=ShotExchange.load_manifest(_project_manifest_path())
    if not exchange_manifest.is_empty() and not ShotExchange.same_wire_payload(saved,exchange_manifest):
        _message("Checkpoint changed. Reload the project before moving shots.")
        return
    if saved.is_empty() and (FileAccess.file_exists(_project_manifest_path()) or FileAccess.file_exists(_project_manifest_path()+".bak")):
        _message("Recover the damaged checkpoint before moving shots.")
        return
    # Queued identities are positional. Reorder only unpublished slots and
    # protect downstream continuous shots that would inherit a different clip.
    var manifest=saved if not saved.is_empty() else ShotExchange.new_manifest(project_id,{"shots":timeline.shots})
    if manifest.project_id!=project_id or not ShotExchange.dependencies_match(manifest,{"shots":timeline.shots}) or not ShotExchange.dependencies_match(manifest,{"shots":ordered}):
        _message("Move conflicts with saved shot dependencies. Preserve the existing scene cuts.")
        return
    var affected: Array[int]=[]
    var first=mini(shot_index,destination)
    var last=maxi(shot_index,destination)
    while last+1<ordered.size() and ordered[last+1].transition=="continuous":last+=1
    for i in range(first,last+1):
        var record=manifest.shots[i]
        if record.status!="pending" or record.revision!=1 or FileAccess.file_exists(_exchange_original_request_path(record)):
            _message("Only undispatched shots without saved revisions can move.")
            return
        affected.append(i)
    if not _exchange_revision_queue_clear(manifest,affected):
        _message("A transfer still references these shots. Wait for it to finish.")
        return
    if not timeline.move_shot(shot_index,destination):return
    shot_index=destination
    _refresh_shots()
    _message("Moved the selected shot to position %d. Captures preserved." % (destination+1))

func _switch_shot(index: int):
    if guide_batch_active:return
    # An unsaved preview must not silently become the next shot's scene.
    if not spin_preview_base.is_empty():
        var original=spin_preview_base.duplicate(true)
        spin_preview_base={}
        spin_preview_context=""
        if not restore_snapshot(original,false):
            _message("Could not restore spin preview before switching shots.")
            return
    _commit_fields()
    shot_index=index;_refresh_shots()
    _load_boundary("start")

func _add_scene_from_toolbar() -> void:
    # Scene creation is an immediate edge-rail action. Do not open the large
    # inspector or expand the controls over the 3D viewport: the shot calendar
    # updates itself and _new_shot persists the new scene checkpoint.
    _new_shot(true)

func _new_shot(new_scene: bool):
    if guide_batch_active:return
    if capturing:return
    _commit_fields()
    shot_index=timeline.append_shot(snapshot(),new_scene)
    if shot_index<0:return
    _refresh_shots()
    _load_boundary("start")
    # Persist the scene and shot-calendar entry before awaiting a GPU guide
    # capture. Android can suspend or kill the tablet during the await, and
    # the shot must remain editable after restart even without its PNG guide.
    if not save_scene():
        _message("New scene could not be saved; check project storage.")
        return
    if shot_index==0 or new_scene:
        await _capture_boundary("start")
    # _capture_boundary persists its guide when available. A missing guide
    # can be regenerated later by Render without losing the saved scene.
    _message("Shot "+str(shot_index+1)+" · "+("new scene start captured." if new_scene or shot_index==0 else "start inherits previous end.")+" Edit scene, then Set end.")

func _load_boundary(side: String):
    if guide_batch_active:return
    if shot_index<0:return
    if restore_snapshot(timeline.shots[shot_index][side],false):_message("Loaded shot "+str(shot_index+1)+" "+side)
    else:_message("Could not restore shot boundary.")

func _capture_boundary(side: String):
    if guide_batch_active:return
    if capturing or shot_index<0:return
    if side=="start" and shot_index>0 and timeline.shots[shot_index].transition=="continuous":_message("Start is locked to previous shot end. Change that end instead.");return
    _commit_fields()
    var state=snapshot()
    var index=shot_index
    var captured_project=project_id
    var captured_shot=timeline.shots[index].duplicate(true)
    var guide=await _capture_guide()
    # The viewport capture yields to Android. Never write a delayed PNG or
    # pose into another project, reordered shot, or revised checkpoint.
    if project_id!=captured_project or index>=timeline.shots.size() or timeline.shots[index]!=captured_shot:
        _message("Pose guide capture was superseded by a project or shot edit. Capture again.")
        return
    if not timeline.set_boundary(index,side,state,guide):
        _message("Shot boundary was not accepted.")
        return
    spin_preview_base={}
    spin_preview_context=""
    if side=="end":
        timeline.shots[index].end_authored=true
        if timeline.shots[index].has("movement_plan"):timeline.shots[index].movement_plan.erase("end_note")
    # Save the complete editable project, not only the generated guide image:
    # a restart must recover the pose, shot order and dialogue together.
    if not save_scene():
        _message("Pose captured but project recovery save failed.")
        return
    _message("Saved shot "+str(index+1)+" "+side+(" and guide image." if guide!="" else " state (no guide image)."))

# Keep the interactive preview cheap. Capture at the phone's actual pixel
# dimensions for the H3 decoder, which rejects scaled preview images.
func _guide_capture_size() -> Vector2i:
    var phone=director_bridge.phone_settings()
    if phone.is_empty():
        # Never export an editor-sized guide after receiving malformed phone
        # dimensions. The preview may fall back safely, but the capture must
        # fail closed rather than silently send incorrectly sized H3 pixels.
        var reported=director_bridge.control_state.get("H3_SETTINGS",{})
        if reported is Dictionary and not reported.is_empty() and not director_bridge.phone_settings_unavailable():
            return Vector2i.ZERO
        return _render_viewport_spec().size
    for key in ["width","height"]:
        var value=int(phone[key])
        if value<256 or value>4096 or value%32!=0:return Vector2i.ZERO
    return Vector2i(int(phone.width),int(phone.height))

func _capture_guide() -> String:
    # The exact same isolated shot viewport produces both the selected-camera
    # preview and a guide PNG. No main viewport/camera switch or overlay pixels.
    if capturing:return ""
    var guide=""
    capturing=true
    if DisplayServer.get_name()!="headless":
        _update_tracking()
        var target=_guide_capture_size()
        if target==Vector2i.ZERO:
            capturing=false
            _message("Unsupported H3 guide dimensions reported by phone.")
            return ""
        for item in items:
            if item.kind=="actor":CharacterFit.clear_display(item.node)
        render_viewport.size=target
        _layout_backgrounds()
        render_viewport.render_target_update_mode=SubViewport.UPDATE_ONCE
        await RenderingServer.frame_post_draw
        var img=render_viewport.get_texture().get_image()
        if img!=null and not img.is_empty() and img.get_size()==target and _guide_capture_size()==target:
            guide=_store_asset(img.save_png_to_buffer(),"png")
        for item in items:
            if item.kind=="actor":CharacterFit.display(item.node,item.get("appearance_mode","photo"))
        _refresh_render_viewport_size()
        render_viewport.render_target_update_mode=SubViewport.UPDATE_ALWAYS if render_preview else SubViewport.UPDATE_DISABLED
    capturing=false
    return guide

func _open_prompt_workspace() -> void:
    # All three approved editing workflows are reachable without expanding
    # the large inspector over the 3D stage. Keep one compact edge action.
    var menu=PopupMenu.new()
    menu.name="H3PromptWorkspace"
    add_child(menu)
    menu.add_item("Paste complete six-section H3 prompt",0)
    menu.add_item("Edit individual H3 sections",1)
    menu.add_item("Append numbered shot instructions",2)
    menu.id_pressed.connect(func(choice: int):
        menu.queue_free()
        match choice:
            0: _master_h3_prompt()
            1: _h3_sections()
            2: _paste_shot_text()
    )
    menu.popup_centered(Vector2i(390,150))

func _master_h3_prompt():
    _commit_fields()
    var dialog=ConfirmationDialog.new()
    dialog.title="Paste complete MiniMax H3 prompt"
    dialog.ok_button_text="Populate sections"
    var editor=TextEdit.new()
    editor.custom_minimum_size=Vector2(440,380)
    editor.placeholder_text="subject_definitions:\n...\nsummary:\n...\ndetailed_description:\n[Shot 1]\n..."
    editor.text=timeline.original_pasted_text
    dialog.add_child(editor);add_child(dialog)
    dialog.confirmed.connect(func():
        _apply_master_prompt(editor.text)
        dialog.queue_free()
    )
    dialog.canceled.connect(dialog.queue_free)
    dialog.popup_centered_ratio(.9)

# A complete prompt on a new, empty stage constructs editable actors and
# furnishings before the first shot is captured. Existing projects, guides
# and manual poses always use the non-destructive text update path.
func _apply_master_prompt(source: String) -> bool:
    _commit_fields()
    var before=snapshot()
    var draft=before
    var sections=H3PromptImport.split_sections(source)
    var construct_cut=false
    if timeline.shots.is_empty() and before.items.is_empty() and sections.has("detailed_description"):
        draft=PhoneWorkflow.draft_prompt(source,before)
        # An empty opening may deliberately precede an independently cut
        # location, so still build its calendar without inventing actors.
        if before.get("background","")=="" and before.get("studio",{})==Studio.defaults(false):
            for entry in H3PromptImport.numbered_shots(sections.detailed_description):
                if entry.get("transition","")=="cut" and Studio.infer_setting(entry.get("action",""))!="":
                    construct_cut=true
                    break
    if draft==before and not construct_cut:
        var result=H3PromptImport.apply(timeline,source,before)
        if not result.ok:
            _message(result.error)
            return false
        _refresh_shots()
        if not save_scene():
            _message("H3 sections imported, but automatic project recovery save failed.")
        else:
            _message("Updated "+str(result.sections.size())+" H3 sections and "+str(result.shots)+" numbered shots. Existing pose guides retained.")
        return true
    if exchange_manifest.get("schedule","")=="running" or capturing or guide_batch_active or not photo_analysis_job.is_empty():
        _message("Finish existing work before drafting a scene.")
        return false
    # Parse into an independent timeline before touching the stage. Rejected
    # shot numbering or an unavailable mesh must not replace editable state.
    var candidate=Timeline.new()
    if not candidate.from_dict(timeline.to_dict()):return false
    var result=H3PromptImport.apply(candidate,source,draft)
    if not result.ok:
        _message(result.error)
        return false
    if result.shots==0:
        _message("Add numbered shots to construct a draft scene.")
        return false
    if not restore_snapshot(draft):
        restore_snapshot(before)
        _message("Could not construct the draft scene; previous project retained.")
        return false
    _apply_draft_pose_states(candidate.summary)
    _apply_draft_pose_states(candidate.shots[0].action)
    frame_all()
    _fit_draft_shot_camera(_draft_aspect())
    var built=snapshot()
    _seed_draft_boundaries(candidate,built,before.get("background","")=="" and before.get("studio",{})==Studio.defaults(false))
    timeline=candidate
    _refresh_shots()
    if not save_scene():
        _message("Draft scene created, but automatic project recovery save failed.")
    else:
        _message("Created "+str(draft.items.size())+" editable scene items and "+str(result.shots)+" shots. Review draft positions and assign character photos before rendering.")
    return true

func _h3_sections():
    _commit_fields()
    var dialog=AcceptDialog.new()
    dialog.title="Edit H3 prompt sections"
    var layout=VBoxContainer.new()
    var tabs=TabContainer.new()
    tabs.custom_minimum_size=Vector2(460,350)
    var editors={}
    var baseline=H3PromptImport.editable_sections(timeline)
    for key in H3PromptImport.HEADERS:
        var editor=TextEdit.new()
        editor.name=key
        editor.text=baseline[key]
        editor.size_flags_horizontal=Control.SIZE_EXPAND_FILL
        tabs.add_child(editor)
        editors[key]=editor
    layout.add_child(tabs)
    var save_button=Button.new()
    save_button.text="Save section changes"
    layout.add_child(save_button)
    save_button.pressed.connect(func():
        var changed={}
        for key in H3PromptImport.HEADERS:
            var value=editors[key].text
            if value!=baseline[key]:
                changed[key]=value
        if changed.is_empty():
            _message("No section changes.")
            return
        var result=H3PromptImport.apply_sections(timeline,changed,snapshot())
        if result.ok:
            _refresh_shots()
            baseline.merge(H3PromptImport.editable_sections(timeline),true)
            for key in editors:editors[key].text=baseline[key]
            if not save_scene():
                _message("H3 section edits applied, but automatic project recovery save failed.")
            else:
                _message("Saved "+str(changed.size())+" H3 sections.")
        else:_message(result.error)
    )
    dialog.add_child(layout);add_child(dialog)
    dialog.confirmed.connect(dialog.queue_free)
    dialog.canceled.connect(dialog.queue_free)
    dialog.popup_centered_ratio(.9)

func _paste_shot_text():
    _commit_fields()
    var dialog=ConfirmationDialog.new()
    dialog.title="Append numbered shots"
    dialog.ok_button_text="Append shots"
    var editor=TextEdit.new()
    editor.placeholder_text="[Shot 1]\\nAction...\\nCamera: ...\\n\\n[Shot 2]\\nAction..."
    editor.custom_minimum_size=Vector2(440,360)
    dialog.add_child(editor)
    add_child(dialog)
    dialog.confirmed.connect(func():
        var source=editor.text
        var parsed=ShotTextParser.parse(source)
        var entries: Array=parsed.shots
        if entries.is_empty():
            _message(parsed.get("error","No shot text to import."))
            dialog.queue_free()
            return
        if timeline.shots.size()+entries.size()>1000:
            _message("Too many shots; import cancelled.")
            dialog.queue_free()
            return
        # Keep existing edited poses and shots. Append imported instructions.
        # Capture the current scene as a starting point; fine-tune each pose afterward.
        var state=snapshot()
        if not timeline.valid_capture(state):
            _message("Cannot append shots with an invalid scene.")
            dialog.queue_free()
            return
        for entry in entries:
            var new_scene=entry.transition=="cut"
            var index=timeline.append_shot(state,new_scene)
            if index<0:break
            timeline.shots[index].action=entry.action
            timeline.shots[index].camera=entry.camera
            timeline.shots[index].dialogue=entry.dialogue
            timeline.shots[index].sound=entry.sound
            state=timeline.shots[index].end.duplicate(true)
        timeline.original_pasted_text=source
        shot_index=timeline.shots.size()-entries.size()
        _refresh_shots()
        # Imported shot instructions are editable project state. Persist the
        # full numbered calendar and original text immediately, not only when
        # the user later captures a pose or explicitly saves.
        if not save_scene():
            _message("Shot text imported, but automatic project recovery save failed.")
            dialog.queue_free()
            return
        _message("Imported "+str(entries.size())+" shots. Select a shot to edit text, camera and poses. Save start/end and intermediate guides before export.")
        dialog.queue_free()
    )
    dialog.canceled.connect(dialog.queue_free)
    dialog.popup_centered_ratio(.9)

func _preview_prompt():
    _commit_fields()
    var d=AcceptDialog.new()
    d.title="H3 numbered prompt"
    var t=TextEdit.new()
    t.editable=false;t.text=timeline.compile_prompt();t.custom_minimum_size=Vector2(400,450)
    d.add_child(t);add_child(d)
    d.confirmed.connect(d.queue_free)
    d.canceled.connect(d.queue_free)
    d.popup_centered_ratio(.9)

func _export_project():
    if _native_picker_busy():
        _message("Finish or cancel the active file selection first.")
        return
    _commit_fields()
    if timeline.shots.is_empty():_message("Create at least one shot first.");return
    for i in range(timeline.shots.size()):
        if timeline.shots[i].action.strip_edges().is_empty():_message("Add an action for shot "+str(i+1)+".");return
    if OS.get_name()=="Android":
        var path="user://NightmareDirector-Shots.zip"
        var result=preload("res://project_bundle.gd").write(path,timeline,snapshot(),soundtrack_path)
        if not result.begins_with("Director project exported"):
            _message(result)
            return
        if _native_save_file(path,"NightmareDirector-Shots.zip"):
            _message("Choose where to save the project ZIP in Android Files.")
        return
    var dialog=FileDialog.new()
    dialog.title="Save Director project (requires new H3 importer for per-shot guides)"
    dialog.access=FileDialog.ACCESS_FILESYSTEM
    dialog.file_mode=FileDialog.FILE_MODE_SAVE_FILE
    dialog.filters=PackedStringArray(["*.zip ; Director project"])
    dialog.current_file="NightmareDirector-Shots.zip"
    add_child(dialog)
    dialog.canceled.connect(dialog.queue_free)
    dialog.file_selected.connect(func(path):
        var result=preload("res://project_bundle.gd").write(path,timeline,snapshot(),soundtrack_path)
        _message(result)
        dialog.queue_free()
    )
    dialog.popup_centered_ratio(.9)

## Discard an unsaved spin preview and restore its original editable scene.
func _cancel_spin_preview() -> void:
    if spin_preview_base.is_empty():
        _message("No active spin preview to cancel.")
        return
    var original=spin_preview_base.duplicate(true)
    spin_preview_base={}
    spin_preview_context=""
    if restore_snapshot(original):
        _message("Pose preview cancelled. Original scene restored.")
    else:
        _message("Could not restore the original spin preview scene.")

## Preview the closest planned phase at the currently selected frame.
## This is deliberately opt-in: never overwrite existing timeline keyframes.
## Lead = selected actor; follower = the other actor in the current scene.
func _preview_spin_phase() -> void:
    if spin_preview_context.begins_with("movement|"):
        _message("Cancel the between-poses preview first.");return
    if shot_index<0 or shot_index>=timeline.shots.size():
        _message("Select a shot before previewing choreography.")
        return
    var lead=_find(selected_id)
    if lead.is_empty() or lead.kind!="actor":
        _message("Select the leading actor first.")
        return
    var followers=[]
    for candidate in items:
        if candidate.kind=="actor" and str(candidate.id)!=selected_id:
            followers.append(str(candidate.id))
    if followers.size()!=1:
        _message("Spin preview requires exactly two actors. Select the leader.")
        return
    var plan=ChoreographyPlan.plan_spin_pair(selected_id,followers[0],int(spin_out_count.value),int(spin_return_count.value))
    if plan.has("error"):
        _message(str(plan.error))
        return
    var assigned=ChoreographyPlan.expand_rotation_samples(plan,1,54)
    if assigned.has("error"):
        _message(str(assigned.error))
        return
    # Use a stable baseline for all phases. Otherwise repeated previews rotate
    # an already-rotated follower and accumulate position/rotation drift.
    var context=str(shot_index)+"|"+selected_id+"|"+followers[0]+"|"+str(int(spin_out_count.value))+"|"+str(int(spin_return_count.value))
    if spin_preview_context!=context or spin_preview_base.is_empty():
        spin_preview_base=snapshot()
        spin_preview_context=context
    var preview=ChoreographyPlan.preview_root_keyframes(spin_preview_base,assigned)
    if preview.has("error"):
        _message(str(preview.error))
        return
    var target=int(pose_frame.value)
    var chosen={}
    var nearest=1000
    for phase in preview.keyframes:
        var difference=abs(int(phase.frame)-target)
        if difference<nearest:
            nearest=difference
            chosen=phase
    if chosen.is_empty():
        _message("No spin phase could be previewed.")
        return
    if not restore_snapshot(chosen.scene):
        _message("Could not restore choreography preview.")
        return
    pose_frame.value=int(chosen.frame)
    pose_note.text=str(chosen.note)
    _message("Spin phase preview only. Check hand contact and footwork, then Save pose to keep it.")

## Generate a continuous shot sequence from the currently selected lead/follower.
## Does not send any work to H3 or replace existing shots.
func _plan_spin_shots() -> void:
    if spin_preview_context.begins_with("movement|"):
        _message("Cancel the between-poses preview first.");return
    if guide_batch_active:return
    if capturing:
        _message("Finish the current capture before planning shots.")
        return
    var leader=_find(selected_id)
    if leader.is_empty() or leader.get("kind","")!="actor":
        _message("Select the leading actor first.")
        return
    var follower_ids=[]
    for candidate in items:
        if candidate.get("kind","")=="actor" and str(candidate.get("id",""))!=selected_id:
            follower_ids.append(str(candidate.id))
    if follower_ids.size()!=1:
        _message("Spin planning requires exactly two actors.")
        return
    var plan=ChoreographyPlan.plan_spin_pair(selected_id,follower_ids[0],int(spin_out_count.value),int(spin_return_count.value))
    var sampled=ChoreographyPlan.expand_rotation_samples(plan,1,54)
    if sampled.has("error"):
        _message(str(sampled.error))
        return
    var base=spin_preview_base.duplicate(true) if not spin_preview_base.is_empty() else snapshot()
    var preview=ChoreographyPlan.preview_root_keyframes(base,sampled)
    if preview.has("error"):
        _message(str(preview.error))
        return
    var partition=ChoreographyPlan.partition_for_guide_budget(sampled,4,false)
    if partition.has("error"):
        _message(str(partition.error))
        return
    _commit_fields()
    var result=timeline.append_choreography(preview,partition,"Coordinated spin",base)
    if result.has("error"):
        _message(str(result.error))
        return
    spin_preview_base={}
    spin_preview_context=""
    shot_index=timeline.shots.size()-int(result.added_shots)
    _refresh_shots()
    _load_boundary("start")
    _message("Planned "+str(result.added_shots)+" continuous spin shots. Review poses, render guides and verify contacts before H3 export.")

## A project's original requests are immutable. Only unpublished pending
## shots may have guide pixels regenerated for new phone dimensions.
func _editable_guide_shots() -> Array[int]:
    var indices: Array[int]=[]
    var manifest=exchange_manifest
    if manifest.is_empty():manifest=ShotExchange.load_manifest(_project_manifest_path())
    if manifest.is_empty():
        for i in range(timeline.shots.size()):indices.append(i)
    elif manifest.get("project_id")==project_id and manifest.shots.size()==timeline.shots.size():
        for i in range(manifest.shots.size()):
            var record=manifest.shots[i]
            if record.status=="pending" and not FileAccess.file_exists(_exchange_original_request_path(record)):indices.append(i)
    return indices

func _phone_guide_size() -> Vector2i:
    var settings=director_bridge.phone_settings()
    return Vector2i.ZERO if settings.is_empty() else Vector2i(int(settings.width),int(settings.height))

func _phone_duration_issue(indices: Variant=null) -> String:
    var phone=director_bridge.phone_settings()
    if phone.is_empty():return ""
    var issues=timeline.duration_issues(int(phone.frames),indices)
    if issues.is_empty():return ""
    var issue=issues[0]
    return "Shot %d pose %d collides with another pose or boundary at the phone's %d frames. Move that pose or select a longer H3 shot on the phone." % [issue.shot,issue.frame,int(phone.frames)]


## Give the user a precise list of guides still requiring rendering.
func _check_pose_guides() -> void:
    if timeline.shots.is_empty():
        _message("No shots to inspect.")
        return
    var pending=_editable_guide_shots()
    var issue=_phone_duration_issue(pending)
    if not issue.is_empty():
        _message(issue)
        return
    var report=timeline.guide_readiness_report(false,_phone_guide_size(),pending)
    if report.ready:
        _message("All pending shot guides are ready within the four-guide budget.")
        return
    var details=[]
    for entry in report.missing_guides:
        details.append("Shot "+str(entry.shot)+": "+", ".join(entry.missing))
    if not report.overflow_shots.is_empty():
        details.append("Guide overflow in shots "+str(report.overflow_shots))
    var dialog=AcceptDialog.new()
    dialog.title="Missing or incorrectly sized pose guides"
    dialog.dialog_text="\n".join(details)
    add_child(dialog)
    dialog.confirmed.connect(dialog.queue_free)
    dialog.canceled.connect(dialog.queue_free)
    dialog.popup_centered_ratio(0.7)

## Render missing or wrong-size guide PNGs from saved poses at the phone's
## resolution. Never resize old pixels or rewrite an immutable request.
var guide_batch_active=false

func _render_missing_pose_guides(indices: Variant=null) -> bool:
    if capturing or guide_batch_active:
        _message("A guide capture is already running.")
        return false
    if timeline.shots.is_empty():
        _message("Create shots before rendering guides.")
        return false
    var allowed=_editable_guide_shots()
    if indices==null:indices=allowed
    for index in indices:
        if index not in allowed:return false
    var target=_phone_guide_size()
    var report=timeline.guide_readiness_report(false,target,indices)
    if not report.overflow_shots.is_empty():
        _message("Reduce intermediate poses in shots "+str(report.overflow_shots)+" before rendering.")
        return false
    if report.tasks.is_empty():
        return true
    _commit_fields()
    var original=snapshot()
    var original_timeline=timeline.to_dict()
    var original_project=project_id
    var original_selection=shot_index
    var tasks=report.tasks.duplicate(true)
    guide_batch_active=true
    var staged=[]
    var failure=""
    for task in tasks:
        if project_id!=original_project or timeline.to_dict()!=original_timeline or _phone_guide_size()!=target:
            failure="Project or phone settings changed during guide preparation."
            break
        if not restore_snapshot(task.scene):
            failure="Cannot restore the saved pose for shot "+str(task.shot+1)+"."
            break
        var guide=await _capture_guide()
        if not Timeline.guide_matches_size(guide,target):
            failure="Could not capture the correctly sized pose image for shot "+str(task.shot+1)+"."
            break
        staged.append({"task":task,"guide":guide})
    var unchanged=project_id==original_project and timeline.to_dict()==original_timeline and _phone_guide_size()==target and shot_index==original_selection
    var restored=project_id==original_project and restore_snapshot(original)
    guide_batch_active=false
    if not restored or not unchanged or not failure.is_empty():
        _message(failure if not failure.is_empty() else "Guide preparation interrupted. Existing assignments preserved.")
        return false
    for result in staged:
        var task=result.task
        if task.shot not in _editable_guide_shots():
            _message("Shot became immutable during guide preparation.")
            return false
    for result in staged:
        var task=result.task
        var shot=timeline.shots[task.shot]
        if task.side=="start":
            shot.start_guide=result.guide
        elif task.side=="end":
            shot.end_guide=result.guide
            if task.shot+1<timeline.shots.size() and timeline.shots[task.shot+1].transition=="continuous":
                timeline.shots[task.shot+1].start_guide=result.guide
        else:
            shot.keyframes[task.key_index].guide=result.guide
    _message("Prepared "+str(staged.size())+" pose guides at the current capture resolution.")
    return true

func _capture_keyframe():
    if guide_batch_active:return
    if capturing or shot_index<0:return
    spin_preview_base={}
    spin_preview_context=""
    _commit_fields()
    var index=shot_index
    var frame=int(pose_frame.value)
    var note=pose_note.text
    var state=snapshot()
    var guide=await _capture_guide()
    if timeline.set_keyframe(index,frame,state,guide,note):
        _refresh_shots()
        if not save_scene():
            _message("Intermediate pose captured, but project recovery save failed.")
            return
        _message("Saved shot "+str(index+1)+", pose frame "+str(frame)+". "+str(timeline.shots[index].keyframes.size())+" intermediate poses.")
func _load_keyframe():
    if guide_batch_active:return
    var key=timeline.get_keyframe(shot_index,int(pose_frame.value))
    if key.is_empty():_message("No pose at that frame.");return
    if restore_snapshot(key.scene,false):
        pose_note.text=key.note
        _message("Loaded intermediate pose.")
func _remove_keyframe():
    if guide_batch_active:return
    if shot_index<0:return
    _commit_fields()
    var keys=timeline.shots[shot_index].keyframes
    for i in range(keys.size()):
        if int(keys[i].frame)==int(pose_frame.value):
            keys.remove_at(i)
            _refresh_shots()
            if not save_scene():
                _message("Intermediate pose removed, but project recovery save failed.")
            else:
                _message("Removed intermediate pose.")
            return
    _message("No pose at that frame.")

func _refresh_keys():
    if not is_instance_valid(key_menu):return
    key_menu.clear()
    key_menu.add_item("Saved poses")
    if shot_index<0:return
    for k in timeline.shots[shot_index].keyframes:
        key_menu.add_item("Frame "+str(k.frame))
        key_menu.set_item_metadata(key_menu.item_count-1,k.frame)


## Durable file queue: compatible with an external transfer service that places
## completed JSON and image files in user://shot_exchange_queue/incoming.
## This is NOT a network connection to Nightmare Mobile.
func _exchange_start_polling():
    for folder in [EXCHANGE_INCOMING,EXCHANGE_OUTGOING,EXCHANGE_PROCESSED,EXCHANGE_ASSETS]:
        DirAccess.make_dir_recursive_absolute(ProjectSettings.globalize_path(folder))
    exchange_poll=Timer.new()
    exchange_poll.wait_time=2.0
    exchange_poll.one_shot=false
    add_child(exchange_poll)
    exchange_poll.timeout.connect(_exchange_poll_incoming)
    exchange_poll.timeout.connect(_advance_schedule)
    exchange_poll.start()

func _exchange_queue_outgoing(payload: Dictionary) -> bool:
    var shot_id=str(payload.get("shot_id","project"))
    var revision=int(payload.get("revision",0))
    # Include the project identity so separate projects cannot overwrite or
    # block one another when shot IDs and revision numbers happen to match.
    var project_id=str(payload.get("project_id",""))
    if project_id.is_empty() or not project_id.is_valid_filename() or project_id.contains("/") or project_id.contains("\\"):
        return false
    var filename="%s_%s_%s_r%d.json" % [str(payload.get("type","message")),project_id,shot_id,revision]
    if payload.get("type")=="PROJECT_ASSEMBLE":
        # Assembly has no shot revision. Key its immutable queue entry by the
        # approved clip list, so a later corrected assembly cannot collide.
        filename="PROJECT_ASSEMBLE_%s.json" % ShotExchange.assembly_key(payload)
    var destination=EXCHANGE_OUTGOING.path_join(filename)
    if FileAccess.file_exists(destination):
        var previous=JSON.parse_string(FileAccess.get_file_as_string(destination))
        return ShotExchange.same_wire_payload(previous,payload)
    var tmp=destination+".tmp"
    # A previous interrupted write must not leave a partial request behind.
    # Replacing the temporary file is safe; the final queued file is immutable.
    if not _exchange_write_json(tmp,payload):return false
    var dir=DirAccess.open(EXCHANGE_OUTGOING)
    if dir==null:return false
    if dir.rename(tmp.get_file(),destination.get_file())!=OK:
        dir.remove(tmp.get_file())
        return false
    return true

## Ingest the returned frame bytes into Director-owned storage before committing
## the result. Never accept remote URLs or paths outside the exchange inbox.
## The external transport must deposit image files in incoming/assets first.
func _exchange_ingest_frames(response: Dictionary) -> Dictionary:
    var prepared=response.duplicate(true)
    var frames=prepared.get("ending_frames",[])
    if not frames is Array or frames.is_empty() or frames.size()>8:return {}
    var project_id=str(prepared.get("project_id",""))
    var shot_id=str(prepared.get("shot_id",""))
    var revision_value=prepared.get("revision",0)
    if not ShotExchange.valid_revision(revision_value):return {}
    var revision=int(revision_value)
    prepared["revision"]=revision
    for token in [project_id,shot_id]:
        if token.is_empty() or not token.is_valid_filename() or token.contains(".."):return {}
    var target=EXCHANGE_ASSETS.path_join(project_id).path_join(shot_id).path_join("r%d" % revision)
    if DirAccess.make_dir_recursive_absolute(ProjectSettings.globalize_path(target))!=OK:return {}
    var copied=[]
    for i in range(frames.size()):
        if not frames[i] is String:return {}
        var basename=frames[i]
        if basename!=basename.get_file() or not basename.is_valid_filename() or basename.contains(".."):return {}
        var extension=basename.get_extension().to_lower()
        if extension not in ["png","jpg","jpeg","webp"]:return {}
        var source=EXCHANGE_INCOMING.path_join("assets").path_join(basename)
        var dest=target.path_join("frame_%03d.%s" % [i,extension])
        if not FileAccess.file_exists(source):
            # Duplicate result already ingested; verify the stored frame exists.
            if not FileAccess.file_exists(dest):return {}
        else:
            var img=Image.new()
            if img.load(source)!=OK:return {}
            if FileAccess.file_exists(dest):
                if FileAccess.get_file_as_bytes(source)!=FileAccess.get_file_as_bytes(dest):return {}
            else:
                var temp_dest=dest+".part"
                if DirAccess.copy_absolute(ProjectSettings.globalize_path(source),ProjectSettings.globalize_path(temp_dest))!=OK:return {}
                var dest_dir=DirAccess.open(target)
                if dest_dir==null or dest_dir.rename(temp_dest.get_file(),dest.get_file())!=OK:return {}
        copied.append(dest)
    prepared["ending_frames"]=copied
    return prepared

# Manual Receive opens a staged workflow; the automatic shot receipt poll
# deliberately never switches projects. Save the existing project first.
func _receive_from_phone() -> void:
    var dir=DirAccess.open(EXCHANGE_INCOMING)
    if dir==null:return
    var pending=[]
    for name in dir.get_files():
        if name.begins_with("PHONE_WORKFLOW_") and name.ends_with(".json"):pending.append(name)
    if pending.is_empty():
        var previous_status=status.text if is_instance_valid(status) else ""
        _exchange_poll_incoming()
        if is_instance_valid(status) and status.text==previous_status:
            _message("No new phone workflow. Open a saved H3 flow on the phone, then tap Transmit.")
        return
    if exchange_manifest.get("schedule","")=="running" or capturing or guide_batch_active:
        _message("Pause the active render and finish guide capture before opening a workflow.")
        return
    pending.sort_custom(func(a,b):return FileAccess.get_modified_time(EXCHANGE_INCOMING.path_join(a))>FileAccess.get_modified_time(EXCHANGE_INCOMING.path_join(b)))
    var path=EXCHANGE_INCOMING.path_join(pending[0])
    var file=FileAccess.open(path,FileAccess.READ)
    if file==null or file.get_length()>PhoneWorkflow.MAX_TRANSFER_BYTES:return
    var payload=JSON.parse_string(file.get_as_text())
    file.close()
    if not PhoneWorkflow.validate_envelope(payload):
        _message("Received workflow is damaged; current project unchanged.")
        return
    _open_phone_workflow(payload,path)

func _open_phone_workflow(payload: Dictionary,inbox: String="") -> void:
    # Keep imported scenes independent. A phone graph contains no 3D
    # transforms, so begin with an empty stage rather than fictional poses.
    if exchange_manifest.get("schedule","")=="running" or capturing or guide_batch_active or not photo_analysis_job.is_empty():
        _message("Finish existing work before opening a phone workflow.")
        return
    var graph=payload.graph
    var spec=PhoneWorkflow.describe(graph)
    if spec.is_empty():_message("Unsupported H3 workflow.");return
    var scene=snapshot()
    scene.items=[]
    scene.selected=""
    scene.background=""
    scene.studio=Studio.defaults(false)
    scene.next_id=1
    scene.shot_camera={"position":[0,2,5],"rotation":[-rad_to_deg(atan(0.2)),0,0],"fov":39}
    var photos=[]
    for image in payload.get("images",[]):
        var asset=_store_asset(Marshalls.base64_to_raw(image.base64),"png")
        if asset.is_empty():_message("Unable to save workflow photos.");return
        photos.append({"node":image.node,"asset":asset})
        if "reference_environment" in spec.roles.get(image.node,[]):
            scene.background=asset
            scene.studio=Studio.defaults(true)
    scene=PhoneWorkflow.draft_scene(graph,scene,photos)
    var candidate=Timeline.new()
    if not PhoneWorkflow.populate(candidate,graph,scene):
        _message("Workflow prompt could not be converted; current project unchanged.")
        return
    candidate.source_workflow={"name":str(payload.get("name","Phone workflow")).left(256),"graph":graph.duplicate(true),"photos":photos}
    if not save_scene():
        _message("Could not preserve existing project; workflow not opened.")
        return
    var project={"schema":3,"project_id":_new_project_id(),"scene":scene,"timeline":candidate.to_dict(),"soundtrack":""}
    if not _apply_loaded_project(project,false):return
    _apply_draft_pose_states(candidate.summary)
    _apply_draft_pose_states(candidate.shots[0].action)
    frame_all()
    var width=float(str(spec.sampler.params.get("width","0")))
    var height=float(str(spec.sampler.params.get("height","0")))
    var aspect=width/height if width>=256 and width<=4096 and height>=256 and height<=4096 else _draft_aspect()
    _fit_draft_shot_camera(aspect)
    var built=snapshot()
    _seed_draft_boundaries(timeline,built,built.background=="")
    if not save_scene():
        _message("Workflow opened but recovery save failed; received file retained.")
        return
    if not inbox.is_empty():
        var archived=EXCHANGE_PROCESSED.path_join(inbox.get_file())
        if DirAccess.rename_absolute(inbox,archived)!=OK:
            _message("Workflow opened; receipt retained for recovery.")
            return
    # Phone workflow images are source-only pose guidance. Never automatically
    # paint them over the 3D stage; the artist may preview one explicitly via
    # Workflow photos without assigning identity, background or geometry.
    _hide_imported_pose_guide()
    _message("Opened "+candidate.source_workflow.name+": "+str(candidate.shots.size())+" editable shots. Workflow photos are optional; assign character identities independently."+( " Some source photos were unavailable." if photos.size()<spec.photos.size() else ""))
    _analyse_imported_pose_reference(photos,spec.roles)

# Opening composition and reusable pose inputs are independent.
# Never analyse identity-only ports.
func _workflow_reference_inputs(photos: Array,roles: Dictionary) -> Array:
    var queue=[]
    for role in ["image","reference_pose"]:
        for photo in photos:
            if role=="reference_pose" and "image" in roles.get(photo.node,[]):continue
            if role in roles.get(photo.node,[]):
                queue.append({"role":"opening_scene" if role=="image" else "pose_reference","path":photo.asset,"node":photo.node})
    return queue

func _analyse_imported_pose_reference(photos: Array,roles: Dictionary) -> void:
    if not is_instance_valid(wifi_direct) or not wifi_direct.has_signal("photo_analysis_complete"):return
    var queue=_workflow_reference_inputs(photos,roles)
    if queue.is_empty():return
    _start_workflow_reference_job(queue)

func _start_workflow_reference_job(queue: Array,library: Array=[],pristine: bool=true,pending: Dictionary={}) -> void:
    if queue.is_empty():return
    var entry=queue.pop_front()
    _start_photo_analysis("pose_reference",entry.path,"",0)
    if not photo_analysis_job.is_empty():
        photo_analysis_job.reference_kind=entry.role
        photo_analysis_job.reference_node=entry.node
        photo_analysis_job.reference_library=library
        photo_analysis_job.opening_pending=pending
        photo_analysis_job.reference_pristine=pristine
        photo_analysis_job.reference_queue=queue
        photo_analysis_job.reference_baseline=snapshot()
        photo_analysis_job.reference_shots=timeline.shots.duplicate(true)

func _queue_imported_actor_photos() -> void:
    imported_actor_photo_queue.clear()
    if not is_instance_valid(wifi_direct) or not wifi_direct.has_signal("photo_analysis_complete"):return
    for item in items:
        if item.kind=="actor" and item.get("reference","")!="" and item.get("asset","")=="":
            imported_actor_photo_queue.append({"project":project_id,"actor":item.id,"instance":item.node.get_instance_id(),"reference":item.reference})

func _advance_imported_actor_photos() -> void:
    if imported_actor_photo_queue.is_empty() or not photo_analysis_job.is_empty() or capturing or guide_batch_active:return
    if not is_instance_valid(wifi_direct) or not wifi_direct.has_signal("photo_analysis_complete"):
        imported_actor_photo_queue.clear()
        return
    while not imported_actor_photo_queue.is_empty():
        var pending=imported_actor_photo_queue.pop_front()
        var item=_find(pending.actor)
        if pending.project!=project_id or item.get("kind")!="actor" or item.node.get_instance_id()!=pending.instance or item.get("reference","")!=pending.reference or item.get("asset","")!="" or not _identity_edit_allowed(item.id):continue
        var views: Dictionary=item.get("photo_views",{"front":item.reference})
        if _apply_character_views(item.id,views,project_id,pending.instance):return

func _exchange_poll_incoming():
    var dir=DirAccess.open(EXCHANGE_INCOMING)
    if dir==null:return
    var files=dir.get_files()
    files.sort()
    for filename in files:
        if not filename.ends_with(".json") or filename.begins_with("PHONE_WORKFLOW_"):continue
        var path=EXCHANGE_INCOMING.path_join(filename)
        var response=JSON.parse_string(FileAccess.get_file_as_string(path))
        if not response is Dictionary:continue
        if response.get("type")=="SHOT_CANCELLED":
            if response.get("project_id")!=project_id or not ShotExchange.valid_revision(response.get("revision")):continue
            if exchange_manifest.is_empty():exchange_manifest=ShotExchange.load_manifest(_project_manifest_path())
            var candidate=exchange_manifest.duplicate(true)
            if not ShotExchange.accept_cancelled(candidate,response):continue
            if not _save_schedule(candidate):return
            # Archive the durable terminal receipt before accepting a new
            # revision. The bridge uses it to answer a lost phone ACK.
            var archived=EXCHANGE_PROCESSED.path_join(filename)
            if FileAccess.file_exists(archived):
                if FileAccess.get_file_as_bytes(archived)==FileAccess.get_file_as_bytes(path):dir.remove(filename)
            elif DirAccess.rename_absolute(ProjectSettings.globalize_path(path),ProjectSettings.globalize_path(archived))!=OK:
                _message("Cancellation saved; receipt retained for retry.")
                continue
            _message("Phone stopped this revision. Edit the shot, choose Revise checkpoint, then Render.")
            continue
        if response.get("type")=="PROJECT_COMPLETE":
            if response.get("project_id")!=project_id:continue
            if exchange_manifest.is_empty():exchange_manifest=ShotExchange.load_manifest(_project_manifest_path())
            if exchange_manifest.get("assembly_status")!="queued" or exchange_manifest.get("project_id")!=project_id:continue
            var key=exchange_manifest.get("assembly_id","")
            if key=="" or response.get("assembly_id")!=key or filename!="PROJECT_COMPLETE_%s.json" % key:continue
            if not preload("res://director_media_transfer.gd").sha_valid(response.get("sha256")):continue
            var finished=exchange_manifest.duplicate(true)
            finished.assembly_status="completed"
            finished.film_sha256=response.sha256
            if _save_schedule(finished):
                # Persist the completion before removing the inbox receipt.
                # A crash after checkpointing may replay the receipt safely,
                # while a successful archive prevents perpetual reprocessing.
                var archived=EXCHANGE_PROCESSED.path_join(filename)
                if FileAccess.file_exists(archived):
                    if FileAccess.get_file_as_bytes(archived)==FileAccess.get_file_as_bytes(path):
                        dir.remove(filename)
                elif DirAccess.rename_absolute(ProjectSettings.globalize_path(path),ProjectSettings.globalize_path(archived))!=OK:
                    _message("Film saved; final receipt retained for retry.")
                    continue
                _message("Final video assembled on the phone.")
            continue
        if response.get("type")!="SHOT_COMPLETE" or response.get("version")!=ShotExchange.VERSION or not ShotExchange.valid_revision(response.get("revision")):continue
        # The incoming folder is shared by all projects. Never stage images
        # from another project or associate them with the active manifest.
        if str(response.get("project_id",""))!=project_id:continue
        if exchange_manifest.is_empty():
            exchange_manifest=ShotExchange.load_manifest(_project_manifest_path())
        if exchange_manifest.is_empty():return
        if exchange_manifest.get("project_id","")!=project_id:continue
        # Validate shot identity, revision and active state before copying any
        # incoming frames into the project's durable asset directory.
        var eligible=false
        for record in exchange_manifest.get("shots",[]):
            if record.get("shot_id","")==response.get("shot_id") and record.get("revision",0)==response.get("revision") and record.get("status","")=="generating":
                eligible=true
                break
        if not eligible:continue
        var candidate=exchange_manifest.duplicate(true)
        var prepared=_exchange_ingest_frames(response)
        if prepared.is_empty():continue
        if not ShotExchange.accept_complete(candidate,prepared):continue
        if not ShotExchange.save_manifest(candidate,_project_manifest_path()):return
        exchange_manifest=candidate
        _refresh_shot_status_labels()
        # Only archive after durable manifest write; a duplicate is harmless.
        var archived=EXCHANGE_PROCESSED.path_join(filename)
        if FileAccess.file_exists(archived):
            if FileAccess.get_file_as_bytes(archived)==FileAccess.get_file_as_bytes(path):dir.remove(filename)
        elif DirAccess.rename_absolute(ProjectSettings.globalize_path(path),ProjectSettings.globalize_path(archived))!=OK:
            _message("Shot saved. Receipt retained in inbox because archiving failed.")
            return
        _message("Shot result received and saved: "+str(response.get("shot_id","")))

## Local-file shot exchange UI. Mobile transport is NOT connected in this checkpoint.
func _exchange_prepare():
    _commit_fields()
    if not timeline.identity_issues().is_empty():
        _message("Conflicting actor identity references or body types. Correct identity before transfer.")
        return
    if timeline.shots.is_empty():
        _message("Add a shot before preparing exchange")
        return
    var old=ShotExchange.load_manifest(_project_manifest_path())
    if not old.is_empty() and old.get("project_id","")==project_id and old.shots.size()==timeline.shots.size():
        # Shot count alone is insufficient: a newly opened project could have
        # the same number of shots but entirely different contents.
        # Preserve existing clips, but never silently associate them with
        # the current timeline unless every recorded original request matches.
        var wire=timeline.wire_dict()
        var compatible=ShotExchange.dependencies_match(old,wire)
        for i in range(old.shots.size()):
            var record=old.shots[i]
            var source_path=_exchange_original_request_path(record)
            if FileAccess.file_exists(source_path):
                var saved_request=JSON.parse_string(FileAccess.get_file_as_string(source_path))
                if not saved_request is Dictionary or saved_request.get("project_id")!=old.project_id or saved_request.get("shot_id")!=record.shot_id or saved_request.get("revision")!=record.revision or not ShotExchange.same_wire_payload(saved_request.get("shot"),wire.shots[i]):
                    compatible=false
                    break
            elif record.status!="pending":
                compatible=false
                break
        if not compatible:
            _message("Existing render manifest belongs to different shot content; preserved without reassignment")
            return
        exchange_manifest=old
        _refresh_shot_status_labels()
        _message("Existing shot manifest loaded; saved clips preserved")
        return
    if not old.is_empty():
        _message("Shot count changed. Existing manifest preserved; do not reset completed clips")
        return
    var candidate=ShotExchange.new_manifest(project_id,timeline.to_dict())
    if ShotExchange.save_manifest(candidate,_project_manifest_path()):
        exchange_manifest=candidate
        _refresh_shot_status_labels()
        _message("Exchange manifest prepared")
    else:
        _message("Could not save exchange manifest; existing state retained")

func _exchange_require_manifest() -> bool:
    if not timeline.identity_issues().is_empty():
        _message("Conflicting actor identity references or body types. Correct identity before transfer.")
        return false
    if exchange_manifest.is_empty():
        exchange_manifest=ShotExchange.load_manifest(_project_manifest_path())
    if exchange_manifest.is_empty():
        _message("Prepare exchange first")
        return false
    if exchange_manifest.get("project_id","")!=project_id:
        _message("Project identity differs from render manifest; refusing transfer")
        return false
    if exchange_manifest.shots.size()!=timeline.shots.size():
        _message("Timeline/manifest mismatch; refusing unsafe transfer")
        return false
    var wire=timeline.wire_dict()
    if not ShotExchange.dependencies_match(exchange_manifest,wire):
        _message("Shot transitions changed; revise the checkpoint before transfer")
        return false
    # A manifest loaded directly from disk must pass the same original-request
    # identity check as one loaded through Prepare exchange.
    for i in range(exchange_manifest.shots.size()):
        var record=exchange_manifest.shots[i]
        var original_path=_exchange_original_request_path(record)
        if FileAccess.file_exists(original_path):
            var saved_request=JSON.parse_string(FileAccess.get_file_as_string(original_path))
            if not saved_request is Dictionary or saved_request.get("project_id")!=exchange_manifest.project_id or saved_request.get("shot_id")!=record.shot_id or saved_request.get("revision")!=record.revision or not ShotExchange.same_wire_payload(saved_request.get("shot"),wire.shots[i]):
                _message("Saved render request differs from current shot; restore the original or create a new revision")
                return false
        elif record.status!="pending":
            _message("Active shot has no preserved request; refusing unsafe transfer")
            return false
    return true

# A queued request may already be leased to the phone. Do not replace its
# revision until the transfer finishes or a verified cancellation exists.
func _exchange_revision_queue_clear(manifest: Dictionary, scope: Array[int]) -> bool:
    var affected={}
    for i in scope:affected[manifest.shots[i].shot_id]=true
    var dir=DirAccess.open(EXCHANGE_OUTGOING)
    if dir==null:return true
    for name in dir.get_files():
        if not name.ends_with(".json"):continue
        var payload=JSON.parse_string(FileAccess.get_file_as_string(EXCHANGE_OUTGOING.path_join(name)))
        if not payload is Dictionary or payload.get("project_id")!=manifest.project_id:continue
        if payload.get("type")=="PROJECT_ASSEMBLE" or (payload.get("type")=="SHOT_READY" and affected.has(payload.get("shot_id"))):
            return false
    return true

func _exchange_revision_plan(index: int) -> Dictionary:
    if exchange_manifest.is_empty():
        exchange_manifest=ShotExchange.load_manifest(_project_manifest_path())
    if exchange_manifest.is_empty() or exchange_manifest.get("project_id")!=project_id:
        _message("Prepare this project's exchange manifest before revising a checkpoint")
        return {}
    var edited=timeline.wire_dict()
    var scope=ShotExchange.revision_scope(exchange_manifest,edited,index)
    if scope.is_empty():
        _message("Cannot revise: affected shot active, timeline changed size, or dependency conflict")
        return {}
    if not _exchange_revision_queue_clear(exchange_manifest,scope):
        _message("An affected transfer or assembly is still queued; finish it before revising")
        return {}
    # Preserve the old originals. Verify the identity of *all* saved requests,
    # and require unchanged content outside this correction's dependency chain.
    for i in range(exchange_manifest.shots.size()):
        var record=exchange_manifest.shots[i]
        var path=_exchange_original_request_path(record)
        if FileAccess.file_exists(path):
            var original=JSON.parse_string(FileAccess.get_file_as_string(path))
            if not original is Dictionary or original.get("type")!="SHOT_READY" or original.get("project_id")!=project_id or original.get("shot_id")!=record.shot_id or original.get("revision")!=record.revision:
                _message("Preserved original request identity conflicts; checkpoint unchanged")
                return {}
            if i not in scope and not ShotExchange.same_wire_payload(original.get("shot"),edited.shots[i]):
                _message("An unrelated dispatched shot was edited; restore or revise that checkpoint separately")
                return {}
        elif record.status!="pending":
            _message("An active or completed shot is missing its preserved original; checkpoint unchanged")
            return {}
    var candidate=exchange_manifest.duplicate(true)
    if not ShotExchange.revise_shot(candidate,index,edited):return {}
    return {"index":index,"scope":scope,"base":exchange_manifest.duplicate(true),"timeline":edited,"candidate":candidate}

func _exchange_apply_revision(plan: Dictionary) -> bool:
    _commit_fields()
    if plan.is_empty():return false
    # The phone may have reported progress while the confirmation was open.
    # Revalidate the complete plan before saving any new revision.
    var refreshed=_exchange_revision_plan(int(plan.index))
    if refreshed.is_empty() or not ShotExchange.same_wire_payload(plan,refreshed):
        _message("Checkpoint or edited timeline changed; review the correction again")
        return false
    if not save_scene():
        _message("Correction not applied: project save failed")
        return false
    if not ShotExchange.save_manifest(refreshed.candidate,_project_manifest_path()):
        _message("Correction not applied: previous manifest retained")
        return false
    exchange_manifest=refreshed.candidate
    _refresh_shot_status_labels()
    _message("Revised %d shot(s). Prior results preserved; corrected shots pending." % refreshed.scope.size())
    return true

func _exchange_revise_selected() -> void:
    _commit_fields()
    var plan=_exchange_revision_plan(shot_index)
    if plan.is_empty():return
    var first=int(plan.scope.front())+1
    var last=int(plan.scope.back())+1
    var affected="Shot %d" % first if first==last else "Shots %d–%d" % [first,last]
    var dialog=ConfirmationDialog.new()
    dialog.title="Revise checkpoint"
    dialog.dialog_text=affected+" will receive new pending revisions. Previous results and original requests are retained. Independent scenes are unchanged. No rendering will start."
    dialog.ok_button_text="Save revision"
    add_child(dialog)
    dialog.confirmed.connect(func():
        _exchange_apply_revision(plan)
        dialog.queue_free()
    )
    dialog.canceled.connect(dialog.queue_free)
    dialog.popup_centered_ratio(0.75)

func _exchange_write_json(path: String, data: Dictionary) -> bool:
    var file=FileAccess.open(path,FileAccess.WRITE)
    if file==null:return false
    file.store_string(JSON.stringify(data,"  "))
    file.flush()
    file.close()
    return true

func _exchange_save_original(path: String, payload: Dictionary) -> bool:
    # Never expose a partially written source file as a recoverable request.
    if FileAccess.file_exists(path):
        var saved=JSON.parse_string(FileAccess.get_file_as_string(path))
        return ShotExchange.same_wire_payload(saved,payload)
    var temporary=path+".tmp"
    if not _exchange_write_json(temporary,payload):return false
    var dir=DirAccess.open(path.get_base_dir())
    if dir==null:return false
    if FileAccess.file_exists(path):
        dir.remove(temporary.get_file())
        var saved=JSON.parse_string(FileAccess.get_file_as_string(path))
        return ShotExchange.same_wire_payload(saved,payload)
    if dir.rename(temporary.get_file(),path.get_file())!=OK:
        dir.remove(temporary.get_file())
        return false
    return true

func _exchange_original_request_path(record: Dictionary) -> String:
    # Durable, per-shot request; unlike the legacy outbox this is never
    # overwritten by a later shot or assembly request.
    return EXCHANGE_OUTGOING.path_join("original_%s_%s_r%d.source" % [project_id,str(record.shot_id),int(record.revision)])

# Readiness must be re-established for every dispatch, including a restart.
# Neither a connected socket nor an ABI number proves guide conditioning.
func _render_block_reason() -> String:
    if photo_analysis_job.get("role","") in ["character","character_volume"] or imported_actor_photo_queue.any(func(entry):return entry.project==project_id):return "Wait for character photo reconstruction to finish."
    # A build-wide permanent block prevents even a paired, ABI-verified phone
    # from consuming the shot calendar. Gate the actual render on an active
    # authenticated phone session and its validated native H3 settings instead.
    if not wifi_direct_ready or not director_bridge.server.is_listening():
        return "Connect the Bluetooth bridge before rendering."
    if not director_bridge.is_control_live("H3_SETTINGS"):
        return "Wait for authenticated phone H3 settings before rendering."
    if director_bridge.phone_settings().is_empty():
        return "The phone has not verified an available H3 runtime."
    return _render_format_reason(exchange_manifest)

func _render_format_reason(manifest: Dictionary) -> String:
    var settings=director_bridge.phone_settings()
    if not ShotExchange.render_format_matches(manifest,settings):
        var format=manifest.render_format
        return "Restore the phone to %dx%d at %d fps to continue this film without changing retained clips." % [int(format.width),int(format.height),int(format.fps)]
    return ""

func _save_schedule(candidate: Dictionary) -> bool:
    if not ShotExchange.save_manifest(candidate,_project_manifest_path()):
        _message("Could not save render checkpoint. Queue unchanged.")
        return false
    exchange_manifest=candidate
    _refresh_shot_status_labels()
    _sync_quick_shots()
    return true

func _render_project() -> void:
    _exchange_poll_incoming()
    var reason=_render_block_reason()
    if reason!="":
        _message(reason)
        return
    _commit_fields()
    if capturing or guide_batch_active:return
    if timeline.shots.is_empty() or not timeline.dialogue_issues().is_empty():
        _message("Create shots and check dialogue assignments before rendering.")
        return
    var retained=exchange_manifest
    if retained.is_empty():retained=ShotExchange.load_manifest(_project_manifest_path())
    reason=_render_format_reason(retained)
    if reason!="":
        _message(reason)
        return
    # Pasted shot calendars and newly created scenes can have saved poses
    # without guide images. Prepare them automatically on Render.
    var pending=_editable_guide_shots()
    var duration_issue=_phone_duration_issue(pending)
    if not duration_issue.is_empty():
        _message(duration_issue)
        return
    if not timeline.guide_readiness_report(false,_phone_guide_size(),pending).ready:
        if not await _render_missing_pose_guides(pending):
            return
    # During capture the phone can disconnect or switch to a new sampling node.
    reason=_render_block_reason()
    if reason!="":
        _message(reason)
        return
    duration_issue=_phone_duration_issue(pending)
    if not duration_issue.is_empty():
        _message(duration_issue)
        return
    if not timeline.guide_readiness_report(false,_phone_guide_size(),pending).ready:return
    if not save_scene():return
    exchange_manifest={}
    _exchange_prepare()
    if exchange_manifest.is_empty() or not _exchange_require_manifest():return
    for record in exchange_manifest.shots:
        if record.status=="generating" and FileAccess.file_exists(EXCHANGE_OUTGOING.path_join(ShotExchange.cancellation_name(project_id,record.shot_id,int(record.revision)))):
            _message("Wait for the phone to acknowledge the stopped shot, then revise it.")
            return
    if exchange_manifest.get("assembly_status")=="completed":
        _message("This revision is already assembled on the phone.")
        return
    if exchange_manifest.get("assembly_status")=="queued":
        _message("Assembly already queued. Awaiting phone output.")
        return
    var candidate=exchange_manifest.duplicate(true)
    candidate.schedule="running"
    candidate.soundtrack_uri=soundtrack_path
    var formats=director_bridge.phone_settings()
    if not candidate.has("render_format") and not formats.is_empty():
        var format={"width":formats.width,"height":formats.height,"fps":formats.fps}
        if not ShotExchange.valid_render_format(format):
            _message("The current phone video format cannot be assembled into a Director MP4.")
            return
        candidate.render_format=format
    if _save_schedule(candidate):_advance_schedule(true)

func _pause_schedule() -> void:
    if exchange_manifest.get("schedule")!="running":
        _message("No active render queue.")
        return
    var candidate=exchange_manifest.duplicate(true)
    candidate.schedule="paused"
    if _save_schedule(candidate):_message("Queue paused. Active phone work may finish. Press Render to resume.")

func _request_shot_correction() -> void:
    _exchange_poll_incoming()
    if exchange_manifest.is_empty() or exchange_manifest.get("project_id")!=project_id or shot_index<0 or shot_index>=exchange_manifest.shots.size():
        _message("Select the active shot first.")
        return
    var record=exchange_manifest.shots[shot_index]
    if record.status!="generating":
        _message("Select a generating shot, or use Revise checkpoint for a stopped/completed shot.")
        return
    var shot_id: String=record.shot_id
    var revision=int(record.revision)
    var requested_project=project_id
    var dialog=ConfirmationDialog.new()
    dialog.title="Stop shot for correction"
    dialog.dialog_text="Stop this shot only and pause the queue. Already completed shots are retained. Wait for the phone to acknowledge before editing and revising this checkpoint."
    dialog.ok_button_text="Stop shot"
    add_child(dialog)
    dialog.confirmed.connect(func():
        _exchange_poll_incoming()
        if project_id!=requested_project:
            _message("Project changed. Select the shot again.")
        else:
            _queue_shot_correction(shot_id,revision)
        dialog.queue_free()
    )
    dialog.canceled.connect(dialog.queue_free)
    dialog.popup_centered_ratio(0.75)

func _queue_shot_correction(shot_id: String,revision: int) -> bool:
    if exchange_manifest.get("project_id")!=project_id:return false
    var active=false
    for record in exchange_manifest.get("shots",[]):
        if record.shot_id==shot_id and record.revision==revision and record.status=="generating":active=true
    if not active:
        _message("Shot is no longer generating. Revise the completed checkpoint instead.")
        return false
    var candidate=exchange_manifest.duplicate(true)
    candidate.schedule="paused"
    if not _save_schedule(candidate):return false
    var marker={"type":"SHOT_CANCEL_REQUEST","version":ShotExchange.VERSION,"project_id":project_id,"shot_id":shot_id,"revision":revision}
    var path=EXCHANGE_OUTGOING.path_join(ShotExchange.cancellation_name(project_id,shot_id,revision))
    if not _exchange_save_original(path,marker):
        _message("Queue paused, but stop request could not be saved. Retry Stop shot for correction.")
        return false
    _message("Stop requested. Waiting for phone acknowledgement; if needed, press Stop on the phone.")
    return true

func _advance_schedule(recover: bool=false) -> void:
    if capturing or guide_batch_active:return
    if exchange_manifest.get("project_id")!=project_id:return
    # The assembly checkpoint is durable before transport. Recover a failed
    # enqueue after restart or disconnection without regenerating any shot.
    if exchange_manifest.get("assembly_status")=="queued":
        var request=ShotExchange.assemble_request(exchange_manifest)
        if not request.is_empty() and ShotExchange.assembly_key(request)==exchange_manifest.get("assembly_id",""):
            var receipt="PROJECT_COMPLETE_%s.json" % exchange_manifest.assembly_id
            if not FileAccess.file_exists(EXCHANGE_INCOMING.path_join(receipt)) and not FileAccess.file_exists(EXCHANGE_PROCESSED.path_join(receipt)):
                _exchange_queue_outgoing(request)
        return
    if exchange_manifest.get("schedule")!="running":return
    var reason=_render_block_reason()
    if reason!="":
        if not _render_format_reason(exchange_manifest).is_empty() and not director_bridge.phone_settings().is_empty():_message(reason)
        return
    if not recover:
        for record in exchange_manifest.shots:
            if record.status=="generating":return
    _commit_fields()
    if not _exchange_require_manifest():return
    var step=ShotScheduler.plan(exchange_manifest,timeline.wire_dict(),reason)
    match step.action:
        "blocked":
            _pause_schedule()
            _message(step.reason)
        "wait":
            # A recovery dispatch restores only the exact original revision.
            if recover:_dispatch_shot(step.index)
        "dispatch":
            if not timeline.dialogue_issues().is_empty():
                _pause_schedule()
                _message("Check dialogue assignments, then press Render.")
                return
            # A future shot may have been edited while another was rendering.
            # Prepare only this pending shot and never overwrite prior guides.
            var duration_issue=_phone_duration_issue([step.index])
            if not duration_issue.is_empty():
                _pause_schedule()
                _message(duration_issue)
                return
            if not timeline.guide_readiness_report(false,_phone_guide_size(),[step.index]).ready:
                if not await _render_missing_pose_guides([step.index]):
                    _pause_schedule()
                    return
                if not _render_block_reason().is_empty():return
                if exchange_manifest.get("schedule")!="running" or not _exchange_require_manifest():return
                step=ShotScheduler.plan(exchange_manifest,timeline.wire_dict(),"")
                if step.action!="dispatch":return
                duration_issue=_phone_duration_issue([step.index])
                if not duration_issue.is_empty():
                    _pause_schedule()
                    _message(duration_issue)
                    return
                if not timeline.guide_readiness_report(false,_phone_guide_size(),[step.index]).ready:return
            # If a pending shot was edited, its durable scene must agree with
            # the original SHOT_READY request after process death.
            if not save_scene():
                _pause_schedule()
                return
            if not ShotExchange.same_wire_payload(step.checkpoint,exchange_manifest) and not _save_schedule(step.checkpoint):return
            _dispatch_shot(step.index)
        "assemble":
            # Commit the assembly checkpoint before making the request visible
            # to the phone. Otherwise a fast PROJECT_COMPLETE receipt can
            # arrive while the tablet still claims assembly is unqueued.
            if not _save_schedule(step.checkpoint):return
            if not _exchange_queue_outgoing(step.request):
                # Keep the queued checkpoint: the next scheduler tick retries
                # this exact immutable assembly rather than losing the clips.
                _message("Assembly transfer unavailable; completed clips preserved for retry.")
                return
            _message("Assembly queued. Awaiting phone output.")

func _exchange_send_shot():
    if exchange_manifest.get("schedule")=="running":
        _message("Pause the automatic queue before manual transfer.")
        return
    _dispatch_shot(shot_index)

func _dispatch_shot(index: int):
    _commit_fields()
    if not _exchange_require_manifest():return
    if index<0 or index>=timeline.shots.size():
        _message("Select a shot")
        return
    var record=exchange_manifest.shots[index]
    if record.status=="generating":
        if FileAccess.file_exists(EXCHANGE_OUTGOING.path_join(ShotExchange.cancellation_name(project_id,record.shot_id,int(record.revision)))):
            _message("Stop requested; wait for the phone to acknowledge before resuming.")
            return
        var receipt_name="bridge_%s_%s_r%d.json" % [project_id,record.shot_id,int(record.revision)]
        for folder in [EXCHANGE_INCOMING,EXCHANGE_PROCESSED]:
            var receipt_path=folder.path_join(receipt_name)
            if FileAccess.file_exists(receipt_path):
                _message("A terminal receipt exists. Check incoming before retrying this revision.")
                return
        # Recover a lost queue file after a crash or interrupted transfer.
        # Reuse the exact same revision; never change a completed result.
        # Requeue only the durable original request. Rebuilding from a
        # newly edited timeline could silently change a running revision.
        var original_path=_exchange_original_request_path(record)
        var retry_payload=JSON.parse_string(FileAccess.get_file_as_string(original_path)) if FileAccess.file_exists(original_path) else null
        if not retry_payload is Dictionary or retry_payload.get("type")!="SHOT_READY" or retry_payload.get("project_id")!=exchange_manifest.project_id or retry_payload.get("shot_id")!=record.shot_id or retry_payload.get("revision")!=record.revision:
            _message("Original shot request unavailable; refusing to alter the active revision")
            return
        if _exchange_queue_outgoing(retry_payload):
            _message("Pending shot transfer restored; existing revision preserved")
        else:
            _message("Could not restore transfer; inspect queued payload for conflict")
        return
    if record.status!="pending":
        _message("Shot is not pending; revise or review it before resending")
        return
    for issue in timeline.dialogue_issues():
        if issue.shot==index+1:
            _message("Correct shot speaker mapping before transfer: "+issue.reason)
            return
    var payload=ShotExchange.shot_ready(exchange_manifest,timeline.wire_dict(),index,_shot_dispatch_references(index))
    if payload.is_empty():return
    # The phone can change shot length between unpublished shots. Once a
    # revision is dispatched, preserve the actual sampling settings with it
    # so reconnect/retry does not silently render different motion timing.
    var settings=director_bridge.phone_settings()
    if not settings.is_empty():
        payload.h3_settings={"width":int(settings.width),"height":int(settings.height),"frames":int(settings.frames),"fps":float(settings.fps)}
    # Save the immutable request by shot and revision before any state change.
    # Do not overwrite an existing revision with different instructions.
    var original_path=_exchange_original_request_path(record)
    # Check dependencies before creating an immutable request. Otherwise a
    # rejected shot could leave an orphan source file that blocks later edits.
    var candidate=exchange_manifest.duplicate(true)
    if not ShotExchange.mark_generating(candidate,index):
        _message("Previous continuous shot needs approval first")
        return
    if not preload("res://director_media_transfer.gd").stage_package(payload,timeline.shots[index],timeline.actor_order,EXCHANGE_OUTGOING.path_join("media")):
        _message("Scene package failed: missing, unsupported or oversized shot asset; no request sent")
        return
    if not _exchange_save_original(original_path,payload):
        _message("Could not preserve original shot request, or revision conflicts with saved instructions")
        return
    # The original request is durable, so commit generating state before
    # exposing the request to the phone. A failed queue can be retried safely.
    if not ShotExchange.save_manifest(candidate,_project_manifest_path()):
        _message("Could not save shot state; request not dispatched")
        return
    exchange_manifest=candidate
    _refresh_shot_status_labels()
    if not _exchange_queue_outgoing(payload):
        _message("Shot state saved; queued transfer failed. Original request preserved")
        return
    # Legacy outbox is a convenience copy, not the authoritative queue.
    # Never let a failed legacy write block a successfully queued shot.
    if not _exchange_write_json(EXCHANGE_OUTBOX,payload):
        _message("SHOT_READY queued; legacy outbox copy unavailable")
        return
    _message("SHOT_READY queued; Bluetooth client can pull it" if director_bridge.server.is_listening() else "SHOT_READY saved; awaiting Bluetooth connection")

func _exchange_pick_result():
    _pick_file("result")

func _exchange_preview_ending():
    if not _exchange_require_manifest():return
    if shot_index<0 or shot_index>=exchange_manifest.shots.size():
        _message("Select a completed shot")
        return
    var record=exchange_manifest.shots[shot_index]
    if record.ending_frames.is_empty():
        _message("No actual ending frames returned for this shot")
        return
    var dialog=AcceptDialog.new()
    dialog.title="Shot %d — returned ending frames" % (shot_index+1)
    var content=VBoxContainer.new()
    dialog.add_child(content)
    var scroll=ScrollContainer.new()
    scroll.custom_minimum_size=Vector2(440,310)
    content.add_child(scroll)
    var images=VBoxContainer.new()
    scroll.add_child(images)
    var count=0
    for frame in record.ending_frames:
        if not frame is String:continue
        var path=frame
        if not FileAccess.file_exists(path):
            var missing=Label.new()
            missing.text="Frame unavailable on this device: "+path.get_file()
            images.add_child(missing)
            continue
        var img=Image.new()
        if img.load(path)!=OK:
            var invalid=Label.new()
            invalid.text="Could not decode image: "+path.get_file()
            images.add_child(invalid)
            continue
        var preview=TextureRect.new()
        preview.texture=ImageTexture.create_from_image(img)
        preview.expand_mode=TextureRect.EXPAND_IGNORE_SIZE
        preview.stretch_mode=TextureRect.STRETCH_KEEP_ASPECT_CENTERED
        preview.custom_minimum_size=Vector2(420,240)
        images.add_child(preview)
        count+=1
    if count==0:
        var note=Label.new()
        note.text="Transfer the returned image files to this device, then preview again."
        images.add_child(note)
    add_child(dialog)
    dialog.confirmed.connect(dialog.queue_free)
    dialog.close_requested.connect(dialog.queue_free)
    dialog.popup_centered_ratio(0.85)

func _exchange_read_result_path(path: String):
    if not _exchange_require_manifest():return
    if not FileAccess.file_exists(path):
        _message("Result JSON file not found")
        return
    var response=JSON.parse_string(FileAccess.get_file_as_string(path))
    if not response is Dictionary:
        _message("Result rejected: invalid JSON")
        return
    # A manually imported JSON file must include locally available, decodable
    # ending frames. Recording missing phone-only paths would make approval
    # appear possible even though the tablet cannot inspect the result.
    var frames=response.get("ending_frames",[])
    if not frames is Array or frames.is_empty() or frames.size()>8:
        _message("Result rejected: no valid ending frames")
        return
    for frame in frames:
        if not frame is String or not FileAccess.file_exists(frame):
            _message("Result rejected: ending frame image is missing on this device")
            return
        if frame.get_extension().to_lower() not in ["png","jpg","jpeg","webp"]:
            _message("Result rejected: unsupported frame image format")
            return
        var image=Image.new()
        if image.load(frame)!=OK:
            _message("Result rejected: ending frame image could not be decoded")
            return
    # Never mutate the live manifest before its updated state is durable.
    var candidate=exchange_manifest.duplicate(true)
    if not ShotExchange.accept_complete(candidate,response):
        _message("Result rejected: wrong shot/revision or missing clip/frames")
        return
    if not ShotExchange.save_manifest(candidate,_project_manifest_path()):
        _message("Could not save result; previous shot state preserved")
        return
    exchange_manifest=candidate
    _refresh_shot_status_labels()
    _message("Clip references recorded; use Preview ending to inspect actual images")

func _exchange_read_result():
    if not FileAccess.file_exists(EXCHANGE_INBOX):
        _message("No local SHOT_COMPLETE inbox file")
        return
    _exchange_read_result_path(EXCHANGE_INBOX)

func _exchange_approve():
    if not _exchange_require_manifest():return
    var candidate=exchange_manifest.duplicate(true)
    if not ShotExchange.approve_shot(candidate,shot_index):
        _message("Only a completed shot with ending frames can be approved")
        return
    if ShotExchange.save_manifest(candidate,_project_manifest_path()):
        exchange_manifest=candidate
        _refresh_shot_status_labels()
        _message("Shot approved; next continuous shot can proceed")
    else:
        _message("Could not save approval; previous state retained")

func _exchange_assemble():
    if not _exchange_require_manifest():return
    var request=ShotExchange.assemble_request(exchange_manifest)
    if request.is_empty():
        _message("All shots must be approved before assembly")
        return
    if not _exchange_queue_outgoing(request):
        _message("Could not queue assembly request")
        return
    # This legacy copy is optional; the durable transfer queue is authoritative.
    if not _exchange_write_json(EXCHANGE_OUTBOX,request):
        _message("PROJECT_ASSEMBLE queued; legacy outbox copy unavailable")
        return
    _message("Assembly request queued for the phone.")
