package com.abrah.nightmare.npu

import org.junit.Test
import org.junit.Assert.*

class H3SequenceTest {
    private val header="""@h3 AUTO 1-2
@story Opening accessory only. Finale: a hug.
@static S1 in blue, S2 in white. Gas lamps and snow.
@state gear=bare head
@state mug=held
@state door=open
"""
    private fun plan(s:String,lines:String?=null,count:Int=1)=H3Sequence.resolve(s,lines,count,56,24)!!
    private fun bad(s:String,lines:String?=null,count:Int=1){
        assertThrows(IllegalArgumentException::class.java){plan(s,lines,count)}
    }
    @Test fun scopedTransitionsAndRoles(){
        val p=plan(header+"""[Shot 1] Put on helmet | @set gear=worn | @event don | @pose
[Shot 2] At 00:02.292 remove helmet | @set gear=uncovered head | @event doff
[Shot 3] Walk
with a long stride.
[Shot 4] Deposit mug | @event place | @set mug=on table
[Shot 5] Close door | @set door=shut | @event close
[Shot 6] Final hug""")
        assertEquals("uncovered head",p.shots[2].before["gear"])
        assertTrue(p.shots[1].prompt.contains("00:00.000"))
        assertTrue(p.shots[2].prompt.contains("long stride"))
        val roles=listOf("reference","reference_character_2","reference_pose","reference_environment")
        p.shots.forEachIndexed { i,s ->
            val base=H3Sequence.condition(s,p.roles(roles,i),true)
            for(q in listOf(base,H3FollowPerson.retryGuide(base,2,1))){
                val final=H3AudioPrompt.apply(q)
                assertEquals(i==5,"hug" in final)
                assertEquals(i==1,"remove helmet" in final)
                assertTrue("Picture 2: S2" in final)
                assertTrue("Picture ${if(i==0)4 else 3}: Setting" in final)
                assertEquals(i==0,"Local pose only" in final)
                assertTrue("Gas lamps" in final && "Audio 1" in final)
            }
        }
    }
    @Test fun explicitModes(){
        val manual=header.replace("AUTO","MANUAL")
        assertEquals(2,plan(manual,"Walk\n@hold",2).shots.size)
        bad(manual,"Walk\n",2)
        bad(manual,"Walk\nWalk",2)
        bad(manual,"Walk\n@hold",3)
        assertEquals(2,plan(manual,"Walk\nWalk | @repeat").shots.size)
        val pair="[Shot 1] Walk [Shot 2] Turn"
        bad(header+pair,"A\nB")
        bad(header+pair.replace("2","3"))
        bad(header+pair.replace("2","1"))
        bad(header+pair.replace("Turn",""))
        bad(header+pair.replace("Turn","At 00:01.000 wave"))
        bad(header+"[Shot 1] Walk | @event go [Shot 2] Run | @event go")
        bad(header.replace("1-2","1-5")+pair)
        assertNull(H3Sequence.resolve("Plain legacy prompt",null,1,56,24))
        assertThrows(IllegalStateException::class.java){plan("summary: final hug\ndetailed_description: $pair")}
        for(n in listOf(85,120)){
            val p=plan(header.replace("AUTO","DIRECTOR")+(1..n).joinToString("\n"){"[Shot $it] Action $it"})
            assertEquals(1+n*55,p.total)
            assertEquals(n,p.shots.size)
            assertEquals(55*(n-1),p.shots.last().firstFrame)
        }
    }
    @Test fun migrationDoesNotDispatchSharedProse(){
        val original="""subject_definitions: adult with helmet at beginning
summary: final hug
retention_analysis: preserve [Shot 2] hero
detailed_description: park
[Shot 1] Walk
[Shot 2] Turn
overall_soundscape: future bell
non_diegetic_music: first theme"""
        val draft=H3Sequence.draft(original)!!
        assertTrue(draft.contains("future bell"))
        bad(draft)
        val approved=plan(draft.replace("@static ","@static Adult in a park."))
        assertTrue(approved.shots.all { "hug" !in it.prompt && "helmet" !in it.prompt && "future bell" !in it.prompt })
        assertEquals(2,approved.shots.size)
    }
    @Test fun existingProjectNeedsNoPromptRewrite(){
        val original="subject_definitions: temporary hat at beginning\nsummary: final hug\nretention_analysis: [Shot 7] reminder\ndetailed_description: park\n"+
            (1..85).joinToString("\n"){"[Shot $it] Motion $it\nline two."}+"\noverall_soundscape: bell\nnon_diegetic_music: theme"
        val input=H3Sequence.legacy(original,null,1,56,24).single()
        assertEquals(85,input.actions.size)
        val edits=input.actions.take(2).map { H3Sequence.Edit(it) }
        val plan=H3Sequence.reviewed(input,1,edits,"","")
        assertEquals(original,plan.original)
        assertEquals(4676,plan.total)
        assertEquals(1..2,plan.range)
        assertTrue(plan.shots[0].prompt.contains("Motion 1\nline two."))
        assertTrue(plan.shots.drop(2).all { it.prompt.isEmpty() })
        assertFalse(plan.shots.any { "hug" in it.prompt || "temporary hat" in it.prompt })
        val late=H3Sequence.reviewed(input,84,listOf(H3Sequence.Edit("At 03:10.208 move","held",true),H3Sequence.Edit("Step")),"Park","free")
        assertEquals(4565,late.shots[83].firstFrame)
        assertTrue("00:00.000" in late.shots[83].prompt)
        assertEquals("held",late.shots[84].before["scene"])
        assertThrows(IllegalArgumentException::class.java){H3Sequence.reviewed(input,85,edits,"","")}
        assertThrows(IllegalArgumentException::class.java){H3Sequence.reviewed(input,1,edits+edits+edits,"","")}
    }
    @Test fun legacyManualIsExplicit(){
        assertTrue(H3Sequence.legacy("Single clip",null,1,56,24).isEmpty())
        val input=H3Sequence.legacy("Stand","Step\n\nTurn",4,56,24).single()
        assertEquals(listOf("Stand","Step","","Turn"),input.actions)
        assertThrows(IllegalArgumentException::class.java){H3Sequence.reviewed(input,2,listOf(H3Sequence.Edit("Step"),H3Sequence.Edit("")),"","")}
        assertEquals(2,H3Sequence.legacy("[Shot 1] Stand [Shot 2] Turn","Step",2,56,24).size)
        assertThrows(IllegalArgumentException::class.java){H3Sequence.legacy("[Shot 1] Stand [Shot 3] Turn",null,1,56,24)}
    }
}
