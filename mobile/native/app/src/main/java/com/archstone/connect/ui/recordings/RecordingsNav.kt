package com.archstone.connect.ui.recordings

import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.navigation.compose.composable
import com.archstone.connect.data.ApiClient

/** The two routes of this package. */
object RecordingsRoutes {
    /** More → Call recordings. */
    const val SETUP = "recordings"
    /** Call recordings → Test call recording. */
    const val CHECK = "recordings/check"
}

/**
 * Adds Call recordings and Test call recording to the app's NavHost.
 * role: the signed-in person's role. flag: the server's callSync block from /api/auth/me when the app already has it
 * (null = the screens ask the CRM themselves through [client]). onConnectCallSync: pair call sync with the CRM.
 */
fun NavGraphBuilder.recordingsScreens(
    nav: NavHostController,
    role: () -> String?,
    flag: () -> CallSyncFlag?,
    client: ApiClient?,
    onConnectCallSync: () -> Unit,
) {
    composable(RecordingsRoutes.SETUP) {
        val context = LocalContext.current
        val vm: RecordingsViewModel = viewModel { RecordingsViewModel(context, role(), flag(), client) }
        CallRecordingsScreen(
            vm,
            onBack = { nav.popBackStack() },
            onTest = { nav.navigate(RecordingsRoutes.CHECK) },
            onConnectCallSync = onConnectCallSync,
        )
    }
    composable(RecordingsRoutes.CHECK) {
        val context = LocalContext.current
        val vm: RecordingCheckViewModel = viewModel { RecordingCheckViewModel(context, role(), flag(), client) }
        RecordingCheckScreen(
            vm,
            onBack = { nav.popBackStack() },
            onOpenSetup = {
                // Back to the setup screen if it is under this one, else open it.
                if (!nav.popBackStack(RecordingsRoutes.SETUP, inclusive = false)) nav.navigate(RecordingsRoutes.SETUP)
            },
            onConnectCallSync = onConnectCallSync,
        )
    }
}
