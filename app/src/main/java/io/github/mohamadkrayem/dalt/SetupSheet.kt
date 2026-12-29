package io.github.mohamadkrayem.dalt

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

/** The pop-up that explains each permission, asks for it, and leads to where it can be changed. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SetupSheet(ui: DaltActivity) {
    ModalBottomSheet(onDismissRequest = ui::closeSetup, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(
            Modifier.verticalScroll(rememberScrollState()).padding(start = 20.dp, end = 20.dp, bottom = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(Modifier.size(72.dp).background(MaterialTheme.colorScheme.primaryContainer, CircleShape), Alignment.Center) {
                Icon(R.drawable.ic_shield, Modifier.size(36.dp), tint = MaterialTheme.colorScheme.onPrimaryContainer)
            }
            Text(
                stringResource(if (ui.vpnAllowed) R.string.setup_title_ready else R.string.setup_title),
                Modifier.padding(top = 16.dp, bottom = 6.dp),
                style = MaterialTheme.typography.headlineSmall,
                textAlign = TextAlign.Center,
            )
            Text(
                stringResource(R.string.setup_text),
                Modifier.padding(bottom = 20.dp),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            Permission(
                R.drawable.ic_shield, R.string.vpn_title, R.string.vpn_text,
                allowed = ui.vpnAllowed, onAllow = ui::allowVpn, onChange = ui::changeVpn,
                note = R.string.vpn_refused.takeIf { ui.vpnRefused },
            )
            Permission(
                R.drawable.ic_bell, R.string.notifications_title, R.string.notifications_text,
                allowed = ui.notificationsAllowed, onAllow = ui::allowNotifications, onChange = ui::changeNotifications,
            )
            Permission(
                R.drawable.ic_tile, R.string.tile_title, R.string.tile_text,
                allowed = ui.tileAdded, onAllow = ui::addTile, onChange = null,
                allow = R.string.add, done = R.string.tile_added,
                note = R.string.tile_help.takeIf { ui.tileHelp && !ui.tileAdded },
            )
            if (ui.vpnAllowed) Button(ui::closeSetup, Modifier.fillMaxWidth().padding(top = 8.dp)) { Text(stringResource(R.string.done)) }
            else TextButton(ui::closeSetup, Modifier.fillMaxWidth().padding(top = 8.dp)) { Text(stringResource(R.string.not_now)) }
        }
    }
}

@Composable
private fun Permission(
    @DrawableRes icon: Int,
    @StringRes title: Int,
    @StringRes text: Int,
    allowed: Boolean,
    onAllow: () -> Unit,
    onChange: (() -> Unit)?,
    @StringRes allow: Int = R.string.allow,
    @StringRes done: Int = R.string.allowed,
    @StringRes note: Int? = null,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(24.dp),
        color = if (allowed) colors.secondaryContainer else colors.surfaceContainerHighest,
        modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
    ) {
        Column(Modifier.animateContentSize().padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(icon, Modifier.size(28.dp), tint = colors.primary)
                Column(Modifier.weight(1f).padding(horizontal = 16.dp)) {
                    Text(stringResource(title), style = MaterialTheme.typography.titleMedium)
                    Text(stringResource(text), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                    if (allowed) Row(Modifier.padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(R.drawable.ic_check, Modifier.size(16.dp), tint = colors.primary)
                        Text(stringResource(done), Modifier.padding(start = 4.dp), style = MaterialTheme.typography.labelLarge, color = colors.primary)
                    }
                }
                if (!allowed) Button(onAllow) { Text(stringResource(allow)) }
                else if (onChange != null) TextButton(onChange) { Text(stringResource(R.string.change)) }
            }
            note?.let {
                Text(stringResource(it), Modifier.padding(top = 12.dp), style = MaterialTheme.typography.bodyMedium, color = colors.primary)
            }
        }
    }
}
