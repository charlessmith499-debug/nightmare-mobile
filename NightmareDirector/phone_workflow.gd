extends RefCounted
## Convert a saved Nightmare Mobile H3 graph to an editable Director draft.
## Graph files describe generation, not measured 3D actors or camera poses.
const H3=preload("res://h3_prompt_import.gd")
const ShotText=preload("res://shot_text_parser.gd")
const MAX_GRAPH_BYTES=2*1024*1024
const MAX_TRANSFER_BYTES=24*1024*1024
const MAX_PHOTOS=8
const PORT_LABELS={"reference":"Character 1","reference_character_2":"Character 2","reference_pose":"Pose guide","reference_environment":"Environment","image":"Opening image"}

static func describe(graph: Variant) -> Dictionary:
    if not graph is Dictionary or (graph.get("format")!=1 and graph.get("format")!=2) or not graph.get("nodes") is Array:return {}
    if JSON.stringify(graph).to_utf8_buffer().size()>MAX_GRAPH_BYTES or graph.nodes.size()>256:return {}
    var nodes={}
    var samplers=[]
    for node in graph.nodes:
        if not node is Dictionary or not node.get("id") is String or node.id.is_empty() or node.id.length()>128 or nodes.has(node.id) or not node.get("type") is String or not node.get("params") is Dictionary or not node.get("inputs") is Dictionary:return {}
        nodes[node.id]=node
        if node.type=="h3.sample":samplers.append(node)
    if samplers.size()!=1:return {}
    var sampler=samplers[0]
    var binding=sampler.inputs.get("prompt","")
    if not binding is String:return {}
    var prompt_node=nodes.get(binding.get_slice(":",0),{})
    if prompt_node.get("type")!="core.prompt":return {}
    var prompt=prompt_node.params.get("prompt","")
    if not prompt is String or prompt.strip_edges().is_empty():return {}
    var photos=[]
    for node in graph.nodes:
        if node.type=="core.image" and node.params.get("uri") is String and not node.params.uri.is_empty():photos.append(node.id)
    var roles={}
    for port in PORT_LABELS:
        var source=sampler.inputs.get(port,"")
        if source is String and source.get_slice(":",0) in photos:
            var node_id=source.get_slice(":",0)
            if not roles.has(node_id):roles[node_id]=[]
            roles[node_id].append(port)
    return {"prompt":prompt,"sampler":sampler,"photos":photos,"roles":roles}

static func digest(bytes: PackedByteArray) -> String:
    var h=HashingContext.new()
    h.start(HashingContext.HASH_SHA256)
    h.update(bytes)
    return h.finish().hex_encode()

# Validate bounded portable data and verify its photos before acknowledging
# the transfer. Never resolve paths named by an untrusted remote graph.
static func validate_envelope(value: Variant) -> bool:
    if not value is Dictionary or value.get("version")!=1 or not value.get("name") is String or value.name.length()>256 or not value.get("id") is String:return false
    var id_regex=RegEx.new()
    id_regex.compile("^[a-f0-9]{32}$")
    if id_regex.search(value.id)==null:return false
    var spec=describe(value.get("graph"))
    if spec.is_empty() or not value.get("images") is Array or value.images.size()>MAX_PHOTOS or not value.get("missing") is Array:return false
    var seen={}
    var total=0
    for photo in value.images:
        if not photo is Dictionary or not photo.get("node") is String or photo.node not in spec.photos or seen.has(photo.node) or not photo.get("base64") is String or photo.base64.length()>6000000:return false
        var bytes=Marshalls.base64_to_raw(photo.base64)
        total+=bytes.size()
        if bytes.size()==0 or bytes.size()>4*1024*1024 or total>12*1024*1024 or digest(bytes)!=photo.get("sha256"):return false
        # Phone sends PNG. Check dimensions before allocation.
        if bytes.size()<24 or bytes.slice(0,8)!=PackedByteArray([137,80,78,71,13,10,26,10]):return false
        var w=(int(bytes[16])<<24)|(int(bytes[17])<<16)|(int(bytes[18])<<8)|int(bytes[19])
        var h=(int(bytes[20])<<24)|(int(bytes[21])<<16)|(int(bytes[22])<<8)|int(bytes[23])
        if w<1 or h<1 or w>2048 or h>2048:return false
        var image=Image.new()
        if image.load_png_from_buffer(bytes)!=OK or image.get_size()!=Vector2i(w,h):return false
        seen[photo.node]=true
    for missing in value.missing:
        if not missing is String or missing not in spec.photos or seen.has(missing):return false
        seen[missing]=true
    return seen.size()==spec.photos.size()

static func photo_label(graph: Dictionary,node: String) -> String:
    var spec=describe(graph)
    var labels=[]
    for role in spec.get("roles",{}).get(node,[]):labels.append(PORT_LABELS[role])
    return node if labels.is_empty() else " / ".join(labels)+" ("+node+")"

