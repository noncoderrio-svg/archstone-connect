package com.archstone.connect.ui.shell

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.archstone.connect.AppGraph
import com.archstone.connect.BuildConfig
import com.archstone.connect.UpdateCheck
import com.archstone.connect.data.ApiError
import com.archstone.connect.data.FollowupsSummary
import com.archstone.connect.data.Notification
import com.archstone.connect.data.call
import com.archstone.connect.ui.more.UpdateUi
import com.archstone.connect.data.about
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class NotificationsUi(val loading: Boolean = true, val items: List<Notification> = emptyList(), val error: String? = null)

@OptIn(kotlinx.coroutines.FlowPreview::class)
class ShellViewModel(private val graph: AppGraph) : ViewModel() {
    private val _summary = MutableStateFlow<FollowupsSummary?>(null)
    val summary: StateFlow<FollowupsSummary?> = _summary.asStateFlow()
    private val _update = MutableStateFlow(UpdateUi())
    val update: StateFlow<UpdateUi> = _update.asStateFlow()
    private val _notifications = MutableStateFlow(NotificationsUi())
    val notifications: StateFlow<NotificationsUi> = _notifications.asStateFlow()
    private val _offline = MutableStateFlow(false)
    val offline: StateFlow<Boolean> = _offline.asStateFlow()

    init {
        refresh()
        checkUpdate(quiet = true)
        // Bottom-nav badges follow the same topics as the web menu badges.
        viewModelScope.launch {
            graph.live.topics.about("leads", "notifications", "inbox", "approvals", "visits", "security", "tasks").debounce(700).collect { refresh() }
        }
        // An admin switched a feature or the screen rules: read them again.
        viewModelScope.launch { graph.live.topics.about("features").collect { graph.auth.refresh() } }
    }

    private fun handle(e: Throwable?) {
        val err = e as? ApiError ?: return
        if (err.signedOut) viewModelScope.launch { graph.auth.signedOutByServer() }
        _offline.value = err.offline
    }

    fun refresh() = viewModelScope.launch {
        call { graph.client.api.followupsSummary() }
            .onSuccess { _summary.value = it; _offline.value = false }
            .onFailure(::handle)
    }

    fun loadNotifications() = viewModelScope.launch {
        _notifications.update { it.copy(loading = true, error = null) }
        call { graph.client.api.notifications() }
            .onSuccess { r -> _notifications.value = NotificationsUi(false, r.notifications) }
            .onFailure { e -> handle(e); _notifications.update { it.copy(loading = false, error = e.message) } }
    }

    fun markAllRead() = viewModelScope.launch {
        call { graph.client.api.markNotificationsRead() }.onSuccess { loadNotifications(); refresh() }
    }

    fun checkUpdate(quiet: Boolean = false) = viewModelScope.launch {
        _update.value = UpdateUi(checking = !quiet)
        call { graph.client.public.appInfo() }
            .onSuccess { info ->
                val v = info.android?.version
                _update.value = if (UpdateCheck.isNewer(v, BuildConfig.VERSION_NAME)) UpdateUi(newVersion = v)
                else UpdateUi(message = if (quiet) null else "You have the latest version (${BuildConfig.VERSION_NAME}).")
            }
            .onFailure { e -> _update.value = UpdateUi(message = if (quiet) null else e.message) }
    }

    fun updateUrl() = graph.client.absolute("/app/download")!!

    /** Call sync pairing: the CRM gives a short code (403 when the Calls feature is off). */
    fun openCallSync(open: (String?) -> Unit) = viewModelScope.launch {
        val code = call { graph.client.api.callSyncCode() }.getOrNull()?.code
        open(code)
    }

    fun signOut() = viewModelScope.launch { graph.auth.logout(graph.pushToken()) }
}
