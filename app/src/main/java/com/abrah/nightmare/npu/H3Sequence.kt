package com.abrah.nightmare.npu

import java.util.Locale

/** One explicit, editable interchange format for H3 and Director. Indices are one-based. */
object H3Sequence {
    const val VERSION="sequence-v2-review-704"
    enum class Source { AUTO, MANUAL, DIRECTOR, CONTROL702 }
    data class Shot(val number:Int,val firstFrame:Int,val frames:Int,val action:String,
                    val before:Map<String,String>,val after:Map<String,String>,val event:String?,
                    val pose:Boolean,val camera:String,val prompt:String)
    data class Plan(val source:Source,val original:String,val shots:List<Shot>,val range:IntRange,val fps:Int) {
        val total get()=shots.last().firstFrame+shots.last().frames
        fun roles(active:List<String>,index:Int)=active.filter { it!="reference_pose" || shots[index].pose }
        fun indices(active:List<String>,index:Int)=roles(active,index).map { active.indexOf(it) }
        fun address()="$VERSION/$source/$range/$fps/$original/"+shots.joinToString("\u0000"){it.toString()}
    }
    private val label=Regex("""(?i)\[shot\s+([^\]]*)\]""")
    private val time=Regex("""\b(\d+):(\d{2})\.(\d{3})\b""")
    private val field=Regex("""(?i)(?:subject_definitions|summary|retention_analysis|detailed_description|overall_soundscape|non_diegetic_music|integrated_multimodal_description):""")
    private val name=Regex("[A-Za-z][A-Za-z0-9_.-]*")
    private fun local(text:String,first:Int,frames:Int,fps:Int):String {
        val result=time.replace(text){ m ->
            val (mm,ss,ms)=m.destructured
            require(ss.toInt()<60)
            val offset=(mm.toLong()*60+ss.toInt())*1000+ms.toInt()-(first*1000L+fps/2)/fps
            require(offset in -1..(frames-1)*1000L/fps+1){"Timestamp outside shot: ${m.value}"}
            String.format(Locale.ROOT,"%02d:%02d.%03d",offset.coerceAtLeast(0)/60000,offset.coerceAtLeast(0)/1000%60,offset.coerceAtLeast(0)%1000)
        }
        require(!Regex("""(?i)\bshot\s*\d|\bat\s+\d+:\d{2}(?![.\d])""").containsMatchIn(result)){"Resolve cross-shot labels or use global MM:SS.mmm"}
        return result
    }
    // Produce a draft only. All shared text remains available for explicit owner classification.
    fun draft(master:String):String?{
        val visual=Regex("""(?m)^[ \t]*(?:detailed_description|integrated_multimodal_description):""").find(master)?:return null
        val start=visual.range.last+1
        val end=field.find(master,start)?.range?.first?:master.length
        val first=label.find(master,start)?.range?.first?:return null
        if(first>=end)return null
        val shared=(master.take(first)+"\n"+master.drop(end)).lines()
            .filter { it.isNotBlank() }.joinToString("\n"){"@story "+it.trim()}
        return "@h3 AUTO 1-2\n$shared\n@static \n"+master.substring(first,end).trim()
    }
    data class Legacy(val original:String,val shared:String,val actions:List<String>,val source:Source,
                      val frames:Int,val fps:Int,val conflict:Boolean)
    data class Edit(val action:String,val result:String="",val pose:Boolean=false,val repeat:Boolean=false,val hold:Boolean=false)

