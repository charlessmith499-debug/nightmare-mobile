package com.abrah.nightmare.npu;

import java.io.*;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.security.*;
import java.util.*;

/**
 * Scene boundary ownership without invalidating the existing append-only RGB checkpoint.
 * Each committed cut retains the original outgoing RGB frame and the independent incoming
 * frame. Only preview/final encoding sees the incoming frame at the shared boundary.
 * A synced active record precedes any in-place overlay. A restart restores the exact outgoing
 * bytes BEFORE RenderCheckpoint checks the journal. Never use this on a concurrently written raw file.
 */
public final class DirectorCutOverlay {
    private static final int MAGIC=0x44434f31; // DCO1
    private final File raw,dir,active;
    private final int stride,frames;
    private final SortedSet<Integer> cuts;
    public DirectorCutOverlay(File raw,int stride,int frames,Collection<Integer> cuts)throws IOException{
        if(stride<=0||stride>3*1024*1024||frames<2)throw new IOException("Invalid cut layout");
        this.raw=raw.getCanonicalFile();this.stride=stride;this.frames=frames;
        this.cuts=new TreeSet<>(cuts);
        for(int shot:this.cuts)if(shot<2||shot>120)throw new IOException("Invalid scene cut shot");
        dir=new File(this.raw.getParentFile(),this.raw.getName()+".director-cuts");
        if(!dir.isDirectory()&&!dir.mkdir())throw new IOException("Cannot create cut checkpoint folder");
        sync(dir.getParentFile()); active=new File(dir,"active");
    }
    private static void sync(File d)throws IOException{
        try(FileChannel ch=FileChannel.open(d.toPath(),StandardOpenOption.READ)){ch.force(true);}
    }
    private void publish(File pending,File target)throws IOException{
        Files.move(pending.toPath(),target.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
        sync(dir);
    }
    private long offset(int shot){return 20L+stride*(shot-1L)*(frames-1L);}
    private File record(int shot){return new File(dir,"cut-"+shot+".rgb");}
    private static byte[] hash(byte[] b)throws IOException{
        try{return MessageDigest.getInstance("SHA-256").digest(b);}
        catch(NoSuchAlgorithmException e){throw new IOException(e);}
    }
    private static void check(boolean ok,String why)throws IOException{if(!ok)throw new IOException("Director scene cut: "+why+". Saved render retained.");}
    private byte[] readFrame(RandomAccessFile f,int shot)throws IOException{
        check(f.length()>=offset(shot)+stride,"incomplete boundary RGB");
        byte[] b=new byte[stride];f.seek(offset(shot));f.readFully(b);return b;
    }
    public void capture(int shot,byte[] incoming)throws IOException{
        check(cuts.contains(shot)&&!active.exists()&&incoming.length==stride,"invalid capture state");
        File next=File.createTempFile("piece-",".tmp",dir);
        try {
            byte[] outgoing;
            try(RandomAccessFile f=new RandomAccessFile(raw,"r")){outgoing=readFrame(f,shot);}
            try(FileOutputStream stream=new FileOutputStream(next);DataOutputStream out=new DataOutputStream(stream)){
                out.writeInt(MAGIC);out.writeInt(shot);out.writeInt(stride);out.write(hash(outgoing));out.write(hash(incoming));
                out.write(outgoing);out.write(incoming);out.flush();stream.getFD().sync();
            }
            publish(next,record(shot));
        }finally{next.delete();}
    }
    private byte[][] pair(int shot)throws IOException{
        File p=record(shot);
        check(p.isFile()&&p.length()==76+2L*stride,"missing or truncated cut "+shot);
        try(DataInputStream in=new DataInputStream(new BufferedInputStream(new FileInputStream(p)))){
            check(in.readInt()==MAGIC&&in.readInt()==shot&&in.readInt()==stride,"cut record header");
            byte[] h1=new byte[32],h2=new byte[32],old=new byte[stride],next=new byte[stride];
            in.readFully(h1);in.readFully(h2);in.readFully(old);in.readFully(next);
            check(Arrays.equals(h1,hash(old))&&Arrays.equals(h2,hash(next)),"cut record digest");
            return new byte[][]{old,next};
        }
    }
    private void mark(List<Integer> ready)throws IOException{
        File pending=File.createTempFile("active-",".tmp",dir);
        try(FileOutputStream stream=new FileOutputStream(pending);DataOutputStream out=new DataOutputStream(stream)){
            out.writeInt(MAGIC);out.writeInt(ready.size());
            for(int shot:ready)out.writeInt(shot);
            out.flush();stream.getFD().sync();
        }
        try{publish(pending,active);}finally{pending.delete();}
    }
    /** Restore the exact original checkpoint after interrupted preview or encode. Idempotent. */
    public void restore()throws IOException{
        if(!active.exists())return;
        List<Integer> ready=new ArrayList<>();
        check(active.isFile()&&active.length()>=12&&active.length()<=488,"invalid active record length");
        try(DataInputStream in=new DataInputStream(new FileInputStream(active))){
            check(in.readInt()==MAGIC,"invalid active record");
            int count=in.readInt();check(count>0&&count<=cuts.size()&&active.length()==8+4L*count,"invalid active count");
            for(int i=0;i<count;i++){int shot=in.readInt();check(cuts.contains(shot)&&!ready.contains(shot),"invalid active shot");ready.add(shot);}
        }
        // Validate EVERY saved boundary before modifying raw. If restoration is interrupted, marker remains.
        check(raw.isFile(),"missing raw while an overlay was active");
        try(RandomAccessFile f=new RandomAccessFile(raw,"rw")){
            for(int shot:ready){pair(shot);check(f.length()>=offset(shot)+stride,"raw truncated during overlay");}
            for(int shot:ready){byte[][] p=pair(shot);f.seek(offset(shot));f.write(p[0]);}
            f.getFD().sync();
        }
        Files.delete(active.toPath());sync(dir);
    }
    /** Immutable incoming frame for restoring the exact current scene colour anchor. */
    public byte[] incoming(int shot)throws IOException { check(cuts.contains(shot),"invalid scene anchor");return pair(shot)[1]; }
    /** Apply only cuts whose corresponding shot passed the existing durable commit. */
    public void apply(int committedShots)throws IOException{
        check(!active.exists(),"restore required before applying another overlay");
        List<Integer> ready=new ArrayList<>(cuts.headSet(committedShots+1));
        if(ready.isEmpty())return;
        try(RandomAccessFile f=new RandomAccessFile(raw,"rw")){
            for(int shot:ready){byte[][] p=pair(shot);check(Arrays.equals(readFrame(f,shot),p[0]),"outgoing frame changed at shot "+shot);}
            // Active record is durable before the first write; rollback works even after a partial write.
            mark(ready);
            for(int shot:ready){byte[][] p=pair(shot);f.seek(offset(shot));f.write(p[1]);}
            f.getFD().sync();
        }
    }
    /** After ordinary checkpoint restoration, only committed sidecars may remain. */
    public void reconcile(int committedShots)throws IOException{
        check(!active.exists(),"overlay still active");
        for(int shot:cuts)if(shot<=committedShots){
            byte[][] p=pair(shot);
            try(RandomAccessFile f=new RandomAccessFile(raw,"r")){check(Arrays.equals(readFrame(f,shot),p[0]),"checkpoint cut mismatch at shot "+shot);}
        }else Files.deleteIfExists(record(shot).toPath());
        sync(dir);
    }
    public void cleanup()throws IOException{
        check(!active.exists(),"cannot clean active overlay");
        for(int shot:cuts)Files.deleteIfExists(record(shot).toPath());
        // Pending files can remain after a process death before atomic publication.
        File[] files=dir.listFiles();check(files!=null,"cannot list cut records");
        for(File f:files)if(f.getName().matches("(piece|active)-[0-9]+[.]tmp"))Files.deleteIfExists(f.toPath());
        Files.delete(dir.toPath());sync(dir.getParentFile());
    }
}
