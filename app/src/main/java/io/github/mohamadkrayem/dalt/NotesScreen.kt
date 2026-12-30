package io.github.mohamadkrayem.dalt

import android.os.Build
import android.text.format.DateFormat
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** Which notifications may arrive when, and what arrived. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NotesScreen(ui: MainActivity, onClose: () -> Unit) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var open by remember { mutableStateOf<Note?>(null) }
    LaunchedEffect(Unit) { ui.noteStore.cleanUpSoon() }
    Page(stringResource(R.string.notes), onClose) {
        if (!ui.noteAccess) {
            AskAccess(ui)
            return@Page
        }
        PrimaryTabRow(tab) {
            for ((index, title) in listOf(R.string.tab_note_apps, R.string.tab_waiting, R.string.tab_history).withIndex()) {
                Tab(tab == index, { tab = index }, text = { Text(stringResource(title)) })
            }
        }
        when (tab) {
            0 -> DeliveryTab(ui)
            1 -> WaitingTab(ui) { open = it }
            else -> HistoryTab(ui) { open = it }
        }
    }
    open?.let { NoteSheet(ui, it, onClose = { open = null }) }
}

@Composable
private fun ColumnScope.AskAccess(ui: MainActivity) = Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 16.dp)) {
    Text(stringResource(R.string.note_access_title), style = MaterialTheme.typography.headlineSmall)
    Text(stringResource(R.string.note_access_text), Modifier.padding(vertical = 12.dp), style = MaterialTheme.typography.bodyLarge)
    Button(ui::allowNotes, Modifier.fillMaxWidth()) { Text(stringResource(R.string.open_settings)) }
    if (Build.VERSION.SDK_INT >= 33) {
        Text(stringResource(R.string.note_restricted), Modifier.padding(top = 24.dp, bottom = 4.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        OutlinedButton(ui::openAppInfo, Modifier.fillMaxWidth()) { Text(stringResource(R.string.open_app_info)) }
    }
}

@Composable
private fun SwitchCard(title: String, text: String, on: Boolean, onChange: (Boolean) -> Unit, more: @Composable ColumnScope.() -> Unit = {}) = Surface(
    shape = RoundedCornerShape(24.dp),
    color = if (on) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
) {
    Column(Modifier.padding(horizontal = 20.dp, vertical = 14.dp)) {
        Row(Modifier.fillMaxWidth().toggleable(on, role = Role.Switch, onValueChange = onChange), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(end = 16.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Switch(on, onCheckedChange = null)
        }
        more()
    }
}

// ---- Apps ----

@Composable
private fun ColumnScope.DeliveryTab(ui: MainActivity) {
    var query by rememberSaveable { mutableStateOf("") }
    var showSystem by rememberSaveable { mutableStateOf(false) }
    var choosing by rememberSaveable { mutableStateOf<String?>(null) }
    val text = query.trim()
    val apps = ui.installed
    LazyColumn(Modifier.weight(1f)) {
        item {
            SwitchCard(
                stringResource(if (ui.noteSorting) R.string.sorting_on else R.string.sorting_off),
                stringResource(if (ui.noteSorting) R.string.sorting_on_text else R.string.sorting_off_text), ui.noteSorting, ui::switchSorting,
            ) { if (Build.VERSION.SDK_INT >= 26) Times(ui) }
        }
        item { SearchField(query, { query = it }, R.string.search) }
        item { FilterChip(showSystem, { showSystem = !showSystem }, { Text(stringResource(R.string.filter_system)) }, Modifier.padding(horizontal = 16.dp)) }
        if (apps == null) item { Box(Modifier.fillMaxWidth().padding(32.dp), Alignment.Center) { CircularProgressIndicator() } }
        // Apps with a choice come first.
        val shown = apps.orEmpty().filter { (showSystem || !it.isSystem || ui.delivery(it.name) != Delivery.NOW) && (it.label.contains(text, true) || it.name.contains(text, true)) }
            .sortedBy { ui.delivery(it.name) == Delivery.NOW }
        items(shown, key = { it.name }) { app ->
            LogRow({ choosing = app.name }, { AppIcon(app.name) }, app.label, listOf(stringResource(name(ui.delivery(app.name)))))
        }
    }
    choosing?.let { app ->
        AlertDialog(
            onDismissRequest = { choosing = null },
            title = { Text(ui.labelOf(app)) },
            text = { Column(Modifier.verticalScroll(rememberScrollState())) { AppChoices(ui, app) } },
            confirmButton = { TextButton({ choosing = null }) { Text(stringResource(R.string.done)) } },
        )
    }
}

/** The settings of one app. */
@Composable
private fun AppChoices(ui: MainActivity, app: String) {
    for (delivery in Delivery.entries) {
        // Android 7 can't hold notifications back.
        if (delivery == Delivery.BATCH && Build.VERSION.SDK_INT < 26) continue
        val chosen = ui.delivery(app) == delivery
        Row(Modifier.fillMaxWidth().selectable(chosen, role = Role.RadioButton) { ui.deliver(app, delivery) }.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            RadioButton(chosen, onClick = null)
            Column(Modifier.padding(start = 16.dp)) {
                Text(stringResource(name(delivery)), style = MaterialTheme.typography.bodyLarge)
                Text(stringResource(explanation(delivery)), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
    if (ui.noteHistory) Row(
        Modifier.fillMaxWidth().toggleable(app !in ui.noteUnsaved, role = Role.Checkbox) { ui.saveNotesOf(app, it) }.padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(app !in ui.noteUnsaved, onCheckedChange = null)
        Text(stringResource(R.string.save_in_history), Modifier.padding(start = 16.dp), style = MaterialTheme.typography.bodyLarge)
    }
}

private fun name(delivery: Delivery) = when (delivery) {
    Delivery.NOW -> R.string.deliver_now
    Delivery.BATCH -> R.string.deliver_batch
    Delivery.NEVER -> R.string.deliver_never
}

private fun explanation(delivery: Delivery) = when (delivery) {
    Delivery.NOW -> R.string.deliver_now_text
    Delivery.BATCH -> R.string.deliver_batch_text
    Delivery.NEVER -> R.string.deliver_never_text
}

/** The times at which batches arrive; a tap removes one. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun Times(ui: MainActivity) {
    var adding by rememberSaveable { mutableStateOf(false) }
    Text(stringResource(R.string.batch_times), Modifier.padding(top = 12.dp), style = MaterialTheme.typography.labelLarge)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (time in ui.noteTimes.sorted()) InputChip(
            true, { ui.changeTimes(ui.noteTimes - time) }, { Text(clock(time)) }, enabled = ui.noteTimes.size > 1,
            colors = InputChipDefaults.inputChipColors(
                selectedContainerColor = MaterialTheme.colorScheme.surface, selectedLabelColor = MaterialTheme.colorScheme.onSurface,
                selectedTrailingIconColor = MaterialTheme.colorScheme.onSurface, disabledSelectedContainerColor = MaterialTheme.colorScheme.surface,
                disabledLabelColor = MaterialTheme.colorScheme.onSurface,
            ),
            trailingIcon = if (ui.noteTimes.size > 1) ({ Icon(R.drawable.ic_close, Modifier.size(18.dp), label = R.string.remove) }) else null,
        )
        AssistChip({ adding = true }, { Text(stringResource(R.string.add_time)) })
    }
    if (adding) {
        val state = rememberTimePickerState(8, 0, DateFormat.is24HourFormat(LocalContext.current))
        AlertDialog(
            onDismissRequest = { adding = false },
            title = { Text(stringResource(R.string.add_time)) },
            text = { TimeInput(state) },
            confirmButton = { TextButton({ ui.changeTimes(ui.noteTimes + (state.hour * 60 + state.minute)); adding = false }) { Text(stringResource(R.string.add)) } },
            dismissButton = { TextButton({ adding = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

@Composable
private fun clock(minutes: Int): String {
    val calendar = java.util.Calendar.getInstance().apply { set(java.util.Calendar.HOUR_OF_DAY, minutes / 60); set(java.util.Calendar.MINUTE, minutes % 60) }
    return DateFormat.getTimeFormat(LocalContext.current).format(calendar.time)
}

// ---- Waiting ----

@Composable
private fun ColumnScope.WaitingTab(ui: MainActivity, onOpen: (Note) -> Unit) {
    // Android doesn't tell us when this list changes.
    val held by produceState<List<Note>?>(null) {
        while (true) {
            value = withContext(Dispatchers.IO) { NoteService.held(ui) }
            delay(2000)
        }
    }
    val notes = held ?: return
    if (notes.isEmpty()) return Empty(if (ui.notesActive) R.string.nothing_waiting else R.string.waiting_unknown)
    LazyColumn(Modifier.weight(1f)) {
        for ((due, group) in notes.groupBy { it.due }) {
            item {
                Text(
                    pluralStringResource(R.plurals.waiting_until, group.size, group.size, DateFormat.getTimeFormat(LocalContext.current).format(due)),
                    Modifier.padding(horizontal = 20.dp, vertical = 12.dp), style = MaterialTheme.typography.titleMedium,
                )
            }
            items(group) { NoteRow(ui, it, showDelivery = false) { onOpen(it) } }
        }
    }
}

// ---- History ----

@Composable
private fun ColumnScope.HistoryTab(ui: MainActivity, onOpen: (Note) -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    var app by rememberSaveable { mutableStateOf<String?>(null) }
    var deleting by rememberSaveable { mutableStateOf(false) }
    val version by ui.noteStore.changes.collectAsState()
    val search = query.trim()
    val found by produceState<Pair<List<Note>, List<String>>?>(null, version, search, app, ui.noteDays) {
        value = withContext(Dispatchers.IO) { ui.noteStore.find(app, search, SHOWN_NOTES) to ui.noteStore.apps() }
    }
    val notes = found?.first.orEmpty()
    val apps = found?.second.orEmpty()
    LazyColumn(Modifier.weight(1f)) {
        item {
            SwitchCard(
                stringResource(if (ui.noteHistory) R.string.history_on else R.string.history_off), stringResource(R.string.history_text), ui.noteHistory, ui::switchHistory,
            ) {
                if (ui.noteHistory || apps.isNotEmpty()) {
                    Text(stringResource(R.string.keep_for), Modifier.padding(top = 12.dp), style = MaterialTheme.typography.labelLarge)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (days in listOf(1, 7, 30)) FilterChip(ui.noteDays == days, { ui.keepNotesFor(days) }, { Text(pluralStringResource(R.plurals.days, days, days)) }, colors = FilterChipDefaults.filterChipColors(selectedContainerColor = MaterialTheme.colorScheme.primary, selectedLabelColor = MaterialTheme.colorScheme.onPrimary))
                    }
                }
            }
        }
        if (apps.isNotEmpty()) {
            item { SearchField(query, { query = it }, R.string.search_notes) }
            item {
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                    Choice(R.string.any_app, app, apps, ui::labelOf) { app = it }
                    TextButton({ deleting = true }) { Text(stringResource(R.string.delete_history)) }
                }
            }
        }
        items(notes, key = { it.id }) { NoteRow(ui, it, showDelivery = true) { onOpen(it) } }
        if (found != null && notes.isEmpty()) item {
            Text(
                stringResource(if (apps.isNotEmpty()) R.string.no_notes_found else if (ui.noteHistory) R.string.no_notes_yet else R.string.no_notes),
                Modifier.padding(horizontal = 24.dp, vertical = 24.dp), color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (notes.size == SHOWN_NOTES) item { Text(stringResource(R.string.only_newest_notes, SHOWN_NOTES), Modifier.padding(20.dp), style = MaterialTheme.typography.bodySmall) }
    }
    if (deleting) AlertDialog(
        onDismissRequest = { deleting = false },
        title = { Text(app?.let { stringResource(R.string.delete_history_of, ui.labelOf(it)) } ?: stringResource(R.string.delete_history_all)) },
        text = { Text(stringResource(R.string.delete_history_text)) },
        confirmButton = { TextButton({ ui.noteStore.delete(app); app = null; deleting = false }) { Text(stringResource(R.string.delete)) } },
        dismissButton = { TextButton({ deleting = false }) { Text(stringResource(R.string.cancel)) } },
    )
}

private const val SHOWN_NOTES = 500

@Composable
private fun NoteRow(ui: MainActivity, note: Note, showDelivery: Boolean, onClick: () -> Unit) = LogRow(
    onClick, { AppIcon(note.app) }, note.title.ifEmpty { ui.labelOf(note.app) },
    listOfNotNull(
        note.text.replace('\n', ' ').take(120).ifEmpty { null },
        listOfNotNull(ui.labelOf(note.app), moment(note.time), if (showDelivery) stateOf(note.delivery) else null).joinToString(" · "),
    ),
)

@Composable
private fun stateOf(delivery: Delivery) = when (delivery) {
    Delivery.NOW -> null
    Delivery.BATCH -> stringResource(R.string.state_batch)
    Delivery.NEVER -> stringResource(R.string.state_removed)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun NoteSheet(ui: MainActivity, note: Note, onClose: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onClose, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(start = 24.dp, end = 24.dp, bottom = 24.dp)) {
            Text(listOfNotNull(ui.labelOf(note.app), moment(note.time)).joinToString(" · "), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            SelectionContainer {
                Column {
                    if (note.title.isNotEmpty()) Text(note.title, Modifier.padding(top = 8.dp), style = MaterialTheme.typography.titleLarge)
                    if (note.text.isNotEmpty()) Text(note.text, Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodyLarge)
                }
            }
            Text(stringResource(R.string.notes_of, ui.labelOf(note.app)), Modifier.padding(top = 20.dp, bottom = 4.dp), style = MaterialTheme.typography.labelLarge)
            AppChoices(ui, note.app)
            Button({ onClose(); ui.openApp(note.app) }, Modifier.fillMaxWidth().padding(top = 12.dp)) { Text(stringResource(R.string.open_name, ui.labelOf(note.app))) }
            if (note.id != 0L) TextButton({ ui.noteStore.delete(note); onClose() }, Modifier.fillMaxWidth()) { Text(stringResource(R.string.delete_from_history)) }
        }
    }
}