# Match the production phone phaser: official three-section and six-section
# prompts permit header values on the same line as the header.
static func sections_of(source: String) -> Dictionary:
    var headers=H3.HEADERS.duplicate()
    headers.append("integrated_multimodal_description")
    var regex=RegEx.new()
    regex.compile("(?im)^[ \t]*("+ "|".join(headers) +"):[ \t]*")
    var matches=regex.search_all(source)
    var sections={}
    for i in range(matches.size()):
        var match=matches[i]
        var end=matches[i+1].get_start() if i+1<matches.size() else source.length()
        var key=match.get_string(1).to_lower()
        if key=="integrated_multimodal_description":key="detailed_description"
        sections[key]=source.substr(match.get_end(),end-match.get_end()).strip_edges()
    return sections


# Draft only explicitly described actors and supported props. Unknown body
# types remain unassigned rather than guessing from a name or photograph.
static func draft_scene(graph: Dictionary, scene: Dictionary, photos: Array) -> Dictionary:
    var spec=describe(graph)
    if spec.is_empty():return scene
    var draft=scene.duplicate(true)
    if not draft.get("items",[]).is_empty():return draft
    var sections=sections_of(spec.prompt)
    var definitions=str(sections.get("subject_definitions",""))
    var actor_pattern=RegEx.new()
    actor_pattern.compile("(?im)^\\s*(S[1-9][0-9]*)\\s*(?::|=| is )\\s*(.+)$")
    var gender=RegEx.new()
    gender.compile("(?i)\\b(woman|female|man|male)\\b")
    var garment=RegEx.new()
    garment.compile("(?i)\\b(?:(white|black|blue|red|gray|grey|green|brown|navy|pink)\\s+)?(t-shirt|t shirt|hoodie|shirt|jeans|pants|trousers|sneakers|shoes)\\b")
    var candidates: Array[Dictionary]=[]
    for match in actor_pattern.search_all(definitions):
        candidates.append({"subject":match.get_string(1).to_upper(),"description":match.get_string(2)})
    # Only infer unnamed actors from explicit singular introductions. Do not
    # count repeated mentions across shots or infer gender from a name.
    if candidates.is_empty() and definitions.strip_edges().is_empty():
        var introduction=RegEx.new()
        introduction.compile("(?i)\\b(?:a|one)\\s+(?:(?:young|adult|slim|muscular)\\s+)?(woman|man|female dancer|male dancer)\\b[^.!;\\n]*")
        var prose=str(sections.get("summary",""))+"\n"+str(sections.get("detailed_description",spec.prompt))
        var introduced={}
        var groups=RegEx.new()
        groups.compile("(?i)\\b(two|three|four|[2-4])\\s+(women|men|female dancers|male dancers)\\b")
        for group in groups.search_all(prose):
            var category="female" if group.get_string(2).to_lower() in ["women","female dancers"] else "male"
            if introduced.has(category):continue
            introduced[category]=true
            var count_word=group.get_string(1).to_lower()
            var count=int({"two":2,"three":3,"four":4}.get(count_word,count_word.to_int()))
            for i in range(count):
                candidates.append({"subject":"S"+str(candidates.size()+1),"description":category})
        for match in introduction.search_all(prose):
            var body_name=match.get_string(1).to_lower()
            var category="female" if body_name in ["woman","female dancer"] else "male"
            if introduced.has(category):continue
            introduced[category]=true
            candidates.append({"subject":"S"+str(candidates.size()+1),"description":match.get_string()})
    var seen={}
    for candidate in candidates:
        var subject: String=candidate.subject
        var description: String=candidate.description
        var body=gender.search(description)
        if body==null or seen.has(subject) or draft.items.size()>=32:continue
        seen[subject]=true
        var preset="slim_woman" if body.get_string(1).to_lower() in ["woman","female"] else ("muscular_man" if "muscular" in description.to_lower() else "slim_man")
        var wardrobe={}
        for clothing in garment.search_all(description):
            var noun=clothing.get_string(2).to_lower()
            var field="bottom" if noun in ["jeans","pants","trousers"] else ("footwear" if noun in ["sneakers","shoes"] else "top")
            wardrobe[field]=clothing.get_string().to_lower()
        var reference=""
        var role="reference" if subject=="S1" else ("reference_character_2" if subject=="S2" else "")
        for photo in photos:
            if role!="" and role in spec.roles.get(photo.node,[]):reference=photo.asset
        draft.items.append({"id":"actor_"+subject.to_lower(),"kind":"actor","preset":preset,"label":subject,"subject":subject,"position":[float(draft.items.size())*1.2,0,0],"rotation":[0,0,0],"scale":1.0,"reference":reference,"wardrobe":wardrobe})
    var prop_pattern=RegEx.new()
    prop_pattern.compile("(?i)\\b(nightstand|candle|bed|chair|table|couch|baseball bat|spatula|floor lamp)\\b")
    var props={}
    for match in prop_pattern.search_all((str(sections.get("summary",""))+"\n"+str(sections.get("detailed_description",spec.prompt)))):
        var name=match.get_string().to_lower()
        if props.has(name) or draft.items.size()>=32:continue
        props[name]=true
        var preset=name.capitalize()
        draft.items.append({"id":"prop_"+name.replace(" ","_"),"kind":"prop","preset":preset,"label":preset,"position":[2.0+float(props.size()-1)*0.8,0,-1.0],"rotation":[0,0,0],"scale":1.0})
    # Furnish recognized settings using editable primitives only. Never
    # fabricate an environment photograph or overwrite imported scenery.
    var context=str(sections.get("summary",""))+"\n"+str(sections.get("detailed_description",spec.prompt))
    var bedroom=RegEx.new()
    bedroom.compile("(?i)\\bbedroom\\b")
    if bedroom.search(context)!=null and not props.has("bed") and draft.items.size()<32:
        draft.items.append({"id":"prop_bed","kind":"prop","preset":"Bed","label":"Bed","position":[-2.0,0,-2.0],"rotation":[0,0,0],"scale":1.0})
    var dining=RegEx.new()
    dining.compile("(?i)\\b(dining room|dining area)\\b")
    if dining.search(context)!=null:
        if not props.has("table") and draft.items.size()<32:
            draft.items.append({"id":"prop_table","kind":"prop","preset":"Table","label":"Table","position":[0,0,-2.0],"rotation":[0,0,0],"scale":1.0})
        if not props.has("chair") and draft.items.size()<32:
            draft.items.append({"id":"prop_chair","kind":"prop","preset":"Chair","label":"Chair","position":[0,0,-1.2],"rotation":[0,0,0],"scale":1.0})
    return draft

