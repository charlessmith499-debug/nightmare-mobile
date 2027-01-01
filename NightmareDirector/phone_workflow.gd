extends RefCounted
## Convert a saved Nightmare Mobile H3 graph to an editable Director draft.
## Graph files describe generation, not measured 3D actors or camera poses.
const H3=preload("res://h3_prompt_import.gd")
const ShotText=preload("res://shot_text_parser.gd")
const Studio=preload("res://studio_environment.gd")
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
    var references={}
    for photo in photos:
        for role in spec.roles.get(photo.node,[]):
            if role=="reference":references["S1"]=photo.asset
            elif role=="reference_character_2":references["S2"]=photo.asset
    return draft_prompt(spec.prompt,scene,references)

# Shared scene construction for the phone importer and the tablet's own
# master-prompt editor. Reference assignments are explicit subject IDs, never
# position-based guesses; an occupied stage is never automatically replaced.
static func draft_prompt(prompt: String, scene: Dictionary, references: Dictionary={}) -> Dictionary:
    var draft=scene.duplicate(true)
    if not draft.get("items",[]).is_empty():return draft
    var sections=sections_of(prompt)
    var definitions=str(sections.get("subject_definitions",""))
    var gender=RegEx.new()
    gender.compile("(?i)\\b(woman|female|man|male)\\b")
    var garment=RegEx.new()
    garment.compile("(?i)\\b((?:(?:plain|solid|dark|light)\\s+)?(?:(?:white|black|blue|red|gray|grey|green|brown|navy|pink|beige|tan|purple|yellow|orange)\\s+)?)(t-shirt|t shirt|hoodie|sweatshirt|jacket|blazer|shirt|jeans|pants|trousers|shorts|skirt|sneakers|boots|shoes|baseball cap|hat)\\b")
    var candidates=_numbered_cast(definitions)
    # A silent H3 scene has no *speaking* subjects, not necessarily no
    # visual actors. Explicit numbered descriptions still take priority.
    var prose=str(sections.get("summary",""))+"\n"+str(sections.get("detailed_description",prompt))
    var silent=RegEx.new()
    silent.compile("(?i)^(?:n/a|none)(?:[. ]*|\\s*[-–:]\\s*no speaking characters? (?:is|are) defined[.]?)$")
    var no_definitions=definitions.strip_edges().is_empty() or silent.search(definitions.strip_edges())!=null
    var explicit=_described_cast(prose)
    if candidates.is_empty() and no_definitions:
        for subject in explicit:
            candidates.append({"subject":subject,"description":explicit[subject]})
    else:
        for candidate in candidates:
            # Only supplement an explicit subject by its own descriptor.
            # Mentioning another actor in an action is not a body definition.
            candidate["supplement"]=explicit.get(candidate.subject,"")
    # Infer unnamed actors only from explicit introductions. Consider all
    # introductions in reading order, including mixed-gender groups.
    if candidates.is_empty() and no_definitions:
        var introduction=RegEx.new()
        introduction.compile("(?i)\\b(?:a|one)\\s+(?:(?:young|adult|slim|muscular|older)\\s+)*(woman|man|female dancer|male dancer)\\b")
        var introductions: Array[Dictionary]=[]
        for match in introduction.search_all(prose):
            var category="female" if match.get_string(1).to_lower() in ["woman","female dancer"] else "male"
            introductions.append({"offset":match.get_start(),"end":match.get_end(),"category":category,"count":1,"description":match.get_string()})
        var groups=RegEx.new()
        groups.compile("(?i)\\b(two|three|four|[2-4])\\s+(women|men|female dancers|male dancers)\\b")
        for group in groups.search_all(prose):
            var category="female" if group.get_string(2).to_lower() in ["women","female dancers"] else "male"
            var count_word=group.get_string(1).to_lower()
            var count=int({"two":2,"three":3,"four":4}.get(count_word,count_word.to_int()))
            introductions.append({"offset":group.get_start(),"end":group.get_end(),"category":category,"count":count,"description":category})
        introductions.sort_custom(func(a,b):return a.offset<b.offset)
        var introduced={}
        for i in range(introductions.size()):
            var entry=introductions[i]
            if introduced.has(entry.category):continue
            introduced[entry.category]=true
            var description=entry.description
            # Do not absorb the other actor's wardrobe, or descriptions
            # from later sentences/shots, when deriving a singular actor.
            if entry.count==1:
                var limit=introductions[i+1].offset if i+1<introductions.size() else prose.length()
                var tail=prose.substr(entry.end,limit-entry.end)
                var stop=RegEx.new()
                stop.compile("[.;!\\n]")
                var boundary=stop.search(tail)
                if boundary!=null:tail=tail.left(boundary.get_start())
                description+=tail
            for j in range(entry.count):
                candidates.append({"subject":"S"+str(candidates.size()+1),"description":description})
    # Stable, numbered identities irrespective of declaration ordering.
    candidates.sort_custom(func(a,b):return int(a.subject.substr(1))<int(b.subject.substr(1)))
    var seen={}
    for candidate in candidates:
        var subject: String=candidate.subject
        var description: String=candidate.description
        var supplement: String=candidate.get("supplement","")
        var body=gender.search(description)
        if body==null:
            body=gender.search(supplement)
        elif gender.search(supplement)!=null and (body.get_string(1).to_lower() in ["woman","female"])!=(gender.search(supplement).get_string(1).to_lower() in ["woman","female"]):
            supplement=""
        if body==null or seen.has(subject) or draft.items.size()>=32:continue
        seen[subject]=true
        var preset="slim_woman" if body.get_string(1).to_lower() in ["woman","female"] else ("muscular_man" if "muscular" in (description+" "+supplement).to_lower() else "slim_man")
        var wardrobe=_draft_wardrobe(supplement,garment)
        wardrobe.merge(_draft_wardrobe(description,garment),true)
        for field in wardrobe.keys():
            if wardrobe[field]=="":wardrobe.erase(field)
        var reference=str(references.get(subject,""))
        draft.items.append({"id":"actor_"+subject.to_lower(),"kind":"actor","preset":preset,"label":subject,"subject":subject,"position":[float(draft.items.size())*1.2,0,0],"rotation":[0,0,0],"scale":1.0,"reference":reference,"wardrobe":wardrobe})
        if not wardrobe.is_empty():draft.items.back()["wardrobe_from_prompt"]=true
    # Center the actors as a group so an opening camera is not dominated
    # by empty stage. Keep their independent stable transforms editable.
    var actor_count=draft.items.size()
    for i in range(actor_count):
        draft.items[i].position[0]=(float(i)-float(actor_count-1)*0.5)*1.2
    var context=_opening_context(sections,prompt)
    var location=Studio.infer_setting(context)
    # A manually selected studio setting or supplied environment photo
    # remains authoritative, even on a stage with no actors yet.
    if draft.get("background","")=="" and draft.get("studio",{})==Studio.defaults(false) and location!="":
        draft.studio.setting=location
    _draft_furnishings(draft,context,location)
    return draft

