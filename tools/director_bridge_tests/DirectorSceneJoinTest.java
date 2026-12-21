package com.abrah.nightmare.npu;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;

/** CPU NMV1 test; no generated humans or native sampling. */
public final class DirectorSceneJoinTest {
    static void check(boolean ok,String why){if(!ok)throw new AssertionError(why);}
    public static void main(String[] args)throws Exception{
        DirectorShotBundle b=DirectorShotBundle.read(new File(args[0],"director_85_abi114.zip"));
        File dir=Files.createTempDirectory(new File(args[1]).toPath(),"scene-join").toFile();
        List<DirectorSceneGroups.Group> groups=DirectorSceneGroups.split(b);
        List<File> files=new ArrayList<>();
        // Distinguishable scene identity and frame index at each pixel; small frames exercise exactly the same NMV1 layout.
        for(int i=0;i<groups.size();i++){
            DirectorSceneGroups.Group g=groups.get(i);
            File f=new File(dir,"scene-"+i+".nmv");
            try(FileOutputStream out=new FileOutputStream(f)){
                out.write(DirectorSceneJoin.header(2,1,g.frames,24));
                for(int j=0;j<g.frames;j++)for(int px=0;px<2;px++)
                    out.write(new byte[]{(byte)(i+1),(byte)(j&255),(byte)(j>>>8)});
            }
            files.add(f);
        }
        File output=new File(dir,"film.nmv");
        DirectorSceneJoin.join(b,files,output,2,1,()->false);
        try(RandomAccessFile in=new RandomAccessFile(output,"r")){
            byte[] head=new byte[20];in.readFully(head);
            check(Arrays.equals(head,DirectorSceneJoin.header(2,1,4676,24)),"exact 85-shot header");
            int expectedFrames=0;
            for(int i=0;i<groups.size();i++){
                DirectorSceneGroups.Group g=groups.get(i);
                check(expectedFrames==g.firstGlobalFrame,"global cut index");
                int keep=g.frames-(i<groups.size()-1?1:0);
                for(int j=0;j<keep;j++)for(int px=0;px<2;px++){
                    check(in.readUnsignedByte()==i+1,"correct scene at cut");
                    check(in.readUnsignedByte()==(j&255)&&in.readUnsignedByte()==(j>>>8),"correct frame at cut");
                }
                expectedFrames+=keep;
            }
            check(expectedFrames==4676&&in.read()==-1,"no lost or duplicate video frames");
        }
        // Never corrupt completed input or an existing output on failure or user stop.
        byte[] prior=Files.readAllBytes(output.toPath());
        try{DirectorSceneJoin.join(b,files,output,2,1,()->false);throw new AssertionError("existing overwrite");}catch(IOException expected){}
        check(Arrays.equals(prior,Files.readAllBytes(output.toPath())),"existing film intact");
        File cancelled=new File(dir,"cancelled.nmv");
        AtomicInteger calls=new AtomicInteger();
        try{DirectorSceneJoin.join(b,files,cancelled,2,1,()->calls.incrementAndGet()>3);throw new AssertionError("no cancellation");}catch(InterruptedIOException expected){}
        check(!cancelled.exists(),"no incomplete film published");
        check(Objects.requireNonNull(dir.listFiles((d,n)->n.startsWith(".director-join-"))).length==0,"pending removed");
        try(RandomAccessFile f=new RandomAccessFile(files.get(1),"rw")){f.setLength(f.length()-1);}
        File bad=new File(dir,"bad.nmv");
        try{DirectorSceneJoin.join(b,files,bad,2,1,()->false);throw new AssertionError("truncated input accepted");}catch(IOException expected){}
        check(!bad.exists(),"bad scene does not publish");
        System.out.println("PASS 3 independent scene groups: exact 4676-frame NMV1 assembly, both new-scene frame-zero boundaries preserved, cancellation and truncated input rejected, existing output unchanged.");
    }
}
