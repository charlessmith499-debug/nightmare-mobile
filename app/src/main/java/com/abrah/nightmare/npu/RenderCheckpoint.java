package com.abrah.nightmare.npu;

import java.io.*;
import java.nio.*;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.Arrays;

/** One atomic commit for RGB, PCM and the ordered list of accepted shot boundaries. */
public final class RenderCheckpoint {
    private static void check(boolean ok,String why)throws IOException{
        if(!ok) throw new IOException("Checkpoint: "+why+". Existing data retained.");
    }
    private static String text(File file)throws IOException{
        check(file.isFile() && file.length()<=262144,"missing or oversized "+file);
        return new String(Files.readAllBytes(file.toPath()),StandardCharsets.UTF_8).trim();
    }
    private static void syncDir(File dir)throws IOException{
        try(FileChannel channel=FileChannel.open(dir.toPath(),StandardOpenOption.READ)){
            channel.force(true);
        }
    }
    private static void replace(File next,File target)throws IOException{
        Files.move(next.toPath(),target.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
        syncDir(target.getParentFile());
    }
    public static void atomic(File target,String value)throws IOException{
        File next=File.createTempFile("pending-", ".tmp",target.getParentFile());
        try(FileOutputStream out=new FileOutputStream(next)){
            out.write(value.getBytes(StandardCharsets.UTF_8));
            out.getFD().sync();
        }
        replace(next,target);
    }
    public static File folder(File root,File old,String key)throws IOException{
        check(key.matches("[a-fA-F0-9]{16}"),"invalid workflow key");
        File dest=new File(root,"h3-parts/"+key);
        check(dest.isDirectory()||dest.mkdirs(),"cannot create "+dest);
        syncDir(root);
        syncDir(dest.getParentFile());
        String stem="wan_"+key;
        File[] group=old.listFiles();
        check(group!=null,"cannot inspect legacy directory "+old);
        // A 700 marker can survive even if migration of the raw file did not.
        for(int pass=0;pass<2;pass++) for(File f:group){
            String name=f.getName();
            if(!name.startsWith(stem))continue;
            String suffix=name.substring(stem.length());
            if(pass==0?!suffix.matches("[.](nmv|audio|audio[.]fmt|nmv[.]recovered-[0-9]+)"):!suffix.equals(".parts"))continue;
            File target=new File(dest,name);
            if(target.exists())continue;
            Files.move(f.toPath(),target.toPath(),StandardCopyOption.ATOMIC_MOVE);
            syncDir(dest);
            syncDir(old);
        }
        return dest;
    }
    static long samples(String fmt)throws IOException{
        if(fmt.equals("-"))return 0;
        String[] v=fmt.split(" ");
        check(v.length==3,"PCM format needs rate, channels and sample count");
        try{
            int rate=Integer.parseInt(v[0]),channels=Integer.parseInt(v[1]);
            long count=Long.parseLong(v[2]);
            check(rate>0&&channels>0&&channels<=8&&count>=0,"invalid PCM format "+fmt);
            return Math.multiplyExact(count,channels*4L);
        }catch(RuntimeException e){throw new IOException("Invalid PCM numbers: "+fmt,e);}
    }
    private static String sound(File pcm,File fmt)throws IOException{
        String info=fmt.exists()?text(fmt):"-";
        long bytes=samples(info);
        check(bytes==pcm.length(),"PCM expected "+bytes+" bytes, found "+pcm.length());
        if(bytes>0)try(RandomAccessFile audio=new RandomAccessFile(pcm,"rw")){audio.getFD().sync();}
        return info;
    }
    private static String record(int done,int total,long seed,String info){
        return done+" "+total+"\n700 "+seed+"\n"+info;
    }
    public static void commit(File marker,int done,int total,File pcm,File fmt,long seed)throws IOException{
        atomic(marker,record(done,total,seed,sound(pcm,fmt)));
    }
    private static String digest(File file,long start,long end)throws IOException{
        if(start==end)return "-";
        check(end>start && file.isFile() && file.length()>=end,"invalid byte range "+start+".."+end+" in "+file);
        MessageDigest md;
        try{md=MessageDigest.getInstance("SHA-256");}catch(NoSuchAlgorithmException e){throw new IOException(e);}
        try(RandomAccessFile in=new RandomAccessFile(file,"r")){
            in.seek(start);
            byte[] buf=new byte[262144];
            while(start<end){
                int n=(int)Math.min(buf.length,end-start);
                in.readFully(buf,0,n);
                md.update(buf,0,n);
                start+=n;
            }
        }
        return java.util.Base64.getEncoder().encodeToString(md.digest());
    }
    // Caller has synced the appended frames. Keep the previous commit until both streams are durable.
    public static void save(File marker,File raw,int done,int total,File pcm,File fmt,long seed,int frames,long stride)throws IOException{
        String info=sound(pcm,fmt);
        String previous=marker.exists()?text(marker):"";
        String[] lines=previous.split("\n",4);
        int before=done==1?0:total-frames+1;
        check(done==1?previous.isEmpty():lines.length>=3 && lines[0].equals((done-1)+" "+before)
                && lines[1].equals("700 "+seed),"shot "+done+" does not follow the committed sequence");
        long from=done==1?0:samples(lines[2]);
        check(raw.length()==20+stride*total,"RGB size at shot "+done+" is "+raw.length()+", expected "+(20+stride*total));
        String row=done+"|"+info+"|"+digest(raw,20+stride*before,raw.length())+"|"+digest(pcm,from,pcm.length());
        atomic(marker,record(done,total,seed,info)+"\n"+(lines.length==4?lines[3]+"\n":"")+row);
    }
    // Keep the entire original inode before switching to a shorter working copy.
    private static void prefix(File f,long bytes)throws IOException{
        if(f.length()==bytes)return;
        check(f.length()>bytes,"short "+f);
        File dir=f.getParentFile();
        check(dir.getUsableSpace()>bytes,"need "+bytes+" free bytes to preserve "+f);
        File staged=File.createTempFile("prefix-", ".tmp",dir);
        try(FileInputStream in=new FileInputStream(f);FileOutputStream out=new FileOutputStream(staged)){
            byte[] buf=new byte[262144];
            for(long left=bytes;left>0;){
                int n=in.read(buf,0,(int)Math.min(left,buf.length));
                if(n<=0)throw new EOFException(f.toString());
                out.write(buf,0,n);
                left-=n;
            }
            out.getFD().sync();
        }
        Files.createLink(new File(dir,f.getName()+".original-"+staged.getName()).toPath(),f.toPath());
        syncDir(dir);
        replace(staged,f);
    }
    public static void archive(File directory)throws IOException{
        File target=new File(directory.getParentFile(),directory.getName()+"-finished-"+System.nanoTime());
        check(!target.exists(),"archive collision "+target);
        Files.move(directory.toPath(),target.toPath(),StandardCopyOption.ATOMIC_MOVE);
        syncDir(target.getParentFile());
    }
    private static int headerCount(File raw,int w,int h,int fps)throws IOException{
        byte[] data=new byte[20];
        try(DataInputStream in=new DataInputStream(new FileInputStream(raw))){in.readFully(data);}
        if(Arrays.equals(data,new byte[20]))return 0; // preview not yet written
        ByteBuffer b=ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
        check(b.getInt()==0x31564d4e,"invalid NMV1 magic in "+raw);
        check(b.getInt()==w && b.getInt()==h,"NMV dimensions differ from "+w+"x"+h);
        int count=b.getInt();
        check(b.getInt()==fps,"NMV frame rate differs from "+fps);
        check(count>0,"invalid NMV count "+count);
        return count;
    }
    private static int number(String s,String component)throws IOException{
        try{return Integer.parseInt(s);}catch(NumberFormatException e){throw new IOException("Invalid "+component+": "+s,e);}
    }
    public static int[] restore(File marker,File raw,File pcm,File fmt,int parts,int frames,long stride,int header,long seed)throws IOException{
        return restore(marker,raw,pcm,fmt,parts,frames,stride,header,seed,0,0,0,false);
    }
    public static int[] restore(File marker,File raw,File pcm,File fmt,int parts,int frames,long stride,int header,long seed,
                                int w,int h,int fps,boolean external)throws IOException{
        check(frames>1 && stride>0 && header==20,"invalid workflow frame layout");
        boolean marked=marker.exists() && marker.length()!=0;
        if(!marked && !marker.exists() && !pcm.exists() && !fmt.exists() && (!raw.exists()||raw.isFile()&&raw.length()==0))return null;
        String[] lines=marked?text(marker).split("\n"):new String[0];
        int done=0,total=0;
        if(marked){
            check(lines.length==1||lines.length>=3,"missing audio boundary in "+marker);
            String[] progress=lines[0].split(" ");
            check(progress.length==2,"invalid shot/frame pair in "+marker);
            done=number(progress[0],"shot index");
            total=number(progress[1],"frame count");
            check(done>=1&&done<=parts&&total==1L+done*(frames-1L),"inconsistent progress "+lines[0]+" for "+parts+" shots of "+frames);
            if(lines.length>=3)check(lines[1].equals("700 "+seed),"seed mismatch for "+marker);
        }
        long expected=header+stride*total;
        check(raw.isFile(),(raw.exists()?"not a regular file ":"missing RGB file ")+raw+" expected "+expected+" bytes");
        check(raw.length()>=header,"short NMV header: "+raw.length()+" bytes, expected "+expected);
        int count=w==0?0:headerCount(raw,w,h,fps);
        if(!marked && !marker.exists() && w!=0 && count==0 && raw.length()==header && !pcm.exists() && !fmt.exists())return null;
        check(count==0||count>1&&(count-1)%(frames-1)==0&&(count-1)/(frames-1)<=parts,"NMV frame count outside shot sequence: "+count);
        if(!marked){
            check(count>1 && raw.length()>=header+stride*count,"missing progress and no complete NMV preview boundary");
            check(external && !pcm.exists() && !fmt.exists(),"missing progress: cannot establish generated PCM boundary");
            total=count;
            done=(count-1)/(frames-1);
        }
        String info=lines.length>=3?lines[2]:(fmt.exists()?text(fmt):"-");
        long audio=samples(info);
        check(!external||info.equals("-"),"unexpected generated PCM with source soundtrack");
        if(lines.length<3)check(audio==pcm.length(),"legacy PCM size "+pcm.length()+" expected "+audio);
        int original=done;
        StringBuilder history=new StringBuilder();
        if(lines.length>3){
            int first=number(lines[3].split("[|]")[0],"first journal shot");
            check(first>=1&&first+lines.length-4==done,"journal does not cover committed shots");
            long start=header; // first record covers the entire migrated prefix
            long offset=0;
            for(int i=3;i<lines.length;i++){
                String[] row=lines[i].split("[|]",-1);
                int shot=first+i-3;
                check(row.length==4&&row[0].equals(""+shot),"journal gap at shot "+shot);
                long end=header+stride*(1L+shot*(frames-1L)),next=samples(row[1]);
                String problem=end>raw.length()?"short RGB":next>pcm.length()?"short PCM":
                    !digest(raw,start,end).equals(row[2])?"RGB checksum mismatch":
                    !digest(pcm,offset,next).equals(row[3])?"PCM checksum mismatch":null;
                if(problem!=null){
                    System.err.println("Checkpoint: "+problem+" at shot "+shot+" in "+marker);
                    check(i>3,problem+" at shot "+shot+" expected RGB "+end+" found "+raw.length()+" PCM "+next+" found "+pcm.length());
                    done=shot-1;
                    info=lines[i-1].split("[|]")[1];
                    break;
                }
                history.append("\n").append(lines[i]);
                start=end;
                offset=next;
                if(shot==original)check(row[1].equals(info),"journal PCM boundary mismatch");
            }
        }else if(raw.length()<expected){
            long have=((raw.length()-header)/stride-1)/(frames-1);
            check(have>=1 && info.equals("-") && pcm.length()==0,"short RGB "+raw+" expected "+expected+" found "+raw.length()+"; no complete synchronized prefix");
            done=(int)have;
        }
        total=1+done*(frames-1);
        long bytes=header+stride*total;
        audio=samples(info);
        check(pcm.length()>=audio,"short PCM expected "+audio+" found "+pcm.length());
        if(done!=original)System.err.println("Checkpoint rollback at shot "+(done+1)+" RGB expected "+expected+" found "+raw.length()+" PCM found "+pcm.length());
        if(lines.length<=3 && w!=0){
            history.append("\n").append(done).append("|").append(info).append("|")
                .append(digest(raw,header,bytes)).append("|").append(digest(pcm,0,audio));
        }
        String value=record(done,total,seed,info)+history;
        if(!marked || !text(marker).equals(value)){
            if(marker.exists())atomic(new File(marker.getPath()+".prior-"+System.nanoTime()),text(marker));
            atomic(marker,value);
        }
        prefix(raw,bytes);
        prefix(pcm,audio);
        if(!info.equals("-"))atomic(fmt,info);
        else if(fmt.exists())Files.move(fmt.toPath(),new File(fmt.getPath()+".prior-"+System.nanoTime()).toPath());
        if(w!=0)atomic(new File(raw.getParentFile(),"restored"),"verified through shot "+done);
        return new int[]{done,total};
    }
    /** Only the same workflow's cumulative previews are eligible. Never count loose part files. */
    public static int missingProgress(File marker,File raw,int parts,int frames,long seed)throws IOException{
        if(raw.exists()||!marker.isFile())return 0;
        String[] lines=text(marker).split("\n");
        check(lines.length==1||lines.length>=3,"incomplete missing-video marker");
        String[] pair=lines[0].split(" ");
        check(pair.length==2,"invalid missing-video progress");
        int done=number(pair[0],"shot index");
        check(done>=1 && done<=parts && number(pair[1],"frame count")==1L+done*(frames-1L),"inconsistent missing-video progress");
        if(lines.length>=3)check(lines[1].equals("700 "+seed),"missing-video seed mismatch");
        return done;
    }
    public static void verifyTimes(long[] times,int count,int fps)throws IOException{
        check(times.length==count && fps>0,"preview frame count "+times.length+" expected "+count);
        Arrays.sort(times);
        for(int i=0;i<count;i++)
            check(Math.abs(times[i]-i*1000000L/fps)<=1000,"preview timing mismatch at frame "+i);
    }
    public static void installPreview(File marker,File raw,File staged,File preview,int done,int frames,
                                       long seed,int w,int h,int fps,int parts)throws IOException{
        int limit=missingProgress(marker,raw,parts,frames,seed);
        int count=1+done*(frames-1);
        check(done>=1 && done<=limit,"preview beyond marker");
        String stem=raw.getName().replace(".nmv","");
        check(stem.matches("wan_[a-f0-9]{16}") && marker.getName().equals(stem+".parts") &&
              preview.getName().equals("parts_"+stem.substring(4)+"_"+(done-1)+".mp4"),"preview workflow or shot mismatch");
        check(staged.length()==20L+3L*w*h*count && headerCount(staged,w,h,fps)==count,"decoded preview dimensions or length");
        String old=text(marker);
        String[] lines=old.split("\n");
        check(lines.length==1||lines[2].equals("-"),"cannot replace generated PCM with a preview");
        File dir=marker.getParentFile();
        // Retain both inputs before a subsequent preview encoder can remove the previous preview.
        File backup=Files.createTempDirectory(dir.toPath(),"preview-source-").toFile();
        atomic(new File(backup,marker.getName()),old);
        File saved=new File(backup,preview.getName());
        Files.copy(preview.toPath(),saved.toPath());
        try(RandomAccessFile f=new RandomAccessFile(saved,"rw")){f.getFD().sync();}
        check(saved.length()==preview.length() && saved.length()>0,"preview backup incomplete");
        syncDir(backup);
        syncDir(dir);
        check(!raw.exists() && text(marker).equals(old),"checkpoint changed during decoding");
        // The source was lossy. Never reuse the absent raw file's checksums.
        // Commit the new boundary only after an entire decoded stream is durable.
        try(RandomAccessFile f=new RandomAccessFile(staged,"rw")){f.getFD().sync();}
        if(lines.length>3)atomic(marker,record(limit,1+limit*(frames-1),seed,"-"));
        Files.move(staged.toPath(),raw.toPath(),StandardCopyOption.ATOMIC_MOVE);
        syncDir(dir);
        atomic(marker,record(done,count,seed,"-"));
    }
    public static boolean recoverBackup(File marker,File raw,int done,int frames,int w,int h,int fps)throws IOException{
        File[] backups=raw.getParentFile().listFiles(f->f.getName().startsWith(raw.getName()+".original-"));
        if(backups==null||backups.length==0)return false;
        long size=20L+3L*w*h*(1L+done*(frames-1L));
        String[] lines=text(marker).split("\n");
        for(File b:backups){
            if(!b.isFile() || b.length()<size)continue;
            int count;
            try{count=headerCount(b,w,h,fps);}catch(IOException e){continue;}
            if(lines.length<=3 && (count!=1+done*(frames-1)||backups.length!=1))continue;
            long start=20;
            boolean valid=true;
            for(int i=3;i<lines.length;i++){
                String[] row=lines[i].split("[|]",-1);
                if(row.length!=4){valid=false;break;}
                int shot=number(row[0],"backup shot");
                long end=20L+3L*w*h*(1L+shot*(frames-1L));
                if(end>size||end<=start||!digest(b,start,end).equals(row[2])){valid=false;break;}
                start=end;
            }
            if(!valid || lines.length>3 && start!=size)continue;
            check(raw.getParentFile().getUsableSpace()>size,"need "+size+" bytes to recover saved RGB");
            File staged=File.createTempFile("prefix-", ".tmp",raw.getParentFile());
            try(FileInputStream in=new FileInputStream(b);FileOutputStream out=new FileOutputStream(staged)){
                byte[] buf=new byte[262144];
                for(long left=size;left>0;){
                    int n=in.read(buf,0,(int)Math.min(left,buf.length));
                    if(n<=0)throw new EOFException(b.toString());
                    out.write(buf,0,n);
                    left-=n;
                }
                out.getFD().sync();
            }
            check(!raw.exists(),"RGB appeared during backup scan");
            Files.move(staged.toPath(),raw.toPath(),StandardCopyOption.ATOMIC_MOVE);
            syncDir(raw.getParentFile());
            return true;
        }
        return false;
    }
}
