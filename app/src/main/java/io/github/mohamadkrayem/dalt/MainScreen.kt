package io.github.mohamadkrayem.dalt

import android.os.Build
import androidx.annotation.DrawableRes
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun DaltTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val context = LocalContext.current
    val colors = when {
        // Android 12+: colours follow the user's wallpaper.
        Build.VERSION.SDK_INT >= 31 -> if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        dark -> darkColorScheme(
            primary = Color(0xFFB9C3FF), onPrimary = Color(0xFF1F2D61),
            primaryContainer = Color(0xFF364479), onPrimaryContainer = Color(0xFFDDE1FF),
            secondaryContainer = Color(0xFF424659), onSecondaryContainer = Color(0xFFDFE1F9),
        )
        else -> lightColorScheme(
            primary = Color(0xFF4E5B92), onPrimary = Color.White,
            primaryContainer = Color(0xFFDDE1FF), onPrimaryContainer = Color(0xFF07164B),
            secondaryContainer = Color(0xFFDFE1F9), onSecondaryContainer = Color(0xFF171B2C),
        )
    }
    MaterialTheme(colorScheme = colors, content = content)
}

private enum class Tool { FOCUS, LIMITS, ACTIVITY, CHECKUP, CONTROL }

@Composable
fun MainScreen(ui: MainActivity) {
    // The rule being edited, and whether it was only just added.
    var editing by rememberSaveable { mutableStateOf<Int?>(null) }
    var isNew by rememberSaveable { mutableStateOf(false) }
    var lockOpen by remember { mutableStateOf(false) }
    var tool by rememberSaveable { mutableStateOf<Tool?>(null) }
    var tab by rememberSaveable { mutableIntStateOf(TAB_ALL) }
    LaunchedEffect(ui.openBlocked) {
        if (ui.openBlocked) {
            editing = null
            tool = Tool.ACTIVITY
            tab = TAB_BLOCKED
            ui.openBlocked = false
        }
    }
    LaunchedEffect(ui.openLimits) {
        if (ui.openLimits) {
            editing = null
            tool = Tool.LIMITS
            ui.openLimits = false
        }
    }
    LaunchedEffect(ui.openControl) {
        if (ui.openControl) {
            editing = null
            tool = Tool.CONTROL
            ui.openControl = false
        }
    }
    val rule = ui.rules.find { it.id == editing }

    if (tool == Tool.ACTIVITY) ActivityScreen(ui, tab, onTab = { tab = it }, onClose = { tool = null })
    else if (tool == Tool.FOCUS) FocusScreen(ui, onClose = { tool = null })
    else if (tool == Tool.LIMITS) LimitsScreen(ui, onClose = { tool = null })
    else if (tool == Tool.CONTROL) ControlScreen(ui, onClose = { tool = null })
    else if (tool == Tool.CHECKUP) CheckupScreen(ui, onClose = { tool = null })
    else if (rule == null) Home(ui, onLock = { lockOpen = true }, onTool = { tool = it; tab = TAB_ALL }, onEdit = { editing = it.id; isNew = false }, onAdd = { editing = ui.addRule(); isNew = true })
    else RuleEditor(
        ui, rule,
        onClose = {
            editing = null
            if (isNew && rule.isEmpty) ui.deleteRule(rule.id)
        },
    )
    if (ui.setupOpen) SetupSheet(ui)
    if (lockOpen) LockSheet(ui, onClose = { lockOpen = false })
}

