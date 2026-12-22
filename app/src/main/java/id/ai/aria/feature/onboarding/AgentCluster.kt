package id.ai.aria.feature.onboarding

import id.ai.aria.data.chat.ChatTint
import id.ai.aria.ui.avatar.AgentLook
import id.ai.aria.ui.avatar.AgentShapes
import kotlin.random.Random

object AgentCluster {
    const val SIZE = 5

    fun random(random: Random = Random): List<AgentLook> {
        val shapes = AgentShapes.faces.shuffled(random).take(SIZE)
        val tints = ChatTint.entries.shuffled(random).take(SIZE)
        return shapes.zip(tints) { shape, tint -> AgentLook(shape, tint) }
    }
}
