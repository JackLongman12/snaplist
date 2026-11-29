package com.listingprep.ui

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.ui.platform.LocalContext
import android.provider.MediaStore
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Checkbox
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Switch
import com.listingprep.data.readyToShare
import com.listingprep.data.isActive
import com.listingprep.data.Regions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.BottomAppBar
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import coil.compose.AsyncImage
import com.listingprep.data.CONDITIONS
import com.listingprep.data.Item
import com.listingprep.data.Photo
import com.listingprep.data.Status

// ---- settings -------------------------------------------------------------

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun SettingsScreen(state: UiState, vm: AppViewModel, onBack: () -> Unit) {
    val context = LocalContext.current

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Settings") },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") }
                },
            )
        },
    ) { padding ->
        Column(
            Modifier
                .padding(padding)
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            StatusCards(state, vm)

            Text("Phone's built-in AI", style = MaterialTheme.typography.titleMedium)
            Text(
                when (state.nano) {
                    com.listingprep.ml.Nano.State.READY -> "Gemini Nano is ready. It writes on the phone's AI chip; nothing is uploaded."
                    com.listingprep.ml.Nano.State.DOWNLOADING -> "Android is downloading Gemini Nano (it manages this itself)…"
                    com.listingprep.ml.Nano.State.DOWNLOADABLE -> "This phone supports Gemini Nano; Android will download it."
                    com.listingprep.ml.Nano.State.UNAVAILABLE -> "Gemini Nano isn't available on this phone (or Android hasn't enabled it yet). Use cloud writing below."
                    null -> "Checking…"
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            TextButton(onClick = { vm.refreshNano(download = true) }) { Text("Check again") }

            HorizontalDivider()
            CloudSection(state, vm)

            HorizontalDivider()
            Text("AI writing style", style = MaterialTheme.typography.titleMedium)
            Text(
                "Applies to every description the AI writes. Facts still come only from the photos, codes and your notes.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                STYLE_PRESETS.forEach { (label, text) ->
                    FilterChip(
                        selected = state.settings.writingStyle == text,
                        onClick = { vm.updateSettings { it.copy(writingStyle = text) } },
                        label = { Text(label) },
                    )
                }
            }
            OutlinedTextField(
                value = state.settings.writingStyle,
                onValueChange = { v -> vm.updateSettings { it.copy(writingStyle = v.take(1000)) } },
                label = { Text("Style instructions") },
                placeholder = { Text("e.g. Short and casual. Mention it's from a smoke-free home. Use Australian spelling.") },
                minLines = 3,
                modifier = Modifier.fillMaxWidth(),
            )

            HorizontalDivider()
            Text("Listing defaults", style = MaterialTheme.typography.titleMedium)
            OutlinedTextField(
                value = state.settings.area,
                onValueChange = { v -> vm.updateSettings { it.copy(area = v.take(100)) } },
                label = { Text("Your area (optional)") },
                placeholder = { Text("e.g. Glasgow") },
                supportingText = {
                    val region = remember(state.settings.region) { Regions.current(state.settings) }
                    Text("For spelling and units in descriptions. Prices are in ${region.currency.ifBlank { "your local currency" }} (${region.name}).")
                },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = state.settings.footer,
                onValueChange = { v -> vm.updateSettings { it.copy(footer = v) } },
                label = { Text("Footer added to every description") },
                minLines = 3,
                modifier = Modifier.fillMaxWidth(),
            )

            HorizontalDivider()
            Text("Updates and crash reports", style = MaterialTheme.typography.titleMedium)
            SettingSwitch(
                title = "Update automatically",
                detail = "Downloads new builds from this app's GitHub releases and installs them by itself when you leave the app. " +
                    "Only builds signed with the same key as this one are accepted.",
                checked = state.settings.autoUpdate,
                onChange = { on -> vm.updateSettings { it.copy(autoUpdate = on) } },
            )
            if (com.listingprep.CrashLog.canSend) {
                SettingSwitch(
                    title = "Send crash reports automatically",
                    detail = "If the app crashes, a report is posted to the app's public issue board on GitHub. It only has the " +
                        "app build, Android version, phone model, the day and which lines of code failed: no error messages, " +
                        "photos, listings or anything about you. Off: you're offered a copy instead.",
                    checked = state.settings.crashReports,
                    onChange = { on -> vm.updateSettings { it.copy(crashReports = on) } },
                )
            }
            OutlinedButton(onClick = { vm.checkForUpdate() }, enabled = !state.updatePopup) {
                Text("Check for updates (now on build ${remember { com.listingprep.update.Updater.installedBuild(context) }})")
            }

            HorizontalDivider()
            PrivacySection(vm)
        }
    }
}

