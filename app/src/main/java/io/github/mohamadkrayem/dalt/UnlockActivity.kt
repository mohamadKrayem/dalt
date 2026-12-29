package io.github.mohamadkrayem.dalt

import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue

/** With the app lock on, a tap on [DaltTile] comes here: it switches only once the user has unlocked Dalt. */
class UnlockActivity : DaltActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val on = intent.getBooleanExtra(TURN_ON, false)
        setContent {
            var switched by rememberSaveable { mutableStateOf(false) }
            DaltTheme {
                when {
                    locked -> LockedSheet(this)
                    setupOpen -> SetupSheet(this)
                    else -> LaunchedEffect(Unit) {
                        if (!switched) switchBlocking(on)
                        switched = true
                        // Without VPN permission, the setup pop-up has just opened instead.
                        if (!setupOpen) finish()
                    }
                }
            }
        }
    }

    companion object {
        const val TURN_ON = "turnOn"
    }
}
