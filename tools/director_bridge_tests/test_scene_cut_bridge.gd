extends SceneTree
# Synthetic transport fixture for Android ABI114 test. No real subject or soundtrack.
func _initialize():
    var root_dir="user://director-cut-ci"
    DirAccess.make_dir_recursive_absolute(ProjectSettings.globalize_path(root_dir))
    var ref1=image(root_dir,"actor1",Color(.12,.3,.65))
    var ref2=image(root_dir,"actor2",Color(.8,.3,.12))
    var bg1=image(root_dir,"environment1",Color(.5,.62,.7))
    var bg2=image(root_dir,"environment2",Color(.25,.4,.3))
    var score=root_dir+"/score.wav"
    var rate=8000
    var samples=rate*8
    var f=FileAccess.open(score,FileAccess.WRITE)
    f.store_string("RIFF");f.store_32(36+2*samples);f.store_string("WAVEfmt ");f.store_32(16)
    f.store_16(1);f.store_16(1);f.store_32(rate);f.store_32(rate*2);f.store_16(2);f.store_16(16)
    f.store_string("data");f.store_32(samples*2)
    for i in samples:f.store_16(i%256)
    f.close()
    var t=preload("res://shot_timeline.gd").new()
    var state={"schema":1,"items":[{"id":"S1","kind":"actor","subject":"Actor One","label":"Actor One","reference":ref1,"asset":""},{"id":"S2","kind":"actor","subject":"Actor Two","label":"Actor Two","reference":ref2,"asset":""}],"background":bg1,"camera":{"yaw":0.0}}
    t.music="Use selected score continuously."
    for n in range(3):
        var cut=n==2
        if cut:state.background=bg2
        var i=t.append_shot(state,cut)
        t.shots[i].action="Distinct motion segment "+str(i+1)+"."
        if n==0 or cut:
            assert(t.set_boundary(i,"start",state,image(root_dir,"start"+str(i),Color.from_hsv(.1+i*.3,.5,.7))))
        for k in ([10,44] if n==0 or cut else [27]):
            var key=state.duplicate(true)
            key.camera.yaw=float(i)+k/100.0
            assert(t.set_keyframe(i,k,key,image(root_dir,"pose"+str(i)+"-"+str(k),Color.from_hsv(.1+i*.3,.3+k/100.0,.8)),"Pose"))
        state=state.duplicate(true)
        state.camera.yaw=float(i)+.55
        assert(t.set_boundary(i,"end",state,image(root_dir,"end"+str(i),Color.from_hsv(.1+i*.3,.7,.55))))
    var dest=root_dir+"/director-cut-test.zip"
    assert(preload("res://project_bundle.gd").write(dest,t,state,score).begins_with("Director project exported"))
    print("FIXTURE ",ProjectSettings.globalize_path(dest))
    quit()
func image(dir:String,name:String,color:Color)->String:
    var p=dir+"/"+name+".png"
    var im=Image.create(16,16,false,Image.FORMAT_RGB8)
    im.fill(color);assert(im.save_png(p)==OK)
    return p
