package io.github.mohamadkrayem.dalt

import android.content.Context
import android.text.format.DateUtils
import android.text.format.Formatter
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Calendar

const val TAB_ALL = 0
const val TAB_BLOCKED = 1
const val TAB_SAVED = 2

/** What the chosen apps do on the network. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ActivityScreen(ui: MainActivity, tab: Int, onTab: (Int) -> Unit, onClose: () -> Unit) {
    var app by rememberSaveable { mutableStateOf<String?>(null) }
    var choosing by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) { ui.logStore.cleanUpSoon() }
    app?.let {
        AppLog(ui, it, onClose = { app = null })
        return
    }
    if (choosing) {
        ChooseApps(ui, onClose = { choosing = false; ui.appsChosen() })
        return
    }
    Page(R.string.activity, onClose) {
        LoggingCard(ui) { choosing = true }
        PrimaryTabRow(tab) {
            for ((index, title) in listOf(R.string.tab_all, R.string.tab_blocked, R.string.tab_saved).withIndex()) {
                Tab(tab == index, { onTab(index) }, text = { Text(stringResource(title)) })
            }
        }
        when (tab) {
            TAB_ALL -> AllTab(ui) { app = it }
            TAB_BLOCKED -> BlockedTab(ui)
            else -> SavedTab(ui) { app = it }
        }
    }
}

@Composable
private fun Page(title: Int, onClose: () -> Unit, content: @Composable ColumnScope.() -> Unit) = Page(stringResource(title), onClose, content = content)

@Composable
fun Page(title: String, onClose: () -> Unit, action: @Composable () -> Unit = {}, content: @Composable ColumnScope.() -> Unit) {
    BackHandler(onBack = onClose)
    Scaffold { padding ->
        Column(Modifier.padding(padding).consumeWindowInsets(padding).imePadding().fillMaxSize()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClose) { Icon(R.drawable.ic_back, label = R.string.back) }
                Text(title, Modifier.weight(1f).padding(horizontal = 8.dp), style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                action()
            }
            content()
        }
    }
}

@Composable
private fun LoggingCard(ui: MainActivity, onChoose: () -> Unit) = Surface(
    shape = RoundedCornerShape(24.dp),
    color = if (ui.logging) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
) {
    Column(Modifier.padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 8.dp)) {
        Row(
            Modifier.fillMaxWidth().toggleable(ui.logging, enabled = ui.logApps.isNotEmpty(), role = Role.Switch, onValueChange = ui::switchLogging),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f).padding(end = 16.dp)) {
                Text(stringResource(if (ui.logging) R.string.logging_on else R.string.logging_off), style = MaterialTheme.typography.titleMedium)
                Text(
                    if (ui.logApps.isEmpty()) stringResource(R.string.logging_text)
                    else pluralStringResource(R.plurals.apps_chosen, ui.logApps.size, ui.logApps.size),
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (ui.logApps.isNotEmpty()) Switch(ui.logging, onCheckedChange = null)
        }
        if (ui.logging && ui.connection.privateDns != null) Text(
            stringResource(R.string.names_missing), Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall,
        )
        TextButton(onChoose, Modifier.align(Alignment.End)) { Text(stringResource(R.string.choose_apps)) }
    }
}

// ---- All activity ----

@Composable
private fun ColumnScope.AllTab(ui: MainActivity, onOpen: (String) -> Unit) {
    var today by rememberSaveable { mutableStateOf(true) }
    val apps = rememberLog(ui, today) { it.apps(rangeStart(today)) }
    TimeFilter(ui, today) { today = it }
    if (apps == null) return
    if (apps.isEmpty()) return Empty(if (ui.logging) R.string.log_waiting else R.string.log_empty)
    LazyColumn(Modifier.weight(1f)) {
        items(apps, key = { it.app }) { totals ->
            LogRow(
                onClick = { onOpen(totals.app) },
                icon = { AppIcon(totals.app) },
                title = ui.labelOf(totals.app),
                lines = listOf(
                    stringResource(R.string.data_used, bytes(totals.sent + totals.received)),
                    listOfNotNull(
                        pluralStringResource(R.plurals.sites_contacted, totals.sites, totals.sites),
                        if (totals.blocked > 0) pluralStringResource(R.plurals.requests_blocked, totals.blocked, totals.blocked) else null,
                    ).joinToString(" · "),
                ),
            )
        }
    }
}

// ---- Blocked ----

@Composable
private fun ColumnScope.BlockedTab(ui: MainActivity) {
    var today by rememberSaveable { mutableStateOf(true) }
    var app by rememberSaveable { mutableStateOf<String?>(null) }
    var rule by rememberSaveable { mutableStateOf<String?>(null) }
    var open by remember { mutableStateOf<BlockedTotals?>(null) }
    val all = rememberLog(ui, today) { it.blocked(rangeStart(today)) }
    TimeFilter(ui, today, onToday = { today = it }) {
        val list = all.orEmpty()
        Choice(R.string.any_app, app, list.map { it.app }.distinct(), ui::labelOf) { app = it }
        Choice(R.string.any_rule, rule, list.flatMap { it.rules }.distinct(), { it }) { rule = it }
    }
    if (all == null) return
    val shown = all.filter { (app == null || it.app == app) && (rule == null || rule in it.rules) }
    if (shown.isEmpty()) return Empty(if (ui.logging) R.string.nothing_blocked else R.string.log_empty)
    val count = shown.sumOf { it.count }
    Text(pluralStringResource(R.plurals.requests_blocked, count, count), Modifier.padding(horizontal = 20.dp, vertical = 8.dp), style = MaterialTheme.typography.titleMedium)
    LazyColumn(Modifier.weight(1f)) {
        items(shown, key = { listOf(it.app, it.site, it.ip).joinToString() }) { item ->
            LogRow(
                onClick = { open = item },
                icon = { AppIcon(item.app) },
                title = stringResource(R.string.tried_to_reach, ui.labelOf(item.app), item.site ?: stringResource(R.string.unknown_server)),
                lines = listOf(
                    pluralStringResource(R.plurals.times_last, item.count, item.count, moment(item.last)),
                    stringResource(R.string.blocked_by, item.rules.joinToString()),
                ),
            )
        }
    }
    open?.let { SiteSheet(ui, it.app, it.site, it.ip, onClose = { open = null }) }
}

// ---- Saved logs ----

@Composable
private fun ColumnScope.SavedTab(ui: MainActivity, onOpen: (String) -> Unit) {
    val saved = rememberLog(ui, ui.logDays) { it.saved() to it.sizeOnDisk() } ?: return
    val (logs, size) = saved
    var deleting by rememberSaveable { mutableStateOf<String?>(null) }
    var deletingAll by rememberSaveable { mutableStateOf(false) }
    LazyColumn(Modifier.weight(1f)) {
        item {
            Column(Modifier.padding(horizontal = 20.dp, vertical = 16.dp)) {
                Text(
                    if (logs.isEmpty()) stringResource(R.string.no_logs)
                    else stringResource(R.string.saved_total, pluralStringResource(R.plurals.apps, logs.size, logs.size), bytes(size)),
                    style = MaterialTheme.typography.titleMedium,
                )
                Text(stringResource(R.string.saved_text), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (ui.logWasFull) Text(stringResource(R.string.log_was_full), Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodyMedium)
                Text(stringResource(R.string.keep_for), Modifier.padding(top = 16.dp), style = MaterialTheme.typography.labelLarge)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (days in listOf(1, 7, 30)) FilterChip(ui.logDays == days, { ui.keepLogsFor(days) }, { Text(pluralStringResource(R.plurals.days, days, days)) })
                }
            }
        }
        items(logs, key = { it.app }) { log ->
            LogRow(
                onClick = { onOpen(log.app) },
                icon = { AppIcon(log.app) },
                title = ui.labelOf(log.app),
                lines = listOf(
                    stringResource(if (ui.logging && log.app in ui.logApps) R.string.logging_on else R.string.logging_stopped),
                    pluralStringResource(R.plurals.entries_between, log.count, log.count, listOf(day(log.first), day(log.last)).distinct().joinToString(" – ")),
                ),
                action = { IconButton({ deleting = log.app }) { Icon(R.drawable.ic_delete, label = R.string.delete_log) } },
            )
        }
        if (logs.isNotEmpty()) item {
            OutlinedButton({ deletingAll = true }, Modifier.fillMaxWidth().padding(20.dp)) { Text(stringResource(R.string.delete_all_logs)) }
        }
    }
    deleting?.let { app -> DeleteLogDialog(ui, app) { deleting = null } }
    if (deletingAll) AlertDialog(
        onDismissRequest = { deletingAll = false },
        title = { Text(stringResource(R.string.delete_all_question)) },
        text = { Text(stringResource(R.string.delete_log_text)) },
        confirmButton = { TextButton({ ui.logStore.delete(null); deletingAll = false }) { Text(stringResource(R.string.delete)) } },
        dismissButton = { TextButton({ deletingAll = false }) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun DeleteLogDialog(ui: MainActivity, app: String, onClose: () -> Unit) = AlertDialog(
    onDismissRequest = onClose,
    title = { Text(stringResource(R.string.delete_log_question, ui.labelOf(app))) },
    text = { Text(stringResource(R.string.delete_log_text)) },
    confirmButton = {
        Column(horizontalAlignment = Alignment.End) {
            TextButton({ ui.logStore.delete(app); onClose() }) { Text(stringResource(R.string.delete_everything)) }
            TextButton({ ui.logStore.delete(app, before = startOfToday()); onClose() }) { Text(stringResource(R.string.delete_before_today)) }
            TextButton(onClose) { Text(stringResource(R.string.cancel)) }
        }
    },
)

// ---- Choosing apps ----

@Composable
private fun ChooseApps(ui: MainActivity, onClose: () -> Unit) = Page(R.string.choose_apps, onClose) {
    var stopping by rememberSaveable { mutableStateOf<String?>(null) }
    AppPicker(
        ui, ui.logApps, { app, on -> if (on) ui.logApp(app, true) else stopping = app },
        ui.rules.filter { it.apps.isNotEmpty() }, { ui.logApps.containsAll(it.apps) }, ui::logRule,
    ) {
        Text(stringResource(R.string.choose_text), Modifier.padding(horizontal = 20.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    stopping?.let { app ->
        AlertDialog(
            onDismissRequest = { stopping = null },
            title = { Text(stringResource(R.string.stop_question, ui.labelOf(app))) },
            text = { Text(stringResource(R.string.stop_text)) },
            confirmButton = { TextButton({ ui.logApp(app, false); stopping = null }) { Text(stringResource(R.string.stop_keep)) } },
            dismissButton = { TextButton({ ui.logApp(app, false); ui.logStore.delete(app); stopping = null }) { Text(stringResource(R.string.stop_delete)) } },
        )
    }
}

// ---- One app ----

@Composable
private fun AppLog(ui: MainActivity, app: String, onClose: () -> Unit) {
    var today by rememberSaveable { mutableStateOf(true) }
    var details by rememberSaveable { mutableStateOf(false) }
    var exporting by rememberSaveable { mutableStateOf(false) }
    Page(ui.labelOf(app), onClose, action = {
        if (details) TextButton({ exporting = true }) { Text(stringResource(R.string.export)) }
    }) {
        TimeFilter(ui, today, onToday = { today = it }) {
            FilterChip(details, { details = !details }, { Text(stringResource(R.string.details)) })
        }
        if (details) Connections(ui, app, today) else Sites(ui, app, today)
    }
    if (exporting) AlertDialog(
        onDismissRequest = { exporting = false },
        title = { Text(stringResource(R.string.export_question)) },
        text = { Text(stringResource(R.string.export_text, ui.labelOf(app))) },
        confirmButton = { TextButton({ exporting = false; ui.exportLog(app) }) { Text(stringResource(R.string.export)) } },
        dismissButton = { TextButton({ exporting = false }) { Text(stringResource(R.string.cancel)) } },
    )
}

/** The simple view: one line per site. */
@Composable
private fun ColumnScope.Sites(ui: MainActivity, app: String, today: Boolean) {
    var open by remember { mutableStateOf<SiteTotals?>(null) }
    val (sites, hours) = rememberLog(ui, today) { it.sites(app, rangeStart(today)) to it.hours(app, rangeStart(today)) } ?: return
    if (sites.isEmpty()) return Empty(R.string.log_empty)
    LazyColumn(Modifier.weight(1f)) {
        item {
            Column(Modifier.padding(horizontal = 20.dp, vertical = 8.dp)) {
                Text(stringResource(R.string.data_used, bytes(sites.sumOf { it.bytes })), style = MaterialTheme.typography.titleMedium)
                busiestHours(hours)?.let {
                    Text(stringResource(R.string.mostly_between, hour(it), hour(it + 2)), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        items(sites, key = { (it.site ?: it.ip).orEmpty() }) { site ->
            LogRow(
                onClick = { open = site },
                icon = { Icon(R.drawable.ic_globe, Modifier.size(28.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant) },
                title = siteName(site.site, site.uncertain),
                lines = listOfNotNull(
                    if (site.allowed > 0) pluralStringResource(R.plurals.bytes_times_last, site.allowed, bytes(site.bytes), site.allowed, moment(site.last)) else null,
                    if (site.blocked > 0) pluralStringResource(R.plurals.requests_blocked, site.blocked, site.blocked) else null,
                ),
            )
        }
    }
    open?.let { SiteSheet(ui, app, it.site, it.ip, onClose = { open = null }) }
}

/** The technical view: one entry per connection. */
@Composable
private fun ColumnScope.Connections(ui: MainActivity, app: String, today: Boolean) {
    var search by rememberSaveable { mutableStateOf("") }
    var blocked by rememberSaveable { mutableStateOf<Boolean?>(null) }
    SearchField(search, { search = it }, R.string.search_log)
    Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(blocked == false, { blocked = if (blocked == false) null else false }, { Text(stringResource(R.string.state_allowed)) })
        FilterChip(blocked == true, { blocked = if (blocked == true) null else true }, { Text(stringResource(R.string.state_blocked)) })
    }
    val entries = rememberLog(ui, today, blocked, search) { it.entries(app, rangeStart(today), blocked, search.trim(), limit = SHOWN) } ?: return
    if (entries.isEmpty()) return Empty(R.string.log_empty)
    LazyColumn(Modifier.weight(1f)) {
        items(entries, key = { it.id }) { Connection(it) }
        if (entries.size == SHOWN) item {
            Text(stringResource(R.string.only_newest, SHOWN), Modifier.padding(20.dp), style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun Connection(entry: LogEntry) = Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp)) {
    val small = MaterialTheme.typography.bodySmall
    val faint = MaterialTheme.colorScheme.onSurfaceVariant
    Text(siteName(entry.site, entry.siteUncertain), style = MaterialTheme.typography.bodyLarge)
    Text(
        listOfNotNull(exactMoment(entry.time), entry.protocol, entry.ip?.let { "$it:${entry.port}" }).joinToString(" · "),
        style = small, fontFamily = FontFamily.Monospace, color = faint,
    )
    if (entry.blocked) Text(stringResource(R.string.blocked_by, entry.rules.joinToString()), style = small, color = MaterialTheme.colorScheme.error)
    else Text(
        stringResource(R.string.connection_data, bytes(entry.sent), bytes(entry.received), DateUtils.formatElapsedTime(entry.durationMs / 1000)),
        style = small, color = faint,
    )
}

/** A checkbox for each of the [rules] and every app, below the [header]. */
@Composable
fun ColumnScope.AppPicker(
    ui: MainActivity, chosen: Set<String>, onChange: (String, Boolean) -> Unit,
    rules: List<Rule>, isChosen: (Rule) -> Boolean, onRule: (Rule, Boolean) -> Unit, header: @Composable () -> Unit,
) {
    var query by rememberSaveable { mutableStateOf("") }
    var showSystem by rememberSaveable { mutableStateOf(false) }
    val text = query.trim()
    val apps = ui.apps
    val shown = apps.orEmpty().filter { (showSystem || !it.isSystem || it.name in chosen) && (it.label.contains(text, true) || it.name.contains(text, true)) }
    LazyColumn(Modifier.weight(1f)) {
        item { header() }
        items(rules, key = { "rule ${it.id}" }) { rule ->
            CheckRow(isChosen(rule), { onRule(rule, it) }, { RuleIcon() }, ui.nameOf(rule), contents(rule))
        }
        item { SearchField(query, { query = it }, R.string.search) }
        item { FilterChip(showSystem, { showSystem = !showSystem }, { Text(stringResource(R.string.filter_system)) }, Modifier.padding(horizontal = 16.dp)) }
        if (shown.isEmpty()) item {
            Box(Modifier.fillMaxWidth().padding(32.dp), Alignment.Center) { if (apps == null) CircularProgressIndicator() else Text(stringResource(R.string.no_apps)) }
        }
        items(shown, key = { it.name }) { app ->
            CheckRow(app.name in chosen, { onChange(app.name, it) }, { AppIcon(app.name) }, app.label)
        }
    }
}

@Composable
private fun CheckRow(checked: Boolean, onChange: (Boolean) -> Unit, icon: @Composable () -> Unit, title: String, text: String? = null) = Row(
    Modifier.fillMaxWidth().toggleable(checked, role = Role.Checkbox, onValueChange = onChange).padding(horizontal = 20.dp, vertical = 8.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    icon()
    Column(Modifier.weight(1f).padding(horizontal = 16.dp)) {
        Text(title, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (text != null) Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    Checkbox(checked, onCheckedChange = null)
}

/** As wide as an app's icon. */
@Composable
fun RuleIcon() = Box(Modifier.size(40.dp), Alignment.Center) { Icon(R.drawable.ic_shield, Modifier.size(28.dp), tint = MaterialTheme.colorScheme.primary) }

// ---- One site ----

/** One app and one site: what happened, and what can be done about it. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SiteSheet(ui: MainActivity, app: String, site: String?, ip: String?, onClose: () -> Unit) {
    var question by remember { mutableStateOf<Question?>(null) }
    val label = ui.labelOf(app)
    val entries = rememberLog(ui) { store -> store.entries(app, 0, search = site ?: ip.orEmpty()).filter { it.site == site && (site != null || it.ip == ip) }.take(200) }
    val appRules = ui.rules.filter { it.on && app in it.apps }
    val siteRules = site?.let { Rules.blockingSite(ui.rules, it) }.orEmpty()

    ModalBottomSheet(onDismissRequest = onClose, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        LazyColumn {
            item {
                Column(Modifier.padding(horizontal = 24.dp)) {
                    Text(site ?: stringResource(R.string.unknown_server), style = MaterialTheme.typography.headlineSmall)
                    Text(label, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (site == null) Text(stringResource(R.string.unknown_text, ip.orEmpty()), Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodyMedium)
                    Spacer(Modifier.height(16.dp))
                    if (appRules.isNotEmpty()) Button({ question = Question.ALLOW_APP }, Modifier.fillMaxWidth()) { Text(stringResource(R.string.allow_name, label)) }
                    if (siteRules.isNotEmpty()) Button({ question = Question.ALLOW_SITE }, Modifier.fillMaxWidth()) { Text(stringResource(R.string.allow_name, site!!)) }
                    else if (site != null) OutlinedButton({ question = Question.BLOCK_SITE }, Modifier.fillMaxWidth()) { Text(stringResource(R.string.block_name, site)) }
                    TextButton({ ui.logStore.delete(app, SiteTotals(site, ip, false, 0, 0, 0, 0)); onClose() }, Modifier.fillMaxWidth()) {
                        Text(stringResource(R.string.delete_from_log))
                    }
                }
            }
            items(entries.orEmpty(), key = { it.id }) { Connection(it) }
            item { Spacer(Modifier.height(24.dp)) }
        }
    }
    val unnamed = stringResource(R.string.unnamed)
    when (question) {
        null -> Unit
        Question.BLOCK_SITE -> PickRule(ui, site!!, onClose = { question = null }) { ui.blockSite(site, it) }
        Question.ALLOW_APP -> AllowDialog(
            stringResource(R.string.allow_app_text, label, appRules.joinToString { it.name.ifBlank { unnamed } }), onClose = { question = null },
        ) { ui.allowApp(app) }
        Question.ALLOW_SITE -> AllowDialog(
            stringResource(
                R.string.allow_site_text, site!!, siteRules.joinToString { it.name.ifBlank { unnamed } },
                // A rule may block the site through a shorter name.
                siteRules.flatMap { rule -> rule.sites.filter { Rules.isDomainBlocked(site, setOf(it)) } }.distinct().joinToString(),
            ),
            onClose = { question = null },
        ) { ui.allowSite(site) }
    }
}

private enum class Question { ALLOW_APP, ALLOW_SITE, BLOCK_SITE }

@Composable
private fun AllowDialog(text: String, onClose: () -> Unit, onAllow: () -> Unit) = AlertDialog(
    onDismissRequest = onClose,
    title = { Text(stringResource(R.string.allow_question)) },
    text = { Text(text) },
    confirmButton = { TextButton({ onAllow(); onClose() }) { Text(stringResource(R.string.allow)) } },
    dismissButton = { TextButton(onClose) { Text(stringResource(R.string.cancel)) } },
)

@Composable
private fun PickRule(ui: MainActivity, site: String, onClose: () -> Unit, onPick: (Rule?) -> Unit) = AlertDialog(
    onDismissRequest = onClose,
    title = { Text(stringResource(R.string.block_name, site)) },
    text = {
        LazyColumn {
            item { Text(stringResource(if (ui.enabled) R.string.pick_rule else R.string.pick_rule_off), Modifier.padding(bottom = 8.dp)) }
            items(ui.rules, key = { it.id }) { rule ->
                val name = rule.name.ifBlank { stringResource(R.string.unnamed) }
                TextButton({ onPick(rule); onClose() }, Modifier.fillMaxWidth()) { Text(if (rule.on) name else stringResource(R.string.rule_is_off, name)) }
            }
            item { TextButton({ onPick(null); onClose() }, Modifier.fillMaxWidth()) { Text(stringResource(R.string.new_rule)) } }
        }
    },
    confirmButton = { TextButton(onClose) { Text(stringResource(R.string.cancel)) } },
)

// ---- Shared ----

private const val SHOWN = 500

/** Runs [query] away from the main thread, and again whenever the log changes. */
@Composable
private fun <T : Any> rememberLog(ui: MainActivity, vararg keys: Any?, query: (LogStore) -> T): T? {
    val version by ui.logStore.changes.collectAsState()
    val result by produceState<T?>(null, version, *keys) { value = withContext(Dispatchers.IO) { query(ui.logStore) } }
    return result
}

@Composable
private fun TimeFilter(ui: MainActivity, today: Boolean, onToday: (Boolean) -> Unit) = TimeFilter(ui, today, onToday) {}

@Composable
private fun TimeFilter(ui: MainActivity, today: Boolean, onToday: (Boolean) -> Unit, more: @Composable () -> Unit) = Row(
    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 4.dp),
    horizontalArrangement = Arrangement.spacedBy(8.dp),
) {
    FilterChip(today, { onToday(true) }, { Text(stringResource(R.string.today)) })
    FilterChip(!today, { onToday(false) }, { Text(pluralStringResource(R.plurals.last_days, ui.logDays, ui.logDays)) })
    more()
}

/** A chip that filters by one of [options], or by none. */
@Composable
fun Choice(any: Int, chosen: String?, options: List<String>, label: (String) -> String, onChoose: (String?) -> Unit) = Box {
    var open by remember { mutableStateOf(false) }
    FilterChip(chosen != null, { open = true }, { Text(chosen?.let(label) ?: stringResource(any)) })
    DropdownMenu(open, { open = false }) {
        for (option in listOf(null) + options) {
            DropdownMenuItem({ Text(option?.let(label) ?: stringResource(any)) }, { onChoose(option); open = false })
        }
    }
}

@Composable
fun LogRow(onClick: () -> Unit, icon: @Composable () -> Unit, title: String, lines: List<String>, action: @Composable () -> Unit = {}) = Row(
    Modifier.fillMaxWidth().clickable(onClick = onClick).padding(start = 20.dp, end = 12.dp, top = 10.dp, bottom = 10.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    icon()
    Column(Modifier.weight(1f).padding(horizontal = 16.dp)) {
        Text(title, style = MaterialTheme.typography.bodyLarge)
        for (line in lines) Text(line, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    action()
}

@Composable
private fun siteName(site: String?, uncertain: Boolean) = when {
    site == null -> stringResource(R.string.unknown_server)
    uncertain -> stringResource(R.string.maybe, site)
    else -> site
}

@Composable
private fun bytes(count: Long): String = Formatter.formatShortFileSize(LocalContext.current, count)

@Composable
fun moment(time: Long) = date(LocalContext.current, time, DateUtils.FORMAT_SHOW_TIME or if (time < startOfToday()) DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_ALL else 0)

@Composable
private fun exactMoment(time: Long): String = remember(time) {
    java.text.SimpleDateFormat(if (time < startOfToday()) "yyyy-MM-dd HH:mm:ss" else "HH:mm:ss", java.util.Locale.US).format(time)
}

@Composable
private fun day(time: Long) = date(LocalContext.current, time, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_ALL)

private fun date(context: Context, time: Long, flags: Int): String = DateUtils.formatDateTime(context, time, flags)

@Composable
private fun hour(hour: Int): String {
    val calendar = Calendar.getInstance().apply { set(Calendar.HOUR_OF_DAY, hour % 24); set(Calendar.MINUTE, 0) }
    return date(LocalContext.current, calendar.timeInMillis, DateUtils.FORMAT_SHOW_TIME)
}

fun startOfToday(): Long = Calendar.getInstance().apply {
    for (field in listOf(Calendar.HOUR_OF_DAY, Calendar.MINUTE, Calendar.SECOND, Calendar.MILLISECOND)) set(field, 0)
}.timeInMillis

/** The store itself never goes further back than the user wants. */
private fun rangeStart(today: Boolean) = if (today) startOfToday() else 0
