package com.abrah.nightmare.npu
import com.abrah.nightmare.npu.H3HeadTemporal.Box
import com.abrah.nightmare.npu.H3HeadTemporal.Frame
import com.abrah.nightmare.npu.H3HeadTemporal.State
fun main() {
val white_attempt1=listOf(
Frame(0,2,Box(0.339622f,0.034073f,0.603640f,0.981826f),null),
Frame(5,2,Box(0.336487f,0.032846f,0.598228f,0.981108f),null),
Frame(10,2,Box(0.331469f,0.034810f,0.585900f,0.984441f),null),
Frame(15,2,Box(0.323853f,0.034673f,0.578346f,0.988617f),null),
Frame(20,2,Box(0.320577f,0.033582f,0.570885f,0.988356f),null),
Frame(25,2,Box(0.311032f,0.024075f,0.564900f,0.991432f),null),
Frame(30,2,Box(0.325715f,0.026961f,0.573624f,0.994782f),null),
Frame(35,1,Box(0.313157f,0.042963f,0.553115f,0.991009f),listOf(Box(0.347988f,0.060977f,0.434780f,0.198078f),Box(0.445572f,0.058145f,0.534405f,0.197551f))),
Frame(40,1,Box(0.317080f,0.053941f,0.541511f,0.985705f),listOf(Box(0.347542f,0.064883f,0.431078f,0.198212f),Box(0.435453f,0.063730f,0.520212f,0.202803f))),
Frame(45,1,Box(0.300626f,0.058972f,0.525958f,0.983981f),listOf(Box(0.420264f,0.071051f,0.504907f,0.205145f),Box(0.351203f,0.070557f,0.432086f,0.200792f))),
Frame(50,1,Box(0.301099f,0.070043f,0.521478f,0.998064f),listOf(Box(0.350292f,0.068919f,0.416355f,0.197585f),Box(0.401567f,0.070720f,0.485001f,0.207519f))),
Frame(55,1,Box(0.302533f,0.069864f,0.499250f,0.995018f),listOf(Box(0.367435f,0.065158f,0.472707f,0.208271f),Box(0.344576f,0.066417f,0.406273f,0.191503f))),
)
val white_attempt2=listOf(
Frame(0,2,Box(0.340343f,0.034652f,0.604398f,0.980602f),null),
Frame(5,2,Box(0.338016f,0.037836f,0.598455f,0.985477f),null),
Frame(10,2,Box(0.328902f,0.038949f,0.594776f,0.988102f),null),
Frame(15,2,Box(0.325333f,0.043922f,0.594316f,0.987472f),null),
Frame(20,2,Box(0.326511f,0.045917f,0.580897f,0.989456f),null),
Frame(25,2,Box(0.335757f,0.018400f,0.575156f,0.995596f),null),
Frame(30,1,Box(0.344580f,0.066069f,0.581536f,0.994545f),listOf(Box(0.377674f,0.068710f,0.460221f,0.203149f),Box(0.465868f,0.065468f,0.550061f,0.199582f))),
Frame(35,1,Box(0.339524f,0.075729f,0.572824f,0.989940f),listOf(Box(0.450150f,0.069939f,0.539441f,0.202696f),Box(0.386928f,0.072061f,0.466992f,0.197415f))),
Frame(40,1,Box(0.332407f,0.082563f,0.552894f,0.991668f),listOf(Box(0.433348f,0.069945f,0.523495f,0.206177f),Box(0.394008f,0.069445f,0.458648f,0.198292f))),
Frame(45,1,Box(0.338459f,0.075167f,0.527141f,0.984381f),listOf(Box(0.395181f,0.064260f,0.504597f,0.201490f))),
Frame(50,1,Box(0.336295f,0.055600f,0.519782f,0.985730f),listOf(Box(0.385860f,0.055493f,0.487649f,0.195240f))),
Frame(55,1,Box(0.326603f,0.053428f,0.504146f,0.986309f),listOf(Box(0.379390f,0.052925f,0.481552f,0.189986f))),
)
val blue_drift=listOf(
Frame(0,2,Box(0.290857f,0.033885f,0.574740f,0.991531f),null),
Frame(5,2,Box(0.258387f,0.036782f,0.544921f,0.999850f),null),
Frame(10,2,Box(0.224869f,0.041431f,0.504450f,0.996903f),null),
Frame(15,2,Box(0.192194f,0.047293f,0.460993f,0.996610f),null),
Frame(20,2,Box(0.153508f,0.062214f,0.420557f,0.999926f),null),
Frame(25,2,Box(0.117106f,0.029099f,0.378514f,1.000000f),null),
Frame(30,1,Box(0.082776f,0.068532f,0.343869f,0.999077f),listOf(Box(0.115749f,0.073229f,0.210219f,0.211701f),Box(0.236906f,0.105997f,0.324052f,0.222134f))),
Frame(35,1,Box(0.044024f,0.078232f,0.282804f,0.995495f),null),
Frame(40,1,Box(0.007389f,0.087015f,0.222399f,0.998324f),null),
Frame(45,1,Box(0.010213f,0.089940f,0.186508f,1.000000f),null),
Frame(50,1,Box(0.001104f,0.097827f,0.137596f,0.994566f),null),
Frame(55,1,Box(0.001961f,0.100031f,0.103951f,0.986643f),null),
)
for ((name,frames) in listOf("white1" to white_attempt1,"white2" to white_attempt2,"blue" to blue_drift)) {
val states=H3HeadTemporal.assess(frames,24); println("$name $states calls="+frames.count {H3HeadTemporal.needsHeads(it)})
check(if(name=="blue") states.last()==State.EDGE_RISK else states.none {it==State.EDGE_RISK})
}
check(H3HeadTemporal.assess(white_attempt1,24).count{it==State.HEAD_PAIR}==5)
check(H3HeadTemporal.assess(white_attempt2,24).count{it==State.HEAD_PAIR}==3)
check(H3HeadTemporal.assess(white_attempt2,24).count{it==State.POSSIBLE_OCCLUSION}==3)
val b=Box(.3f,.05f,.6f,.95f); val a=Box(.38f,.05f,.46f,.18f); val c=Box(.48f,.05f,.56f,.18f)
fun assess(vararg f:Frame)=H3HeadTemporal.assess(f.toList(),24).last()
check(assess(Frame(0,1,b,listOf(a,a)))==State.UNKNOWN)
check(assess(Frame(0,1,b,listOf(a,c,Box(.7f,.8f,.8f,.9f))))==State.HEAD_PAIR)
check(assess(Frame(0,2,b),Frame(5,1,b,null))==State.UNKNOWN)
check(assess(Frame(0,2,b),Frame(30,1,b,listOf(a)))==State.UNKNOWN)
check(assess(Frame(0,2,b),Frame(5,1,Box(.01f,.05f,.3f,.95f),listOf(a,c)))==State.EDGE_RISK)
check(assess(Frame(0,2,b),Frame(5,1,b,listOf(a)),Frame(10,1,b,listOf(a)),Frame(15,1,b,listOf(a)),Frame(20,1,b,listOf(a)))==State.UNKNOWN)
println("12/12 assertions passed")

fun decide(frames:List<Frame>):H3HeadAcceptance.Decision {
    val states=H3HeadTemporal.assess(frames,24)
    // Saved sheets do not prove independent full-body clearance for head-only frames.
    val evidence=frames.zip(states).map { (f,state) -> H3HeadAcceptance.Evidence(state, f.people==2 && f.body!!.t>.025f && f.body.b<.975f) }
    return H3HeadAcceptance.decide(evidence,true,false,true,false)
}
check(decide(white_attempt1)==H3HeadAcceptance.Decision.REVIEW)
check(decide(white_attempt2)==H3HeadAcceptance.Decision.REVIEW)
check(decide(blue_drift)==H3HeadAcceptance.Decision.RETRY)
val p1=H3HeadAcceptance.Evidence(State.POSE_PAIR,true)
val h1=H3HeadAcceptance.Evidence(State.HEAD_PAIR,true)
val unverified=H3HeadAcceptance.Evidence(State.HEAD_PAIR,false)
val edge=H3HeadAcceptance.Evidence(State.EDGE_RISK,false)
val unknown=H3HeadAcceptance.Evidence(State.UNKNOWN,false)
val occlusion=H3HeadAcceptance.Evidence(State.POSSIBLE_OCCLUSION,false)
fun policy(vararg e:H3HeadAcceptance.Evidence,complete:Boolean=true,close:Boolean=false,rejected:Boolean=true,end:Boolean=true)=H3HeadAcceptance.decide(e.toList(),complete,close,rejected,end)
check(policy(p1,h1,p1)==H3HeadAcceptance.Decision.ACCEPT)
check(policy(p1,h1,p1,end=false)==H3HeadAcceptance.Decision.REVIEW)
check(policy(p1,unverified,p1)==H3HeadAcceptance.Decision.REVIEW)
check(policy(p1,h1,occlusion)==H3HeadAcceptance.Decision.REVIEW)
check(policy(p1,h1,unknown)==H3HeadAcceptance.Decision.BASELINE)
check(policy(p1,h1,edge,edge)==H3HeadAcceptance.Decision.RETRY)
check(policy(edge,edge,edge,p1)==H3HeadAcceptance.Decision.RETRY)
check(policy(p1,h1,edge)==H3HeadAcceptance.Decision.BASELINE)
check(policy(p1,h1,complete=false)==H3HeadAcceptance.Decision.BASELINE)
check(policy(p1,h1,close=true)==H3HeadAcceptance.Decision.BASELINE)
check(policy(p1,unverified,rejected=false)==H3HeadAcceptance.Decision.BASELINE)
check(policy()==H3HeadAcceptance.Decision.BASELINE)
println("15/15 acceptance assertions passed (3 recorded + 12 simulated)")
}
