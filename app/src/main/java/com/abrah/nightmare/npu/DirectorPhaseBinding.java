package com.abrah.nightmare.npu;

import java.io.File;
import java.io.IOException;
import java.util.*;
import java.util.regex.Pattern;

/**
 * Validated bridge between a Director schedule and an existing numbered-shot compiler.
 * The Android caller must obtain capabilities from the installed/native implementation;
 * none are inferred from the model name or from an archive.
 */
public final class DirectorPhaseBinding {
    private DirectorPhaseBinding(){}
    private static final Pattern LOCAL_SHOT=Pattern.compile("(?m)^[ \\t]*\\[Shot 1\\][ \\t]*");

    public static final class Capabilities {
        public final int identitySlots,maxPoseGuides;
        public final boolean videoFrameIndexedGuides,referencePlusContinuation,sceneCuts,dynamicEnvironment,continuousSoundtrack;
        public Capabilities(int identitySlots,int maxPoseGuides,boolean videoFrameIndexedGuides,
                            boolean referencePlusContinuation,boolean sceneCuts,boolean dynamicEnvironment,boolean continuousSoundtrack){
            if(identitySlots<0||maxPoseGuides<0)throw new IllegalArgumentException("Invalid native capability count");
            this.identitySlots=identitySlots;this.maxPoseGuides=maxPoseGuides;
            this.videoFrameIndexedGuides=videoFrameIndexedGuides;this.referencePlusContinuation=referencePlusContinuation;
            this.sceneCuts=sceneCuts;this.dynamicEnvironment=dynamicEnvironment;this.continuousSoundtrack=continuousSoundtrack;
        }
    }

    public static final class Guide {
        public final int frame,globalFrame;
        public final File image,environment;
        public final List<String> actorIds;
        Guide(DirectorShotBundle.Pose pose,File image,File environment){
            frame=pose.localFrame;globalFrame=pose.globalFrame;
            this.image=image;this.environment=environment;
            List<String> ids=new ArrayList<>();for(DirectorShotBundle.Actor a:pose.actors)ids.add(a.id);
            actorIds=Collections.unmodifiableList(ids);
        }
    }
    public static final class Phase {
        public final int number,firstFrame,frames,appendFromFrame;
        public final DirectorShotBundle.Handoff handoff;
        public final boolean replacePreviousBoundary;
        public final String localPrompt;
        public final Map<String,File> identityReferences;
        public final Map<String,String> subjectSlots;
        public final List<Guide> guides,nativeGuides;
        public final File soundtrack;
        public final long soundtrackOffsetMs;
        Phase(DirectorShotBundle.Shot shot,String prompt,Map<String,File> refs,Map<String,String> slots,List<Guide> guides,File soundtrack){
            number=shot.number;firstFrame=shot.firstFrame;frames=shot.frames;
            handoff=shot.handoff;
            // The exported timeline uses a shared boundary even across a cut. A verified cut-capable
            // writer must replace the boundary at a cut, not append an extra duplicated frame.
            appendFromFrame=number==1?0:1;
            replacePreviousBoundary=handoff==DirectorShotBundle.Handoff.NEW_SCENE;
            localPrompt=prompt;
            identityReferences=Collections.unmodifiableMap(new LinkedHashMap<>(refs));
            subjectSlots=Collections.unmodifiableMap(new LinkedHashMap<>(slots));
            this.guides=Collections.unmodifiableList(new ArrayList<>(guides));
            // ABI114 forbids another frame-0 timed guide when the accepted previous frame is supplied.
            // Keep that Director boundary for validation, and send every OTHER saved pose separately.
            nativeGuides=Collections.unmodifiableList(new ArrayList<>(
                shot.handoff==DirectorShotBundle.Handoff.PREVIOUS_END?guides.subList(1,guides.size()):guides));
            this.soundtrack=soundtrack;soundtrackOffsetMs=shot.soundtrackOffsetMs();
        }
    }
    public static final class Plan {
        public final List<Phase> phases;
        public final int frames,fps;
        public final long requiredSoundtrackMs;
        public final String fingerprint;
        public final File soundtrack;
        Plan(List<Phase> phases,int frames,int fps,File soundtrack,String fingerprint){
            this.phases=Collections.unmodifiableList(new ArrayList<>(phases));this.frames=frames;this.fps=fps;this.soundtrack=soundtrack;
            requiredSoundtrackMs=(frames*1000L+fps-1)/fps;this.fingerprint=fingerprint;
        }
    }

