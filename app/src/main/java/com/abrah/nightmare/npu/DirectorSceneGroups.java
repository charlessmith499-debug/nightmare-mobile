package com.abrah.nightmare.npu;

import java.util.*;

/** Scene-cut scheduler for a future independent-run joiner. Does not call native or mutate a checkpoint. */
public final class DirectorSceneGroups {
    private DirectorSceneGroups(){}
    public static final class Group {
        public final int firstShot,lastShot,firstGlobalFrame,frames,outputNewFrames;
        public final boolean replaceBoundary;
        public final long soundtrackOffsetMs;
        public final List<DirectorShotBundle.Shot> shots;
        Group(List<DirectorShotBundle.Shot> all,int start,int end){
            firstShot=all.get(start).number;lastShot=all.get(end-1).number;
            firstGlobalFrame=all.get(start).firstFrame;
            frames=1+(end-start)*(DirectorShotBundle.PART_FRAMES-1);
            replaceBoundary=start>0;
            outputNewFrames=frames-(replaceBoundary?1:0);
            soundtrackOffsetMs=(firstGlobalFrame*1000L+DirectorShotBundle.FPS/2)/DirectorShotBundle.FPS;
            shots=Collections.unmodifiableList(new ArrayList<>(all.subList(start,end)));
        }
    }
    public static List<Group> split(DirectorShotBundle bundle){
        List<Group> out=new ArrayList<>();
        int count=bundle.shots.size(),start=0;
        for(int i=1;i<count;i++){
            if(bundle.shots.get(i).handoff==DirectorShotBundle.Handoff.NEW_SCENE){
                out.add(new Group(bundle.shots,start,i));start=i;
            }
        }
        out.add(new Group(bundle.shots,start,count));
        return Collections.unmodifiableList(out);
    }
}
