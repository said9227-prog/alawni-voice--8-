package com.example.ui.screens

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AddCircleOutline
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.OpenInNew
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import com.example.command.ActionType
import com.example.command.InstalledAppInfo
import com.example.data.local.CommandAliasEntity
import com.example.ui.components.AlawniCard
import com.example.ui.components.StatusPill
import com.example.ui.theme.EmeraldPrimary
import com.example.ui.theme.SkyBlueAccent

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun InstalledAppsTab(
    installedApps: List<InstalledAppInfo>,
    aliases: List<CommandAliasEntity>,
    onRefreshApps: () -> Unit,
    onCreateAppCommands: (
        appInfo: InstalledAppInfo,
        createOpen: Boolean,
        createClose: Boolean,
        customOpenPhrase: String?,
        customClosePhrase: String?,
        addToKeyterms: Boolean
    ) -> Unit
) {
    var searchQuery by remember { mutableStateOf("") }
    var customizingApp by remember { mutableStateOf<InstalledAppInfo?>(null) }

    val filteredApps = remember(installedApps, searchQuery) {
        val q = searchQuery.trim().lowercase()
        if (q.isBlank()) installedApps
        else installedApps.filter {
            it.label.lowercase().contains(q) || it.packageName.lowercase().contains(q)
        }
    }

    val openPackages = remember(aliases) {
        aliases.filter { it.actionType == ActionType.OPEN_APP.name }
            .map { it.actionTarget.lowercase() }
            .toSet()
    }
    val closePackages = remember(aliases) {
        aliases.filter { it.actionType == ActionType.CLOSE_APP.name }
            .map { it.actionTarget.lowercase() }
            .toSet()
    }

    customizingApp?.let { app ->
        AppCommandCustomizerDialog(
            appInfo = app,
            onDismiss = { customizingApp = null },
            onConfirm = { createOpen, createClose, openPhrase, closePhrase, addKeyterms ->
                onCreateAppCommands(app, createOpen, createClose, openPhrase, closePhrase, addKeyterms)
                customizingApp = null
            }
        )
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .testTag("installed_apps_list"),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                    trailingIcon = {
                        if (searchQuery.isNotEmpty()) {
                            IconButton(onClick = { searchQuery = "" }) {
                                Icon(Icons.Default.Clear, contentDescription = "Clear search")
                            }
                        }
                    },
                    label = { Text("Search installed apps") },
                    placeholder = { Text("Name or package (e.g. Camera, WhatsApp)") },
                    singleLine = true,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("search_installed_apps_input")
                )
                IconButton(
                    onClick = onRefreshApps,
                    modifier = Modifier.testTag("refresh_apps_button")
                ) {
                    Icon(Icons.Default.Refresh, contentDescription = "Refresh installed apps")
                }
            }
        }

        item {
            Text(
                text = "Showing ${filteredApps.size} of ${installedApps.size} launchable apps • Tap +Open / +Close to bind voice commands & keyterms.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        if (filteredApps.isEmpty()) {
            item {
                AlawniCard {
                    Text(
                        text = if (installedApps.isEmpty()) {
                            "No launchable apps detected yet. Tap Refresh to reload installed packages."
                        } else {
                            "No installed apps match \"$searchQuery\"."
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        items(filteredApps, key = { it.packageName }) { app ->
            val hasOpen = app.packageName.lowercase() in openPackages ||
                app.normalizedLabel in openPackages
            val hasClose = app.packageName.lowercase() in closePackages ||
                app.normalizedLabel in closePackages

            AlawniCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    AppIconThumbnail(packageName = app.packageName, label = app.label)
                    Spacer(Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = app.label,
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = app.packageName,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                if (hasOpen || hasClose) {
                    Spacer(Modifier.height(8.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        if (hasOpen) {
                            StatusPill(
                                label = "Open Command Ready",
                                color = EmeraldPrimary,
                                icon = Icons.Default.CheckCircle
                            )
                        }
                        if (hasClose) {
                            StatusPill(
                                label = "Close Command Ready",
                                color = SkyBlueAccent,
                                icon = Icons.Default.CheckCircle
                            )
                        }
                    }
                }

                Spacer(Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = {
                            onCreateAppCommands(app, true, false, null, null, true)
                        },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("quick_open_app_${app.packageName}")
                    ) {
                        Icon(Icons.Default.OpenInNew, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Open")
                    }
                    OutlinedButton(
                        onClick = {
                            onCreateAppCommands(app, false, true, null, null, true)
                        },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("quick_close_app_${app.packageName}")
                    ) {
                        Icon(Icons.Default.Close, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Close")
                    }
                    FilledTonalButton(
                        onClick = { customizingApp = app },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("custom_app_cmd_${app.packageName}")
                    ) {
                        Icon(Icons.Default.Edit, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Custom")
                    }
                }
            }
        }
    }
}

@Composable
fun AppIconThumbnail(
    packageName: String,
    label: String,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val bitmap: Bitmap? = remember(packageName) {
        runCatching {
            val drawable = context.packageManager.getApplicationIcon(packageName)
            drawable.toBitmap(width = 72, height = 72)
        }.getOrNull()
    }
    if (bitmap != null) {
        Image(
            bitmap = bitmap.asImageBitmap(),
            contentDescription = "$label icon",
            modifier = modifier
                .size(40.dp)
                .clip(RoundedCornerShape(10.dp))
        )
    } else {
        Icon(
            imageVector = Icons.Default.Apps,
            contentDescription = "$label icon",
            tint = SkyBlueAccent,
            modifier = modifier.size(36.dp)
        )
    }
}

@Composable
private fun AppCommandCustomizerDialog(
    appInfo: InstalledAppInfo,
    onDismiss: () -> Unit,
    onConfirm: (Boolean, Boolean, String, String, Boolean) -> Unit
) {
    var createOpen by remember { mutableStateOf(true) }
    var createClose by remember { mutableStateOf(true) }
    var openPhrase by remember { mutableStateOf("Open ${appInfo.label}") }
    var closePhrase by remember { mutableStateOf("Close ${appInfo.label}") }
    var addToKeyterms by remember { mutableStateOf(true) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Voice Commands for ${appInfo.label}") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = appInfo.packageName,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(
                        checked = createOpen,
                        onCheckedChange = { createOpen = it },
                        modifier = Modifier.testTag("dialog_check_open_app")
                    )
                    Text("Create Open Command", style = MaterialTheme.typography.bodyLarge)
                }
                if (createOpen) {
                    OutlinedTextField(
                        value = openPhrase,
                        onValueChange = { openPhrase = it },
                        label = { Text("Open Spoken Phrase") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("dialog_open_phrase_input")
                    )
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(
                        checked = createClose,
                        onCheckedChange = { createClose = it },
                        modifier = Modifier.testTag("dialog_check_close_app")
                    )
                    Text("Create Close Command", style = MaterialTheme.typography.bodyLarge)
                }
                if (createClose) {
                    OutlinedTextField(
                        value = closePhrase,
                        onValueChange = { closePhrase = it },
                        label = { Text("Close Spoken Phrase") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("dialog_close_phrase_input")
                    )
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(
                        checked = addToKeyterms,
                        onCheckedChange = { addToKeyterms = it },
                        modifier = Modifier.testTag("dialog_check_add_keyterms")
                    )
                    Column {
                        Text("Boost with Moonshine Keyterms", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            text = "Prioritizes app name & phrases during Streaming ASR",
                            style = MaterialTheme.typography.labelSmall,
                            color = SkyBlueAccent
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(createOpen, createClose, openPhrase, closePhrase, addToKeyterms) },
                enabled = (createOpen && openPhrase.isNotBlank()) || (createClose && closePhrase.isNotBlank()),
                colors = ButtonDefaults.buttonColors(containerColor = EmeraldPrimary),
                modifier = Modifier.testTag("confirm_app_commands_button")
            ) {
                Icon(Icons.Default.AddCircleOutline, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Save")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        }
    )
}
