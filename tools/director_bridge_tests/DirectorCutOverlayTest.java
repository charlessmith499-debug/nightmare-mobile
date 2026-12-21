package com.abrah.nightmare.npu;

import java.io.*;
import java.nio.file.*;
import java.util.*;

/** Pure JVM test with the REAL package-710 RenderCheckpoint implementation. */
public final class DirectorCutOverlayTest {
    static void check(boolean ok,String why){if(!ok)throw new AssertionError(why);}
    static byte[] bytes(int value){byte[] b=new byte[6];Arrays.fill(b,(byte)value);return b;}
    static int read(File raw,int frame)throws Exception{
        try(RandomAccessFile r=new RandomAccessFile(raw,"r")){r.seek(20+6L*frame);return r.readUnsignedByte();}
    }
    static void append(File raw,int frames,int value)throws Exception{
        try(RandomAccessFile r=new RandomAccessFile(raw,"rw")){
            r.seek(r.length());for(int i=0;i<frames;i++)r.write(bytes(value));r.getFD().sync();
        }
    }
    static void header(File raw,int frames)throws Exception{
        try(RandomAccessFile r=new RandomAccessFile(raw,"rw")){r.seek(0);r.write(DirectorSceneJoin.header(2,1,frames,24));r.getFD().sync();}
    }
    public static void main(String[] args)throws Exception{
        File root=Files.createTempDirectory(new File(args[0]).toPath(),"director-overlay").toFile();
        File raw=new File(root,"film.nmv"),mark=new File(root,"film.parts"),pcm=new File(root,"film.audio"),fmt=new File(root,"film.fmt");
        final int n=85,frames=56,stride=6; final long seed=12345;
        List<Integer> cuts=Arrays.asList(36,61);
        DirectorCutOverlay o=new DirectorCutOverlay(raw,stride,frames,cuts);
        Files.write(raw.toPath(),new byte[20]);
        for(int shot=1;shot<=n;shot++){
            int prior=shot==1?0:1+(shot-1)*55;
            if(cuts.contains(shot)){
                o.capture(shot,bytes(shot));
                // Simulate crash after capture but BEFORE the actual checkpoint commit.
                o=new DirectorCutOverlay(raw,stride,frames,cuts);
                o.restore();o.reconcile(shot-1);
                check(read(raw,prior-1)==shot-1,"uncommitted cut leaves old boundary");
                o.capture(shot,bytes(shot));
            }
            append(raw,shot==1?56:55,shot);
            int count=1+shot*55;header(raw,count);
            RenderCheckpoint.save(mark,raw,shot,count,pcm,fmt,seed,frames,stride);
            if(cuts.contains(shot)){
                o.apply(shot);
                check(read(raw,prior-1)==shot,"incoming owns shared boundary");
                // Simulate process death during preview (no finally), reopen cut overlay and restore.
                // Also simulate a partially written boundary; active record must restore exact bytes.
                try(RandomAccessFile r=new RandomAccessFile(raw,"rw")){r.seek(20+6L*(prior-1));r.write(99);r.getFD().sync();}
                o=new DirectorCutOverlay(raw,stride,frames,cuts);o.restore();
                check(read(raw,prior-1)==shot-1,"crash restored outgoing frame");
                int[] resumed=RenderCheckpoint.restore(mark,raw,pcm,fmt,n,frames,stride,20,seed,2,1,24,true);
                check(resumed[0]==shot&&resumed[1]==count,"real checkpoint resume keeps committed shot");
                o.reconcile(shot);check(Arrays.equals(o.incoming(shot),bytes(shot)),"exact incoming colour anchor");
            }
        }
        byte[] committed=Files.readAllBytes(raw.toPath());
        o.apply(n);
        for(int shot:cuts)check(read(raw,(shot-1)*55)==shot,"final incoming boundary");
        check(raw.length()==20+4676*6L,"exact frame count");
        o.restore();
        check(Arrays.equals(committed,Files.readAllBytes(raw.toPath())),"original full journal bytes unchanged");
        int[] resumed=RenderCheckpoint.restore(mark,raw,pcm,fmt,n,frames,stride,20,seed,2,1,24,true);
        check(resumed[0]==85&&resumed[1]==4676,"real checkpoint preserves all 85 phases");
        // Corrupt a sidecar and refuse to touch the saved film.
        File cut=new File(root,"film.nmv.director-cuts/cut-61.rgb");
        try(RandomAccessFile f=new RandomAccessFile(cut,"rw")){f.seek(f.length()-1);f.write(11);}
        try{o.apply(n);throw new AssertionError("corruption accepted");}catch(IOException good){}
        check(Arrays.equals(committed,Files.readAllBytes(raw.toPath())),"preflight failure no partial mutation");
        System.out.println("PASS actual package-710 RenderCheckpoint: 85 commits, 2 scene cuts, crash-before-commit and partial-overlay recovery, final full frame count and original journal checksums intact, corrupt sidecar refused.");
    }
}