@Composable
private fun Home(ui: MainActivity, onLock: () -> Unit, onTool: (Tool) -> Unit, onEdit: (Rule) -> Unit, onAdd: () -> Unit) {
    Scaffold(
        // In landscape, Android's buttons or the camera can be at the side.
        Modifier.background(MaterialTheme.colorScheme.background).windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)),
        floatingActionButton = {
            // The variant with separate text and icon hides its text from screen readers.
            ExtendedFloatingActionButton(onAdd) {
                Icon(R.drawable.ic_add)
                Text(stringResource(R.string.new_rule), Modifier.padding(start = 12.dp))
            }
        },
    ) { padding ->
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(
            top = padding.calculateTopPadding(),
            bottom = padding.calculateBottomPadding() + 96.dp, // Room for the button.
        )) {
            item {
                Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 12.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.app_name), Modifier.weight(1f), style = MaterialTheme.typography.headlineMedium)
                    IconButton(onLock) { Icon(R.drawable.ic_lock, label = R.string.app_lock) }
                    IconButton(ui::openSetup) {
                        BadgedBox({ if (!ui.vpnAllowed || !ui.notificationsAllowed) Badge() }) {
                            Icon(R.drawable.ic_tune, label = R.string.permissions)
                        }
                    }
                }
            }
            item { StatusCard(ui) }
            item { ToolsCard(ui, onTool) }
            items(ui.rules, key = { it.id }) { rule ->
                RuleCard(ui, rule, onClick = { onEdit(rule) })
            }
            if (ui.rules.isEmpty()) item {
                Text(
                    stringResource(R.string.no_rules),
                    Modifier.fillMaxWidth().padding(horizontal = 40.dp, vertical = 48.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

/** The main switch. */
@Composable
fun StatusCard(ui: DaltActivity) {
    val on = ui.enabled
    val color by animateColorAsState(
        if (on) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHighest, label = "card"
    )
    Surface(
        checked = on,
        onCheckedChange = ui::switchBlocking,
        shape = RoundedCornerShape(28.dp),
        color = color,
        modifier = Modifier.fillMaxWidth().padding(16.dp),
    ) {
        Row(Modifier.padding(20.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(R.drawable.ic_shield, Modifier.size(36.dp))
            Column(Modifier.weight(1f).padding(horizontal = 16.dp)) {
                Text(stringResource(if (on) R.string.protection_on else R.string.protection_off), style = MaterialTheme.typography.titleLarge)
                if (on) {
                    Text(stringResource(BlockVpnService.connectionName(ui.connection.type)), style = MaterialTheme.typography.bodyMedium)
                    Text(
                        BlockVpnService.summary(LocalContext.current, ui.rules, ui.temporary, ui.connection, ui.now).replace(" · ", "\n"),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                } else {
                    Text(stringResource(R.string.off_hint), style = MaterialTheme.typography.bodyMedium)
                }
            }
            Switch(checked = on, onCheckedChange = null)
        }
    }
}

/** Leads to everything besides the rules. */
@Composable
private fun ToolsCard(ui: MainActivity, onOpen: (Tool) -> Unit) = Surface(
    shape = RoundedCornerShape(24.dp),
    color = MaterialTheme.colorScheme.surfaceContainerHigh,
    modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
) {
    Column {
        val focus = ui.temporary.focusEnd(ui.now)?.takeIf { ui.enabled }
        ToolRow(
            R.drawable.ic_timer, stringResource(R.string.focus), active = focus != null,
            if (focus != null) stringResource(R.string.applies_until, ScheduleText.time(LocalContext.current, focus)) else stringResource(R.string.focus_off),
        ) { onOpen(Tool.FOCUS) }
        val limited = if (ui.usageAllowed) ui.limits.size else 0
        ToolRow(
            R.drawable.ic_hourglass, stringResource(R.string.limits), active = limited > 0 && ui.enabled,
            if (limited > 0) pluralStringResource(R.plurals.limits_set, limited, limited) else stringResource(R.string.limits_off),
        ) { onOpen(Tool.LIMITS) }
        ToolRow(
            R.drawable.ic_activity, stringResource(R.string.activity), active = ui.logging,
            if (ui.logging) pluralStringResource(R.plurals.apps_logged, ui.logApps.size, ui.logApps.size) else stringResource(R.string.logging_off),
        ) { onOpen(Tool.ACTIVITY) }
        val found = ui.accesses?.sumOf { Checkup.findings(it, ui.accepted).size }
        ToolRow(
            R.drawable.ic_eye, stringResource(R.string.checkup), active = (found ?: 0) > 0,
            when (found) {
                null -> stringResource(R.string.checkup_reading)
                0 -> stringResource(R.string.checkup_clear)
                else -> pluralStringResource(R.plurals.checkup_found, found, found)
            },
        ) { onOpen(Tool.CHECKUP) }
        val frozen = ui.installed?.count { it.frozen } ?: 0
        ToolRow(
            R.drawable.ic_freeze, stringResource(R.string.control), active = frozen > 0,
            if (frozen > 0) pluralStringResource(R.plurals.apps_frozen, frozen, frozen) else stringResource(R.string.control_off),
        ) { onOpen(Tool.CONTROL) }
    }
}

@Composable
private fun ToolRow(@DrawableRes icon: Int, title: String, active: Boolean, text: String, onClick: () -> Unit) =
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 20.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, Modifier.size(28.dp), tint = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
        Column(Modifier.weight(1f).padding(horizontal = 16.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }

/** One rule with its switch. It looks faded unless it applies right now. */
@Composable
fun RuleCard(ui: DaltActivity, rule: Rule, onClick: (() -> Unit)? = null) {
    val strength by animateFloatAsState(if (ui.enabled && rule.appliesAt(ui.now)) 1f else 0.6f, label = "rule")
    val context = LocalContext.current
    val name = rule.name.ifBlank { stringResource(R.string.unnamed) }
    Surface(
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
    ) {
        Row(
            Modifier.then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier).padding(start = 20.dp, end = 20.dp, top = 14.dp, bottom = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f).padding(end = 16.dp).alpha(strength)) {
                Text(name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(contents(rule), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                rule.schedule?.let { Text(ScheduleText.summary(context, it), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                if (ui.enabled) ScheduleText.next(context, rule, ui.now)?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary) }
                if (!rule.isEmpty) Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    rule.apps.sorted().take(5).forEach { AppIcon(it, 28.dp) }
                    if (rule.sites.isNotEmpty()) Icon(R.drawable.ic_globe, Modifier.size(28.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (ui.enabled && rule.isDueAt(ui.now)) PauseButton(name, rule.pause?.contains(ui.now) == true) { ui.pauseRule(rule, it) }
            Switch(rule.on, { ui.switchRule(rule, it) }, Modifier.semantics { contentDescription = name })
        }
    }
}

/** Offers a break of some minutes, or ends it. */
@Composable
private fun PauseButton(name: String, paused: Boolean, onPause: (Int?) -> Unit) = Box(Modifier.padding(end = 8.dp)) {
    var open by remember { mutableStateOf(false) }
    val label = stringResource(if (paused) R.string.resume_rule else R.string.pause_rule, name)
    IconButton({ if (paused) onPause(null) else open = true }, Modifier.semantics { contentDescription = label }) {
        Icon(if (paused) R.drawable.ic_play else R.drawable.ic_pause, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    DropdownMenu(open, { open = false }) {
        for ((text, minutes) in listOf(R.string.pause_15 to 15, R.string.pause_60 to 60)) {
            DropdownMenuItem({ Text(stringResource(text)) }, { open = false; onPause(minutes) })
        }
    }
}

/** For example "2 apps, 1 site". */
@Composable
fun contents(rule: Rule): String {
    val apps = rule.apps.size
    val sites = rule.sites.size
    return listOfNotNull(
        if (apps > 0) pluralStringResource(R.plurals.apps, apps, apps) else null,
        if (sites > 0) pluralStringResource(R.plurals.sites, sites, sites) else null,
    ).joinToString().ifEmpty { stringResource(R.string.empty_rule) }
}

// ---- Shared ----

private val iconCache = android.util.LruCache<String, ImageBitmap>(200)

@Composable
fun AppIcon(name: String, size: Dp = 40.dp) {
    val pm = LocalContext.current.packageManager
    val icon by produceState(iconCache[name], name) {
        if (value == null) value = withContext(Dispatchers.IO) {
            runCatching { pm.getApplicationIcon(name).toBitmap(120, 120).asImageBitmap() }.getOrNull()
        }?.also { iconCache.put(name, it) }
    }
    Box(Modifier.size(size)) {
        icon?.let { Image(it, contentDescription = null, Modifier.fillMaxSize()) }
    }
}

@Composable
fun SearchField(query: String, onChange: (String) -> Unit, hint: Int) = TextField(
    value = query,
    onValueChange = onChange,
    placeholder = { Text(stringResource(hint)) },
    leadingIcon = { Icon(R.drawable.ic_search) },
    trailingIcon = {
        if (query.isNotEmpty()) IconButton({ onChange("") }) { Icon(R.drawable.ic_close, label = R.string.clear) }
    },
    singleLine = true,
    shape = CircleShape,
    colors = TextFieldDefaults.colors(focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent),
    modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 16.dp),
)

@Composable
fun ColumnScope.Empty(text: Int) = Box(Modifier.weight(1f).fillMaxWidth(), Alignment.Center) {
    Text(stringResource(text), Modifier.padding(horizontal = 40.dp), color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
}

@Composable
fun Icon(@DrawableRes id: Int, modifier: Modifier = Modifier, label: Int? = null, tint: Color = LocalContentColor.current) =
    Icon(painterResource(id), label?.let { stringResource(it) }, modifier, tint)
