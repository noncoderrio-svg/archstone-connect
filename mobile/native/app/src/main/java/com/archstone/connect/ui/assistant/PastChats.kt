@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.archstone.connect.ui.assistant

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.archstone.connect.data.ApiClient
import com.archstone.connect.data.CardView
import com.archstone.connect.data.CrmJson
import com.archstone.connect.data.CrmTime
import com.archstone.connect.data.Domain
import com.archstone.connect.data.call
import com.archstone.connect.ui.design.CrmBottomSheet
import com.archstone.connect.ui.design.CrmCard
import com.archstone.connect.ui.design.CrmIcons
import com.archstone.connect.ui.design.CrmText
import com.archstone.connect.ui.design.EmptyState
import com.archstone.connect.ui.design.ErrorNote
import com.archstone.connect.ui.design.Hairline
import com.archstone.connect.ui.design.ListRow
import com.archstone.connect.ui.design.SearchField
import com.archstone.connect.ui.design.SectionHeader
import com.archstone.connect.ui.design.Skeleton
import com.archstone.connect.ui.design.nowInstant
import com.archstone.connect.ui.theme.Crm
import kotlinx.coroutines.launch
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import okhttp3.MediaType.Companion.toMediaType
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import retrofit2.http.GET
import retrofit2.http.Path
import java.time.Instant
import java.time.temporal.ChronoUnit

// ---------- Server shapes (server/routes/aiExec.ts GET /ai/conversations, /ai/conversations/:id) ----------

/** One saved chat: the person's own, newest first, at most 30. */
@Serializable
data class PastChat(
    val id: Long = 0,
    val title: String? = null,
    @SerialName("lead_id") val leadId: Long? = null,
    @SerialName("created_at") val createdAt: String? = null,
    @SerialName("updated_at") val updatedAt: String? = null,
)

@Serializable data class PastChatList(val conversations: List<PastChat> = emptyList())

/** A saved line: what was asked or answered; `action_id` ties an answer to the card it proposed. */
@Serializable
data class PastLine(
    val role: String = "",
    val text: String? = null,
    val at: String? = null,
    @SerialName("action_id") val actionId: Long? = null,
)

/** orchestrator.ts conversationView: the chat's lines and its change cards (with their state now). */
@Serializable
data class ConversationView(
    val id: Long = 0,
    val title: String? = null,
    @SerialName("lead_id") val leadId: Long? = null,
    val lines: List<PastLine> = emptyList(),
    val actions: List<CardView> = emptyList(),
)

interface PastChatsApi {
    @GET("ai/conversations") suspend fun list(): PastChatList
    @GET("ai/conversations/{id}") suspend fun open(@Path("id") id: Long): ConversationView
}

/** Where past chats come from; screenshots pass a fake. Both calls need `ai.use`, which the server checks. */
interface PastChatsSource {
    suspend fun list(): List<PastChat>
    suspend fun open(id: Long): ConversationView
}

/** The real source, on the app's signed-in client (same cookies, user agent and error rules). */
class PastChatsRepository(client: ApiClient) : PastChatsSource {
    private val api: PastChatsApi = Retrofit.Builder()
        .baseUrl(client.serverUrl.resolve("api/")!!)
        .client(client.http)
        .addConverterFactory(CrmJson.asConverterFactory("application/json".toMediaType()))
        .build()
        .create(PastChatsApi::class.java)

    override suspend fun list(): List<PastChat> = api.list().conversations
    override suspend fun open(id: Long): ConversationView = api.open(id)
}

// ---------- Rules (pure; JVM-tested) ----------

/** A line put back on screen from a past chat. */
data class RestoredLine(val mine: Boolean, val text: String, val card: CardView? = null)

object PastChatRules {
    /** The server's fixed answer for a turn that made a card. */
    const val PREPARED = "I've prepared this."

    /**
     * Port of web Assistant.tsx withCards(): each card goes back under the answer that proposed it. Answers saved with
     * the card's id get exactly that card (under the newest such answer); older answers without an id fall back to the
     * order of the "I've prepared this." line. The outcome line the server added after a decision is not repeated,
     * because the card already shows it. Cards left over go at the end.
     */
    fun withCards(lines: List<PastLine>, actions: List<CardView>): List<RestoredLine> {
        val usable = lines.filter { it.text != null && (it.role == "user" || it.role == "assistant") }
        val cards = actions.sortedBy { it.id }
        val byId = cards.associateBy { it.id }
        val outcomes = cards.map { it.outcome }.filter { it.isNotEmpty() }.toSet()
        val lastLineFor = mutableMapOf<Long, Int>()
        usable.forEachIndexed { i, l -> if (l.role == "assistant" && l.actionId != null && l.actionId in byId) lastLineFor[l.actionId] = i }
        val rest = cards.filter { it.id !in lastLineFor.keys }
        val out = mutableListOf<RestoredLine>()
        var k = 0
        usable.forEachIndexed { i, l ->
            val text = l.text.orEmpty()
            val mine = l.role == "user"
            if (!mine && text in outcomes) return@forEachIndexed
            val id = l.actionId
            when {
                id != null && id in byId -> out += RestoredLine(mine, text, if (lastLineFor[id] == i) byId[id] else null)
                id == null && !mine && k < rest.size && text.startsWith(PREPARED) -> out += RestoredLine(false, text, rest[k++])
                else -> out += RestoredLine(mine, text)
            }
        }
        while (k < rest.size) out += RestoredLine(false, "", rest[k++])
        return out
    }