    /** Extract candidates without interpreting shared prose or changing the project. */
    fun legacy(master:String,manual:String?,count:Int,frames:Int,fps:Int):List<Legacy>{
        val text=master.trim().replace("\r\n","\n")
        if(text.startsWith("@h3 "))return emptyList()
        val section=Regex("""(?im)^[ \t]*(?:detailed_description|integrated_multimodal_description):""").find(text)
        val start=section?.range?.last?.plus(1)?:0
        val end=field.find(text,start)?.range?.first?:text.length
        val detail=text.substring(start,end)
        val marks=label.findAll(detail).toList()
        val candidates=mutableListOf<Legacy>()
        val original=if(manual.isNullOrBlank())master else "$master\nManual lines:\n$manual"
        val shared=if(marks.isEmpty())text else text.take(start+marks.first().range.first)+"\n"+text.drop(end)
        fun add(rows:List<String>,source:Source){
            require(rows.size in 2..120){"Review supports 2 to 120 shots"}
            candidates+=Legacy(original,shared,rows,source,frames,fps,count>1 && count!=rows.size)
        }
        if(marks.isNotEmpty()){
            require(marks.size<=120 && marks.withIndex().all { (i,m)->m.groupValues[1]=="${i+1}" }){
                "Fix missing or duplicate shot numbers before review"
            }
        }
        fun action(i:Int)=detail.substring(marks[i].range.last+1,marks.getOrNull(i+1)?.range?.first?:detail.length).trim()
        if(marks.size>=2)add(marks.indices.map(::action),Source.AUTO)
        if(!manual.isNullOrBlank() || count>1 && marks.size<2){
            require(count in 1..120)
            val first=if(marks.isNotEmpty())action(0) else detail.trim()
            val rows=listOf(first)+manual.orEmpty().lines()
            add(rows+List((count-rows.size).coerceAtLeast(0)){""},Source.MANUAL)
        }
        return candidates
    }

