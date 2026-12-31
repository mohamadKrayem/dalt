package io.github.mohamadkrayem.dalt

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp

/** Freezes apps and brings them back. */
@Composable
fun ControlScreen(ui: MainActivity, onClose: () -> Unit) = Page(stringResource(R.string.control), onClose) {
    when {
        !AppControl.supported -> Empty(R.string.control_unsupported)
        ui.paired -> AppsToFreeze(ui)
        else -> PairingSteps(ui)
    }
    ui.controlProblem?.let { Problem(ui, it) }
}

@Composable
private fun ColumnScope.AppsToFreeze(ui: MainActivity) {
    var query by rememberSaveable { mutableStateOf("") }
    var asking by rememberSaveable { mutableStateOf<String?>(null) }
    var forgetting by rememberSaveable { mutableStateOf(false) }
    val text = query.trim()
    val apps = ui.installed
    if (apps == null) {
        Box(Modifier.weight(1f).fillMaxWidth(), Alignment.Center) { CircularProgressIndicator() }
        return
    }
    val frozen = apps.filter { it.frozen }
    val others = apps.filter { !it.frozen && !it.isSystem && !it.essential && (it.label.contains(text, true) || it.name.contains(text, true)) }
    LazyColumn(Modifier.weight(1f)) {
        item { Note(R.string.control_text) }
        if (frozen.isNotEmpty()) item { Heading(R.string.frozen) }
        items(frozen, key = { "frozen " + it.name }) { app ->
            val since = ui.frozenSince[app.name]?.let { stringResource(R.string.frozen_since, moment(it)) }
            FreezeRow(ui, app, listOfNotNull(since), R.string.undo) { ui.freeze(app.name, false) }
        }
        item { Heading(R.string.other_apps) }
        item { SearchField(query, { query = it }, R.string.search) }
        items(others, key = { it.name }) { app -> FreezeRow(ui, app, emptyList(), R.string.freeze) { asking = app.name } }
        item { Note(R.string.control_essential) }
        item { TextButton({ forgetting = true }, Modifier.padding(horizontal = 12.dp)) { Text(stringResource(R.string.unpair)) } }
    }
    asking?.let { app ->
        AlertDialog(
            onDismissRequest = { asking = null },
            title = { Text(stringResource(R.string.freeze_question, ui.labelOf(app))) },
            text = { Text(stringResource(R.string.freeze_text)) },
            confirmButton = { TextButton({ ui.freeze(app, true); asking = null }) { Text(stringResource(R.string.freeze)) } },
            dismissButton = { TextButton({ asking = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }
    if (forgetting) AlertDialog(
        onDismissRequest = { forgetting = false },
        title = { Text(stringResource(R.string.unpair_question)) },
        text = { Text(stringResource(R.string.unpair_text)) },
        confirmButton = { TextButton({ ui.unpair(); forgetting = false }) { Text(stringResource(R.string.unpair)) } },
        dismissButton = { TextButton({ forgetting = false }) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun FreezeRow(ui: MainActivity, app: AppItem, lines: List<String>, action: Int, onClick: () -> Unit) =
    LogRow({ if (ui.freezing == null) onClick() }, { AppIcon(app.name) }, app.label, lines) {
        // As high as the button, so that the list doesn't move.
        if (ui.freezing == app.name) Box(Modifier.height(48.dp).padding(end = 12.dp), Alignment.Center) { CircularProgressIndicator(Modifier.size(24.dp)) }
        else TextButton(onClick, enabled = ui.freezing == null) { Text(stringResource(action)) }
    }

@Composable
private fun Heading(text: Int) = Text(stringResource(text), Modifier.padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 4.dp), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)

@Composable
private fun Note(text: Int) = Text(stringResource(text), Modifier.padding(horizontal = 20.dp, vertical = 8.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)

@Composable
private fun ColumnScope.PairingSteps(ui: MainActivity) = Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 16.dp)) {
    Text(stringResource(R.string.control_title), style = MaterialTheme.typography.headlineSmall)
    Text(stringResource(R.string.control_intro), Modifier.padding(top = 12.dp), style = MaterialTheme.typography.bodyLarge)
    val frozen = ui.installed.orEmpty().filter { it.frozen }
    if (frozen.isNotEmpty()) Text(stringResource(R.string.still_frozen, frozen.joinToString { it.label }), Modifier.padding(top = 12.dp), style = MaterialTheme.typography.bodyLarge)
    Step(1, R.string.step_developer) { if (!ui.developer) OutlinedButton(ui::openAbout) { Text(stringResource(R.string.open_about)) } else Text(stringResource(R.string.step_done), color = MaterialTheme.colorScheme.primary) }
    Step(2, R.string.step_code) {
        if (ui.notificationsAllowed) Button(ui::startPairing, enabled = ui.developer) { Text(stringResource(R.string.start_pairing)) }
        else Button(ui::allowNotifications) { Text(stringResource(R.string.allow_notifications)) }
    }
    Step(3, R.string.step_type)
    Text(stringResource(R.string.control_warning), Modifier.padding(top = 16.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun Step(number: Int, text: Int, action: @Composable () -> Unit = {}) = Row(Modifier.padding(top = 16.dp)) {
    Text("$number", Modifier.width(28.dp), style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.primary)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(text), style = MaterialTheme.typography.bodyLarge)
        action()
    }
}

@Composable
private fun Problem(ui: MainActivity, problem: AppControl.Result) {
    val (title, text) = when (problem) {
        AppControl.Result.OFF -> R.string.link_off to R.string.link_off_text
        AppControl.Result.NOT_PAIRED -> R.string.link_unpaired to R.string.link_unpaired_text
        else -> R.string.freeze_refused to R.string.freeze_refused_text
    }
    AlertDialog(
        onDismissRequest = ui::closeProblem,
        title = { Text(stringResource(title)) },
        text = { Text(stringResource(text)) },
        confirmButton = {
            if (problem == AppControl.Result.OFF) TextButton({ ui.closeProblem(); ui.openDebugging() }) { Text(stringResource(R.string.open_settings)) }
            else TextButton(ui::closeProblem) { Text(stringResource(R.string.done)) }
        },
        dismissButton = { if (problem == AppControl.Result.OFF) TextButton(ui::closeProblem) { Text(stringResource(R.string.cancel)) } },
    )
}
