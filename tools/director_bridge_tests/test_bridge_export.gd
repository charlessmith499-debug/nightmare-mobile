extends SceneTree
## Test fixtures for actual Director.ShotGuides.1 writer. No subject likenesses or genuine guide renders.
func _initialize():
    var root_dir="user://bridge-fixtures"
    DirAccess.make_dir_recursive_absolute(ProjectSettings.globalize_path(root_dir))
    var ref1=make_image(root_dir,"actor1",Color(.12,.3,.65))
    var ref2=make_image(root_dir,"actor2",Color(.8,.3,.12))
    var bg1=make_image(root_dir,"environment1",Color(.5,.62,.7))
    var bg2=make_image(root_dir,"environment2",Color(.25,.4,.3))
    var score=root_dir+"/score.wav"
    make_wav(score,200)
    var timeline_script=preload("res://shot_timeline.gd")
    for spec in [[8,false],[85,false],[8,true],[85,true]]:
        var count=spec[0]
        var native_compatible=spec[1]
        var t=timeline_script.new()
        var state={"schema":1,"items":[{"id":"S1","kind":"actor","subject":"Actor One","label":"Actor One","reference":ref1,"asset":""},{"id":"S2","kind":"actor","subject":"Actor Two","label":"Actor Two","reference":ref2,"asset":""}],"background":bg1,"camera":{"yaw":0.0}}
        t.music="One continuous soundtrack; do not restart."
        for n in range(count):
            var cut=count==85 and n in [35,60]
            if cut:state.background=bg2 if n==35 else bg1
            var i=t.append_shot(state,cut)
            t.shots[i].action="Choreography segment "+str(i+1)+"."
            if i==0 or cut:
                var start=make_image(root_dir,"start_"+str(count)+"_"+str(i),Color.from_hsv(float(i)/count,.55,.6))
                assert(t.set_boundary(i,"start",state,start))
            for k in ([10,44] if native_compatible and (i==0 or cut) else [10,27,44]):
                var key=state.duplicate(true)
                key.camera.yaw=float(i)+k/100.0
                var img=make_image(root_dir,"pose_"+str(count)+"_"+str(i)+"_"+str(k),Color.from_hsv(float(i)/count,.35+k/100.0,.8))
                assert(t.set_keyframe(i,k,key,img,"Pose at frame "+str(k)))
            state=state.duplicate(true)
            state.camera.yaw=float(i)+.55
            var end=make_image(root_dir,"end_"+str(count)+"_"+str(i),Color.from_hsv(float(i)/count,.7,.55))
            assert(t.set_boundary(i,"end",state,end))
        var dest=root_dir+"/director_"+str(count)+("_abi114" if native_compatible else "")+".zip"
        var result=preload("res://project_bundle.gd").write(dest,t,state,score)
        assert(result.begins_with("Director project exported"))
        print("FIXTURE ",ProjectSettings.globalize_path(dest))
    quit()
func make_image(dir:String,name:String,color:Color)->String:
    var p=dir+"/"+name+".png"
    var im=Image.create(16,16,false,Image.FORMAT_RGB8)
    im.fill(color);im.save_png(p)
    return p
func make_wav(path:String,seconds:int):
    var f=FileAccess.open(path,FileAccess.WRITE)
    var rate=8000
    var bytes=seconds*rate*2
    f.store_string("RIFF");f.store_32(36+bytes);f.store_string("WAVEfmt ");f.store_32(16)
    f.store_16(1);f.store_16(1);f.store_32(rate);f.store_32(rate*2);f.store_16(2);f.store_16(16)
    f.store_string("data");f.store_32(bytes)
    var zeros=PackedByteArray();zeros.resize(bytes);f.store_buffer(zeros);f.close()
