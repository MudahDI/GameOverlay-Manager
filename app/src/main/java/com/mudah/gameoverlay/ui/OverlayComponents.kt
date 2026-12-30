package com.mudah.gameoverlay.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Android
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mudah.gameoverlay.model.*
import com.mudah.gameoverlay.viewmodel.*

private data class GameModeOption(val id: Int, val label: String)

private val gameModes = listOf(
    GameModeOption(1, "Standard"),
    GameModeOption(2, "Performance"),
    GameModeOption(3, "Battery")
)

private val scalePresets = listOf(0.90f, 0.85f, 0.80f, 0.75f, 0.70f, 0.65f, 0.60f, 0.55f, 0.50f, 0.45f, 0.40f, 0.35f, 0.30f)
private val fpsOptions = listOf("disable", "30", "45", "60", "90", "120")

@Composable
fun ShizukuStatusHeader(
    status: ShizukuStatus,
    angleAvailable: Boolean,
    isLoading: Boolean,
    onRequestPermission: () -> Unit,
    onOpenShizuku: () -> Unit,
    onRefresh: () -> Unit,
    onReapplyAll: () -> Unit
) {
    Card(
        Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Shizuku · $status", fontWeight = FontWeight.SemiBold)
                    Text(
                        if (angleAvailable) "ANGLE Available" else "ANGLE Unavailable",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                IconButton(onClick = onReapplyAll, enabled = !isLoading && status == ShizukuStatus.READY) {
                    Icon(Icons.Rounded.Sync, "Reapply saved")
                }
                IconButton(onClick = onRefresh, enabled = !isLoading) {
                    Icon(Icons.Rounded.Refresh, "Refresh")
                }
            }
            if (status != ShizukuStatus.READY) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (status == ShizukuStatus.PERMISSION_DENIED) {
                        Button(onClick = onRequestPermission) { Text("Grant permission") }
                    }
                    OutlinedButton(onClick = onOpenShizuku) { Text("Open Shizuku") }
                }
            }
        }
    }
}

@Composable
fun FilterAndSearchBar(
    query: String,
    activeFilter: AppFilter,
    onQueryChange: (String) -> Unit,
    onFilterChange: (AppFilter) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
            query,
            onQueryChange,
            Modifier.fillMaxWidth(),
            singleLine = true,
            leadingIcon = { Icon(Icons.Rounded.Search, null) },
            placeholder = { Text("Search apps") },
            shape = RoundedCornerShape(28.dp)
        )
        LazyRow(
            contentPadding = PaddingValues(end = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            items(AppFilter.entries) { filter ->
                FilterChip(
                    selected = filter == activeFilter,
                    onClick = { onFilterChange(filter) },
                    label = { Text(filter.label, maxLines = 1, softWrap = false) }
                )
            }
        }
    }
}

