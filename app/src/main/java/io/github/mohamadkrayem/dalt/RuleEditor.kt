package io.github.mohamadkrayem.dalt

import androidx.activity.compose.BackHandler
import androidx.annotation.DrawableRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

@OptIn(ExperimentalMaterial3Api::class)
/** Changes one rule. Every change is saved, and applied if the rule is active, at once. */
@Composable
fun RuleEditor(ui: MainActivity, rule: Rule, onClose: () -> Unit) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var name by rememberSaveable { mutableStateOf(rule.name) }
    var deleting by rememberSaveable { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    BackHandler(onBack = onClose)

    Scaffold { padding ->
        Column(Modifier.padding(padding).consumeWindowInsets(padding).imePadding().fillMaxSize()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClose) { Icon(R.drawable.ic_back, label = R.string.back) }
                TextField(
                    value = name,
                    onValueChange = { name = it; ui.changeRule(rule.copy(name = it.trim())) },
                    placeholder = { Text(stringResource(R.string.rule_name)) },
                    textStyle = MaterialTheme.typography.titleLarge,
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { focus.clearFocus() }),
                    colors = TextFieldDefaults.colors(
                        focusedContainerColor = Color.Transparent, unfocusedContainerColor = Color.Transparent,
                        unfocusedIndicatorColor = Color.Transparent,
                    ),
                    modifier = Modifier.weight(1f),
                )
                IconButton({ deleting = true }) { Icon(R.drawable.ic_delete, label = R.string.delete_rule) }
            }
            PrimaryTabRow(tab) {
                Tab(tab == 0, { tab = 0 }, text = { Text(stringResource(R.string.tab_apps, rule.apps.size)) })
                Tab(tab == 1, { tab = 1 }, text = { Text(stringResource(R.string.tab_sites, rule.sites.size)) })
            }
            if (tab == 0) AppsTab(ui.apps, rule, ui::changeRule) else SitesTab(ui.connection.privateDns, rule, ui::changeRule)
        }
    }
    if (deleting) AlertDialog(
        onDismissRequest = { deleting = false },
        icon = { Icon(R.drawable.ic_delete) },
        title = { Text(stringResource(R.string.delete_question, rule.name.ifBlank { stringResource(R.string.unnamed) })) },
        text = { Text(stringResource(R.string.delete_text)) },
        confirmButton = { TextButton({ onClose(); ui.deleteRule(rule.id) }) { Text(stringResource(R.string.delete)) } },
        dismissButton = { TextButton({ deleting = false }) { Text(stringResource(R.string.cancel)) } },
    )
}

// ---- Apps ----

@Composable
private fun ColumnScope.AppsTab(apps: List<AppItem>?, rule: Rule, onChange: (Rule) -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    var onlyBlocked by rememberSaveable { mutableStateOf(false) }
    var showSystem by rememberSaveable { mutableStateOf(false) }
    if (apps == null) {
        Box(Modifier.weight(1f).fillMaxWidth(), Alignment.Center) { CircularProgressIndicator() }
        return
    }
    val text = query.trim()
    val shown = apps.filter { app ->
        val blocked = app.name in rule.apps
        (if (onlyBlocked) blocked else showSystem || !app.isSystem) &&
            (app.label.contains(text, true) || app.name.contains(text, true))
    }

    TextField(
        value = query,
        onValueChange = { query = it },
        placeholder = { Text(stringResource(R.string.search)) },
        leadingIcon = { Icon(R.drawable.ic_search) },
        trailingIcon = {
            if (query.isNotEmpty()) IconButton({ query = "" }) { Icon(R.drawable.ic_close, label = R.string.clear) }
        },
        singleLine = true,
        shape = CircleShape,
        colors = TextFieldDefaults.colors(focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent),
        modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 16.dp),
    )
    Row(
        Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        FilterChip(onlyBlocked, { onlyBlocked = !onlyBlocked }, { Text(stringResource(R.string.filter_blocked)) })
        FilterChip(showSystem, { showSystem = !showSystem }, { Text(stringResource(R.string.filter_system)) }, enabled = !onlyBlocked)
        Spacer(Modifier.weight(1f))
        Box {
            var open by remember { mutableStateOf(false) }
            IconButton({ open = true }) { Icon(R.drawable.ic_more, label = R.string.more) }
            DropdownMenu(open, { open = false }) {
                for ((label, block) in listOf(R.string.block_listed to true, R.string.allow_listed to false)) {
                    DropdownMenuItem({ Text(stringResource(label)) }, {
                        open = false
                        onChange(rule.withApps(shown.map { it.name }, onWifi = block, onMobile = block))
                    })
                }
            }
        }
    }
    if (shown.isEmpty()) {
        Empty(R.string.no_apps)
        return
    }
    LazyColumn(Modifier.weight(1f)) {
        items(shown, key = { it.name }) { app -> AppRow(app, rule, onChange) }
    }
}

