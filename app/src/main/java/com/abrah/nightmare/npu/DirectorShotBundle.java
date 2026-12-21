package com.abrah.nightmare.npu;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.charset.*;
import java.security.*;
import java.util.*;
import java.util.regex.*;
import java.util.zip.*;

/**
 * Reader for Director.ShotGuides.1, independent of the older shared-reference ZIP.
 * A key's frame is a VIDEO frame (not a guessed latent index). A future native
 * binding must use the backend's verified frame-index convention.
 * Import does not execute a workflow or start a render.
 */
public final class DirectorShotBundle {
    public static final String PROFILE="Director.ShotGuides.1";
    public static final int FPS=24, PART_FRAMES=56, MAX_SHOTS=120;
    private static final long MAX_ASSET=200_000_000L, MAX_ASSETS_TOTAL=1_000_000_000L;
    private static final int MAX_JSON=48*1024*1024, MAX_PROMPT=1024*1024;
    private static final String MANIFEST="Metadata/manifest.json", EDIT_SCENE="Metadata/scene.json",
        TIMELINE="Workflow/timeline.json", PROMPT="Workflow/prompt.txt", GRAPH="Workflow/shot.json";
    private static final Pattern ASSET=Pattern.compile("Assets/([0-9a-f]{64})\\.(png|wav|mp3|glb)");
    private static final Pattern MARK=Pattern.compile("(?m)^[ \\t]*\\[Shot ([1-9][0-9]*)\\][ \\t]*");
    private static final Pattern VISUAL=Pattern.compile("(?m)^[ \\t]*(?:detailed_description|integrated_multimodal_description):[ \\t]*");
    private static final Pattern SECTION=Pattern.compile("(?m)^[ \\t]*(?:subject_definitions|summary|retention_analysis|detailed_description|integrated_multimodal_description|overall_soundscape|non_diegetic_music):[ \\t]*");

    public enum Handoff { FIRST, PREVIOUS_END, NEW_SCENE }

    public static final class Actor {
        public final String id,name,reference;
        Actor(String id,String name,String reference){this.id=id;this.name=name;this.reference=reference;}
    }
    public static final class Pose {
        public final int localFrame,globalFrame;
        public final String image,environment,note;
        public final List<Actor> actors;
        Pose(int localFrame,int globalFrame,String image,String environment,String note,List<Actor> actors){
            this.localFrame=localFrame;this.globalFrame=globalFrame;this.image=image;this.environment=environment;this.note=note;
            this.actors=Collections.unmodifiableList(new ArrayList<>(actors));
        }
    }
    public static final class Shot {
        public final int number,firstFrame,frames;
        public final Handoff handoff;
        public final String action,camera,dialogue,sound;
        public final List<Pose> poses;
        Shot(int number,Handoff handoff,String action,String camera,String dialogue,String sound,List<Pose> poses){
            this.number=number;this.firstFrame=(number-1)*(PART_FRAMES-1);this.frames=PART_FRAMES;
            this.handoff=handoff;this.action=action;this.camera=camera;this.dialogue=dialogue;this.sound=sound;
            this.poses=Collections.unmodifiableList(new ArrayList<>(poses));
        }
        public long soundtrackOffsetMs(){return (firstFrame*1000L+FPS/2)/FPS;}
    }
    private static final class Asset {
        final String path,hash;final long bytes;
        Asset(String path,String hash,long bytes){this.path=path;this.hash=hash;this.bytes=bytes;}
    }
    public final File archive;
    public final String masterPrompt,soundtrack,fingerprint;
    public final int frames;
    public final List<Shot> shots;
    public final List<String> missingGuides;
    private final Map<String,Asset> assets;

    private DirectorShotBundle(File archive,String prompt,String soundtrack,int frames,List<Shot> shots,
                               List<String> missing,Map<String,Asset> assets,String fingerprint){
        this.archive=archive;masterPrompt=prompt;this.soundtrack=soundtrack;this.frames=frames;this.fingerprint=fingerprint;
        this.shots=Collections.unmodifiableList(new ArrayList<>(shots));
        missingGuides=Collections.unmodifiableList(new ArrayList<>(missing));
        this.assets=Collections.unmodifiableMap(new LinkedHashMap<>(assets));
    }