# Numbered declaration blocks can wrap across lines and can use common
# Subject 1 / [S1] / bullet syntax. Stop at the next declaration rather
# than accidentally consuming another person's identity or clothes.
static func _numbered_cast(definitions: String) -> Array[Dictionary]:
    var pattern=RegEx.new()
    pattern.compile("(?im)^[ \t]*(?:[-*][ \t]+)?(?:\\[)?(?:S|Subject[ \t]+)([1-9][0-9]*)(?:\\])?[ \t]*(?::|=|[ \t]+is[ \t]+|$)[ \t]*")
    var blocks=pattern.search_all(definitions)
    var candidates: Array[Dictionary]=[]
    for i in range(blocks.size()):
        var block=blocks[i]
        var end=blocks[i+1].get_start() if i+1<blocks.size() else definitions.length()
        candidates.append({"subject":"S"+block.get_string(1),"description":definitions.substr(block.get_end(),end-block.get_end()).strip_edges()})
    return candidates

# Match explicit visual descriptors, not action sentences such as "S1
# approaches the woman". Parenthesized and declarative forms are accepted
# only when the descriptor begins with a stated body category.
static func _described_cast(prose: String) -> Dictionary:
    var pattern=RegEx.new()
    var body="(?:(?:an?|the|adult|young|older|slim|muscular)[ \t]+)*(?:woman|man|female|male)\\b"
    pattern.compile("(?i)\\bS([1-9][0-9]*)[ \t]*(?:\\(("+body+"[^)\\n]*)\\)|(?:is[ \t]+|:[ \t]*|,[ \t]+)("+body+"(?:(?!\\bS[1-9][0-9]*\\b)[^.;!\\n])*))")
    var next_subject=RegEx.new()
    next_subject.compile("(?i)\\b(?:and[ \t]+)?S[1-9][0-9]*\\b")
    var described={}
    for match in pattern.search_all(prose):
        var subject="S"+match.get_string(1)
        if described.has(subject):continue
        var description=match.get_string(2) if match.get_string(2)!="" else match.get_string(3)
        var boundary=next_subject.search(description)
        if boundary!=null:description=description.left(boundary.get_start())
        described[subject]=description
    return described

