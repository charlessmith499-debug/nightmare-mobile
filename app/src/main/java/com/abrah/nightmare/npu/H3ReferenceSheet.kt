package com.abrah.nightmare.npu

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import java.io.ByteArrayOutputStream
import kotlin.math.min

/**
 * Mobile-first reference studio. The existing Ref2VA transport accepts one image.
 * Keep identity and pose inputs separate in the graph, then pack their pixels into
 * one bounded reference image. The role map is sent in the H3 prompt.
 * This is visual conditioning, NOT a hard joint constraint or multi-image attention.
 */
object H3ReferenceSheet {
    const val CHARACTER_1 = "reference"
    const val CHARACTER_2 = "reference_character_2"
    const val POSE = "reference_pose"
    const val ENVIRONMENT = "reference_environment"
    val ports = listOf(CHARACTER_1, CHARACTER_2, POSE, ENVIRONMENT)
    val extraPorts = ports.drop(1)

    data class Panel(val role: String, val position: String, val left: Float, val top: Float,
                     val right: Float, val bottom: Float)

    fun panels(active: Set<String>): List<Panel> {
        val roles = ports.filter { it in active }
        require(roles.isNotEmpty()) { "Connect at least one studio reference" }
        return roles.mapIndexed { index, role ->
            when (roles.size) {
                1 -> Panel(role, "whole picture", 0f, 0f, 1f, 1f)
                2 -> if (index == 0) Panel(role, "left panel", 0f, 0f, .5f, 1f)
                    else Panel(role, "right panel", .5f, 0f, 1f, 1f)
                3 -> when (index) {
                    0 -> Panel(role, "upper left panel", 0f, 0f, .5f, .5f)
                    1 -> Panel(role, "upper right panel", .5f, 0f, 1f, .5f)
                    else -> Panel(role, "bottom panel", 0f, .5f, 1f, 1f)
                }
                else -> {
                    val x = (index % 2) * .5f
                    val y = (index / 2) * .5f
                    val where = listOf("upper left panel", "upper right panel", "lower left panel", "lower right panel")[index]
                    Panel(role, where, x, y, x + .5f, y + .5f)
                }
            }
        }
    }

    fun guidance(active: Set<String>): String = panels(active).joinToString(
        separator = "\n",
        prefix = "Picture 1 is a reference board, not a scene to reproduce. Never show the panel layout, duplicate views, or diagram graphics in the final video.\n",
    ) { panel ->
        val description = when (panel.role) {
            CHARACTER_1 -> "Character 1 (S1): use only the identity, face, hair, body proportions and clothing; repeated views depict the same individual."
            CHARACTER_2 -> "Character 2 (S2): use only the identity, face, hair, body proportions and clothing; keep distinct from S1."
            POSE -> "Pose and anatomy guide only: match the intended body orientation, joint placement, limb angles, relative scale and contact between people. Ignore this guide's identities, clothes and background. A diagram is not a person."
            ENVIRONMENT -> "Environment guide only: use the setting and lighting, not any people in this panel."
            else -> error("Unknown H3 reference role")
        }
        "${panel.position}: $description"
    }

    fun applyGuidance(prompt: String, active: Set<String>): String {
        val guide = guidance(active)
        val marker = "retention_analysis:"
        return if (marker in prompt) {
            // Replace the old generic single-subject retention section, preserving all
            // other sections, including the user's action and audio instructions.
            val start = prompt.indexOf(marker) + marker.length
            val next = prompt.indexOf("\ndetailed_description:", start)
            if (next >= 0) prompt.substring(0, start) + "\n" + guide + "\n" + prompt.substring(next)
            else prompt + "\n" + guide
        } else prompt + "\n" + guide
    }

    /** Only this bounded bitmap is allocated; the caller owns the source bitmaps. */
    fun encode(width: Int, height: Int, active: Set<String>, image: (String) -> Bitmap): ByteArray {
        require(width > 0 && height > 0)
        val scale = min(1.0, 1024.0 / maxOf(width, height))
        val w = (width * scale).toInt().coerceAtLeast(1)
        val h = (height * scale).toInt().coerceAtLeast(1)
        val board = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(board)
            canvas.drawColor(Color.rgb(32, 32, 32))
            val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            for (panel in panels(active)) {
                val bmp = image(panel.role)
                val left = panel.left * w
                val top = panel.top * h
                val right = panel.right * w
                val bottom = panel.bottom * h
                val factor = min((right-left) / bmp.width, (bottom-top) / bmp.height)
                val dw = bmp.width * factor
                val dh = bmp.height * factor
                val x = (left + right - dw) / 2f
                val y = (top + bottom - dh) / 2f
                canvas.drawBitmap(bmp, null, RectF(x, y, x + dw, y + dh), paint)
            }
            return ByteArrayOutputStream().use { stream ->
                check(board.compress(Bitmap.CompressFormat.PNG, 100, stream)) { "Could not encode H3 reference board" }
                stream.toByteArray()
            }
        } finally {
            board.recycle()
        }
    }
}
