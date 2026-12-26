package com.archstone.connect.data

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

// The AI assistant's JSON, as the server sends it (server/routes/aiExec.ts, web/src/lib/api.ts AiCardView / JobView).

/** GET /api/ai/voice/config: the admin's voice settings (AI Command Center). Nothing secret. */
@Serializable
data class VoiceConfig(
    @Serializable(with = FlexBool::class) val enabled: Boolean = false,
    @SerialName("assistant_name") val assistantName: String = "",
    @SerialName("welcome_message") val welcomeMessage: String = "",
    val languages: List<String> = listOf("en"),
    @SerialName("default_language") val defaultLanguage: String = "en",
    /** "push" (one question per tap) or "continuous" (listens again after each answer). */
    val mode: String = "push",
    @SerialName("speak_replies") @Serializable(with = FlexBool::class) val speakReplies: Boolean = true,
    val rate: Double = 1.0,
    @SerialName("speak_names") @Serializable(with = FlexBool::class) val speakNames: Boolean = true,
    @SerialName("silence_seconds") val silenceSeconds: Double = 2.5,
    @SerialName("continuous_idle_seconds") val continuousIdleSeconds: Int = 60,
    /** May people switch on "Hey CRM" on their own phone. Missing = allowed (older servers). */
    @SerialName("wake_word") val wakeWord: Boolean? = null,
    @SerialName("writes_enabled") val writesEnabled: Boolean? = null,
) {
    /** Release G: the device never waits less than 2 s of silence (shared/voiceCapture.ts effectiveSilenceSeconds). */
    val silenceMs: Long get() = (maxOf(2.0, silenceSeconds.coerceAtMost(5.0)) * 1000).toLong()
    val continuous get() = mode == "continuous"
}

@Serializable
data class ConverseRequest(
    val message: String,
    @SerialName("conversation_id") val conversationId: Long? = null,
    @SerialName("lead_id") val leadId: Long? = null,
    val voice: Boolean? = null,
    val lang: String? = null,
)

@Serializable
data class ToolUse(val name: String = "", val label: String = "", @Serializable(with = FlexBool::class) val ok: Boolean = true)

@Serializable
data class CardRecord(
    @SerialName("lead_id") val leadId: Long? = null,
    @SerialName("user_id") val userId: Long? = null,
    val name: String = "",
    val from: String? = null,
    val to: String? = null,
    val note: String? = null,
)

/** A change the AI prepared. Nothing happens until the person answers Yes (and an admin approves, when needed). */
@Serializable
data class CardView(
    val id: Long,
    val key: String = "",
    val tool: String = "",
    val label: String = "",
    val summary: String = "",
    val question: String = "",
    val records: List<CardRecord> = emptyList(),
    val count: Int = 0,
    val risk: String = "normal",
    @SerialName("needs_reason") @Serializable(with = FlexBool::class) val needsReason: Boolean = false,
    val warnings: List<String> = emptyList(),
    val status: String = "pending",
    @SerialName("expires_at") val expiresAt: String = "",
    val outcome: String = "",
    @SerialName("voice_ok") @Serializable(with = FlexBool::class) val voiceOk: Boolean = false,
    @SerialName("needs_approval") @Serializable(with = FlexBool::class) val needsApproval: Boolean = false,
) {
    val pending get() = status == "pending"
    val open get() = status == "pending" || status == "awaiting_approval"
    val highRisk get() = risk == "high"
}

/** A command run the answer started (shown as a line; its steps live in the full assistant). */
@Serializable
data class JobView(
    val id: Long = 0,
    val title: String = "",
    val status: String = "",
    val progress: String = "",
    @SerialName("final_text") val finalText: String = "",
    val error: String = "",
)

/** What POST /api/ai/converse (and the stream's `done` event) returns. */
@Serializable
data class ConverseResult(
    @SerialName("conversation_id") val conversationId: Long? = null,
    val text: String = "",
    val tools: List<ToolUse> = emptyList(),
    val provider: String = "",
    val model: String = "",
    @SerialName("model_label") val modelLabel: String = "",
    val action: CardView? = null,
    val job: JobView? = null,
    val ms: Long? = null,
)

@Serializable
data class DecideBody(
    val key: String,
    val via: String = "tap",
    val reason: String? = null,
    @SerialName("typed_count") val typedCount: Int? = null,
)

@Serializable
data class CardResponse(val action: CardView? = null, val replayed: Boolean? = null)
