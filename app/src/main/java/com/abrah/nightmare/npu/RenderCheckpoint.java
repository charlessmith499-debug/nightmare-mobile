package com.abrah.nightmare.npu;

import java.io.*;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;

/** Private checkpoint group. The marker commits only synced RGB and PCM prefixes. */
public final class RenderCheckpoint {
    private static void require(boolean ok) throws IOException {
        if(!ok) throw new IOException("Incomplete render checkpoint. Preserved existing files. Check storage and original workflow.");
    }
    private static String text(File f)throws IOException{
        require(f.isFile()&&f.length()<=1024);
        return new String(Files.readAllBytes(f.toPath()),StandardCharsets.UTF_8).trim();
    }
    private static void atomic(File target,String value)throws IOException{
        File next=new File(target.getPath()+".new");
        try(FileOutputStream out=new FileOutputStream(next)){
            out.write(value.getBytes(StandardCharsets.UTF_8));out.getFD().sync();
        }
        Files.move(next.toPath(),target.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
    }
    // Adopt a 699 group without copying gigabytes. Marker moves last. A retry
    // after process death skips files already moved and never replaces a file.
    public static File folder(File root,File old,String key)throws IOException{
        require(key.matches("[a-fA-F0-9]{16}"));
        File dest=new File(root,"h3-parts/"+key);
        require(dest.isDirectory()||dest.mkdirs());
        String stem="wan_"+key;
        File legacy=new File(old,stem+".parts");
        if(legacy.isFile()&&!new File(dest,legacy.getName()).exists()){
            File[] group=old.listFiles();
            require(group!=null);
            for(File f:group){
                String name=f.getName();
                if(!name.startsWith(stem))continue;
                String suffix=name.substring(stem.length());
                if(!suffix.matches("[.](nmv|audio|audio[.]fmt|nmv[.]recovered-[0-9]+)"))continue;
                File target=new File(dest,name);
                require(!target.exists());
                Files.move(f.toPath(),target.toPath(),StandardCopyOption.ATOMIC_MOVE);
            }
            Files.move(legacy.toPath(),new File(dest,legacy.getName()).toPath(),StandardCopyOption.ATOMIC_MOVE);
        }
        return dest;
    }
    static long samples(String fmt)throws IOException{
        if(fmt.equals("-"))return 0;
        String[] v=fmt.split(" ");
        require(v.length==3);
        int rate=Integer.parseInt(v[0]),channels=Integer.parseInt(v[1]);
        long count=Long.parseLong(v[2]);
        require(rate>0&&channels>0&&channels<=8&&count>=0);
        return Math.multiplyExact(count,channels*4L);
    }
    public static void commit(File marker,int done,int total,File pcm,File fmt,long seed)throws IOException{
        String info=fmt.isFile()?text(fmt):"-";
        long bytes=samples(info);
        require(bytes==pcm.length());
        if(bytes>0)try(RandomAccessFile audio=new RandomAccessFile(pcm,"rw")){audio.getFD().sync();}
        atomic(marker,done+" "+total+"\n700 "+seed+"\n"+info);
    }
    public static int[] restore(File marker,File raw,File pcm,File fmt,int parts,int frames,long stride,int header,long seed)throws IOException{
        if(!marker.exists())return null;
        String[] lines=text(marker).split("\n");
        require(lines.length==1||lines.length==3);
        String[] progress=lines[0].split(" ");
        require(progress.length==2);
        int done=Integer.parseInt(progress[0]),total=Integer.parseInt(progress[1]);
        require(done>=1&&done<=parts&&frames>1&&total==1L+done*(frames-1L));
        long bytes=Math.addExact(header,Math.multiplyExact(stride,total));
        require(raw.isFile()&&raw.length()>=bytes);
        if(lines.length==3)require(lines[1].equals("700 "+seed));
        String info=lines.length==3?lines[2]:(fmt.isFile()?text(fmt):"-");
        long audio=samples(info);
        require(pcm.length()>=audio);
        if(lines.length==1)require(audio==pcm.length());
        // Upgrade a legacy checkpoint before the next append, including its audio boundary.
        if(lines.length==1)commit(marker,done,total,pcm,fmt,seed);
        if(raw.length()>bytes)try(RandomAccessFile f=new RandomAccessFile(raw,"rw")){f.setLength(bytes);}
        if(pcm.length()>audio)try(RandomAccessFile f=new RandomAccessFile(pcm,"rw")){f.setLength(audio);}
        if(!info.equals("-"))atomic(fmt,info);else Files.deleteIfExists(fmt.toPath());
        return new int[]{done,total};
    }
}