    public static DirectorShotBundle read(File file) throws IOException {
        if(file==null||!file.isFile())throw fail("Director archive not found");
        try(ZipFile zip=new ZipFile(file)){
            Map<String,ZipEntry> entries=index(zip);
            Map<String,Object> manifest=object(json(zip,entries,MANIFEST,MAX_JSON),"manifest");
            same(manifest,"profile",PROFILE);
            number(manifest,"schema",1,1);
            same(manifest,"model","MiniMax H3 Reference");
            number(manifest,"fps",FPS,FPS);number(manifest,"frames_per_part",PART_FRAMES,PART_FRAMES);
            number(manifest,"shared_boundary_frames",1,1);
            same(manifest,"timeline",TIMELINE);same(manifest,"prompt",PROMPT);
            same(manifest,"workflow",GRAPH);same(manifest,"scene",EDIT_SCENE);
            int count=(int)number(manifest,"shots",1,MAX_SHOTS);
            int frames=1+count*(PART_FRAMES-1);
            number(manifest,"frames",frames,frames);
            Map<String,Asset> assets=manifestAssets(object(manifest.get("assets"),"assets"),entries);
            String soundtrack=asset(text(manifest,"soundtrack"),assets,"soundtrack","wav","mp3");
            Set<String> expected=new HashSet<>(Arrays.asList(MANIFEST,EDIT_SCENE,TIMELINE,PROMPT,GRAPH));
            expected.addAll(assets.keySet());
            if(!entries.keySet().equals(expected))throw fail("Unknown or missing archive entries");
            // Validate the graph's format and cross-links, never execute it as supplied.
            Map<String,Object> graph=object(json(zip,entries,GRAPH,MAX_JSON),"graph");
            number(graph,"format",2,2);
            Map<String,Object> binding=object(graph.get("director_binding"),"director binding");
            same(binding,"timeline",TIMELINE);same(binding,"soundtrack",soundtrack);
            Map<String,Object> t=object(json(zip,entries,TIMELINE,MAX_JSON),"timeline");
            number(t,"schema",1,1);
            List<Object> rows=array(t.get("shots"),"shots");
            if(rows.size()!=count)throw fail("Shot count differs between manifest and timeline");
            scene(object(json(zip,entries,EDIT_SCENE,MAX_JSON),"editable scene"),assets);
            String prompt=utf8(readBounded(zip,entries,PROMPT,MAX_PROMPT));
            validateGraph(graph,prompt,assets);
            List<Shot> shots=new ArrayList<>();
            List<String> missing=new ArrayList<>();
            Map<String,Object> lastEnd=null;String lastGuide="";
            for(int i=0;i<rows.size();i++){
                int shotNo=i+1,first=i*(PART_FRAMES-1);
                Map<String,Object> row=object(rows.get(i),"shot "+shotNo);
                String transition=text(row,"transition");
                if(!transition.equals("continuous")&&!transition.equals("cut"))throw fail("Unknown shot transition "+transition);
                Handoff handoff=i==0?Handoff.FIRST:transition.equals("cut")?Handoff.NEW_SCENE:Handoff.PREVIOUS_END;
                Map<String,Object> start=object(row.get("start"),"start scene");
                Map<String,Object> end=object(row.get("end"),"end scene");
                String startImage=asset(text(row,"start_guide"),assets,"start guide","png");
                String endImage=asset(text(row,"end_guide"),assets,"end guide","png");
                if(handoff==Handoff.PREVIOUS_END && (!start.equals(lastEnd)||!startImage.equals(lastGuide)))
                    throw fail("Continuous Shot "+shotNo+" does not inherit previous end");
                List<Pose> poses=new ArrayList<>();
                poses.add(pose(shotNo,0,first,start,startImage,"",assets,missing));
                int previous=0;
                for(Object raw:array(row.get("keyframes"),"keyframes")){
                    Map<String,Object> key=object(raw,"keyframe");
                    int frame=(int)number(key,"frame",1,PART_FRAMES-2);
                    if(frame<=previous)throw fail("Unordered or duplicate pose in Shot "+shotNo);
                    previous=frame;
                    poses.add(pose(shotNo,frame,first,object(key.get("scene"),"key scene"),
                        asset(text(key,"guide"),assets,"key guide","png"),text(key,"note"),assets,missing));
                }
                poses.add(pose(shotNo,PART_FRAMES-1,first,end,endImage,"",assets,missing));
                String action=text(row,"action");
                if(action.trim().isEmpty())throw fail("Shot "+shotNo+" has no action");
                shots.add(new Shot(shotNo,handoff,action,text(row,"camera"),text(row,"dialogue"),text(row,"sound"),poses));
                lastEnd=end;lastGuide=endImage;
            }
            Set<String> declared=new LinkedHashSet<>();
            for(Object r:array(manifest.get("missing_guide_images"),"missing guide list")){
                Map<String,Object> row=object(r,"missing guide");
                String key=number(row,"shot",1,count)+":"+number(row,"frame",0,PART_FRAMES-1);
                if(!declared.add(key))throw fail("Duplicate missing-guide declaration");
            }
            if(!declared.equals(new LinkedHashSet<>(missing)))throw fail("Missing-guide declaration does not match timeline");
            validatePrompt(prompt,shots);
            // Stream and verify all entries, without decoding image or audio data into heap.
            for(Asset a:assets.values())verifyAsset(zip,entries.get(a.path),a,null);
            return new DirectorShotBundle(file.getCanonicalFile(),prompt,soundtrack,frames,shots,missing,assets,fingerprint(zip,entries));
        }
    }

