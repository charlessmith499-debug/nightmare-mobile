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
}
