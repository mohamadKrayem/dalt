package io.github.mohamadkrayem.dalt

import android.content.Intent
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp

/** A small panel over whatever is on screen, opened by a long press on [DaltTile]. */
class PanelActivity : DaltActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            DaltTheme {
                when {
                    locked -> LockedSheet(this)
                    setupOpen -> SetupSheet(this)
                    else -> Panel(this)
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Panel(ui: PanelActivity) {
    ModalBottomSheet(onDismissRequest = ui::finish, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        StatusCard(ui)
        LazyColumn(Modifier.weight(1f, fill = false)) {
            items(ui.rules, key = { it.id }) { rule ->
                RuleCard(rule, applied = ui.enabled, onSwitch = { ui.switchRule(rule, it) })
            }
        }
        TextButton(
            onClick = {
                ui.startActivity(Intent(ui, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                ui.finish()
            },
            modifier = Modifier.fillMaxWidth().padding(16.dp),
        ) { Text(stringResource(R.string.open_app)) }
    }
}