static func _draft_wardrobe(description: String, garment: RegEx) -> Dictionary:
    var wardrobe={}
    var negative=RegEx.new()
    negative.compile("(?i)\\b(?:no|without|not wearing|not in)\\s+(?:a |an |the )?$")
    for clothing in garment.search_all(description):
        var noun=clothing.get_string(2).to_lower()
        var field="top"
        if noun in ["jeans","pants","trousers","shorts","skirt"]:field="bottom"
        elif noun in ["sneakers","boots","shoes"]:field="footwear"
        elif noun in ["baseball cap","hat"]:field="accessories"
        wardrobe[field]="" if negative.search(description.left(clothing.get_start()))!=null else clothing.get_string().to_lower()
    return wardrobe

# A new, explicitly cut scene should not drag furnishings from a later
# location into the opening. Keep consecutive shots in the opening segment.
static func _opening_context(sections: Dictionary,prompt: String) -> String:
    var summary=str(sections.get("summary",""))
    var detailed=str(sections.get("detailed_description",prompt))
    var parsed=ShotText.parse(detailed)
    var opening=[]
    var has_cut=false
    for shot in parsed.get("shots",[]):
        if not opening.is_empty() and shot.transition=="cut":
            has_cut=true
            break
        opening.append(shot.action)
    if has_cut:
        var first="\n".join(opening)
        # If the first segment names its location, it overrides a summary
        # that describes the entire multi-location story.
        if Studio.infer_setting(first)!="":return first
        return summary+"\n"+first
    return summary+"\n"+detailed

static func _append_prop(draft: Dictionary,preset: String,id: String,label: String="") -> void:
    if draft.items.size()>=32:return
    draft.items.append({"id":id,"kind":"prop","preset":preset,"label":preset if label=="" else label,"position":[0,0,-1],"rotation":[0,0,0],"scale":1.0})

static func _draft_furnishings(draft: Dictionary,context: String,location: String) -> void:
    var prop_pattern=RegEx.new()
    prop_pattern.compile("(?i)\\b(nightstands?|candles?|beds?|chairs?|tables?|couch(?:es)?|sofas?|baseball bats?|spatulas?|floor lamps?|park bench(?:es)?|(?:gas )?street[ -]?lamps?|boxes|box|balls?)\\b")
    var quantity=RegEx.new()
    quantity.compile("(?i)\\b(one|two|three|four|five|six|[1-6])(?:[ \t]+(?:small|large|wooden|ornate|lit|unlit))*[ \t]+$")
    var negative=RegEx.new()
    negative.compile("(?i)\\b(?:no|without|not a|not an)[ \t]+(?:(?:a|an|any|the|small|large|wooden|ornate|lit|unlit)[ \t]+)*$")
    var words={"one":1,"two":2,"three":3,"four":4,"five":5,"six":6}
    var props={}
    var excluded={}
    for match in prop_pattern.search_all(context):
        var noun=match.get_string().to_lower()
        var name=noun
        if "street" in noun:name="streetlamp"
        elif noun in ["couches","sofas","sofa"]:name="couch"
        elif noun=="park benches":name="park bench"
        elif noun=="boxes":name="box"
        elif noun.ends_with("s"):name=noun.trim_suffix("s")
        var prefix=context.left(match.get_start())
        if negative.search(prefix)!=null:
            excluded[name]=true
            continue
        var amount=quantity.search(prefix)
        var count=2 if name=="streetlamp" and noun.ends_with("s") else 1
        if amount!=null:
            var number=amount.get_string(1).to_lower()
            count=int(words.get(number,number.to_int()))
        props[name]=maxi(count,int(props.get(name,0)))
    # Built-in furnishings are defaults, never additions specifically
    # excluded by the author. Repeated shot mentions do not inflate counts.
    if location=="bedroom" and not excluded.has("bed") and not props.has("bed"):
        props.bed=1
    if location=="dining_room":
        if not excluded.has("table") and not props.has("table"):props.table=1
        if not excluded.has("chair") and not props.has("chair"):props.chair=1
    if location=="living_room" and not excluded.has("couch") and not props.has("couch"):
        props.couch=1
    for name in props:
        var preset="Gas streetlamp" if name=="streetlamp" else name.substr(0,1).to_upper()+name.substr(1)
        var prefix="prop_"+name.replace(" ","_")
        for i in range(props[name]):
            var suffix="_"+str(i+1) if i>0 or name=="streetlamp" else ""
            var label=preset+(" "+str(i+1) if props[name]>1 else "")
            _append_prop(draft,preset,prefix+suffix,label)
    _layout_draft_props(draft,context)

