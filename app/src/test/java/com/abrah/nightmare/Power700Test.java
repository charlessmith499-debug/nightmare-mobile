package com.abrah.nightmare;

import com.abrah.nightmare.npu.RenderCheckpoint;
import org.junit.Test;
import org.junit.Rule;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;
import java.io.*;
import java.nio.file.Files;

public class Power700Test {
    @Rule public TemporaryFolder tmp=new TemporaryFolder();

    @Test public void independentPausesSurviveCycles(){
        boolean held=false;
        for(int cycle=0;cycle<10;cycle++){
            for(int p:new int[]{10,9,-1,14,80,95,99}){
                held=Recharge.held(held,true,p,10,100);
                assertTrue(held);
            }
            held=Recharge.held(held,true,100,10,100);
            assertFalse(held);
            assertTrue(Recharge.blocked(held,true,false));
            assertTrue(Recharge.blocked(held,false,true));
            assertFalse(Recharge.blocked(held,false,false));
        }
        assertTrue(Recharge.held(true,true,79,15,80));
        assertFalse(Recharge.held(true,true,80,15,80));
        assertFalse(Recharge.held(true,false,5,10,100));
        assertThrows(IllegalArgumentException.class,()->Recharge.held(true,true,5,10,10));
    }
    private static void length(File f,long n)throws Exception{
        try(RandomAccessFile a=new RandomAccessFile(f,"rw")){a.setLength(n);a.getFD().sync();}
    }
    @Test public void adopt699ThenRestartAfterEveryPartAndEncode() throws Exception {
        File old=tmp.newFolder(),root=tmp.newFolder();
        String key="0123456789abcdef",name="wan_"+key;
        File raw=new File(old,name+".nmv");
        length(raw,20+56*3);
        Files.write(new File(old,name+".parts").toPath(),"1 56".getBytes());
        Files.write(new File(old,name+".nmv.recovered-0").toPath(),new byte[]{42});
        File dir=RenderCheckpoint.folder(root,old,key);
        assertTrue(new File(dir,name+".nmv.recovered-0").exists());
        File m=new File(dir,name+".parts"),r=new File(dir,name+".nmv");
        File a=new File(dir,name+".audio"),f=new File(dir,name+".audio.fmt");
        for(int i=1;i<=85;i++){
            int frames=55*i+1;
            if(i>1){
                length(r,20+frames*3);
                RenderCheckpoint.commit(m,i,frames,a,f,123);
            }
            length(r,r.length()+11);
            assertArrayEquals(new int[]{i,frames},RenderCheckpoint.restore(m,r,a,f,85,56,3,20,123));
            assertEquals(20+frames*3,r.length());
        }
        assertEquals(20+4676*3,r.length());
        assertThrows(IOException.class,()->RenderCheckpoint.restore(m,r,a,f,85,56,3,20,124));
        length(r,100);
        assertThrows(IOException.class,()->RenderCheckpoint.restore(m,r,a,f,85,56,3,20,123));
        assertTrue(m.isFile());assertEquals(100,r.length());
    }
    @Test public void dropOnlyUncommittedAudioAndFrames()throws Exception{
        File m=tmp.newFile(),r=tmp.newFile(),a=tmp.newFile(),f=tmp.newFile();
        length(r,20+56*3);length(a,80);Files.write(f.toPath(),"24000 2 10".getBytes());
        RenderCheckpoint.commit(m,1,56,a,f,17);
        length(a,160);length(r,20+111*3);Files.write(f.toPath(),"24000 2 20".getBytes());
        assertArrayEquals(new int[]{1,56},RenderCheckpoint.restore(m,r,a,f,85,56,3,20,17));
        assertEquals(80,a.length());assertEquals(188,r.length());
        assertEquals("24000 2 10",new String(Files.readAllBytes(f.toPath())));
        assertThrows(IOException.class,()->RenderCheckpoint.restore(m,r,a,f,85,39,3,20,17));
        Files.write(m.toPath(),"corrupt".getBytes());
        assertThrows(IOException.class,()->RenderCheckpoint.restore(m,r,a,f,85,56,3,20,17));
        assertEquals(188,r.length());
    }
    private final String key="0123456789abcdef",stem="wan_"+key;
    private File dir,m,r,a,f;
    private void init() throws Exception{
        dir=tmp.newFolder();
        m=new File(dir,stem+".parts");r=new File(dir,stem+".nmv");
        a=new File(dir,stem+".audio");f=new File(dir,stem+".audio.fmt");
    }
    private int[] load(boolean score)throws Exception{
        return RenderCheckpoint.restore(m,r,a,f,85,56,3,20,17,1,1,24,score);
    }
    private void video(int shots)throws Exception{
        int count=1+55*shots;
        Files.write(r.toPath(),java.nio.ByteBuffer.allocate(20).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            .putInt(0x31564d4e).putInt(1).putInt(1).putInt(count).putInt(24).array());
        length(r,20+3*count);
    }
    @Test public void freshAndMissingMarker()throws Exception{
        init();assertNull(load(true));
        length(r,20);assertNull(load(true));
        video(3);
        assertThrows(IOException.class,()->load(false));
        assertArrayEquals(new int[]{3,166},load(true));
        assertArrayEquals(new int[]{3,166},load(true));
        assertThrows(IOException.class,()->RenderCheckpoint.restore(m,r,a,f,85,56,3,20,18,1,1,24,true));
        assertThrows(IOException.class,()->RenderCheckpoint.restore(m,r,a,f,85,56,3,20,17,1,1,30,true));
    }
    @Test public void splitMigrationAndShort700()throws Exception{
        init();File old=tmp.newFolder(),root=tmp.newFolder();
        File dest=RenderCheckpoint.folder(root,old,key);
        video(4);Files.move(r.toPath(),new File(old,r.getName()).toPath());
        m=new File(dest,m.getName());r=new File(dest,r.getName());
        RenderCheckpoint.commit(m,4,221,a,f,17);
        assertTrue(assertThrows(IOException.class,()->load(true)).getMessage().contains("missing RGB"));
        RenderCheckpoint.folder(root,old,key);
        length(r,20+3*166+2);
        assertArrayEquals(new int[]{3,166},load(true));
        assertEquals(1,dest.listFiles(file->file.getName().contains(".original-")&&file.length()==520).length);
        assertArrayEquals(new int[]{3,166},load(true));
    }
    @Test public void interruptedSaveAndDamagedMiddleShot()throws Exception{
        init();video(1);
        for(int i=1;i<=4;i++){
            length(r,20+3*(1+55*i));length(a,80*i);
            RenderCheckpoint.atomic(f,"24000 2 "+10*i);
            RenderCheckpoint.save(m,r,i,1+55*i,a,f,17,56,3);
            assertEquals(i,load(false)[0]);
        }
        Files.write(new File(dir,"pending-crash.tmp").toPath(),"5".getBytes());
        length(r,800);length(a,400);
        assertEquals(4,load(false)[0]);assertEquals(320,a.length());
        try(RandomAccessFile x=new RandomAccessFile(r,"rw")){x.seek(360);x.write(42);}
        assertEquals(2,load(false)[0]);assertEquals(160,a.length());
        assertEquals(2,load(false)[0]);
    }
    @Test public void migrationWithGeneratedAudio()throws Exception{
        init();video(3);length(a,240);
        RenderCheckpoint.atomic(f,"24000 2 30");RenderCheckpoint.atomic(m,"3 166");
        assertEquals(3,load(false)[0]);
        length(r,683);length(a,320);RenderCheckpoint.atomic(f,"24000 2 40");
        RenderCheckpoint.save(m,r,4,221,a,f,17,56,3);
        assertEquals(4,load(false)[0]);
        length(a,300);
        assertEquals(3,load(false)[0]);assertEquals(240,a.length());
    }
    @Test public void phoneReportAndCumulativePreview()throws Exception{
        init();
        RenderCheckpoint.atomic(m,"28 1541\n700 1234\n-");
        assertEquals(28,RenderCheckpoint.missingProgress(m,r,85,56,1234));
        assertThrows(IOException.class,()->RenderCheckpoint.missingProgress(m,r,85,56,1235));
        assertTrue(assertThrows(IOException.class,()->RenderCheckpoint.restore(m,r,a,f,85,56,921600,20,1234,640,480,24,true)).getMessage().contains("1420185620"));
        video(28);
        File staged=new File(dir,"decode.tmp");
        Files.move(r.toPath(),staged.toPath());
        File preview=new File(dir,"parts_"+key+"_27.mp4");
        Files.write(preview.toPath(),new byte[]{1,2,3});
        assertThrows(IOException.class,()->RenderCheckpoint.installPreview(m,r,staged,new File(dir,"parts_other_27.mp4"),28,56,1234,1,1,24,85));
        assertFalse(r.exists());
        RenderCheckpoint.installPreview(m,r,staged,preview,28,56,1234,1,1,24,85);
        assertArrayEquals(new int[]{28,1541},RenderCheckpoint.restore(m,r,a,f,85,56,3,20,1234,1,1,24,true));
        assertTrue(preview.exists());
        assertEquals(1,dir.listFiles(file->file.getName().startsWith("preview-source-")).length);
    }
    @Test public void frameTimeline()throws Exception{
        long[] times=new long[1541];
        for(int i=0;i<times.length;i++)times[i]=i*1000000L/24;
        RenderCheckpoint.verifyTimes(times,1541,24);
        assertThrows(IOException.class,()->RenderCheckpoint.verifyTimes(times,1542,24));
        times[520]=times[519];
        assertThrows(IOException.class,()->RenderCheckpoint.verifyTimes(times,1541,24));
    }
    @Test public void preferRawBackup()throws Exception{
        init();video(28);RenderCheckpoint.atomic(m,"28 1541");
        assertEquals(28,load(true)[0]);
        File original=new File(dir,r.getName()+".original-1");
        Files.move(r.toPath(),original.toPath());
        assertTrue(RenderCheckpoint.recoverBackup(m,r,28,56,1,1,24));
        assertEquals(28,load(true)[0]);
        assertTrue(original.exists());
    }
}