@Composable
fun AppOverlayRow(item: InstalledAppItem, onClick: () -> Unit) {
    val active = item.activeRecord?.modes?.get(item.savedOverride?.mode ?: 2)
        ?: item.activeRecord?.modes?.values?.firstOrNull()
    val status = when {
        active != null -> "M${active.mode} · ${active.scaling ?: "default"}x · FPS ${active.fps ?: "Game/OEM"}"
        item.savedOverride != null -> "Saved · unverified"
        else -> "Not configured"
    }

    Card(
        Modifier.fillMaxWidth().clickable(onClick = onClick),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)
    ) {
        Row(Modifier.padding(13.dp), verticalAlignment = Alignment.CenterVertically) {
            val bitmap = remember(item.packageName, item.icon) { item.icon?.asImageBitmap() }
            if (bitmap != null) {
                Image(bitmap, item.label, Modifier.size(48.dp).clip(RoundedCornerShape(12.dp)))
            } else {
                Surface(Modifier.size(48.dp), shape = RoundedCornerShape(12.dp)) {
                    Icon(Icons.Rounded.Android, null, Modifier.padding(10.dp))
                }
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(item.label, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    item.packageName,
                    fontFamily = FontFamily.Monospace,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    AssistChip(
                        onClick = onClick,
                        label = { Text(status, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis) }
                    )
                    if (item.savedOverride?.forceSupported == true) {
                        AssistChip(
                            onClick = onClick,
                            label = { Text("Force req.", maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis) }
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OverlayConfigSheet(
    item: InstalledAppItem,
    angleAvailable: Boolean,
    onDismiss: () -> Unit,
    onApply: (Int, String, String, Boolean, Boolean) -> Unit,
    onReset: () -> Unit
) {
    var mode by remember(item.packageName, item.savedOverride) {
        mutableIntStateOf(item.savedOverride?.mode ?: 2)
    }
    var scale by remember(item.packageName, item.savedOverride) {
        mutableFloatStateOf(item.savedOverride?.downscaleFactor?.toFloatOrNull()?.coerceIn(0.3f, 1f) ?: 0.70f)
    }
    var fps by remember(item.packageName, item.savedOverride) {
        mutableStateOf(item.savedOverride?.fps ?: "disable")
    }
    var angle by remember(item.packageName, item.savedOverride) {
        mutableStateOf(item.savedOverride?.useAngle == true && angleAvailable)
    }
    var forceStop by remember(item.packageName) { mutableStateOf(true) }

    val scalePercent = (scale * 100).toInt()
    val scaleValue = String.format(java.util.Locale.US, "%.2f", scale)

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            Modifier.fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(item.label, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
            Text(item.packageName, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)

            Text("Game mode", fontWeight = FontWeight.SemiBold)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                gameModes.forEach { option ->
                    FilterChip(
                        selected = mode == option.id,
                        onClick = {
                            mode = option.id
                            if (option.id == 1) {
                                scale = 1.00f
                                fps = "disable"
                            }
                        },
                        label = { Text(option.label, maxLines = 1) }
                    )
                }
            }

            HorizontalDivider()
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Render scale · $scalePercent%", fontWeight = FontWeight.SemiBold)
                Text(
                    "Adjust from 30% to 90% in 1% increments, or choose a preset below.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Slider(
                    value = scale.coerceIn(0.30f, 0.90f),
                    onValueChange = { scale = (it * 100f).toInt() / 100f },
                    valueRange = 0.30f..0.90f,
                    steps = 59,
                    enabled = mode in 2..3
                )
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(scalePresets) { preset ->
                        FilterChip(
                            selected = kotlin.math.abs(scale - preset) < 0.006f,
                            onClick = { scale = preset },
                            enabled = mode in 2..3,
                            label = { Text("${(preset * 100).toInt()}%") }
                        )
                    }
                }
            }

            HorizontalDivider()
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("FPS target", fontWeight = FontWeight.SemiBold)
                Text(
                    "A target only. GameManager or the game may ignore unsupported values.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(fpsOptions) { value ->
                        FilterChip(
                            selected = fps == value,
                            onClick = { fps = value },
                            enabled = mode in 2..3 || value == "disable",
                            label = { Text(if (value == "disable") "Default" else "$value FPS") }
                        )
                    }
                }
            }

            HorizontalDivider()
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Use ANGLE")
                    Text(
                        if (angleAvailable) "ANGLE package detected" else "Unavailable on this ROM",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = angle && angleAvailable,
                    onCheckedChange = { angle = it },
                    enabled = angleAvailable
                )
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Force-stop after Apply")
                    Text(
                        "Downscale always force-stops the target so its render buffer can reload.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(checked = forceStop, onCheckedChange = { forceStop = it })
            }

            HorizontalDivider()
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onReset, modifier = Modifier.weight(1f)) {
                    Text("Reset")
                }
                Button(
                    onClick = {
                        onApply(mode, scaleValue, fps, angle && angleAvailable, forceStop)
                        onDismiss()
                    },
                    modifier = Modifier.weight(1.5f)
                ) {
                    Text("Apply settings")
                }
            }
            Spacer(Modifier.height(18.dp))
        }
    }
}

@Composable
fun ConsoleLogSection(logs: List<ConsoleLogEntry>) {
    val latest = logs.firstOrNull { it.targetPackage != null } ?: logs.firstOrNull() ?: return
    var expanded by remember { mutableStateOf(false) }
    Card(
        Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
    ) {
        Column(
            Modifier.fillMaxWidth().padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            TextButton(
                onClick = { expanded = !expanded },
                contentPadding = PaddingValues(horizontal = 0.dp, vertical = 0.dp)
            ) {
                Text(if (expanded) "Hide console ▲" else "Show console ▼")
            }
            if (expanded) {
                Column(
                    Modifier.fillMaxWidth().heightIn(max = 280.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        "Console · ${latest.targetPackage ?: "system"}" +
                            if (latest.exitCode >= 0) " · exit ${latest.exitCode}" else "",
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(latest.command, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
                    if (latest.stage != null) Text("Status: ${latest.stage}", fontWeight = FontWeight.Medium)
                    if (latest.stdout.isNotBlank()) Text(latest.stdout, style = MaterialTheme.typography.bodySmall)
                    if (latest.stderr.isNotBlank()) {
                        Text(latest.stderr, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }
}
