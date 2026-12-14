package com.archstone.connect.ui.inbox

import com.archstone.connect.data.CrmJson
import com.archstone.connect.data.FlexBool
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** One chat in GET /api/inbox (server messaging.ts). */
@Serializable
data class Conversation(
    val id: Long,
    val name: String = "",
    val phone: String? = null,
    val stage: String? = null,
    val temperature: String? = null,
    val sentiment: String? = null,
    val labels: List<String> = emptyList(),
    @SerialName("unread_count") val unreadCount: Int = 0,
    @SerialName("last_message_at") val lastMessageAt: String? = null,
    @SerialName("owner_name") val ownerName: String? = null,
    @SerialName("number_label") val numberLabel: String? = null,
    @SerialName("last_body") val lastBody: String? = null,
    @SerialName("last_direction") val lastDirection: String? = null,
    @SerialName("window_open") @Serializable(with = FlexBool::class) val windowOpen: Boolean = false,
)

@Serializable
data class ConversationsResponse(val conversations: List<Conversation> = emptyList())

/** GET /api/wa-numbers/mine: staff see their own number; people with whatsapp.monitor can pick any inbox. */
@Serializable
data class WaNumber(
    val id: Long = 0,
    val label: String = "",
    @SerialName("display_number") val displayNumber: String? = null,
    @SerialName("user_id") val userId: Long? = null,
    @SerialName("user_name") val userName: String? = null,
)

@Serializable
data class WaNumbers(@Serializable(with = FlexBool::class) val monitor: Boolean = false, val numbers: List<WaNumber> = emptyList())

@Serializable
data class ThreadLead(
    val id: Long = 0,
    val name: String = "",
    val phone: String? = null,
    val stage: String? = null,
    @SerialName("owner_id") val ownerId: Long? = null,
    val labels: List<String> = emptyList(),
    val sentiment: String? = null,
    val intent: String? = null,
    @SerialName("do_not_contact") @Serializable(with = FlexBool::class) val doNotContact: Boolean = false,
)

/** A WhatsApp message. `buttons` is the template's buttons as a JSON string (or null). */
@Serializable
data class WaMessage(
    val id: Long = 0,
    val direction: String = "in",
    val body: String? = null,
    val status: String? = null,
    val error: String? = null,
    @Serializable(with = FlexBool::class) val simulated: Boolean = false,
    @SerialName("created_at") val createdAt: String = "",
    @SerialName("media_url") val mediaUrl: String? = null,
    @SerialName("media_type") val mediaType: String? = null,
    val source: String? = null,
    val buttons: String? = null,
    val sender: String? = null,
)

/** An internal note on the lead, shown in the chat (never sent to the customer). */
@Serializable
data class ThreadNote(val id: Long = 0, val body: String = "", @SerialName("created_at") val createdAt: String = "", val sender: String? = null)

/** GET /api/inbox/:leadId */
@Serializable
data class InboxThread(
    val lead: ThreadLead = ThreadLead(),
    @SerialName("brochure_url") val brochureUrl: String? = null,
    val notes: List<ThreadNote> = emptyList(),
    @SerialName("window_open") @Serializable(with = FlexBool::class) val windowOpen: Boolean = false,
    val blockers: List<String> = emptyList(),
    val messages: List<WaMessage> = emptyList(),
)

@Serializable
data class WaTemplate(
    val id: Long = 0,
    val name: String = "",
    val status: String = "",
    val body: String = "",
    val category: String? = null,
    val language: String? = null,
)

@Serializable
data class TemplatesResponse(val templates: List<WaTemplate> = emptyList())

/** A file in the media library (GET /api/media); `preview` is a public link for photos. */
@Serializable
data class MediaItem(
    val id: Long = 0,
    val title: String = "",
    val kind: String = "",
    val filename: String? = null,
    @SerialName("project_name") val projectName: String? = null,
    val preview: String? = null,
)

@Serializable
data class MediaResponse(val media: List<MediaItem> = emptyList())

@Serializable data class TextBody(val body: String)
@Serializable data class TemplateBody(@SerialName("template_id") val templateId: Long)
@Serializable data class MediaBody(@SerialName("media_id") val mediaId: Long)
@Serializable data class LabelsBody(val labels: List<String>)
@Serializable data class DraftBody(val language: String)
@Serializable data class DraftResponse(val text: String = "")
@Serializable data class AssignBody(
    @SerialName("lead_ids") val leadIds: List<Long>,
    @SerialName("owner_id") val ownerId: Long,
    @SerialName("override_reason") val overrideReason: String? = null,
)

/** One line of the chat: a message or an internal note, in time order (web Thread timeline). */
sealed interface ChatItem {
    val createdAt: String
    val key: String
    data class Message(val m: WaMessage) : ChatItem { override val createdAt get() = m.createdAt; override val key get() = "m${m.id}" }
    data class Note(val n: ThreadNote) : ChatItem { override val createdAt get() = n.createdAt; override val key get() = "n${n.id}" }
}

/** The inbox's rules from web Inbox.tsx, kept apart from the screens so they can be tested. */
object InboxRules {
    enum class View(val label: String) { All("All"), Unread("Unread"), Waiting("Waiting") }

    /** Web "Last message" date presets used on phones. */
    enum class DatePreset(val key: String, val label: String) {
        Today("today", "Today"), Yesterday("yesterday", "Yesterday"), Last7("last_7", "Last 7 days"),
        Last30("last_30", "Last 30 days"), ThisMonth("this_month", "This month"),
    }

