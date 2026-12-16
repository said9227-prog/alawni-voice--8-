package com.example.ui.screens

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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.data.local.KeytermEntity
import com.example.speech.ModelVariant
import com.example.ui.components.AlawniCard
import com.example.ui.components.StatusPill
import com.example.ui.theme.AmberWarning
import com.example.ui.theme.EmeraldPrimary
import com.example.ui.theme.ErrorCoral
import com.example.ui.theme.SkyBlueAccent

private val QUICK_SUGGESTIONS = listOf(
    "Camera",
    "WhatsApp",
    "Flashlight",
    "Settings",
    "Open Camera",
    "Close Camera",
    "Open Settings",
    "Take Screenshot"
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun KeytermsTab(
    keyterms: List<KeytermEntity>,
    keytermBoostEnabled: Boolean,
    keytermBoostStrength: Float,
    activeModelVariant: ModelVariant?,
    keytermsActiveOnEngine: Boolean,
    onToggleBoostEnabled: (Boolean) -> Unit,
    onBoostStrengthChange: (Float) -> Unit,
    onAddKeyterm: (String, String) -> Unit,
    onToggleKeyterm: (Int, Boolean) -> Unit,
    onDeleteKeyterm: (Int) -> Unit,
    onNavigateToModelManager: () -> Unit
) {
    var inputTerm by remember { mutableStateOf("") }
    val enabledCount = remember(keyterms) { keyterms.count { it.enabled } }
    val existingNorms = remember(keyterms) { keyterms.map { it.normalizedTerm }.toSet() }
    val remainingSuggestions = remember(existingNorms) {
        QUICK_SUGGESTIONS.filter { it.lowercase() !in existingNorms }
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .testTag("keyterms_list"),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Streaming Status Banner
        item {
            val isStreamingSelectedOrActive = activeModelVariant?.supportsKeyterms == true
            val isStandardOnly = activeModelVariant == ModelVariant.TINY_STANDARD
            val borderColor = when {
                keytermsActiveOnEngine -> EmeraldPrimary
                isStandardOnly -> AmberWarning
                isStreamingSelectedOrActive -> SkyBlueAccent
                else -> MaterialTheme.colorScheme.outline
            }
            AlawniCard(borderColor = borderColor) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Moonshine Keyterm Boosting",
                        style = MaterialTheme.typography.titleLarge,
                        modifier = Modifier.weight(1f)
                    )
                    StatusPill(
                        label = when {
                            keytermsActiveOnEngine -> "Active ($enabledCount)"
                            isStreamingSelectedOrActive && keytermBoostEnabled -> "Ready ($enabledCount)"
                            isStandardOnly -> "Needs Streaming"
                            else -> "Saved ($enabledCount)"
                        },
                        color = when {
                            keytermsActiveOnEngine -> EmeraldPrimary
                            isStandardOnly -> AmberWarning
                            else -> SkyBlueAccent
                        },
                        icon = when {
                            isStandardOnly -> Icons.Default.Warning
                            keytermsActiveOnEngine -> Icons.Default.Bolt
                            else -> Icons.Default.Info
                        }
                    )
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    text = when {
                        isStandardOnly ->
                            "Keyterm Boosting works only with Moonshine Streaming models. Currently using Standard Tiny — switch to Moonshine Tiny Streaming in AI Model Manager."
                        isStreamingSelectedOrActive ->
                            "Streaming model selected. Boosted words & full phrases get priority during offline speech recognition so they aren't misheard as similar-sounding words."
                        else ->
                            "Add keywords and full spoken phrases below. They will activate automatically as soon as Moonshine Tiny Streaming is installed."
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (isStandardOnly || activeModelVariant == null) {
                    Spacer(Modifier.height(10.dp))
                    FilledTonalButton(
                        onClick = onNavigateToModelManager,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("go_to_model_manager_button")
                    ) {
                        Text("Open AI Model Manager (Get Streaming Model)")
                    }
                }
            }
        }

        // Master Boost Controls
        item {
            AlawniCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Enable Keyterm Boosting", style = MaterialTheme.typography.titleMedium)
                        Text(
                            text = "Pass $enabledCount active terms to Moonshine Streaming",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = keytermBoostEnabled,
                        onCheckedChange = onToggleBoostEnabled,
                        modifier = Modifier.testTag("keyterm_boost_switch")
                    )
                }
                Spacer(Modifier.height(10.dp))
                Text(
                    text = "Boost Weight: ${String.format("%.1fx", keytermBoostStrength)}",
                    style = MaterialTheme.typography.labelLarge,
                    color = SkyBlueAccent
                )
                Slider(
                    value = keytermBoostStrength,
                    onValueChange = onBoostStrengthChange,
                    valueRange = 0.5f..5.0f,
                    steps = 8,
                    enabled = keytermBoostEnabled,
                    modifier = Modifier.testTag("keyterm_boost_slider")
                )
                Text(
                    text = "Higher weight favors your keyterms more strongly; 2.0x is balanced.",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        // Add Keyword or Phrase Card
        item {
            AlawniCard {
                Text("Add Priority Word or Phrase", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(6.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = inputTerm,
                        onValueChange = { inputTerm = it },
                        label = { Text("Word or full phrase") },
                        placeholder = { Text("e.g. Open Camera, WhatsApp") },
                        singleLine = true,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("add_keyterm_input")
                    )
                    Button(
                        onClick = {
                            if (inputTerm.isNotBlank()) {
                                val cat = if (inputTerm.trim().contains(" ")) "PHRASE" else "CUSTOM"
                                onAddKeyterm(inputTerm, cat)
                                inputTerm = ""
                            }
                        },
                        enabled = inputTerm.isNotBlank(),
                        colors = ButtonDefaults.buttonColors(containerColor = EmeraldPrimary),
                        modifier = Modifier.testTag("add_keyterm_button")
                    ) {
                        Icon(Icons.Default.Add, contentDescription = "Add keyterm")
                        Spacer(Modifier.width(4.dp))
                        Text("Add")
                    }
                }
                if (remainingSuggestions.isNotEmpty()) {
                    Spacer(Modifier.height(10.dp))
                    Text(
                        text = "Quick suggestions:",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(6.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        remainingSuggestions.forEach { suggestion ->
                            AssistChip(
                                onClick = {
                                    val cat = if (suggestion.contains(" ")) "PHRASE" else "SYSTEM"
                                    onAddKeyterm(suggestion, cat)
                                },
                                label = { Text("+ $suggestion") }
                            )
                        }
                    }
                }
            }
        }

        // Saved Keyterms List
        items(keyterms, key = { it.id }) { item ->
            AlawniCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = item.term,
                            style = MaterialTheme.typography.titleMedium
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = item.category,
                            style = MaterialTheme.typography.labelSmall,
                            color = SkyBlueAccent
                        )
                    }
                    Switch(
                        checked = item.enabled,
                        onCheckedChange = { onToggleKeyterm(item.id, it) },
                        modifier = Modifier.testTag("toggle_keyterm_${item.id}")
                    )
                    IconButton(
                        onClick = { onDeleteKeyterm(item.id) },
                        modifier = Modifier.testTag("delete_keyterm_${item.id}")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Delete,
                            contentDescription = "Delete keyterm ${item.term}",
                            tint = ErrorCoral,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }
        }
    }
}
