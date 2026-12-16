package com.abrah.nightmare.npu
import com.abrah.nightmare.npu.H3HorizontalEvidence.Observation
import com.abrah.nightmare.npu.H3HorizontalEvidence.Status
import com.abrah.nightmare.npu.H3HorizontalEvidence.Warning
import com.abrah.nightmare.npu.H3HorizontalEvidence.Direction
fun main() {
    val white_attempt1 = H3HorizontalEvidence.assess(listOf(Observation(0, 0.339622f, 0.603640f), Observation(5, 0.336487f, 0.598228f), Observation(10, 0.331469f, 0.585900f), Observation(15, 0.323853f, 0.578346f), Observation(20, 0.320577f, 0.570885f), Observation(25, 0.311032f, 0.564900f), Observation(30, 0.325715f, 0.573624f), Observation(35, 0.313157f, 0.553115f), Observation(40, 0.317080f, 0.541511f), Observation(45, 0.300626f, 0.525958f), Observation(50, 0.301099f, 0.521478f), Observation(55, 0.302533f, 0.499250f)), 24)
    check(white_attempt1.status == Status.NO_EDGE_EVIDENCE && white_attempt1.firstWarning == null)
    println("white_attempt1: $white_attempt1")
    val white_attempt2 = H3HorizontalEvidence.assess(listOf(Observation(0, 0.340343f, 0.604398f), Observation(5, 0.338016f, 0.598455f), Observation(10, 0.328902f, 0.594776f), Observation(15, 0.325333f, 0.594316f), Observation(20, 0.326511f, 0.580897f), Observation(25, 0.335757f, 0.575156f), Observation(30, 0.344580f, 0.581536f), Observation(35, 0.339524f, 0.572824f), Observation(40, 0.332407f, 0.552894f), Observation(45, 0.338459f, 0.527141f), Observation(50, 0.336295f, 0.519782f), Observation(55, 0.326603f, 0.504146f)), 24)
    check(white_attempt2.status == Status.NO_EDGE_EVIDENCE && white_attempt2.firstWarning == null)
    println("white_attempt2: $white_attempt2")
    val blue_drift = H3HorizontalEvidence.assess(listOf(Observation(0, 0.290857f, 0.574740f), Observation(5, 0.258387f, 0.544921f), Observation(10, 0.224869f, 0.504450f), Observation(15, 0.192194f, 0.460993f), Observation(20, 0.153508f, 0.420557f), Observation(25, 0.117106f, 0.378514f), Observation(30, 0.082776f, 0.343869f), Observation(35, 0.044024f, 0.282804f), Observation(40, 0.007389f, 0.222399f), Observation(45, 0.010213f, 0.186508f), Observation(50, 0.001104f, 0.137596f), Observation(55, 0.001961f, 0.103951f)), 24)
    check(blue_drift.status == Status.EDGE_RISK && blue_drift.firstWarning == Warning(20, Direction.LEFT))
    println("blue_drift: $blue_drift")
    check(H3HorizontalEvidence.assess(listOf(null),24).status == Status.UNKNOWN)
    check(H3HorizontalEvidence.assess(emptyList(),24).status == Status.UNKNOWN)
    check(H3HorizontalEvidence.assess(listOf(Observation(0,.3f,.5f),Observation(5,.01f,.2f)),24).status == Status.UNKNOWN)
    check(H3HorizontalEvidence.assess(listOf(Observation(0,.01f,.2f),null,Observation(10,.01f,.2f)),24).status == Status.UNKNOWN)
    check(H3HorizontalEvidence.assess(listOf(Observation(0,.4f,.6f),Observation(6,.5f,.7f),Observation(12,.6f,.8f),Observation(18,.7f,.9f)),24).firstWarning == Warning(18,Direction.RIGHT))
    check(H3HorizontalEvidence.assess(listOf(Observation(0,.5f,.4f)),24).status == Status.UNKNOWN)
    println("9/9 Kotlin replay checks passed")
}