@Composable
private fun AppRow(app: AppItem, rule: Rule, onChange: (Rule) -> Unit) {
    val wifi = app.name in rule.wifi
    val mobile = app.name in rule.mobile
    Row(
        Modifier
            .fillMaxWidth()
            // Tapping the row switches both at once.
            .clickable { (!(wifi && mobile)).let { onChange(rule.withApps(listOf(app.name), it, it)) } }
            .padding(start = 16.dp, end = 12.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AppIcon(app.name)
        Text(
            app.label,
            Modifier.weight(1f).padding(horizontal = 16.dp),
            style = MaterialTheme.typography.bodyLarge,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        BlockToggle(wifi, R.string.wifi, R.drawable.ic_wifi, R.drawable.ic_wifi_off) { onChange(rule.withApps(listOf(app.name), onWifi = it)) }
        BlockToggle(mobile, R.string.mobile, R.drawable.ic_mobile, R.drawable.ic_mobile_off) { onChange(rule.withApps(listOf(app.name), onMobile = it)) }
    }
}

@Composable
private fun BlockToggle(blocked: Boolean, label: Int, @DrawableRes allowedIcon: Int, @DrawableRes blockedIcon: Int, onChange: (Boolean) -> Unit) {
    val name = stringResource(label)
    val state = stringResource(if (blocked) R.string.state_blocked else R.string.state_allowed)
    FilledIconToggleButton(
        checked = blocked,
        onCheckedChange = onChange,
        colors = IconButtonDefaults.filledIconToggleButtonColors(
            containerColor = Color.Transparent,
            contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
            checkedContainerColor = MaterialTheme.colorScheme.errorContainer,
            checkedContentColor = MaterialTheme.colorScheme.onErrorContainer,
        ),
        modifier = Modifier.semantics {
            contentDescription = name
            stateDescription = state
        },
    ) { Icon(if (blocked) blockedIcon else allowedIcon) }
}

// ---- Sites ----

@Composable
private fun ColumnScope.SitesTab(privateDns: String?, rule: Rule, onChange: (Rule) -> Unit) {
    var input by rememberSaveable { mutableStateOf("") }
    var invalid by rememberSaveable { mutableStateOf(false) }
    val add = {
        val site = Rules.normalizeDomain(input)
        invalid = site == null
        if (site != null) {
            input = ""
            onChange(rule.copy(sites = rule.sites + site))
        }
    }
    privateDns?.let { provider ->
        Surface(
            color = MaterialTheme.colorScheme.errorContainer,
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 16.dp),
        ) { Text(stringResource(R.string.private_dns, provider), Modifier.padding(16.dp), style = MaterialTheme.typography.bodyMedium) }
    }
    Row(Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(
            value = input,
            onValueChange = { input = it; invalid = false },
            label = { Text(stringResource(R.string.site_label)) },
            placeholder = { Text(stringResource(R.string.site_hint)) },
            isError = invalid,
            singleLine = true,
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { add() }),
            modifier = Modifier.weight(1f),
        )
        Spacer(Modifier.width(12.dp))
        Button(add, enabled = input.isNotBlank(), modifier = Modifier.padding(top = 8.dp)) { Text(stringResource(R.string.add)) }
    }
    Text(
        stringResource(if (invalid) R.string.site_invalid else R.string.site_help),
        Modifier.padding(horizontal = 20.dp, vertical = 10.dp),
        style = MaterialTheme.typography.bodySmall,
        color = if (invalid) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
    )
    if (rule.sites.isEmpty()) {
        Empty(R.string.no_sites)
        return
    }
    LazyColumn(Modifier.weight(1f)) {
        items(rule.sites.sorted(), key = { it }) { domain ->
            Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(R.drawable.ic_globe, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(domain, Modifier.weight(1f).padding(horizontal = 16.dp), style = MaterialTheme.typography.bodyLarge)
                val label = stringResource(R.string.remove_site, domain)
                IconButton({ onChange(rule.copy(sites = rule.sites - domain)) }, Modifier.semantics { contentDescription = label }) { Icon(R.drawable.ic_close) }
            }
        }
    }
}
