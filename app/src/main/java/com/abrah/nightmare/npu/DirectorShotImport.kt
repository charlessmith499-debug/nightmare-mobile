package com.abrah.nightmare.npu

import java.io.File

/**
 * Entry point for the Director.ShotGuides.1 importer, deliberately separate from legacy WorkflowIo.
 *
 * The active production H3 importer passes the private extracted project and verified native
 * capabilities, plus real soundtrack duration, into bind(). No production sampler is replaced.
 */
object DirectorShotImport {
    fun open(file: File): DirectorShotBundle = DirectorShotBundle.read(file)

    fun bind(
        project: DirectorShotBundle,
        extracted: File,
        frames: Int,
        fps: Int,
        fallbackIdentity: Map<String, File>,
        soundtrackDurationMs: Long,
        capabilities: DirectorPhaseBinding.Capabilities,
    ): DirectorPhaseBinding.Plan {
        // Use Nightmare's own phaser rather than constructing a parallel numbering scheme.
        val prompts = H3ShotPlan.compile(project.masterPrompt, frames, fps)?.prompts
            ?: listOf(H3Prompt.build(project.masterPrompt, frames, fps, reference = true))
        return DirectorPhaseBinding.bind(
            project, extracted, prompts, frames, fps, fallbackIdentity,
            soundtrackDurationMs, capabilities,
        )
    }
}