static func populate(timeline, graph: Dictionary, scene: Dictionary) -> bool:
    var spec=describe(graph)
    if spec.is_empty():return false
    var prompt: String=spec.prompt
    var normalized=prompt.replace("\r\n","\n").replace("\r","\n")
    # Phone H3 prompts commonly use "[Shot 1] action" on a single line.
    var marker=RegEx.new()
    marker.compile("(?im)^(\\s*\\[shot [0-9]+\\])(?:[ \\t]+)(\\S.*)$")
    normalized=marker.sub(normalized,"$1\n$2",true)
    var sections=sections_of(normalized)
    var detailed=str(sections.get("detailed_description",normalized))
    var parsed=ShotText.parse(detailed)
    # Older phone workflows may contain freeform instructions or malformed
    # shot markers. Preserve the original prompt as one editable shot rather
    # than rejecting an otherwise valid graph after Bluetooth transfer.
    if parsed.get("error","")!="" or parsed.get("shots",[]).is_empty():
        var fallback=detailed.strip_edges()
        if fallback.is_empty():fallback=normalized.strip_edges()
        if fallback.is_empty():return false
        parsed={"preamble":"","shots":[{"action":fallback,"camera":"","dialogue":"","sound":"","transition":"cut"}]}
    for key in sections:timeline.prompt_sections[key]=sections[key]
    timeline.summary=sections.get("summary",timeline.summary)
    timeline.ambience=sections.get("overall_soundscape",timeline.ambience)
    timeline.music=sections.get("non_diegetic_music","")
    var preamble: String=parsed.get("preamble","").strip_edges()
    if not preamble.is_empty():
        var duration=RegEx.new()
        duration.compile("(?i)The target video lasts [0-9]+(?:[.][0-9]+)? seconds[.]")
        preamble=duration.sub(preamble,"",true).strip_edges()
        if not preamble.is_empty():timeline.summary+="\n"+preamble
    # Plain prompts with native Parts use the phone's exact repeat/override
    # rule. Explicit multi-shot master prompts are already a shot calendar.
    if parsed.shots.size()==1:
        var parts=clampi(str(spec.sampler.params.get("parts","1")).to_int(),1,10)
        var overrides=str(spec.sampler.params.get("part_prompts","")).split("\n")
        for i in range(1,parts):
            var next=parsed.shots.back().duplicate()
            if i-1<overrides.size() and not overrides[i-1].strip_edges().is_empty():
                next.action=overrides[i-1].strip_edges()
            next.transition="continuous"
            parsed.shots.append(next)
    for entry in parsed.shots:
        var index=timeline.append_shot(scene,entry.transition=="cut")
        if index<0:return false
        for key in ["action","camera","dialogue","sound"]:timeline.shots[index][key]=entry[key]
    timeline.original_pasted_text=prompt
    return true

static func valid_source(data: Variant) -> bool:
    if not data is Dictionary:return false
    if data.is_empty():return true
    if not data.get("name") is String or data.name.length()>256:return false
    var spec=describe(data.get("graph"))
    if spec.is_empty() or not data.get("photos") is Array or data.photos.size()>MAX_PHOTOS:return false
    var ids={}
    for photo in data.photos:
        if not photo is Dictionary or not photo.get("node") is String or photo.node not in spec.photos or ids.has(photo.node) or not photo.get("asset") is String or photo.asset.get_extension().to_lower()!="png":return false
        ids[photo.node]=true
    return true
