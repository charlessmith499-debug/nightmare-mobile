extends RefCounted
# Small deterministic selector for a user-authored pose. No model inference.
# Do not apply a clause explicitly addressing another or multiple actors.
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

static func selected(text: String,actors: Array,actor_id: String) -> Dictionary:
    var clauses=[]
    var explicit=false
    # Split sentence punctuation without corrupting decimal durations (e.g. 2.3 s).
    var boundaries=RegEx.new()
    boundaries.compile("(?<![0-9])[.]|[.](?![0-9])|[!?;]")
    var separated=boundaries.sub(text.replace("\n",";"),";",true)
    for clause in separated.split(";",false):
        var ids=mentions(clause,actors)
        if not ids.is_empty():explicit=true
        clauses.append({"text":clause.strip_edges(),"ids":ids})
    var relevant=[]
    var skipped=0
    var current: Array[String]=[]
    for clause in clauses:
        if not clause.ids.is_empty():current.assign(clause.ids)
        var normalized=words(clause.text)
        var negated=false
        for phrase in [" do not "," don t "," does not "," doesn t "," never "," must not "," should not "]:
            if normalized.contains(phrase):negated=true;break
        if not negated and (not explicit or (current.size()==1 and current[0]==actor_id)):relevant.append(clause.text)
        else:skipped+=1
    return {"text":"; ".join(relevant),"skipped":skipped}

static func planted_foot(instruction: String) -> String:
    var re=RegEx.new()
    re.compile("\\b(?:stand|stands|standing|balance|balances|balancing)\\s+on\\s+(?:(?:her|his|their|the)\\s+)?(left|right|one)\\s+foot\\b")
    var result=re.search(instruction.to_lower())
    return result.get_string(1) if result!=null else ""
