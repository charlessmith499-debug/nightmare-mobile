package com.abrah.nightmare.npu

/**
 * Phone-side H3 continuation contract. This is deliberately separate from the
 * Director tablet: the phone owns engine capability and shot-boundary policy.
 *
 * A native continuation ABI must be explicitly verified before it can be used.
 * ABI114 alone has no latent continuation fields. Never infer compatibility
 * from an upstream ABI number or from the existence of a latent file.
 */
internal object H3ContinuationPolicy {
    const val CURRENT_ENGINE_ABI = 114
    const val REQUIRED_CONTINUATION_ABI = 115

    data class Shot(
        val width: Int,
        val height: Int,
        val fps: Int,
        val frames: Int,
        val hasOpeningImage: Boolean,
        val hasTimedGuides: Boolean,
        val hardCut: Boolean,
        val audioEnabled: Boolean,
    )

    data class NativeCapability(
        val engineAbi: Int,
        val pairedBackendVerified: Boolean,
        val supportsGuidedContinuation: Boolean,
        val supportsAudioContinuation: Boolean,
        val supportsExactOverlapAssembly: Boolean = false,
    )

    data class Decision(val enabled: Boolean, val overlapFrames: Int = 0) {
        init { require(!enabled || overlapFrames > 0) }
    }

    /**
     * Fail closed until a paired native engine can consume *both* the opening
     * image / timed guide path and latent continuation. Existing shots render
     * exactly as before while the native port is unfinished.
     */
    fun decide(previous: Shot?, next: Shot, capability: NativeCapability, requested: Boolean): Decision {
        if (!requested || previous == null || next.hardCut) return Decision(false)
        if (capability.engineAbi < REQUIRED_CONTINUATION_ABI ||
            !capability.pairedBackendVerified ||
            !capability.supportsGuidedContinuation ||
            !capability.supportsExactOverlapAssembly) return Decision(false)
        if (previous.width != next.width || previous.height != next.height ||
            previous.fps != next.fps || previous.audioEnabled != next.audioEnabled) return Decision(false)
        if (next.audioEnabled && !capability.supportsAudioContinuation) return Decision(false)
        // Upstream supports 5 or 22 retained frames. Preserve exact shot
        // duration by requiring enough frames to trim the overlap later.
        val overlap = if (previous.frames >= 22 && next.frames > 22) 22 else 5
        if (previous.frames < overlap || next.frames <= overlap) return Decision(false)
        return Decision(true, overlap)
    }
}
