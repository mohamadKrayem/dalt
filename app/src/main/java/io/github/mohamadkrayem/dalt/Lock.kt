package io.github.mohamadkrayem.dalt

import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/** Remembers whether the user has unlocked Dalt. Forgotten when Android ends the process. */
object Lock {
    private const val DELAY_MS = 60_000L
    private var visible = 0
    private var leftAt = 0L

    var open by mutableStateOf(false)

    /** One of our screens appears. */
    fun entered() {
        if (visible++ == 0 && SystemClock.elapsedRealtime() - leftAt > DELAY_MS) open = false
    }

    /** One of our screens disappears; [rotating] means that it is about to come back. */
    fun left(delayed: Boolean, rotating: Boolean) {
        leftAt = SystemClock.elapsedRealtime()
        if (--visible == 0 && !delayed && !rotating) open = false
    }
}

/** Stores passwords only as slow, salted hashes. */
object Passwords {
    const val MIN_LENGTH = 4
    private const val ROUNDS = 150_000
    private const val FREE_ATTEMPTS = 5

    fun hash(password: String, salt: ByteArray = ByteArray(16).also(SecureRandom()::nextBytes), rounds: Int = ROUNDS): String {
        val spec = PBEKeySpec(password.toCharArray(), salt, rounds, 160)
        // The SHA-256 variant is missing before Android 8.
        val key = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA1").generateSecret(spec).encoded
        return "$rounds:${hex(salt)}:${hex(key)}"
    }

    fun matches(password: String, stored: String): Boolean {
        val (rounds, salt) = stored.split(':')
        val bytes = salt.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        return MessageDigest.isEqual(hash(password, bytes, rounds.toInt()).toByteArray(), stored.toByteArray())
    }

    /** How long to wait after this many wrong passwords in a row: 30 s after the fifth, then twice as long each time. */
    fun waitMs(failures: Int): Long =
        if (failures < FREE_ATTEMPTS) 0 else (30_000L shl (failures - FREE_ATTEMPTS).coerceAtMost(5)).coerceAtMost(15 * 60_000L)

    private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }
}
