package com.mudah.gameoverlay

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.mudah.gameoverlay.ui.*
import com.mudah.gameoverlay.viewmodel.MainViewModel
import java.io.File

class MainActivity : ComponentActivity() {
    private val viewModel: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val crashReport = runCatching {
            File(filesDir, GameOverlayApplication.CRASH_REPORT_FILE)
                .takeIf { it.isFile && it.length() > 0L }
                ?.readText(Charsets.UTF_8)
        }.getOrNull()

        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                GameOverlayScreen(viewModel, crashReport)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun GameOverlayScreen(viewModel: MainViewModel, crashReport: String?) {
    val state by viewModel.uiState.collectAsState()
    val snackbar = remember { SnackbarHostState() }
    var showCrashReport by remember { mutableStateOf(crashReport != null) }
    val context = LocalContext.current

    LaunchedEffect(state.bannerMessage) {
        state.bannerMessage?.let {
            snackbar.showSnackbar(it)
            viewModel.clearBanner()
        }
    }

    Scaffold(
        topBar = { TopAppBar(title = { Text("GameOverlay Manager") }) },
        snackbarHost = { SnackbarHost(snackbar) }
    ) { padding ->
        LazyColumn(
            Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            item {
                ShizukuStatusHeader(
                    state.shizukuStatus, state.angleAvailable, state.isLoading,
                    viewModel::requestShizukuPermission, viewModel::openShizukuApp,
                    viewModel::refreshAll, viewModel::reapplyAllSaved
                )
            }
            item {
                FilterAndSearchBar(
                    state.searchQuery, state.filter,
                    viewModel::setSearchQuery, viewModel::setFilter
                )
            }
            item { ConsoleLogSection(state.logs) }
            items(state.items, key = { it.packageName }) { item ->
                AppOverlayRow(item) { viewModel.selectPackage(item.packageName) }
            }
            if (state.items.isEmpty() && !state.isLoading) {
                item {
                    Text(
                        "No matching applications.",
                        modifier = Modifier.padding(16.dp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        state.items.firstOrNull { it.packageName == state.selectedPackage }?.let { item ->
            OverlayConfigSheet(
                item,
                state.angleAvailable,
                { viewModel.selectPackage(null) },
                { mode, scale, fps, angle, stop ->
                    viewModel.applyOverlay(item.packageName, mode, scale, fps, angle, stop)
                },
                {
                    viewModel.resetOverlay(item.packageName)
                    viewModel.selectPackage(null)
                }
            )
        }
    }

    if (showCrashReport && crashReport != null) {
        AlertDialog(
            onDismissRequest = { showCrashReport = false },
            title = { Text("Crash report ditemukan") },
            text = {
                Text(
                    crashReport,
                    modifier = Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState()),
                    style = MaterialTheme.typography.bodySmall
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    clipboard.setPrimaryClip(ClipData.newPlainText("GameOverlay crash report", crashReport))
                    showCrashReport = false
                }) {
                    Text("Salin laporan")
                }
            },
            dismissButton = {
                TextButton(onClick = { showCrashReport = false }) {
                    Text("Tutup")
                }
            }
        )
    }
}
