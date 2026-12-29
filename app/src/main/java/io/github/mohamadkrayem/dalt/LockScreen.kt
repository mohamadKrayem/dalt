package io.github.mohamadkrayem.dalt

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.withResumed
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Fills the screen until the user has unlocked Dalt. */
@Composable
fun LockScreen(ui: DaltActivity) = Scaffold { padding ->
    Box(Modifier.padding(padding).consumeWindowInsets(padding).imePadding().fillMaxSize(), Alignment.Center) {
        UnlockForm(ui, R.string.locked_title) { Lock.open = true }
    }
}

/** The same for screens that only cover the bottom. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LockedSheet(ui: DaltActivity) =
    ModalBottomSheet(onDismissRequest = ui::finish, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        UnlockForm(ui, R.string.locked_title) { Lock.open = true }
    }

/** Asks for the fingerprint, if used, and offers the password. */
@Composable
private fun UnlockForm(ui: DaltActivity, @StringRes title: Int, onUnlock: () -> Unit) {
    var password by remember { mutableStateOf("") } // Never saved with the screen's state.
    var checking by remember { mutableStateOf(false) }
    var wrong by remember { mutableStateOf(false) }
    var wait by remember { mutableLongStateOf(ui.passwordWaitMs()) }
    val fingerprint = ui.lockFingerprint && ui.fingerprintAvailable

    LaunchedEffect(wait > 0) {
        while (wait > 0) {
            delay(500)
            wait = ui.passwordWaitMs()
        }
    }
    val owner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    LifecycleStartEffect(fingerprint) {
        val job = scope.launch {
            delay(300) // Android can leave a prompt behind when two follow each other too closely.
            if (fingerprint) owner.lifecycle.withResumed { ui.askFingerprint(onUnlock) }
        }
        onStopOrDispose { job.cancel() }
    }
    val submit = {
        if (password.isNotEmpty() && !checking && wait == 0L) {
            checking = true
            ui.tryPassword(password) { right ->
                checking = false
                wrong = !right
                password = ""
                wait = ui.passwordWaitMs()
                if (right) onUnlock()
            }
        }
    }
    LockColumn(title) {
        PasswordField(
            password, { password = it; wrong = false }, R.string.password,
            error = when {
                wait > 0 -> stringResource(R.string.password_wait, waitText(wait))
                wrong -> stringResource(R.string.password_wrong)
                else -> null
            },
            onDone = submit,
        )
        Button(submit, Modifier.fillMaxWidth().padding(top = 16.dp), enabled = password.isNotEmpty() && !checking && wait == 0L) {
            Text(stringResource(R.string.unlock))
        }
        if (fingerprint) TextButton({ ui.askFingerprint(onUnlock) }, Modifier.fillMaxWidth()) {
            Icon(R.drawable.ic_fingerprint, Modifier.padding(end = 8.dp).size(20.dp))
            Text(stringResource(R.string.use_fingerprint))
        }
    }
}

/** For example "1:05". */
private fun waitText(ms: Long): String = ((ms + 999) / 1000).let { "%d:%02d".format(it / 60, it % 60) }