    /** Needs an explicitly selected fallback identity image only if Director did not supply one. */
    public static Plan bind(DirectorShotBundle bundle,File extracted,List<String> localPrompts,int frames,int fps,
                            Map<String,File> fallbackIdentity,long soundtrackDurationMs,Capabilities caps)throws IOException{
        if(bundle==null||extracted==null||!extracted.isDirectory())throw error("Director assets are not materialized");
        if(frames!=DirectorShotBundle.PART_FRAMES||fps!=DirectorShotBundle.FPS)throw error("Shot duration/fps differs from exported pose timeline; re-export or explicitly retime the project");
        if(localPrompts.size()!=bundle.shots.size())throw error("Automatic phaser count differs from Director shot count");
        if(!bundle.missingGuides.isEmpty())throw error("Missing rendered guide images: "+bundle.missingGuides+"; generate guides in Director before enabling full-pose mode");
        if(!caps.videoFrameIndexedGuides)throw error("Installed H3 backend has not established video-frame indexed pose conditioning");
        File score=resolve(extracted,bundle.soundtrack);
        if(score!=null&&!caps.continuousSoundtrack)throw error("Continuous soundtrack input is not established");
        if(score!=null&&soundtrackDurationMs<(bundle.frames*1000L+fps-1)/fps)
            throw error("Selected soundtrack is shorter than the Director timeline or its duration is not verified");
        Map<String,String> slots=new LinkedHashMap<>();
        Map<String,File> refs=new LinkedHashMap<>();
        Map<String,String> actorNames=new LinkedHashMap<>();
        for(DirectorShotBundle.Shot shot:bundle.shots){
            for(DirectorShotBundle.Pose pose:shot.poses){
                for(DirectorShotBundle.Actor actor:pose.actors){
                    if(!slots.containsKey(actor.id)){
                        int next=slots.size();
                        if(next>=caps.identitySlots)throw error("Native identity slots cannot bind all distinct actors; actor "+actor.name+" requires a new slot");
                        slots.put(actor.id,next==0?"reference":next==1?"reference_character_2":"reference_character_"+(next+1));
                        actorNames.put(actor.id,actor.name);
                    }
                    File image=resolve(extracted,actor.reference);
                    
                    if(image!=null){
                        if(!image.isFile())throw error("Missing identity image for "+actor.name);
                        image=image.getCanonicalFile();
                        File previous=refs.get(actor.id);
                        if(previous!=null&&!previous.equals(image))throw error("Conflicting character references for "+actor.name+"; resolve identity before dispatch");
                        refs.put(actor.id,image);
                    }
                }
            }
        }
        for(String id:slots.keySet())if(!refs.containsKey(id)){
            File selected=fallbackIdentity.get(id);
            if(selected==null||!selected.isFile())throw error("Assign a character reference in Director or Nightmare Mobile for "+actorNames.get(id));
            refs.put(id,selected.getCanonicalFile());
        }
        List<Phase> phases=new ArrayList<>();
        for(int i=0;i<bundle.shots.size();i++){
            DirectorShotBundle.Shot shot=bundle.shots.get(i);
            String prompt=localPrompts.get(i);
            if(prompt==null||!LOCAL_SHOT.matcher(prompt).find()
                ||!prompt.contains(shot.action.trim().replace('[','(').replace(']',')')))
                throw error("Phaser prompt does not match Shot "+shot.number);
            if(shot.handoff==DirectorShotBundle.Handoff.NEW_SCENE&&!caps.sceneCuts)
                throw error("Scene cuts not supported by the active native/video join path: Shot "+shot.number);
            if(shot.handoff==DirectorShotBundle.Handoff.PREVIOUS_END&&!caps.referencePlusContinuation)
                throw error("Reference plus previous-frame continuation not verified: Shot "+shot.number);
            int sent=shot.poses.size()-(shot.handoff==DirectorShotBundle.Handoff.PREVIOUS_END?1:0);
            if(sent>caps.maxPoseGuides)
                throw error("Shot "+shot.number+" needs "+sent+" timed pose guides; native limit "+caps.maxPoseGuides+". Split this shot or remove a pose explicitly.");
            Set<String> environments=new HashSet<>();
            Set<String> active=new LinkedHashSet<>();
            List<Guide> guides=new ArrayList<>();
            for(DirectorShotBundle.Pose p:shot.poses){
                environments.add(p.environment);
                if(environments.size()>1&&!caps.dynamicEnvironment)throw error("Changing background within Shot "+shot.number+" is unsupported");
                for(DirectorShotBundle.Actor actor:p.actors)active.add(actor.id);
                guides.add(new Guide(p,resolve(extracted,p.image),resolve(extracted,p.environment)));
            }
            Map<String,File> phaseRefs=new LinkedHashMap<>();
            Map<String,String> phaseSlots=new LinkedHashMap<>();
            for(String actor:active){
                phaseRefs.put(slots.get(actor),refs.get(actor));
                phaseSlots.put(actor,slots.get(actor));
            }
            phases.add(new Phase(shot,prompt,phaseRefs,phaseSlots,guides,score));
        }
        return new Plan(phases,bundle.frames,fps,score,bundle.fingerprint);
    }
    /** Exact ABI 114 transport ceiling from the staged H3 Android/native checks. */
    public static long abi114GuidePixels(Phase phase,int width,int height,long independentReferencePixels,boolean motionContext)throws IOException{
        if(width<32||width>1024||height<32||height>1024||independentReferencePixels<=0)throw error("Invalid ABI114 dimensions or reference budget");
        int history=motionContext&&phase.handoff==DirectorShotBundle.Handoff.PREVIOUS_END?2:0;
        int count=phase.nativeGuides.size()+history;
        if(count>4)throw error("Shot "+phase.number+" exceeds ABI114 four-guide capacity (including "+history+" history frames)");
        long pixels=independentReferencePixels+count*width*(long)height;
        if(pixels>2L*1024*1024)throw error("Combined H3 references and guides exceed ABI114 pixel budget");
        return pixels;
    }
    private static File resolve(File root,String entry)throws IOException{
        if(entry.isEmpty())return null;
        File file=new File(root,entry).getCanonicalFile();
        if(!file.getPath().startsWith(root.getCanonicalPath()+File.separator)||!file.isFile())throw error("Missing materialized asset "+entry);
        return file;
    }
    private static IOException error(String message){return new IOException("Director binding: "+message);}
}
