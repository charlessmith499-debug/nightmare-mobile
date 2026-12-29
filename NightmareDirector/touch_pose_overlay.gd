extends Node2D
## High-contrast touch targets, drawn only in the editing viewport.
const TouchPose=preload("res://touch_pose.gd")
const YELLOW=Color("#ffdb36")
const BLACK=Color("#000000")
const SILVER=Color("#b5cedc")
var points: Array=[]
var active=-1
var active_label=""
var surface_point: Variant=null
var move_handle: Variant=null

func update_points(rows: Array,selected: int,label: String,drop: Variant,move_target: Variant) -> void:
    points=rows
    active=selected
    active_label=label
    surface_point=drop
    move_handle=move_target
    queue_redraw()

func _draw() -> void:
    if surface_point is Vector2:
        draw_circle(surface_point,14,YELLOW,false,3.0,true)
        draw_line(surface_point-Vector2(20,0),surface_point+Vector2(20,0),YELLOW,2.0,true)
        draw_line(surface_point-Vector2(0,20),surface_point+Vector2(0,20),YELLOW,2.0,true)
    if move_handle is Vector2:
        draw_circle(move_handle,12,Color("#22272c"),true,-1,true)
        draw_circle(move_handle,12,SILVER,false,1.6,true)
        for axis in [Vector2.RIGHT,Vector2.DOWN]:
            draw_line(move_handle-axis*7,move_handle+axis*7,Color.WHITE,1.8,true)
            for side in [-1,1]:
                var end=move_handle+axis*7*side
                var flank=axis.orthogonal()*3
                draw_line(end,end-axis*3*side+flank,Color.WHITE,1.4,true)
                draw_line(end,end-axis*3*side-flank,Color.WHITE,1.4,true)
    for p in points:
        if p.index==active:continue
        _marker(p,false)
    for p in points:
        if p.index==active:_marker(p,true)
    for p in points:
        if p.index==active and not active_label.is_empty():
            var font=ThemeDB.fallback_font
            var at=p.screen+Vector2(12,-13)
            var size=font.get_string_size(active_label,HORIZONTAL_ALIGNMENT_LEFT,-1,14)
            var rect=Rect2(at-Vector2(4,14),size+Vector2(8,5))
            draw_rect(rect,Color(0,0,0,.82))
            draw_string(font,at,active_label,HORIZONTAL_ALIGNMENT_LEFT,-1,14,YELLOW)

func _marker(p: Dictionary,selected: bool) -> void:
    var radius=8.5 if selected else 5.5
    var color=BLACK if p.locked else (YELLOW if selected else SILVER)
    draw_circle(p.screen,radius,color,true,-1,true)
    draw_circle(p.screen,radius,YELLOW if selected else Color.WHITE,false,1.6,true)
    if p.locked:draw_circle(p.screen,2.0,Color.WHITE,true,-1,true)
