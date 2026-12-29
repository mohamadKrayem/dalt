package io.github.mohamadkrayem.dalt

import android.os.Build
import androidx.annotation.DrawableRes
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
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
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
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

@Composable
fun MainScreen(ui: MainActivity) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    Scaffold(
        bottomBar = {
            NavigationBar {
                NavigationBarItem(tab == 0, { tab = 0 }, { Icon(R.drawable.ic_apps) }, label = { Text(stringResource(R.string.tab_apps)) })
                NavigationBarItem(tab == 1, { tab = 1 }, { Icon(R.drawable.ic_globe) }, label = { Text(stringResource(R.string.tab_sites)) })
            }
        },
    ) { padding ->
        Column(Modifier.padding(padding).consumeWindowInsets(padding).imePadding().fillMaxSize()) {
            StatusCard(ui)
            if (tab == 0) AppsTab(ui) else SitesTab(ui)
        }
    }
}

@Composable
private fun StatusCard(ui: MainActivity) {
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
                    val apps = Rules.blockedOn(ui.connection.type, ui.wifi, ui.mobile).size
                    val sites = if (ui.connection.privateDns == null) ui.domains.size else 0
                    Text(stringResource(BlockVpnService.connectionName(ui.connection.type)), style = MaterialTheme.typography.bodyMedium)
                    Text(BlockVpnService.summary(LocalResources.current, apps, sites), style = MaterialTheme.typography.bodyMedium)
                } else {
                    Text(stringResource(R.string.off_hint), style = MaterialTheme.typography.bodyMedium)
                }
            }
            Switch(checked = on, onCheckedChange = null)
        }
    }
}

// ---- Apps ----

@Composable
private fun ColumnScope.AppsTab(ui: MainActivity) {
    var query by rememberSaveable { mutableStateOf("") }
    var onlyBlocked by rememberSaveable { mutableStateOf(false) }
    var showSystem by rememberSaveable { mutableStateOf(false) }
    val apps = ui.apps
    if (apps == null) {
        Box(Modifier.weight(1f).fillMaxWidth(), Alignment.Center) { CircularProgressIndicator() }
        return
    }
    val text = query.trim()
    val shown = apps.filter { app ->
        val blocked = app.name in ui.wifi || app.name in ui.mobile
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
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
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
                        ui.setBlocked(shown.map { it.name }, onWifi = block, onMobile = block)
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
        items(shown, key = { it.name }) { app -> AppRow(app, ui) }
    }
}

@Composable
private fun AppRow(app: AppItem, ui: MainActivity) {
    val wifi = app.name in ui.wifi
    val mobile = app.name in ui.mobile
    Row(
        Modifier
            .fillMaxWidth()
            // Tapping the row switches both at once.
            .clickable { (!(wifi && mobile)).let { ui.setBlocked(listOf(app.name), it, it) } }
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
        BlockToggle(wifi, R.string.wifi, R.drawable.ic_wifi, R.drawable.ic_wifi_off) { ui.setBlocked(listOf(app.name), onWifi = it) }
        BlockToggle(mobile, R.string.mobile, R.drawable.ic_mobile, R.drawable.ic_mobile_off) { ui.setBlocked(listOf(app.name), onMobile = it) }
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

private val iconCache = android.util.LruCache<String, ImageBitmap>(200)

@Composable
private fun AppIcon(name: String) {
    val pm = LocalContext.current.packageManager
    val icon by produceState(iconCache[name], name) {
        if (value == null) value = withContext(Dispatchers.IO) {
            runCatching { pm.getApplicationIcon(name).toBitmap(120, 120).asImageBitmap() }.getOrNull()
        }?.also { iconCache.put(name, it) }
    }
    Box(Modifier.size(40.dp)) {
        icon?.let { Image(it, contentDescription = null, Modifier.fillMaxSize()) }
    }
}

// ---- Sites ----

@Composable
private fun ColumnScope.SitesTab(ui: MainActivity) {
    var input by rememberSaveable { mutableStateOf("") }
    var invalid by rememberSaveable { mutableStateOf(false) }
    val add = {
        invalid = !ui.addSite(input)
        if (!invalid) input = ""
    }
    ui.connection.privateDns?.let { provider ->
        Surface(
            color = MaterialTheme.colorScheme.errorContainer,
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
        ) { Text(stringResource(R.string.private_dns, provider), Modifier.padding(16.dp), style = MaterialTheme.typography.bodyMedium) }
    }
    Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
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
    if (ui.domains.isEmpty()) {
        Empty(R.string.no_sites)
        return
    }
    LazyColumn(Modifier.weight(1f)) {
        items(ui.domains.sorted(), key = { it }) { domain ->
            Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(R.drawable.ic_globe, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(domain, Modifier.weight(1f).padding(horizontal = 16.dp), style = MaterialTheme.typography.bodyLarge)
                val label = stringResource(R.string.remove_site, domain)
                IconButton({ ui.removeSite(domain) }, Modifier.semantics { contentDescription = label }) { Icon(R.drawable.ic_close) }
            }
        }
    }
}

// ---- Shared ----

@Composable
private fun ColumnScope.Empty(text: Int) = Box(Modifier.weight(1f).fillMaxWidth(), Alignment.Center) {
    Text(stringResource(text), color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
}

@Composable
private fun Icon(@DrawableRes id: Int, modifier: Modifier = Modifier, label: Int? = null, tint: Color = LocalContentColor.current) =
    Icon(painterResource(id), label?.let { stringResource(it) }, modifier, tint)