    /** "Today", "Yesterday", "Earlier this week", "Older": by the India day the chat was last used. */
    fun group(chats: List<PastChat>, now: Instant): List<Pair<String, List<PastChat>>> {
        val today = now.atZone(Domain.IST).toLocalDate()
        fun label(c: PastChat): String {
            val d = CrmTime.parse(c.updatedAt ?: c.createdAt)?.atZone(Domain.IST)?.toLocalDate() ?: return "Older"
            val days = ChronoUnit.DAYS.between(d, today)
            return when {
                days <= 0L -> "Today"
                days == 1L -> "Yesterday"
                days < 7L -> "Earlier this week"
                else -> "Older"
            }
        }
        val order = listOf("Today", "Yesterday", "Earlier this week", "Older")
        val grouped = chats.groupBy(::label)
        return order.mapNotNull { k -> grouped[k]?.let { k to it } }
    }

    fun title(c: PastChat): String = c.title?.trim()?.ifEmpty { null } ?: "Chat"

    fun matching(chats: List<PastChat>, q: String): List<PastChat> =
        if (q.isBlank()) chats else chats.filter { title(it).contains(q.trim(), ignoreCase = true) }

    /** Search shows when there are enough chats to need it. */
    const val SEARCH_FROM = 6
}

// ---------- Sheet ----------

/**
 * Past chats (web Assistant "Past chats" list), as a bottom sheet: grouped by day, searchable, newest first. Tapping one
 * loads it into the assistant, and the next question carries on in that chat.
 */
@Composable
fun PastChatsSheet(source: PastChatsSource, onOpen: (ConversationView) -> Unit, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    var chats by remember { mutableStateOf<List<PastChat>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var openError by remember { mutableStateOf<String?>(null) }
    var opening by remember { mutableStateOf<Long?>(null) }
    var attempt by remember { mutableIntStateOf(0) }
    var q by remember { mutableStateOf("") }
    LaunchedEffect(source, attempt) {
        error = null
        call { source.list() }.onSuccess { chats = it }.onFailure { error = it.message ?: "Could not load your past chats." }
    }
    val now = nowInstant()
    CrmBottomSheet(onDismiss = onDismiss, title = "Past chats", subtitle = "Your last 30 chats with the assistant", icon = CrmIcons.History, iconTone = com.archstone.connect.data.Domain.Tone.Violet) {
        val list = chats
        when {
            error != null && list == null -> ErrorNote(error!!, onRetry = { attempt++ })
            list == null -> Column(verticalArrangement = Arrangement.spacedBy(10.dp)) { repeat(4) { Skeleton(Modifier.fillMaxWidth(), height = 48.dp, delayMs = it * 80) } }
            list.isEmpty() -> EmptyState(CrmIcons.MessagesSquare, "No past chats yet", "Chats you have with the assistant are kept here, so you can carry on later.", t = com.archstone.connect.data.Domain.Tone.Violet)
            else -> {
                if (list.size >= PastChatRules.SEARCH_FROM) SearchField(q, { q = it }, "Search past chats")
                openError?.let { ErrorNote(it) }
                val groups = PastChatRules.group(PastChatRules.matching(list, q), now)
                if (groups.isEmpty()) Text("No chat matches \"${q.trim()}\".", style = CrmText.hint, color = Crm.colors.muted)
                CrmCard(padding = PaddingValues(0.dp)) {
                    LazyColumn(Modifier.fillMaxWidth().heightIn(max = 480.dp)) {
                        groups.forEach { (label, rows) ->
                            item(key = "h-$label") { SectionHeader(label, Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 4.dp), count = rows.size) }
                            items(rows, key = { it.id }) { c ->
                                ListRow(
                                    PastChatRules.title(c),
                                    subtitle = listOfNotNull(
                                        Domain.ago(CrmTime.parse(c.updatedAt ?: c.createdAt), now).ifEmpty { null }?.let { "Last used $it" },
                                        if (c.leadId != null) "About a lead" else null,
                                    ).joinToString(" · ").ifEmpty { null },
                                    icon = if (c.leadId != null) CrmIcons.UserRound else CrmIcons.MessageSquareText,
                                    iconTone = com.archstone.connect.data.Domain.Tone.Violet,
                                    trailing = { if (opening == c.id) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp, color = Crm.colors.brand) },
                                    chevron = opening != c.id,
                                    onClick = {
                                        if (opening == null) {
                                            opening = c.id
                                            openError = null
                                            scope.launch {
                                                call { source.open(c.id) }
                                                    .onSuccess { onOpen(it) }
                                                    .onFailure { openError = it.message ?: "Could not open that chat." }
                                                opening = null
                                            }
                                        }
                                    },
                                )
                                Hairline(inset = 16.dp)
                            }
                        }
                    }
                }
            }
        }
    }
}