    data class Filters(
        val q: String = "",
        val view: View = View.All,
        val number: String = "",
        val label: String = "",
        val owner: String = "",
        val project: String = "",
        val stage: String = "",
        val temperature: String = "",
        val date: DatePreset? = null,
    ) {
        /** The "More filters (n)" count: everything except search, view and inbox. */
        val moreCount get() = listOf(label, owner, project, stage, temperature).count { it.isNotEmpty() } + (if (date != null) 1 else 0)
    }

    private val UTC_ISO = DateTimeFormatter.ISO_INSTANT

    /** Web dateBounds() for the presets above, in India time, sent as UTC ISO strings. */
    fun dateBounds(p: DatePreset, now: Instant, zone: ZoneId = ZoneId.of("Asia/Kolkata")): Pair<String, String> {
        val today = now.atZone(zone).toLocalDate()
        fun start(d: LocalDate) = d.atStartOfDay(zone).toInstant()
        val (from, toExclusive) = when (p) {
            DatePreset.Today -> start(today) to start(today.plusDays(1))
            DatePreset.Yesterday -> start(today.minusDays(1)) to start(today)
            DatePreset.Last7 -> start(today.minusDays(6)) to start(today.plusDays(1))
            DatePreset.Last30 -> start(today.minusDays(29)) to start(today.plusDays(1))
            DatePreset.ThisMonth -> start(today.withDayOfMonth(1)) to start(today.withDayOfMonth(1).plusMonths(1))
        }
        return UTC_ISO.format(from) to UTC_ISO.format(toExclusive.minusMillis(1))
    }

    /** GET /api/inbox query, as the web page builds it. */
    fun query(f: Filters, now: Instant): Map<String, String> = buildMap {
        put("q", f.q.trim())
        when (f.view) {
            View.Unread -> put("unread", "1")
            View.Waiting -> put("awaiting", "1")
            View.All -> Unit
        }
        if (f.number.isNotEmpty()) put("number", f.number)
        if (f.label.isNotEmpty()) put("label", f.label)
        if (f.owner.isNotEmpty()) put("owner", f.owner)
        if (f.project.isNotEmpty()) put("project", f.project)
        if (f.stage.isNotEmpty()) put("stage", f.stage)
        if (f.temperature.isNotEmpty()) put("temperature", f.temperature)
        f.date?.let { val (a, b) = dateBounds(it, now); put("message_from", a); put("message_to", b) }
    }

    /** The preview line: "<inbox>: " for people who watch several inboxes, "You: " for our last message. */
    fun preview(c: Conversation, monitor: Boolean): String {
        val prefix = when {
            monitor && !c.numberLabel.isNullOrBlank() -> "${c.numberLabel}: "
            c.lastDirection == "out" -> "You: "
            else -> ""
        }
        return prefix + c.lastBody.orEmpty()
    }

    /** Messages and internal notes together, oldest first (web: sorted by created_at text). */
    fun timeline(t: InboxThread): List<ChatItem> =
        (t.messages.map { ChatItem.Message(it) } + t.notes.map { ChatItem.Note(it) }).sortedBy { it.createdAt }

    /** Who sent our message: the person, "Phone", or "Auto" (chatbot, automations); "X on phone" from the phone app. */
    fun senderLine(m: WaMessage): String = when {
        m.source == "phone" && m.sender != null -> "${m.sender} on phone"
        m.sender != null -> m.sender
        m.source == "phone" -> "Phone"
        else -> "Auto"
    }

    /** Template quick-reply / link buttons stored as JSON text on the template. */
    fun buttons(m: WaMessage): List<String> = m.buttons?.takeIf { it.isNotBlank() }?.let { raw ->
        runCatching {
            CrmJson.decodeFromString(ListSerializer(ButtonText.serializer()), raw).map { it.text }.filter { it.isNotBlank() }
        }.getOrNull()
    }.orEmpty()

    @Serializable private data class ButtonText(val text: String = "")

    /** Web: read only without whatsapp.send, and for the view-only payment follow-up role. */
    fun readOnly(canSend: Boolean, viewOnly: Boolean) = !canSend || viewOnly

    /** Only approved templates can be sent. */
    fun approved(templates: List<WaTemplate>) = templates.filter { it.status == "approved" }

    /**
     * Sentiment badge in plain words (server insight.ts values): "Happy", or "Happy · wants a site visit" when the
     * intent is more than general. Unknown values are shown title-cased with underscores as spaces.
     */
    fun mood(lead: ThreadLead): String? = lead.sentiment?.takeIf { it.isNotBlank() }?.let { s ->
        val feel = SENTIMENTS[s.trim().lowercase()] ?: plain(s)
        val intent = lead.intent?.trim()?.lowercase()?.takeIf { it.isNotEmpty() && it != "general" }
        if (intent != null) "$feel · ${INTENTS[intent.replace(' ', '_')] ?: plain(intent).lowercase()}" else feel
    }

    private val SENTIMENTS = mapOf("positive" to "Happy", "negative" to "Unhappy", "neutral" to "Neutral")
    private val INTENTS = mapOf(
        "price" to "asking about price", "site_visit" to "wants a site visit", "brochure" to "wants the brochure",
        "home_loan" to "asking about a home loan", "possession" to "asking about possession", "location" to "asking about the location",
        "not_interested" to "not interested",
    )

    /** "site_visit" → "Site visit". */
    internal fun plain(v: String): String = v.trim().replace('_', ' ').replace(Regex("\\s+"), " ").replaceFirstChar { it.uppercase() }

    val DRAFT_LANGUAGES = listOf("English", "Hindi", "Marathi")

    /** Labels per lead: at most 12, as the server allows. */
    const val MAX_LABELS = 12
}