# Used only while constructing a brand-new timeline. A cut with a recognized
# new location gets distinct furnishings and a set, while actor identities,
# rigs, wardrobe and references retain their exact previously seeded values.
static func draft_location_cut(scene: Dictionary,context: String) -> Dictionary:
    var location=Studio.infer_setting(context)
    if location=="" or scene.get("background","")!="" or location==scene.get("studio",{}).get("setting","studio"):return scene.duplicate(true)
    var draft=scene.duplicate(true)
    draft.items=[]
    for row in scene.items:
        if row.kind=="actor":draft.items.append(row.duplicate(true))
    draft.studio=Studio.defaults(false)
    draft.studio.setting=location
    draft.selected=""
    _draft_furnishings(draft,context,location)
    var prop_ids={}
    for row in draft.items:
        if row.kind=="prop":prop_ids[row.id]=true
    for row in draft.items:
        if row.kind=="actor" and not row.get("support",{}).is_empty() and not prop_ids.has(row.support.get("id","")):
            row.erase("support")
            row.erase("bones")
            row.rotation=[0,row.rotation[1],0]
            row.position[1]=0
    return draft

# Place furnishings in an editable opening layout rather than in a line
# that collides with actors. Only infer a raised object when the text
# explicitly places it on a supported surface. Heights match add_prop().
static func _layout_draft_props(draft: Dictionary, context: String) -> void:
    var lookup={}
    var count=0
    for item in draft.items:
        if item.kind=="actor":count+=1
        elif not lookup.has(item.preset):lookup[item.preset]=item
    var side=maxf(1.6,float(count-1)*0.6+0.9)
    var positions={
        "Bed":[-side,0,-2.0],
        "Nightstand":[-side+1.15,0,-2.45] if lookup.has("Bed") else [-side,0,-1.2],
        "Table":[side,0,-2.0],
        "Chair":[side,0,-1.15] if lookup.has("Table") else [side,0,-0.8],
        "Couch":[0,0,-3.4],
        "Floor lamp":[side+0.8,0,-3.0],
        "Park bench":[-side-0.5,0,-2.2]
    }
    var loose=0
    var streetlamp=0
    var copies={}
    for item in draft.items:
        if item.kind!="prop":continue
        if item.preset=="Gas streetlamp":
            item.position=[(-1.0 if streetlamp%2==0 else 1.0)*maxf(2.25,side),0,-1.8-floorf(float(streetlamp)/2.0)*2.0]
            streetlamp+=1
        elif positions.has(item.preset):
            var copy_index=int(copies.get(item.preset,0))
            item.position=positions[item.preset].duplicate()
            if copy_index>0:
                # Each repeated furnishing is independently accessible.
                # Put extra chairs beside the first, larger furniture farther
                # back instead of stacking overlapping meshes.
                if item.preset=="Chair":
                    item.position[0]+=float(copy_index)*0.65
                else:
                    item.position[2]-=float(copy_index)*2.6
            copies[item.preset]=copy_index+1
        else:
            item.position=[side+0.6+float(loose%3)*0.5,0,-0.3-floorf(float(loose)/3.0)*0.5]
            loose+=1
    if lookup.has("Candle"):
        var placed=RegEx.new()
        placed.compile("(?i)\\bcandle\\b\\s+(?:(?:rests|sits|stands|is)\\s+)?on\\s+(?:the |a )?(nightstand|table)\\b")
        var match=placed.search(context)
        if match!=null:
            var support=match.get_string(1).capitalize()
            if lookup.has(support):
                var base=lookup[support].position
                lookup.Candle.position=[base[0],0.61 if support=="Nightstand" else 0.795,base[2]]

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