/** What leaves the phone, and buttons to remove everything. */
@Composable
private fun PrivacySection(vm: AppViewModel) {
    var confirmErase by remember { mutableStateOf(false) }

    Text("Privacy", style = MaterialTheme.typography.titleMedium)
    Text(
        "Photos, items and AI writing stay on this phone unless you turn on cloud writing with Claude. " +
            "The app only connects to GitHub (app updates), the crash-report relay and, when it's on, Claude " +
            "(api.anthropic.com); everything else, including library telemetry, is blocked. Shared photos are " +
            "re-saved without location or camera data.\n\n" +
            "Android keeps photo copies in Pictures/ListingPrep after uninstall, so delete them first if you're removing the app.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    OutlinedButton(onClick = { vm.deleteAllSharedCopies() }, modifier = Modifier.fillMaxWidth()) {
        Text("Delete shared photo copies")
    }
    OutlinedButton(onClick = { confirmErase = true }, modifier = Modifier.fillMaxWidth()) {
        Text("Erase everything (before uninstalling)")
    }

    if (confirmErase) {
        AlertDialog(
            onDismissRequest = { confirmErase = false },
            title = { Text("Erase everything?") },
            text = {
                Text(
                    "Deletes all items, photo copies in Pictures/ListingPrep, your Anthropic API key and settings. " +
                        "Your original photos are not touched. This can't be undone."
                )
            },
            confirmButton = {
                TextButton(onClick = { confirmErase = false; vm.eraseEverything() }) { Text("Erase") }
            },
            dismissButton = { TextButton(onClick = { confirmErase = false }) { Text("Cancel") } },
        )
    }
}

/** Optional cloud writing with Claude: your own Anthropic API key, off by default. */
@Composable
private fun CloudSection(state: UiState, vm: AppViewModel) {
    var editing by remember { mutableStateOf(false) }
    Text("Better descriptions (cloud)", style = MaterialTheme.typography.titleMedium)
    Text(
        "Claude, a large AI from Anthropic, looks at up to ${com.listingprep.ml.Claude.MAX_PHOTOS} photos of each item and " +
            "writes far more accurate listings than the phone's AI. It needs your own Anthropic API key " +
            "(console.anthropic.com) and costs about 5 cents per listing, billed to that key.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    SettingSwitch(
        title = "Write with Claude",
        detail = if (state.hasClaudeKey) {
            "When on, the item's photos (shrunk), what was read from them and your notes are sent over HTTPS to " +
                "api.anthropic.com. Nothing else leaves the phone. If Claude can't be reached, the phone's AI writes it instead."
        } else {
            "Add an API key first."
        },
        checked = state.settings.cloudWriting && state.hasClaudeKey,
        onChange = { on ->
            if (on && !state.hasClaudeKey) editing = true
            else vm.updateSettings { it.copy(cloudWriting = on) }
        },
    )
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = { editing = true }) { Text(if (state.hasClaudeKey) "Change API key" else "Add API key") }
        if (state.hasClaudeKey) TextButton(onClick = { vm.saveClaudeKey(null) }) { Text("Remove key") }
    }
    if (editing) {
        var key by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { editing = false },
            title = { Text("Anthropic API key") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "Create one at console.anthropic.com → API keys, then paste it here. It's stored encrypted " +
                            "with a key locked in the phone's hardware, and only ever sent to api.anthropic.com. " +
                            "Set a monthly spend limit in the Console if you like.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    OutlinedTextField(
                        value = key,
                        onValueChange = { key = it.trim() },
                        label = { Text("sk-ant-…") },
                        singleLine = true,
                        visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = key.startsWith("sk-ant-") && key.length > 20,
                    onClick = {
                        vm.saveClaudeKey(key)
                        vm.updateSettings { it.copy(cloudWriting = true) }
                        editing = false
                    },
                ) { Text("Save and turn on") }
            },
            dismissButton = { TextButton(onClick = { editing = false }) { Text("Cancel") } },
        )
    }
}