    private static Pose pose(int shot,int frame,int first,Map<String,Object> state,String image,String note,
                             Map<String,Asset> assets,List<String> missing)throws IOException{
        List<Actor> actors=scene(state,assets);
        if(image.isEmpty())missing.add(shot+":"+frame);
        return new Pose(frame,first+frame,image,asset(text(state,"background"),assets,"environment","png"),note,actors);
    }
    private static List<Actor> scene(Map<String,Object> s,Map<String,Asset> assets)throws IOException{
        number(s,"schema",1,1);
        asset(text(s,"background"),assets,"environment","png");
        List<Object> items=array(s.get("items"),"scene items");
        if(items.size()>32)throw fail("Scene has more than 32 items");
        Set<String> ids=new HashSet<>();
        List<Actor> actors=new ArrayList<>();
        for(Object item:items){
            Map<String,Object> row=object(item,"item");
            String id=text(row,"id"),kind=text(row,"kind");
            if(id.isEmpty()||id.length()>128||!ids.add(id))throw fail("Missing or duplicate item ID");
            String ref=asset(text(row,"reference"),assets,"character identity","png");
            asset(text(row,"asset"),assets,"custom object","glb");
            if("actor".equals(kind)){
                String name=text(row,"subject");
                if(name.isEmpty()) name=text(row,"label");
                actors.add(new Actor(id,name,ref));
            }else if(!"prop".equals(kind))throw fail("Unknown item type");
        }
        return actors;
    }