    fun reviewed(input:Legacy,first:Int,edits:List<Edit>,traits:String,initial:String):Plan{
        require(first>=1 && edits.size in 2..4 && first<=input.actions.size-edits.size+1){"Choose 2–4 consecutive shots within the project"}
        fun clean(s:String):String{
            val value=s.trim()
            require(!field.containsMatchIn(value) && !label.containsMatchIn(value) &&
                value.lines().none { it.trimStart().startsWith("@") } && '|' !in value){
                "Use plain text in each field. Remove section headings or vertical bars."
            }
            return value
        }
        val range=first..first+edits.size-1
        val opening=clean(initial).replace('\n',' ')
        val fixed=clean(traits).replace('\n',' ').ifBlank { "Keep the supplied subject identities and current setting." }
        val spec=buildString {
            appendLine("@h3 AUTO ${range.first}-${range.last}")
            appendLine("@static $fixed")
            if(opening.isNotEmpty())appendLine("@state scene=$opening")
            input.actions.indices.forEach { i->
                append("[Shot ${i+1}] ")
                if(i+1 !in range){appendLine("@hold");return@forEach}
                val edit=edits[i+1-first]
                val action=clean(edit.action)
                require(action.isNotBlank() || edit.hold){"Shot ${i+1} needs an action or an explicit hold"}
                require(!edit.hold || action.isBlank()){"Clear movement before selecting Hold"}
                append(action)
                if(edit.hold)append(" | @hold")
                if(edit.pose)append(" | @pose")
                if(edit.repeat)append(" | @repeat")
                if(edit.result.isNotBlank()){
                    require(opening.isNotBlank()){"Add a starting state before scheduling a change"}
                    append(" | @event change${i+1} | @set scene="+clean(edit.result).replace('\n',' '))
                }
                appendLine()
            }
        }
        val plan=requireNotNull(resolve(spec,null,1,input.frames,input.fps))
        return plan.copy(source=input.source,original=input.original,shots=plan.shots.mapIndexed { i,s ->
            if(i+1 in range)s else s.copy(action=input.actions[i],before=emptyMap(),after=emptyMap(),prompt="")
        })
    }
    fun resolve(master:String,manual:String?,count:Int,frames:Int,fps:Int):Plan? {
        val text=master.trim().replace("\r\n","\n")
        val first=text.substringBefore('\n')
        val marks=label.findAll(text).filterNot {
            text.substring(text.lastIndexOf('\n',it.range.first)+1,it.range.first).trimStart().startsWith("@story ")
        }.toList()
        if(!first.startsWith("@h3 ")){
            if(count<=1 && manual.isNullOrBlank() && (marks.isEmpty() || marks.size==1 && marks.single().groupValues[1]=="1"))return null
            error("Legacy multipart held for review. Keep the original. In a copy add @h3 AUTO 1-2, separate @story / @static / @state id=value, then numbered actions. For manual lines use @h3 MANUAL 1-2. Global sections cannot be dispatched unchanged.")
        }
        val header=first.split(Regex("\\s+"))
        require(header.size==3 && frames>1 && fps>0){"Use @h3 AUTO|MANUAL|DIRECTOR first-last"}
        val source=Source.valueOf(header[1].uppercase(Locale.ROOT))
        val selection=header[2].split('-').map { it.toInt() }
        require(selection.size==2)
        val range=selection[0]..selection[1]
        require(range.first>=1 && range.last>range.first && range.last-range.first<4){"Diagnostic range must contain 2–4 shots"}
        if(source==Source.CONTROL702){
            require(manual.isNullOrBlank()){"702 comparison accepts only numbered reference plans"}
            val original=text.substringAfter('\n')
            val old=requireNotNull(H3ShotPlan.compile(original,frames,fps))
            require(old.count>=range.last && (count==1 || old.count==count))
            return Plan(source,text,old.prompts.mapIndexed { i,p ->
                Shot(i+1,i*(frames-1),frames,"702 control: inspect the original local action before acceptance",
                    emptyMap(),emptyMap(),null,true,"",p)
            },range,fps)
        }
        val prefix=text.substring(first.length,marks.firstOrNull()?.range?.first?:text.length)
        val traits=mutableListOf<String>()
        val state=linkedMapOf<String,String>()
        fun assign(line:String,into:MutableMap<String,String>){
            val id=line.substringBefore('=').trim()
            val value=line.substringAfter('=',"").trim()
            require(name.matches(id)&&value.isNotEmpty() && into.put(id,value)==null){"Missing or duplicate state $id"}
        }
        for(line in prefix.lines().map(String::trim).filter { it.isNotEmpty() }){
            when {
                line.startsWith("@story ")->continue
                line.startsWith("@static ")->traits+=line.removePrefix("@static ")
                line.startsWith("@state ")->assign(line.drop(7),state)
                line=="detailed_description:"->continue
                else->throw IllegalArgumentException("Review shared prose. Mark each line @story (never sent), @static (permanent), or @state id=value.")
            }
        }
        require(traits.isNotEmpty() && traits.all { it.isNotBlank() }){"Confirm permanent traits with @static"}
        for(value in traits+state.values)require(!field.containsMatchIn(value) && !time.containsMatchIn(value) &&
            !Regex("""(?i)\b(beginning|initially|finally|concludes?|later|first shot|last shot|finale|ending)\b""").containsMatchIn(value)){"Move temporal clauses to @story or individual actions"}
        val rows=if(source==Source.MANUAL){
            require(marks.isEmpty() && !manual.isNullOrBlank()){"MANUAL requires one explicit line per shot and no numbered source"}
            manual.lines()
        }else{
            require(manual.isNullOrBlank()){"Choose one source. Clear competing manual actions in the copy."}
            marks.mapIndexed { i,m ->
                require(m.groupValues[1]=="${i+1}"){"Expected [Shot ${i+1}]"}
                text.substring(m.range.last+1,marks.getOrNull(i+1)?.range?.first?:text.length)
            }
        }
        require(rows.size in 2..120 && range.last<=rows.size && (count==1 || count==rows.size)){"Require 2–120 actions matching the selected range and explicit parts count"}
        val seen=mutableSetOf<String>()
        val actions=mutableSetOf<String>()
        val shots=rows.mapIndexed { i,row ->
            val before=state.toMap()
            val changes=linkedMapOf<String,String>()
            val body=mutableListOf<String>()
            var event:String?=null
            var pose=false
            var camera=""
            var repeat=false
            var hold=false
            var sound="Local sound of this scene."
            var music="Continue the current musical setting."
            for(piece in row.split('\n','|').map(String::trim).filter { it.isNotEmpty() })when{
                piece.startsWith("@set ")->assign(piece.drop(5),changes)
                piece.startsWith("@event ")->{
                    val id=piece.drop(7)
                    require(event==null && name.matches(id))
                    event=id
                }
                piece=="@pose"->pose=true
                piece=="@repeat"->repeat=true
                piece=="@hold"->hold=true
                piece.startsWith("@camera ")->camera=piece.drop(8)
                piece.startsWith("@sound ")->sound=piece.drop(7)
                piece.startsWith("@music ")->music=piece.drop(7)
                else->{require(!piece.startsWith("@")){"Unknown directive: $piece"};body+=piece}
            }
            require(changes.keys.all { it in state } && (changes.isEmpty() || event!=null)){"Declare starting state and @event for changes in shot ${i+1}"}
            require(!hold || changes.isEmpty() && event==null && !repeat){"Hold cannot change state"}
            require(body.isNotEmpty()||hold){"Missing shot ${i+1}. Use @hold explicitly."}
            if(event!=null)require(seen.add(event)||repeat){"Repeated event $event requires @repeat"}
            val start=i*(frames-1)
            require(!Regex("""(?i)<(?:lora|lyco):""").containsMatchIn(row)){"Specify adapters on the project, outside manual actions"}
            val action=local((if(hold)"Hold the accepted pose. " else "")+body.joinToString("\n"),start,frames,fps)
            require(hold || actions.add(action.lowercase(Locale.ROOT)) || repeat){"Repeated movement requires @repeat"}
            state.putAll(changes)
            val static=traits.joinToString(" ")
            val current=before.entries.joinToString("; "){"${it.key}: ${it.value}"}
            val result=changes.entries.joinToString("; "){"${it.key}: ${it.value}"}
            val seconds=String.format(Locale.ROOT,"%.2f",frames.toDouble()/fps)
            val scoped=listOf(action,camera,sound,music,result)
            require(scoped.none { field.containsMatchIn(it)||label.containsMatchIn(it) }){"Move custom sections into local directives"}
            require(scoped.drop(1).none(time::containsMatchIn)){"Put timed cues in the action"}
            val prompt=listOf("subject_definitions:\n$static\n$current",
                "summary:\nOne continuous local shot. $action",
                "retention_analysis:\nPreserve identities and the current visible state. Scheduled changes take precedence over reference appearance.",
                "detailed_description:\nThe target video lasts $seconds seconds.\n[Shot 1] $action $camera"+
                    if(result.isEmpty())"" else " End state: $result.",
                "overall_soundscape:\n$sound","non_diegetic_music:\n$music").joinToString("\n\n")
            Shot(i+1,start,frames,action,before,state.toMap(),event,pose,camera,prompt)
        }
        return Plan(source,if(source==Source.MANUAL)"$text\n$manual" else text,shots,range,fps)
    }
    fun condition(shot:Shot,roles:List<String>,follow:Boolean,source:Source=Source.AUTO):String {
        if(shot.prompt.isEmpty())return ""
        if(source==Source.CONTROL702){
            val active=roles.toSet()
            val base=if(active.isEmpty())shot.prompt else H3Retention.merge(shot.prompt,
                H3ReferenceSheet.independentGuidance(active),"reference" in active && "reference_character_2" in active)
            return if(follow)H3FollowPerson.guide(base,"reference_character_2" in active) else base
        }
        require(!shot.pose || "reference_pose" in roles){"Pose requested but unavailable for shot ${shot.number}"}
        val labels=roles.mapIndexed { i,r ->
            "Picture ${i+1}: "+when(r){
                "reference"->"S1 identity, face and hair."
                "reference_character_2"->"S2 identity, face and hair."
                "reference_pose"->"Local pose only."
                "reference_environment"->"Setting and lighting only."
                else->error("Unknown role $r")
            }
        }.joinToString("\n")
        val p=shot.prompt.replace("retention_analysis:\n","retention_analysis:\n$labels\n")
        return if(follow)H3FollowPerson.guide(p,"reference_character_2" in roles).replaceFirst(
            "The camera follows the people, not their hands, detached clothing, thrown objects or scenery. When an object leaves their hands, let it leave the frame while the camera stays with the people.",
            "Keep the camera with the people.") else p
    }
}
