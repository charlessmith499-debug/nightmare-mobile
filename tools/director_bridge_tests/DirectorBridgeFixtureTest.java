package com.abrah.nightmare.npu;

import java.io.*;
import java.util.*;
import java.util.regex.*;

/** Standalone CPU contract test; a mock phaser supplies already isolated local prompts.
 * Android/Kotlin/native rendering is NOT exercised here.
 */
public final class DirectorBridgeFixtureTest {
    static final DirectorPhaseBinding.Capabilities VERIFIED_TEST_CAPS=
        new DirectorPhaseBinding.Capabilities(2,56,true,true,true,true,true);
    interface Checked {void run() throws Exception;}
    static void check(boolean ok,String reason){if(!ok)throw new AssertionError(reason);}
    static void rejects(String message,Checked task)throws Exception{
        try{task.run();}catch(IOException e){
            check(e.getMessage().contains(message),"Unexpected refusal: "+e.getMessage()+" wanted "+message);
            return;
        }
        throw new AssertionError("Expected refusal: "+message);
    }
    static List<String> mockPhaser(DirectorShotBundle project){
        List<String> local=new ArrayList<>();
        // In production DirectorShotImport.kt calls H3ShotPlan.compile, not this fixture method.
        for(DirectorShotBundle.Shot shot:project.shots)
            local.add("subject_definitions:\nFixture actors.\ndetailed_description:\n[Shot 1] "+shot.action);
        return local;
    }
    static DirectorPhaseBinding.Plan bind(DirectorShotBundle b,File p,DirectorPhaseBinding.Capabilities caps,long ms)throws Exception{
        return DirectorPhaseBinding.bind(b,p,mockPhaser(b),56,24,Collections.<String,File>emptyMap(),ms,caps);
    }
    static void exercise(File source,int count,File temp)throws Exception{
        DirectorShotBundle b=DirectorShotBundle.read(source);
        check(b.shots.size()==count,"exact count");
        check(b.frames==1+55*count,"exact total frames");
        check(b.missingGuides.isEmpty(),"fixture complete guides");
        File privateDir=b.materialize(temp);
        b.verifyMaterialized(privateDir);
        DirectorPhaseBinding.Plan plan=bind(b,privateDir,VERIFIED_TEST_CAPS,200000);
        check(plan.phases.size()==count&&plan.frames==b.frames,"one phase per shot");
        check(plan.fingerprint.equals(b.fingerprint)&&plan.fingerprint.length()==64,"checkpoint fingerprint");
        check(plan.requiredSoundtrackMs==(b.frames*1000L+23)/24,"required audio length");
        int emitted=0,cuts=0;
        File score=plan.soundtrack;
        for(int i=0;i<count;i++){
            DirectorPhaseBinding.Phase p=plan.phases.get(i);
            check(p.number==i+1&&p.firstFrame==i*55&&p.frames==56,"exact phase offsets");
            check(p.guides.size()==5,"every boundary and three intermediate poses retained");
            int[] keys={0,10,27,44,55};
            for(int k=0;k<keys.length;k++){
                DirectorPhaseBinding.Guide g=p.guides.get(k);
                check(g.frame==keys[k]&&g.globalFrame==p.firstFrame+keys[k],"exact guide frame");
                check(g.image.isFile()&&g.environment.isFile()&&g.actorIds.size()==2,"guide, environment and actors bound");
            }
            check(p.identityReferences.size()==2&&p.subjectSlots.get("S1").equals("reference")&&p.subjectSlots.get("S2").equals("reference_character_2"),"stable character assignment");
            check(p.soundtrack.equals(score)&&p.soundtrackOffsetMs==(i*55L*1000+12)/24,"one soundtrack without per-shot restart");
            check(p.appendFromFrame==(i==0?0:1),"shared boundary convention");
            if(p.replacePreviousBoundary){
                check(p.handoff==DirectorShotBundle.Handoff.NEW_SCENE,"cut replacement contract");
                cuts++;
            }else if(i>0){
                check(p.handoff==DirectorShotBundle.Handoff.PREVIOUS_END,"continuous shot");
                DirectorPhaseBinding.Guide previous=plan.phases.get(i-1).guides.get(4);
                check(previous.image.equals(p.guides.get(0).image),"same inherited boundary guide");
            }
            emitted+=p.frames-p.appendFromFrame;
        }
        check(emitted==b.frames,"no duplicated output boundary frame");
        check(cuts==(count==85?2:0),"intentional cuts retained");
        List<DirectorSceneGroups.Group> groups=DirectorSceneGroups.split(b);
        check(groups.size()==(count==85?3:1),"scene groups split only on explicit cuts");
        int groupFrames=0;
        for(DirectorSceneGroups.Group g:groups){
            check(g.firstGlobalFrame==(g.firstShot-1)*55,"global scene clock");
            check(g.soundtrackOffsetMs==(g.firstGlobalFrame*1000L+12)/24,"scene soundtrack offset");
            groupFrames+=g.outputNewFrames;
        }
        check(groupFrames==b.frames,"scene group join timing");
        rejects("duration/fps",()->DirectorPhaseBinding.bind(b,privateDir,mockPhaser(b),39,24,Collections.emptyMap(),200000,VERIFIED_TEST_CAPS));
        rejects("phaser count",()->DirectorPhaseBinding.bind(b,privateDir,Collections.emptyList(),56,24,Collections.emptyMap(),200000,VERIFIED_TEST_CAPS));
        rejects("shorter",()->bind(b,privateDir,VERIFIED_TEST_CAPS,1));
        rejects("video-frame indexed",()->bind(b,privateDir,new DirectorPhaseBinding.Capabilities(2,56,false,true,true,true,true),200000));
        rejects("native limit",()->bind(b,privateDir,new DirectorPhaseBinding.Capabilities(2,1,true,true,true,true,true),200000));
        rejects("continuation not verified",()->bind(b,privateDir,new DirectorPhaseBinding.Capabilities(2,56,true,false,true,true,true),200000));
        rejects("identity slots",()->bind(b,privateDir,new DirectorPhaseBinding.Capabilities(1,56,true,true,true,true,true),200000));
        if(cuts>0)rejects("Scene cuts not supported",()->bind(b,privateDir,new DirectorPhaseBinding.Capabilities(2,56,true,true,false,true,true),200000));
        File guide=plan.phases.get(0).guides.get(0).image;
        try(RandomAccessFile corrupt=new RandomAccessFile(guide,"rw")){
            corrupt.seek(corrupt.length()-1);int old=corrupt.read();corrupt.seek(corrupt.length()-1);corrupt.write(old^1);
        }
        rejects("Materialized asset SHA-256 mismatch",()->b.verifyMaterialized(privateDir));
        System.out.println("PASS "+count+" shots: "+(count*5)+" boundary/keyframe entries, "+emitted+" output frames, "+cuts+" cuts, fixed subject roles, continuous audio offsets, capability gates.");
    }
    static void abi114(File dir,File temp,int count)throws Exception{
        DirectorShotBundle b=DirectorShotBundle.read(new File(dir,"director_"+count+"_abi114.zip"));
        File p=b.materialize(temp);
        // The staged engine can handle four timed guide images per part; cuts still require independent scene runs.
        DirectorPhaseBinding.Capabilities nativeLimits=new DirectorPhaseBinding.Capabilities(2,4,true,true,count==85,false,true);
        DirectorPhaseBinding.Plan plan=bind(b,p,nativeLimits,200000);
        int totalNative=0;
        for(DirectorPhaseBinding.Phase phase:plan.phases){
            check(phase.nativeGuides.size()==4,"exactly four timed guides");
            check(phase.nativeGuides.get(0).frame==(phase.handoff==DirectorShotBundle.Handoff.PREVIOUS_END?10:0),"continuation opening never re-sent");
            check(phase.nativeGuides.get(3).frame==55,"end pose guidance preserved");
            check(DirectorPhaseBinding.abi114GuidePixels(phase,640,480,270336,false)==1499136L,"pixel budget uses actual reference+guide area");
            totalNative+=phase.nativeGuides.size();
        }
        rejects("four-guide capacity",()->DirectorPhaseBinding.abi114GuidePixels(plan.phases.get(1),640,480,270336,true));
        rejects("pixel budget",()->DirectorPhaseBinding.abi114GuidePixels(plan.phases.get(0),1024,1024,270336,false));
        DirectorShotBundle overflow=DirectorShotBundle.read(new File(dir,"director_"+count+".zip"));
        File overdir=overflow.materialize(temp);
        rejects("native limit 4",()->bind(overflow,overdir,nativeLimits,200000));
        if(count==85)rejects("Scene cuts not supported",()->bind(b,p,new DirectorPhaseBinding.Capabilities(2,4,true,true,false,false,true),200000));
        System.out.println("PASS ABI114 "+count+" shots: "+totalNative+" actual timed guide requests; previous boundary kept as metadata, not duplicate frame zero. No overflow, motion history or pixel budget bypass.");
    }
    public static void main(String[] args)throws Exception{
        File dir=new File(args[0]),temp=new File(args[1]);
        check(temp.isDirectory(),"temp directory");
        exercise(new File(dir,"director_8.zip"),8,temp);
        exercise(new File(dir,"director_85.zip"),85,temp);
        abi114(dir,temp,8);
        abi114(dir,temp,85);
        File missing=new File(dir,"missing.zip");
        DirectorShotBundle incomplete=DirectorShotBundle.read(missing);
        check(!incomplete.missingGuides.isEmpty(),"editable incomplete project marked missing");
        File privateDir=incomplete.materialize(temp);
        rejects("Missing rendered guide images",()->bind(incomplete,privateDir,VERIFIED_TEST_CAPS,200000));
        rejects("SHA-256 mismatch",()->DirectorShotBundle.read(new File(dir,"tampered.zip")));
        rejects("Unexpected ZIP entry",()->DirectorShotBundle.read(new File(dir,"traversal.zip")));
        rejects("Unordered or duplicate pose",()->DirectorShotBundle.read(new File(dir,"duplicate-keyframe.zip")));
        rejects("Prompt shot numbers not consecutive",()->DirectorShotBundle.read(new File(dir,"wrong-number.zip")));
        rejects("does not inherit previous end",()->DirectorShotBundle.read(new File(dir,"wrong-continuation.zip")));
        rejects("Asset size mismatch",()->DirectorShotBundle.read(new File(dir,"wrong-size.zip")));
        System.out.println("PASS incomplete guide reporting, malformed/tampered archive rejection, no silent downshift to one pose.");
    }
}
