package com.abrah.nightmare.npu

fun main() {
    val audio = "\nnon_diegetic_music: continuous tango"
    fun shot(action: String) = "detailed_description:\n[Shot 1] $action" + audio
    val wide = shot("He removes her hat and throws it down. Camera tracks both dancers.")
    val guided = H3FollowPerson.guide(wide,true)
    val retry = H3FollowPerson.retryGuide(guided,6,5,"EDGE_RISK","LEFT")
    val orbit = shot("Camera orbits both dancers.")
    val fixed = shot("Camera stays fixed.")
    val close = shot("[Camera framing: close-up] Both faces remain visible.")
    val transition = shot("Start full-body. Zoom in to faces only. [Camera transition: 70%]")
    val medium = shot("Start medium shot. Zoom in to faces only. [Camera transition: 70%]")
    val transitionGuide = H3FollowPerson.guide(transition,true)
    val transitionRetry = H3FollowPerson.retryGuide(transitionGuide,3,4)
    val checks = listOf(
        "wide reserves shoe space" to guided.contains(H3CameraRule.WIDE_CLEARANCE),
        "wide tracks group in both axes" to guided.contains(H3CameraRule.TRACK_PAIR),
        "detached hat is not target" to guided.contains("let it leave the frame while the camera stays with the people"),
        "wide preserves original action and audio" to guided.endsWith(wide.substringAfter("detailed_description:\n")),
        "wide guide idempotent" to (guided == H3FollowPerson.guide(guided,true)),
        "retry retains reserve and direction" to (retry.contains(H3CameraRule.WIDE_CLEARANCE) && retry.contains("toward the left")),
        "retry does not duplicate generated rules" to (Regex(H3CameraRule.MARKER).findAll(retry).count()==1),
        "orbit remains directed" to (H3FollowPerson.guide(orbit,true).contains(H3CameraRule.DIRECTED) && !H3FollowPerson.guide(orbit,true).contains(H3CameraRule.TRACK_PAIR)),
        "fixed shot not forced to track" to (H3FollowPerson.guide(fixed,true).contains(H3CameraRule.DIRECTED) && !H3FollowPerson.guide(fixed,true).contains(H3CameraRule.TRACK_PAIR)),
        "close shot not forced to show shoes" to !H3FollowPerson.guide(close,true).contains(H3CameraRule.WIDE_CLEARANCE),
        "close retry ignores horizontal wide correction" to !H3FollowPerson.retryGuide(close,6,5,"EDGE_RISK","LEFT").contains(H3CameraRule.WIDE_CLEARANCE),
        "full body opening before 70 percent" to (H3FollowPerson.fullBodyUntil(transition)==.7f),
        "transition first attempt and retry reserve shoe space" to (transitionGuide.contains(H3CameraRule.WIDE_CLEARANCE) && transitionRetry.contains(H3CameraRule.WIDE_CLEARANCE)),
        "extreme close may crop limbs after transition" to transitionRetry.contains("shoulders and limbs may leave"),
        "medium timing preserved without full body validation" to (H3FollowPerson.transitionStart(medium)==.7f && H3FollowPerson.fullBodyUntil(medium)==null),
        "medium transition no extra shoe rule" to !H3FollowPerson.guide(medium,true).contains(H3CameraRule.WIDE_CLEARANCE),
        "plain full body opening without tag" to (H3FollowPerson.fullBodyUntil(shot("Start full-body. Zoom in to a close-up."))==.5f),
        "explicit full-body tag wins" to (H3FollowPerson.fullBodyUntil(shot("[Camera framing: full-body] Zoom in. [Camera transition: 70%]"))==null),
        "negated opening does not force full body" to (H3FollowPerson.fullBodyUntil(shot("Do not start full-body. Close-up. [Camera transition: 70%]"))==null),
        "close-up audio preserved" to transitionRetry.endsWith(audio)
    )
    for ((name,ok) in checks) check(ok) { name }
    println("${checks.size}/${checks.size} camera prevention checks passed")
}