/** Turns the lock on or off and changes how it works. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LockSheet(ui: DaltActivity, onClose: () -> Unit) {
    // An unlocked phone could be in someone else's hands, so the lock's own settings ask again.
    var confirmed by remember { mutableStateOf(!ui.lockOn) }
    var choosing by remember { mutableStateOf(false) }
    ModalBottomSheet(onDismissRequest = onClose, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        when {
            !confirmed -> UnlockForm(ui, R.string.lock_confirm) { confirmed = true }
            !ui.lockOn || choosing -> NewPassword(change = ui.lockOn) { ui.setPassword(it) { choosing = false } }
            else -> LockColumn(R.string.lock_is_on, R.string.lock_on_text) {
                if (ui.fingerprintAvailable) Option(R.string.fingerprint, R.string.fingerprint_text, ui.lockFingerprint) { on ->
                    // Shows right away whether it works on this phone.
                    if (on) ui.askFingerprint { ui.useFingerprint(true) } else ui.useFingerprint(false)
                }
                Option(R.string.lock_delay, R.string.lock_delay_text, ui.lockDelayed, ui::delayLock)
                OutlinedButton({ choosing = true }, Modifier.fillMaxWidth().padding(top = 12.dp)) { Text(stringResource(R.string.change_password)) }
                TextButton(ui::removeLock, Modifier.fillMaxWidth()) { Text(stringResource(R.string.turn_lock_off)) }
            }
        }
    }
}

@Composable
private fun NewPassword(change: Boolean, onSave: (String) -> Unit) {
    var first by remember { mutableStateOf("") }
    var second by remember { mutableStateOf("") }
    var saving by remember { mutableStateOf(false) }
    val tooShort = first.length < Passwords.MIN_LENGTH
    val ready = !tooShort && first == second && !saving
    val save = {
        if (ready) {
            saving = true
            onSave(first)
        }
    }
    LockColumn(if (change) R.string.change_password else R.string.app_lock, R.string.lock_text) {
        PasswordField(first, { first = it }, R.string.new_password, hint = stringResource(R.string.password_length, Passwords.MIN_LENGTH), action = ImeAction.Next)
        PasswordField(
            second, { second = it }, R.string.repeat_password,
            error = if (second.length >= first.length && second.isNotEmpty() && first != second) stringResource(R.string.passwords_differ) else null,
            onDone = save,
        )
        Text(
            stringResource(R.string.no_recovery),
            Modifier.fillMaxWidth().padding(top = 12.dp),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Button(save, Modifier.fillMaxWidth().padding(top = 16.dp), enabled = ready) {
            Text(stringResource(if (change) R.string.save else R.string.turn_lock_on))
        }
    }
}

@Composable
private fun LockColumn(@StringRes title: Int, @StringRes text: Int? = null, content: @Composable ColumnScope.() -> Unit) = Column(
    Modifier.widthIn(max = 480.dp).verticalScroll(rememberScrollState()).padding(start = 24.dp, end = 24.dp, bottom = 24.dp),
    horizontalAlignment = Alignment.CenterHorizontally,
) {
    Box(Modifier.size(72.dp).background(MaterialTheme.colorScheme.primaryContainer, CircleShape), Alignment.Center) {
        Icon(R.drawable.ic_lock, Modifier.size(36.dp), tint = MaterialTheme.colorScheme.onPrimaryContainer)
    }
    Text(stringResource(title), Modifier.padding(top = 16.dp, bottom = 6.dp), style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
    text?.let {
        Text(stringResource(it), Modifier.padding(bottom = 8.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
    }
    content()
}

@Composable
private fun PasswordField(
    value: String,
    onChange: (String) -> Unit,
    @StringRes label: Int,
    hint: String? = null,
    error: String? = null,
    action: ImeAction = ImeAction.Done,
    onDone: () -> Unit = {},
) = OutlinedTextField(
    value, onChange,
    label = { Text(stringResource(label)) },
    supportingText = (error ?: hint)?.let { { Text(it) } },
    isError = error != null,
    singleLine = true,
    visualTransformation = PasswordVisualTransformation(),
    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Password, imeAction = action),
    keyboardActions = KeyboardActions(onDone = { onDone() }),
    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
)

@Composable
private fun Option(@StringRes title: Int, @StringRes text: Int, on: Boolean, onChange: (Boolean) -> Unit) = Row(
    Modifier.fillMaxWidth().toggleable(on, role = Role.Switch, onValueChange = onChange).padding(vertical = 12.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    Column(Modifier.weight(1f).padding(end = 16.dp)) {
        Text(stringResource(title), style = MaterialTheme.typography.titleMedium)
        Text(stringResource(text), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    Switch(on, onCheckedChange = null)
}
