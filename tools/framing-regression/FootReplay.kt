package com.abrah.nightmare.npu
import com.abrah.nightmare.npu.H3FootClearance.State
fun main() {
var n=0
var accepted=0
var withheld=0
fun f(name:String, original:Boolean, expected:State, vararg people:Pair<Float,Float>) {
  val result=H3FootClearance.pair(people.map { (ankle, head) -> H3FootClearance.assess(ankle,head,1f,true) })
  check(result==expected) { "$name: $result != $expected" }
  if(original && result==State.LIKELY_CLEAR) accepted++
  if(!original && result!=State.LIKELY_CLEAR) withheld++
  n++
}
f("white_attempt1_35_original", true, State.LIKELY_CLEAR, 0.90659374f to 0.13710091f, 0.91641808f to 0.13940591f)
f("white_attempt1_40_original", true, State.LIKELY_CLEAR, 0.89745897f to 0.13332956f, 0.90774727f to 0.13907340f)
f("white_attempt1_45_original", true, State.LIKELY_CLEAR, 0.91976327f to 0.13023418f, 0.91211957f to 0.13409397f)
f("white_attempt1_50_original", true, State.TIGHT, 0.92816764f to 0.12866595f, 0.93556112f to 0.13679898f)
f("white_attempt1_55_original", true, State.TIGHT, 0.91862649f to 0.12508519f, 0.93539083f to 0.14311390f)
f("white_attempt2_30_original", true, State.LIKELY_CLEAR, 0.90780926f to 0.13443959f, 0.92103934f to 0.13411376f)
f("white_attempt2_35_original", true, State.LIKELY_CLEAR, 0.89872754f to 0.12535426f, 0.90853596f to 0.13275684f)
f("white_attempt2_40_original", true, State.LIKELY_CLEAR, 0.91229486f to 0.12884651f, 0.90385538f to 0.13623229f)
f("white_attempt1_35_crop04", false, State.TIGHT, 0.94894618f to 0.14265905f, 0.94669145f to 0.14505750f)
f("white_attempt1_40_crop04", false, State.TIGHT, 0.92758858f to 0.13873481f, 0.92701173f to 0.14471151f)
f("white_attempt1_45_crop04", false, State.UNKNOWN)
f("white_attempt1_50_crop04", false, State.UNKNOWN)
f("white_attempt1_55_crop04", false, State.UNKNOWN)
f("white_attempt2_30_crop04", false, State.UNKNOWN)
f("white_attempt2_35_crop04", false, State.TIGHT, 0.93482608f to 0.13043619f, 0.93998563f to 0.13813888f)
f("white_attempt2_40_crop04", false, State.UNKNOWN)
for (crop in listOf("crop10","crop20")) {
  for (name in listOf("white_attempt1_35","white_attempt1_40","white_attempt1_45","white_attempt1_50","white_attempt1_55","white_attempt2_30","white_attempt2_35","white_attempt2_40")) f("${name}_$crop",false,State.UNKNOWN)
}
check(n==32 && accepted==6 && withheld==24)
println("32/32 recorded fixtures: $accepted/8 originals likely clear; $withheld/24 cropped controls withheld")
check(H3FootClearance.assess(Float.NaN,.1f,1f,true)==State.UNKNOWN)
check(H3FootClearance.assess(.9f,.1f,0f,true)==State.UNKNOWN)
check(H3FootClearance.assess(1.1f,.1f,1f,true)==State.UNKNOWN)
check(H3FootClearance.assess(.8f,-.1f,1f,true)==State.UNKNOWN)
check(H3FootClearance.assess(850f,900f,1000f,false)==State.LIKELY_CLEAR)
check(H3FootClearance.assess(950f,900f,1000f,false)==State.TIGHT)
check(H3FootClearance.pair(listOf(State.LIKELY_CLEAR))==State.UNKNOWN)
check(H3FootClearance.pair(listOf(State.LIKELY_CLEAR,State.UNKNOWN))==State.UNKNOWN)
check(H3FootClearance.pair(listOf(State.TIGHT,State.UNKNOWN))==State.TIGHT)
println("9/9 geometry and missing-evidence controls passed")
}
