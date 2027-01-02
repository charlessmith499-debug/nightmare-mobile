extends RefCounted
# Small deterministic selector for a user-authored pose. No model inference.
# Explicit independent clauses can name different actors in one sentence.
# Shared commands are opt-in for the multi-actor shot route.
static func words(value: String) -> String:
    var separator=RegEx.new()
    separator.compile("[^\\p{L}\\p{N}_]+")
    return " "+separator.sub(value.to_lower()," ",true).strip_edges()+" "

static func mentions(clause: String,actors: Array) -> Array[String]:
    var found: Array[String]=[]
    var text=words(clause)
    for actor in actors:
        var id=str(actor.get("id",""))
        var names=[actor.get("code",""),actor.get("subject",""),actor.get("label","")]
        var preset=str(actor.get("preset",""))
        if preset=="slim_woman":names.append_array(["woman","female"])
        if preset in ["slim_man","muscular_man"]:names.append_array(["man","male"])
        for raw in names:
            if not str(raw).strip_edges().is_empty() and text.contains(words(str(raw))):
                if id not in found:found.append(id)
                break
    # Unknown S-number addresses must never become an unscoped command.
    var code_match=RegEx.new()
    code_match.compile("\\bs[0-9]+\\b")
    for match_value in code_match.search_all(text):
        var code=match_value.get_string()
        var recognized=false
        for actor in actors:
            if str(actor.get("code","")).to_lower()==code:recognized=true;break
        if not recognized and ("unknown:"+code) not in found:found.append("unknown:"+code)
    return found

# Split coordinated sentences at an actual new subject, not at every
# conjunction or a reference to another actor as the movement target.
static func _aliases(actor: Dictionary) -> Array:
    var names=[actor.get("code",""),actor.get("subject",""),actor.get("label","")]
    if actor.get("preset")=="slim_woman":names.append_array(["woman","female"])
    elif actor.get("preset") in ["slim_man","muscular_man"]:names.append_array(["man","male"])
    return names

static func leading_actor(clause: String,actors: Array) -> String:
    var normalized=clause.strip_edges().to_lower().trim_prefix("the ")
    var longest=0
    var ids: Array[String]=[]
    for actor in actors:
        for raw in _aliases(actor):
            var name=str(raw).strip_edges().to_lower()
            if name.is_empty() or not (normalized.begins_with(name+" ") or normalized.begins_with(name+":")):continue
            if name.length()>longest:
                longest=name.length()
                ids=[str(actor.id)]
            elif name.length()==longest and str(actor.id) not in ids:ids.append(str(actor.id))
    if ids.size()==1:return ids[0]
    if not ids.is_empty():return ""
    # Pronouns are unambiguous only when precisely one present actor matches.
    var pronoun="he" if normalized.begins_with("he ") else ("she" if normalized.begins_with("she ") else "")
    if pronoun.is_empty():return ""
    for actor in actors:
        if (pronoun=="she" and actor.get("preset")=="slim_woman") or (pronoun=="he" and actor.get("preset") in ["slim_man","muscular_man"]):
            ids.append(str(actor.id))
    return ids[0] if ids.size()==1 else ""

static func actor_parts(text: String,actors: Array) -> String:
    var separators=RegEx.new()
    separators.compile("(?i)[, ]+\\b(?:and|while|whereas)\\s+")
    var result=""
    var cursor=0
    for hit in separators.search_all(text):
        var before=text.substr(cursor,hit.get_start()-cursor).strip_edges()
        # Keep a shared leading subject together, e.g. "S1 and S2 raise".
        var bare_subject=false
        var segments=before.replace("!",";").replace("?",";").replace(".",";").replace("\n",";").split(";")
        var last=segments[-1].strip_edges()
        for actor in actors:
            for raw in _aliases(actor):
                if not str(raw).strip_edges().is_empty() and (words(last)==words(str(raw)) or words(last)==words("the "+str(raw))):bare_subject=true
        if bare_subject:continue
        var after=text.substr(hit.get_end())
        if not leading_actor(after,actors).is_empty() or not shared_command(after,actors).is_empty():
            result+=text.substr(cursor,hit.get_start()-cursor)+"; "
            cursor=hit.get_end()
    return result+text.substr(cursor)

# Only an explicit leading collective subject is shared; merely mentioning
# two people (e.g. S1 approaches S2) is not a shared action.
static func shared_command(clause: String,actors: Array) -> Dictionary:
    var group=RegEx.new()
    group.compile("(?i)^\\s*(?:both (?:actors|dancers|mannequins|subjects|people)|all (?:actors|dancers|mannequins|subjects))\\s+(.+)$")
    var match_value=group.search(clause)
    if match_value!=null and actors.size()>1 and (not clause.strip_edges().to_lower().begins_with("both ") or actors.size()==2):
        return {"ids":actors.map(func(actor):return str(actor.id)),"command":match_value.get_string(1)}
    group.compile("(?i)^\\s*(s[0-9]+)(?:\\s*,?\\s+and\\s+|\\s*,\\s*)(s[0-9]+)\\s*:?\\s+(.+)$")
    match_value=group.search(clause)
    if match_value==null:return {}
    var ids=mentions(match_value.get_string(1)+" "+match_value.get_string(2),actors)
    if ids.size()!=2 or ids.any(func(id):return id.begins_with("unknown:")):return {}
    return {"ids":ids,"command":match_value.get_string(3)}

static func selected(text: String,actors: Array,actor_id: String,allow_shared: bool=false) -> Dictionary:
    var clauses=[]
    var explicit=false
    # Split sentence punctuation without corrupting decimal durations (e.g. 2.3 s).
    var boundaries=RegEx.new()
    boundaries.compile("(?<![0-9])[.]|[.](?![0-9])|[!?;]")
    var separated=boundaries.sub(actor_parts(text,actors).replace("\n",";"),";",true)
    for clause in separated.split(";",false):
        var shared=shared_command(clause,actors) if allow_shared else {}
        var ids=mentions(clause,actors) if shared.is_empty() else shared.ids
        # The leading actor owns a targeted action (e.g. S1 faces S2).
        # Unknown references are still rejected by the shot route.
        if allow_shared and shared.is_empty() and not ids.any(func(id):return id.begins_with("unknown:")):
            var lead=leading_actor(clause,actors)
            if not lead.is_empty():ids=[lead]
        if not ids.is_empty():explicit=true
        clauses.append({"text":clause.strip_edges() if shared.is_empty() else shared.command,"ids":ids,"shared":not shared.is_empty()})
    var relevant=[]
    var skipped=0
    var current: Array[String]=[]
    var shared_scope=false
    for clause in clauses:
        if not clause.ids.is_empty():
            current.assign(clause.ids)
            shared_scope=clause.shared
        var normalized=words(clause.text)
        var negated=false
        for phrase in [" do not "," don t "," does not "," doesn t "," never "," must not "," should not "]:
            if normalized.contains(phrase):negated=true;break
        if not negated and (not explicit or (actor_id in current and (current.size()==1 or shared_scope))):relevant.append(clause.text)
        else:skipped+=1
    return {"text":"; ".join(relevant),"skipped":skipped,"explicit":explicit}

static func planted_foot(instruction: String) -> String:
    var re=RegEx.new()
    re.compile("\\b(?:stand|stands|standing|balance|balances|balancing)\\s+on\\s+(?:(?:her|his|their|the)\\s+)?(left|right|one)\\s+foot\\b")
    var result=re.search(instruction.to_lower())
    return result.get_string(1) if result!=null else ""