    private static Map<String,Asset> manifestAssets(Map<String,Object> list,Map<String,ZipEntry> entries)throws IOException{
        Map<String,Asset> result=new LinkedHashMap<>();
        long total=0;
        for(Map.Entry<String,Object> e:list.entrySet()){
            String path=e.getKey();
            Matcher match=ASSET.matcher(path);
            if(!match.matches())throw fail("Unsafe asset path");
            Map<String,Object> data=object(e.getValue(),"asset");
            String hash=text(data,"sha256");
            if(!hash.equals(match.group(1)))throw fail("Asset hash/path mismatch");
            long bytes=number(data,"bytes",1,MAX_ASSET);
            ZipEntry entry=entries.get(path);
            if(entry==null||entry.getSize()!=bytes)throw fail("Asset size mismatch: "+path);
            total+=bytes;
            if(total>MAX_ASSETS_TOTAL)throw fail("Archive assets exceed import budget");
            result.put(path,new Asset(path,hash,bytes));
        }
        return result;
    }
    private static Map<String,ZipEntry> index(ZipFile zip)throws IOException{
        Map<String,ZipEntry> entries=new LinkedHashMap<>();
        Enumeration<? extends ZipEntry> iterator=zip.entries();
        Set<String> directories=new HashSet<>();
        while(iterator.hasMoreElements()){
            ZipEntry e=iterator.nextElement();
            String name=e.getName();
            if(e.isDirectory()){
                if(!Arrays.asList("Assets/","Metadata/","Workflow/").contains(name)||!directories.add(name)||e.getSize()!=0)
                    throw fail("Unexpected ZIP directory: "+name);
                continue;
            }
            if(!Arrays.asList(MANIFEST,EDIT_SCENE,TIMELINE,PROMPT,GRAPH).contains(name)&&!ASSET.matcher(name).matches())
                throw fail("Unexpected ZIP entry: "+name);
            if(entries.put(name,e)!=null)throw fail("Duplicate ZIP entry: "+name);
            if(entries.size()>8192)throw fail("Too many ZIP entries");
        }
        return entries;
    }
    private static String asset(String path,Map<String,Asset> assets,String role,String...exts)throws IOException{
        if(path.isEmpty())return path;
        if(!assets.containsKey(path))throw fail("Missing "+role+" asset: "+path);
        for(String ext:exts)if(path.endsWith("."+ext))return path;
        throw fail("Wrong asset type for "+role);
    }
    private static void validateGraph(Map<String,Object> graph,String prompt,Map<String,Asset> assets)throws IOException{
        List<Object> nodes=array(graph.get("nodes"),"graph nodes");
        if(nodes.size()<3||nodes.size()>7)throw fail("Unexpected Director graph node count");
        Set<String> ids=new HashSet<>();
        boolean promptOk=false,render=false,output=false;
        for(Object n:nodes){
            Map<String,Object> node=object(n,"graph node");
            String id=text(node,"id"),type=text(node,"type");
            if(!ids.add(id))throw fail("Duplicate graph node");
            Map<String,Object> params=object(node.get("params"),"graph parameters");
            if(type.equals("core.image")){
                if(!Arrays.asList("reference","reference_character_2","reference_pose","reference_environment").contains(id))throw fail("Unexpected image slot");
                if(asset(text(params,"uri"),assets,"graph image","png").isEmpty())throw fail("Empty graph image");
            }else if(type.equals("core.prompt")&&id.equals("description")){
                same(params,"prompt",prompt);promptOk=true;
            }else if(type.equals("h3.sample")&&id.equals("render"))render=true;
            else if(type.equals("core.output")&&id.equals("output"))output=true;
            else throw fail("Unexpected graph node type");
        }
        if(!promptOk||!render||!output)throw fail("Incomplete graph template");
    }
    private static void validatePrompt(String s,List<Shot> shots)throws IOException{
        Matcher v=VISUAL.matcher(s);
        if(!v.find())throw fail("Prompt missing structured visual section");
        int start=v.end();
        Matcher next=SECTION.matcher(s);int end=next.find(start)?next.start():s.length();
        String detail=s.substring(start,end);
        Matcher m=MARK.matcher(detail);List<Integer> offsets=new ArrayList<>(),ends=new ArrayList<>();
        int number=0;
        while(m.find()){
            number++;
            if(!m.group(1).equals(Integer.toString(number)))throw fail("Prompt shot numbers not consecutive");
            offsets.add(m.start());ends.add(m.end());
        }
        if(number!=shots.size())throw fail("Prompt shot count differs from Director timeline");
        for(int i=0;i<number;i++){
            String body=detail.substring(ends.get(i),i+1<number?offsets.get(i+1):detail.length()).trim();
            String action=shots.get(i).action.trim().replace('[','(').replace(']',')');
            if(!body.equals(action)&&!body.startsWith(action+"\n"))throw fail("Prompt and timeline action differ in Shot "+(i+1));
        }
    }

