#!/usr/bin/env python3
"""Experimental Android request switch. Apply AFTER normal ABI113 and ref2v staging.
Only pair this with an engine built from h3_native_anchor_experiment.py.
"""
from pathlib import Path
import sys

def once(s, old, new):
    if s.count(old) != 1:
        raise ValueError("Android anchor context mismatch: " + old[:120])
    return s.replace(old,new,1)

def stage(root):
    base=root/"app/src/main/java/com/abrah/nightmare"
    wan=base/"npu/WanVideoNode.kt"
    node=base/"npu/H3Node.kt"
    backend=base/"Backend.kt"
    w=wan.read_text()
    n=node.read_text()
    b=backend.read_text()
    w=once(w, '        val keepColours = p[WanParts.KEEP_COLOURS] != "false"', '''        val nativeAnchor = H3AnchorRequest.enabled(p[H3AnchorRequest.PARAM],
            node.type == H3Node.name && spec.id == ModelCatalog.MINIMAX_H3_REF.id,
            partCount, prof.sampler, prof.steps, prof.sigmas.isNotEmpty())
        val keepColours = p[WanParts.KEEP_COLOURS] != "false"''')
    w=once(w, '                "h3_follow_policy=9".takeIf { followPeople },', '''                "h3_follow_policy=9".takeIf { followPeople },
                H3AnchorRequest.cacheTag(nativeAnchor),''')
    w=once(w, 'guardPair = followPeople && twoPeople, cancelled = cancelled, shotSeedStrategy = shotSeedStrategy,',
        'guardPair = followPeople && twoPeople, cancelled = cancelled, shotSeedStrategy = shotSeedStrategy, nativeAnchor = nativeAnchor,')
    w=once(w, '        shotSeedStrategy: String = H3ShotSeeds.SEQUENTIAL,', '        shotSeedStrategy: String = H3ShotSeeds.SEQUENTIAL,\n        nativeAnchor: Boolean = false,')
    w=once(w, 'seed = shotSeed, steps = prof.steps, sampleMethod = prof.sampler, sigmas = prof.sigmas,',
        '''seed = shotSeed, steps = prof.steps,
                            sampleMethod = H3AnchorRequest.sampler(prof.sampler, nativeAnchor, pi, start != null,
                                H3FollowPerson.allowsRecentering(shotPrompt)), sigmas = prof.sigmas,''')
    n=once(n, '        Widget(WanVideoNode.SMOOTH, "bool", "false", hintRes = R.string.hint_wan_smooth),',
        '''        Widget(WanVideoNode.SMOOTH, "bool", "false", hintRes = R.string.hint_wan_smooth),
        Widget(H3AnchorRequest.PARAM, "bool", "false", hint = "Experimental native continuation anchor: four-step H3 Reference, later tracking shots only"),''')
    old='steps == 4 && sampleMethod == "euler" && sigmas.isEmpty()'
    if b.count(old)!=2:
        raise ValueError("Expected exactly two Ref2VA Euler schedule predicates")
    b=b.replace(old,'steps == 4 && com.abrah.nightmare.npu.H3AnchorRequest.isEuler(sampleMethod) && sigmas.isEmpty()')
    test=root/"app/src/test/java/com/abrah/nightmare/npu/H3NodeTest.kt"
    t=test.read_text()
    t=once(t, 'H3Node.SOUNDTRACK_WAV, H3ShotSeeds.PARAM) + WanParts.KNOBS,',
        'H3Node.SOUNDTRACK_WAV, H3ShotSeeds.PARAM, H3AnchorRequest.PARAM) + WanParts.KNOBS,')
    for path,data in [(wan,w),(node,n),(backend,b),(test,t)]:
        path.write_text(data)
if __name__=="__main__":
    stage(Path(sys.argv[1]))
