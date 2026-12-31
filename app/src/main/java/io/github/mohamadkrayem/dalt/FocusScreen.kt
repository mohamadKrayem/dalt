package io.github.mohamadkrayem.dalt

import android.os.Build
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Blocks chosen apps for a while. */
@Composable
fun FocusScreen(ui: MainActivity, onClose: () -> Unit) = Page(stringResource(R.string.focus), onClose) {
    AppPicker(
        ui, ui.temporary.focusApps, { app, on -> ui.focusOn(app, on) },
        ui.rules.filterNot { it.isEmpty }, { it.id in ui.temporary.focusRules }, { rule, on -> ui.focusOn(rule, on) },
    ) { FocusCard(ui) }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FocusCard(ui: MainActivity) {
    val context = LocalContext.current
    val end = ui.temporary.focusEnd(ui.now)?.takeIf { ui.enabled }
    Card(active = end != null) {
        if (end != null) {
            Text(stringResource(R.string.focus_until, ScheduleText.time(context, end)), style = MaterialTheme.typography.headlineSmall)
            Text(stringResource(R.string.focus_running), style = MaterialTheme.typography.bodyMedium)
            OutlinedButton(ui::endFocus, Modifier.padding(top = 8.dp)) { Text(stringResource(R.string.focus_end)) }
        } else {
            val ready = ui.temporary.focusApps.isNotEmpty() || ui.rules.any { !it.isEmpty && it.id in ui.temporary.focusRules }
            Text(stringResource(R.string.focus_text), style = MaterialTheme.typography.bodyLarge)
            FlowRow(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (minutes in listOf(25, 60, 120)) Button({ ui.startFocus(minutes) }, enabled = ready) { Text(ScheduleText.duration(context, minutes * Limits.MINUTE)) }
            }
            if (!ready) Text(stringResource(R.string.focus_none), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun Card(active: Boolean, content: @Composable ColumnScope.() -> Unit) = Surface(
    shape = RoundedCornerShape(24.dp),
    color = if (active) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
) { Column(Modifier.padding(20.dp), content = content) }

/** How long each app may be used per day, and how long it was. */
@Composable
fun LimitsScreen(ui: MainActivity, onClose: () -> Unit) = Page(stringResource(R.string.limits), onClose) {
    if (!ui.usageAllowed) {
        AskAccess(ui)
        return@Page
    }
    val context = LocalContext.current
    var query by rememberSaveable { mutableStateOf("") }
    var showSystem by rememberSaveable { mutableStateOf(false) }
    var open by rememberSaveable { mutableStateOf<String?>(null) }
    // Today and the last 7 days. Read again every minute, and when a limit runs out.
    val use by produceState<Pair<Use, Use>?>(null, ui.now, ui.temporary) {
        value = withContext(Dispatchers.IO) {
            val now = System.currentTimeMillis()
            Use.read(context, Limits.midnight(now), now) to Use.read(context, Limits.midnight(now, -6), now)
        }
    }
    fun total(key: String, use: Use?) = Limits.apps(key, ui.rules).sumOf { use?.times?.get(it) ?: 0 }
    fun today(key: String) = total(key, use?.first)
    val text = query.trim()
    val apps = ui.apps
    val shown = apps.orEmpty().filter { (showSystem || !it.isSystem || it.name in ui.limits) && (it.label.contains(text, true) || it.name.contains(text, true)) }
        .sortedWith(compareBy({ it.name !in ui.limits }, { -today(it.name) }))
    val usedUp = ui.temporary.takeIf { ui.enabled && it.usedUpOn == Limits.day(ui.now) }?.usedUp.orEmpty()
    LazyColumn(Modifier.weight(1f)) {
        if (!ui.enabled && ui.limits.isNotEmpty()) item {
            Card(active = false) {
                Text(stringResource(R.string.limits_blocking_off), style = MaterialTheme.typography.bodyLarge)
                Button({ ui.switchBlocking(true) }, Modifier.padding(top = 8.dp)) { Text(stringResource(R.string.turn_on)) }
            }
        }
        item { Text(stringResource(R.string.limits_help), Modifier.padding(horizontal = 20.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        items(ui.rules.filter { it.apps.isNotEmpty() }, key = Limits::key) { rule ->
            val key = Limits.key(rule)
            LimitRow(ui, key, ui.nameOf(rule), today(key), key in usedUp, { RuleIcon() }) { open = key }
        }
        item { SearchField(query, { query = it }, R.string.search) }
        item { FilterChip(showSystem, { showSystem = !showSystem }, { Text(stringResource(R.string.filter_system)) }, Modifier.padding(horizontal = 16.dp)) }
        items(shown, key = { it.name }) { app -> LimitRow(ui, app.name, app.label, today(app.name), app.name in usedUp, { AppIcon(app.name) }) { open = app.name } }
    }
    open?.let { key ->
        val rule = ui.rules.find { Limits.key(it) == key }
        LimitDialog(ui, key, rule?.let(ui::nameOf) ?: ui.labelOf(key), rule, today(key), total(key, use?.second), key in usedUp, onClose = { open = null })
    }
}

@Composable
private fun LimitRow(ui: MainActivity, key: String, label: String, today: Long, usedUp: Boolean, icon: @Composable () -> Unit, onClick: () -> Unit) {
    val context = LocalContext.current
    val used = ScheduleText.duration(context, today)
    val limit = ui.limits[key]?.let { it + (ui.extraMinutes[key] ?: 0) }
    LogRow(onClick, icon, label, listOfNotNull(
        if (limit == null) stringResource(R.string.used_today, used) else stringResource(R.string.used_of_limit, used, ScheduleText.duration(context, limit * Limits.MINUTE)),
        if (usedUp) stringResource(R.string.used_up) else null,
    ))
}

/** [app] can also stand for a [rule]. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LimitDialog(ui: MainActivity, app: String, label: String, rule: Rule?, today: Long, week: Long, usedUp: Boolean, onClose: () -> Unit) {
    val context = LocalContext.current
    val limit = ui.limits[app]
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(label) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (rule != null) Text(stringResource(R.string.limit_rule_text), Modifier.padding(bottom = 12.dp))
                Text(stringResource(R.string.used_text, ScheduleText.duration(context, today), ScheduleText.duration(context, week)))
                if (usedUp) Button({ ui.addMinutes(app, today); onClose() }, Modifier.padding(top = 12.dp)) { Text(stringResource(R.string.add_minutes)) }
                Text(stringResource(R.string.limit_per_day), Modifier.padding(top = 16.dp), style = MaterialTheme.typography.titleSmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (minutes in listOf(null, 15, 30, 45, 60, 90, 120, 180)) FilterChip(
                        limit == minutes, { if (limit != minutes) ui.limit(app, minutes) },
                        { Text(if (minutes == null) stringResource(R.string.no_limit) else ScheduleText.duration(context, minutes * Limits.MINUTE)) },
                    )
                }
            }
        },
        confirmButton = { TextButton(onClose) { Text(stringResource(R.string.done)) } },
    )
}

@Composable
private fun ColumnScope.AskAccess(ui: MainActivity) = Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 16.dp)) {
    Text(stringResource(R.string.usage_title), style = MaterialTheme.typography.headlineSmall)
    Text(stringResource(R.string.usage_text), Modifier.padding(vertical = 12.dp), style = MaterialTheme.typography.bodyLarge)
    Button(ui::allowUsage, Modifier.fillMaxWidth()) { Text(stringResource(R.string.open_settings)) }
    if (Build.VERSION.SDK_INT >= 33) {
        Text(stringResource(R.string.usage_restricted), Modifier.padding(top = 24.dp, bottom = 4.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        OutlinedButton(ui::openAppInfo, Modifier.fillMaxWidth()) { Text(stringResource(R.string.open_app_info)) }
    }
}