    /** Verified assets are materialized into a new private directory. Original project stays unchanged. */
    public File materialize(File parent)throws IOException{
        if(parent==null||!parent.isDirectory())throw fail("Private import directory missing");
        File stage=new File(parent,".director-"+UUID.randomUUID()+".partial");
        File dest=new File(parent,"director-"+UUID.randomUUID());
        if(!stage.mkdir())throw fail("Cannot allocate import directory");
        boolean committed=false;
        try(ZipFile zip=new ZipFile(archive)){
            Map<String,ZipEntry> entries=index(zip);
            if(!fingerprint.equals(fingerprint(zip,entries)))throw fail("Metadata changed after import");
            File output=new File(stage,"Assets");
            if(!output.mkdir())throw fail("Cannot create asset directory");
            for(Asset a:assets.values()){
                File target=new File(stage,a.path);
                try(OutputStream out=new BufferedOutputStream(new FileOutputStream(target))){
                    verifyAsset(zip,entries.get(a.path),a,out);
                }
            }
            for(String meta:Arrays.asList(MANIFEST,EDIT_SCENE,TIMELINE,PROMPT,GRAPH)){
                File target=new File(stage,meta);
                if(!target.getParentFile().isDirectory()&&!target.getParentFile().mkdirs())throw fail("Cannot create private metadata directory");
                try(OutputStream out=new BufferedOutputStream(new FileOutputStream(target));
                    InputStream in=zip.getInputStream(entries.get(meta))){
                    byte[] buf=new byte[32768];int n;long size=0;long expected=entries.get(meta).getSize();
                    while((n=in.read(buf))!=-1){size+=n;if(size>expected)throw fail("Metadata size changed");out.write(buf,0,n);}
                    if(size!=expected)throw fail("Metadata truncated");
                }
            }
            if(!stage.renameTo(dest))throw fail("Cannot commit imported assets");
            committed=true;
            return dest;
        }finally{if(!committed)deleteTree(stage);}
    }
    /** Verify the private materialized bytes against the validated archive before any resume or native dispatch. */
    public void verifyMaterialized(File root)throws IOException{
        if(root==null||!root.isDirectory())throw fail("Private Director assets missing");
        String prefix=root.getCanonicalPath()+File.separator;
        byte[] buf=new byte[65536];
        for(Asset asset:assets.values()){
            File file=new File(root,asset.path).getCanonicalFile();
            if(!file.getPath().startsWith(prefix)||!file.isFile()||file.length()!=asset.bytes)throw fail("Materialized asset missing or changed: "+asset.path);
            MessageDigest digest;
            try{digest=MessageDigest.getInstance("SHA-256");}catch(NoSuchAlgorithmException e){throw new IOException(e);}
            long bytes=0;
            try(InputStream in=new BufferedInputStream(new FileInputStream(file))){
                int n;while((n=in.read(buf))!=-1){bytes+=n;if(bytes>asset.bytes)throw fail("Materialized asset grew");digest.update(buf,0,n);}
            }
            if(bytes!=asset.bytes||!hex(digest.digest()).equals(asset.hash))throw fail("Materialized asset SHA-256 mismatch: "+asset.path);
        }
    }
    private static String fingerprint(ZipFile zip,Map<String,ZipEntry> entries)throws IOException{
        MessageDigest hash;
        try{hash=MessageDigest.getInstance("SHA-256");}catch(NoSuchAlgorithmException e){throw new IOException(e);}
        for(String p:Arrays.asList(MANIFEST,EDIT_SCENE,TIMELINE,PROMPT,GRAPH)){
            ZipEntry e=entries.get(p);int limit=p.equals(PROMPT)?MAX_PROMPT:MAX_JSON;
            if(e==null||e.getSize()<0||e.getSize()>limit)throw fail("Missing or oversized metadata");
            hash.update(p.getBytes(StandardCharsets.UTF_8));hash.update((byte)0);
            hash.update(ByteBuffer.allocate(8).putLong(e.getSize()).array());
            byte[] buf=new byte[32768];long total=0;
            try(InputStream in=zip.getInputStream(e)){
                int n;while((n=in.read(buf))!=-1){total+=n;if(total>e.getSize())throw fail("Invalid metadata size");hash.update(buf,0,n);}
            }
            if(total!=e.getSize())throw fail("Truncated metadata");
        }
        return hex(hash.digest());
    }
    private static void verifyAsset(ZipFile zip,ZipEntry entry,Asset asset,OutputStream out)throws IOException{
        if(entry==null||entry.getSize()!=asset.bytes)throw fail("Missing or changed asset "+asset.path);
        MessageDigest digest;
        try{digest=MessageDigest.getInstance("SHA-256");}catch(NoSuchAlgorithmException e){throw new IOException(e);}
        byte[] buffer=new byte[65536],header=new byte[8];int headerBytes=0;
        long total=0;
        try(InputStream in=zip.getInputStream(entry)){
            int n;while((n=in.read(buffer))!=-1){
                if(n==0)continue;
                if(total+n>asset.bytes)throw fail("Asset decompression exceeds declared size");
                int copy=Math.min(n,8-headerBytes);
                if(copy>0){System.arraycopy(buffer,0,header,headerBytes,copy);headerBytes+=copy;}
                total+=n;digest.update(buffer,0,n);if(out!=null)out.write(buffer,0,n);
            }
        }
        if(total!=asset.bytes||!hex(digest.digest()).equals(asset.hash))throw fail("Asset SHA-256 mismatch: "+asset.path);
        if(asset.path.endsWith(".png")&&!Arrays.equals(header,new byte[]{(byte)137,80,78,71,13,10,26,10}))throw fail("Invalid PNG signature");
    }
    private static String hex(byte[] bytes){StringBuilder b=new StringBuilder();for(byte x:bytes)b.append(String.format(Locale.ROOT,"%02x",x&255));return b.toString();}
    private static void deleteTree(File f){if(f.isDirectory()){File[] a=f.listFiles();if(a!=null)for(File child:a)deleteTree(child);}f.delete();}
    private static Object json(ZipFile zip,Map<String,ZipEntry> entries,String path,int limit)throws IOException{
        return DirectorBundleJson.parse(utf8(readBounded(zip,entries,path,limit)));
    }
    private static byte[] readBounded(ZipFile zip,Map<String,ZipEntry> entries,String path,int limit)throws IOException{
        ZipEntry e=entries.get(path);
        if(e==null||e.getSize()<0||e.getSize()>limit)throw fail("Missing or oversized "+path);
        ByteArrayOutputStream bytes=new ByteArrayOutputStream((int)e.getSize());
        byte[] buf=new byte[32768];
        try(InputStream in=zip.getInputStream(e)){int n;while((n=in.read(buf))!=-1){if(bytes.size()+n>limit||bytes.size()+n>e.getSize())throw fail("Oversized "+path);bytes.write(buf,0,n);}}
        if(bytes.size()!=e.getSize())throw fail("Truncated "+path);
        return bytes.toByteArray();
    }
    private static String utf8(byte[] bytes)throws IOException{
        return StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString();
    }
    @SuppressWarnings("unchecked") private static Map<String,Object> object(Object v,String label)throws IOException{
        if(!(v instanceof Map))throw fail("Expected object: "+label);
        return (Map<String,Object>)v;
    }
    @SuppressWarnings("unchecked") private static List<Object> array(Object v,String label)throws IOException{
        if(!(v instanceof List))throw fail("Expected array: "+label);
        return (List<Object>)v;
    }
    private static String text(Map<String,Object> m,String key)throws IOException{
        Object v=m.get(key);if(!(v instanceof String))throw fail("Expected text: "+key);return (String)v;
    }
    private static void same(Map<String,Object> m,String key,String expected)throws IOException{
        if(!text(m,key).equals(expected))throw fail("Unexpected "+key);
    }
    private static long number(Map<String,Object> m,String key,long min,long max)throws IOException{
        Object v=m.get(key);if(!(v instanceof Number))throw fail("Expected integer: "+key);
        Number n=(Number)v;long value=n.longValue();
        if(n.doubleValue()!=value||value<min||value>max)throw fail("Invalid "+key);
        return value;
    }
    private static IOException fail(String msg){return new IOException("Director: "+msg);}
}
