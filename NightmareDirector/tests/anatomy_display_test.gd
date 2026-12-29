extends SceneTree
const Touch=preload("res://touch_pose.gd")
const Contact=preload("res://contact_pose.gd")

func _initialize():
    call_deferred("_run")

func _run():
    var editor=load("res://main.tscn").instantiate()
    editor.skip_project_restore=true
    root.add_child(editor)
    await process_frame
    for preset in ["slim_man","slim_woman","muscular_man"]:
        var id=editor.add_actor(preset,Vector3(0,0,0))
        assert(not id.is_empty())
        var item=editor._find(id)
        var model=item.node.find_child("AnatomyBody",true,false) as MeshInstance3D
        var rig=editor._rig(item)
        assert(model!=null and model.visible and model.skin!=null and model.get_node(model.skeleton)==rig)
        assert(not item.node.find_child("Outfit_original",true,false).visible)
        assert(not item.node.find_child("Skin_original",true,false).visible)
        assert(model.mesh.get_surface_count()==2)
        assert(model.mesh.surface_get_primitive_type(0)==Mesh.PRIMITIVE_TRIANGLES)
        assert(model.mesh.surface_get_primitive_type(1)==Mesh.PRIMITIVE_LINES)
        var data=model.mesh.surface_get_arrays(0)
        var wires=model.mesh.surface_get_arrays(1)
        var vertices: PackedVector3Array=data[Mesh.ARRAY_VERTEX]
        var weights: PackedFloat32Array=data[Mesh.ARRAY_WEIGHTS]
        var bones: PackedInt32Array=data[Mesh.ARRAY_BONES]
        assert(vertices.size()>8500 and data[Mesh.ARRAY_INDEX].size()>45000)
        assert(wires[Mesh.ARRAY_INDEX].size()>1600 and wires[Mesh.ARRAY_INDEX].size()<4500)
        assert(model.mesh.surface_get_material(0).albedo_color==Color("#687D89"))
        # Actor-specific actual skin weights; all four influences normalized.
        for i in range(vertices.size()):
            var sum_weights=0.0
            for j in range(4):
                var slot=bones[i*4+j]
                assert(slot>=0 and slot<rig.get_bone_count())
                sum_weights+=weights[i*4+j]
            assert(absf(sum_weights-1.0)<.005)
        var elbow=Contact.bone(rig,"RightForeArm")
        var knee=Contact.bone(rig,"RightLeg")
        assert(elbow>=0 and knee>=0)
        for bone in [elbow,knee]:
            var influenced=0
            for i in range(vertices.size()):
                for j in range(4):
                    if bones[i*4+j]==bone and weights[i*4+j]>.4:influenced+=1
            assert(influenced>40)
        var pose=editor._bone_snapshot(item)
        assert(editor._set_actor_wardrobe(id,{"top":"blue tee"}))
        assert(not model.visible and item.node.find_child("Top_tee",true,false).visible)
        assert(editor._set_actor_wardrobe(id,{}))
        assert(model.visible and not item.node.find_child("Top_tee",true,false).visible)
        assert(editor._bone_snapshot(item)==pose)
        print("DIRECTOR_ANATOMY_SKINNED_SURFACE_PASSED ",preset," vertices=",vertices.size()," quad_edges=",wires[Mesh.ARRAY_INDEX].size()/2)
        editor._select(id)
        editor.remove_selected()
    print("DIRECTOR_ANATOMY_DISPLAY_PASSED")
    quit(0)
