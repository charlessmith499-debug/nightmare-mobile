package com.abrah.nightmare.npu;

import java.io.*;
import java.nio.*;
import java.nio.file.*;
import java.util.*;
import java.util.function.BooleanSupplier;

/** Streaming NMV1 assembly for independently completed Director scene groups.
 * Cut frame zero replaces the previous group's last frame, not the other way round.
 * Input group files are read-only. The entire destination is published atomically.
 * No audio per group is joined: the selected score stays on the global frame clock.
 * The Android scene runner has not yet been wired to this helper.
 */
public final class DirectorSceneJoin {
    private DirectorSceneJoin(){}
    private static final int HEADER=20;
    static byte[] header(int w,int h,int frames,int fps){
        return ByteBuffer.allocate(HEADER).order(ByteOrder.LITTLE_ENDIAN)
            .put(new byte[]{'N','M','V','1'}).putInt(w).putInt(h).putInt(frames).putInt(fps).array();
    }
    private static void validate(RandomAccessFile f,int w,int h,int frames,int fps)throws IOException{
        byte[] actual=new byte[HEADER]; f.readFully(actual);
        if(!Arrays.equals(actual,header(w,h,frames,fps)))throw new IOException("Scene NMV header differs from plan");
        if(f.length()!=HEADER+3L*w*h*frames)throw new IOException("Scene NMV payload length differs from plan");
    }
    public static void join(DirectorShotBundle project,List<File> completedGroups,File destination,int width,int height,
                            BooleanSupplier cancelled)throws IOException{
        if(width<1||height<1||width>4096||height>4096)throw new IOException("Invalid NMV dimensions");
        List<DirectorSceneGroups.Group> groups=DirectorSceneGroups.split(project);
        if(completedGroups.size()!=groups.size())throw new IOException("Not every scene is complete");
        File dest=destination.getCanonicalFile(),parent=dest.getParentFile();
        if(parent==null||!parent.isDirectory()||dest.exists())throw new IOException("Destination must be a new private file");
        Set<File> distinct=new HashSet<>();
        for(int i=0;i<groups.size();i++){
            File f=completedGroups.get(i).getCanonicalFile();
            if(f.equals(dest)||!distinct.add(f))throw new IOException("Duplicate or aliased scene input");
            try(RandomAccessFile r=new RandomAccessFile(f,"r")){validate(r,width,height,groups.get(i).frames,DirectorShotBundle.FPS);}
        }
        int frames=0;
        byte[] buf=new byte[256*1024];
        File pending=File.createTempFile(".director-join-", ".nmv",parent);
        boolean committed=false;
        try {
            try(RandomAccessFile out=new RandomAccessFile(pending,"rw")){
                out.write(header(width,height,project.frames,DirectorShotBundle.FPS));
                for(int i=0;i<groups.size();i++){
                    if(cancelled.getAsBoolean())throw new InterruptedIOException("Scene join cancelled");
                    DirectorSceneGroups.Group g=groups.get(i);
                    if(g.firstGlobalFrame!=frames)throw new IOException("Scene frame timing differs from global plan");
                    int keep=g.frames-(i<groups.size()-1?1:0);
                    // A cut's outgoing boundary is discarded; the next scene's own first frame occupies that index.
                    try(RandomAccessFile in=new RandomAccessFile(completedGroups.get(i),"r")){
                        validate(in,width,height,g.frames,DirectorShotBundle.FPS);
                        long left=keep*3L*width*height;
                        while(left>0){
                            if(cancelled.getAsBoolean())throw new InterruptedIOException("Scene join cancelled");
                            int n=(int)Math.min(left,buf.length);
                            in.readFully(buf,0,n);out.write(buf,0,n);left-=n;
                        }
                    }
                    frames+=keep;
                }
                if(frames!=project.frames||out.length()!=HEADER+3L*width*height*frames)
                    throw new IOException("Joined frame count differs from Director shot calendar");
                out.getFD().sync();
            }
            if(cancelled.getAsBoolean())throw new InterruptedIOException("Scene join cancelled");
            if(dest.exists())throw new IOException("Destination already exists");
            Files.move(pending.toPath(),dest.toPath(),StandardCopyOption.ATOMIC_MOVE);
            committed=true;
        } finally { if(!committed)pending.delete(); }
    }
}
