package io.github.mohamadkrayem.dalt

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp

/** Which apps may use the camera, the location and so on. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CheckupScreen(ui: MainActivity, onClose: () -> Unit) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var access by rememberSaveable { mutableStateOf<Access?>(null) }
    var open by rememberSaveable { mutableStateOf<String?>(null) }
    val apps = ui.accesses
    val shown = access
    if (shown != null) Page(stringResource(shown.title), onClose = { access = null }) { AppsWith(apps.orEmpty(), shown) { open = it } }
    else Page(stringResource(R.string.checkup), onClose) {
        PrimaryTabRow(tab) {
            Tab(tab == 0, { tab = 0 }, text = { Text(stringResource(R.string.tab_look)) })
            Tab(tab == 1, { tab = 1 }, text = { Text(stringResource(R.string.tab_access)) })
        }
        when {
            apps == null -> Box(Modifier.weight(1f).fillMaxWidth(), Alignment.Center) { CircularProgressIndicator() }
            tab == 0 -> WorthALook(ui, apps) { open = it }
            else -> AllAccess(apps) { access = it }
        }
    }
    apps?.find { it.name == open }?.let { AccessSheet(ui, it, onClose = { open = null }) }
}

@Composable
private fun ColumnScope.WorthALook(ui: MainActivity, apps: List<AppAccess>, onOpen: (String) -> Unit) {
    val found = apps.map { it to Checkup.findings(it, ui.accepted) }.filter { it.second.isNotEmpty() }
    LazyColumn(Modifier.weight(1f)) {
        item { Explanation(if (found.isEmpty()) R.string.look_nothing else R.string.look_text) }
        items(found, key = { it.first.name }) { (app, findings) ->
            LogRow({ onOpen(app.name) }, { AppIcon(app.name) }, app.label, findings.map { why(app, it) })
        }
        if (ui.accepted.isNotEmpty()) item {
            TextButton(ui::forgetAccepted, Modifier.padding(12.dp)) { Text(stringResource(R.string.look_again)) }
        }
    }
}

@Composable
private fun why(app: AppAccess, access: Access) = when (Checkup.reason(app, access)) {
    Checkup.Reason.GAME -> stringResource(R.string.why_game, stringResource(access.title))
    Checkup.Reason.TOOL -> stringResource(R.string.why_tool, stringResource(access.title))
    else -> stringResource(access.text)
}

@Composable
private fun ColumnScope.AllAccess(apps: List<AppAccess>, onOpen: (Access) -> Unit) = LazyColumn(Modifier.weight(1f)) {
    items(Access.entries) { access ->
        val own = apps.count { access in it.access && !it.preinstalled }
        val pre = apps.count { access in it.access && it.preinstalled }
        LogRow(
            { onOpen(access) }, {}, stringResource(access.title),
            listOf(listOfNotNull(
                pluralStringResource(R.plurals.apps, own, own),
                if (pre > 0) stringResource(R.string.and_preinstalled, pre) else null,
            ).joinToString(" · ")),
        )
    }
}

@Composable
private fun ColumnScope.AppsWith(apps: List<AppAccess>, access: Access, onOpen: (String) -> Unit) {
    val (preinstalled, own) = apps.filter { access in it.access }.partition { it.preinstalled }
    LazyColumn(Modifier.weight(1f)) {
        item { Explanation(access.text) }
        for ((title, list) in listOf(R.string.group_own to own, R.string.group_preinstalled to preinstalled)) {
            if (list.isEmpty()) continue
            item { Text(stringResource(title), Modifier.padding(horizontal = 20.dp, vertical = 8.dp), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary) }
            items(list, key = { it.name }) { LogRow({ onOpen(it.name) }, { AppIcon(it.name) }, it.label, emptyList()) }
        }
        if (own.isEmpty() && preinstalled.isEmpty()) item { Explanation(R.string.access_none) }
    }
}

@Composable
private fun Explanation(text: Int) = Text(
    stringResource(text), Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
)

/** Everything one app may use, and the way to change it. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AccessSheet(ui: MainActivity, app: AppAccess, onClose: () -> Unit) {
    val findings = Checkup.findings(app, ui.accepted)
    ModalBottomSheet(onDismissRequest = onClose, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        LazyColumn(Modifier.fillMaxWidth()) {
            item {
                Row(Modifier.padding(start = 24.dp, end = 24.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    AppIcon(app.name, 48.dp)
                    Text(app.label, Modifier.padding(start = 16.dp), style = MaterialTheme.typography.headlineSmall)
                }
            }
            if (app.access.isEmpty()) item { Explanation(R.string.access_nothing) }
            items(app.access.sorted()) { access ->
                Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 16.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f).padding(end = 8.dp)) {
                        Text(stringResource(access.title), style = MaterialTheme.typography.bodyLarge)
                        Text(why(app, access), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    TextButton({ ui.changeAccess(app.name, access) }) { Text(stringResource(R.string.change)) }
                }
            }
            item {
                Column(Modifier.padding(horizontal = 24.dp, vertical = 16.dp)) {
                    Text(stringResource(R.string.change_text), Modifier.padding(bottom = 12.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (findings.isNotEmpty()) OutlinedButton({ ui.accept(app.name, findings); onClose() }, Modifier.fillMaxWidth()) { Text(stringResource(R.string.this_is_fine)) }
                }
            }
        }
    }
}
