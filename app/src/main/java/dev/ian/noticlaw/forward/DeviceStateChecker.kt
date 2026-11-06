package dev.ian.noticlaw.forward

import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.PowerManager
import androidx.core.content.ContextCompat

interface DeviceStateSource {
    /** True while the lock screen shows, with or without a secure lock. */
    fun isKeyguardLocked(): Boolean
    fun isInteractive(): Boolean
    /** Wall-clock time the user last left the phone (screen off), or null while in use. */
    fun awaySinceMillis(): Long? = null
    fun lastUnlockAtMillis(): Long? = null
    /** True once the user has opened or swiped away the notification. */
    fun wasHandledByUser(notificationKey: String): Boolean = false
}

/**
 * Tracks when the user last put the phone down, unlocked it, or acted on a
 * notification. SCREEN_ON / SCREEN_OFF are only delivered to runtime receivers,
 * so this lives as long as the process (kept alive by the notification listener).
 */
class DeviceActivityTracker(private val clock: () -> Long = System::currentTimeMillis) {
    @Volatile
    private var awaySince: Long? = null

    @Volatile
    private var lastUnlockAt: Long? = null

    private val handledKeys = object : LinkedHashMap<String, Long>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Long>?) =
            size > MAX_HANDLED_KEYS
    }

    val awaySinceMillis: Long? get() = awaySince
    val lastUnlockAtMillis: Long? get() = lastUnlockAt

    fun start(context: Context) {
        val app = context.applicationContext
        val keyguard = app.getSystemService(KeyguardManager::class.java)
        val power = app.getSystemService(PowerManager::class.java)
        if (keyguard.isKeyguardLocked || !power.isInteractive) {
            // The real moment is unknown; counting from now never overstates absence.
            awaySince = clock()
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                when (intent.action) {
                    Intent.ACTION_SCREEN_OFF -> onScreenOff()
                    Intent.ACTION_SCREEN_ON -> onScreenOn(keyguard.isKeyguardLocked)
                    Intent.ACTION_USER_PRESENT -> onUserPresent()
                }
            }
        }
        ContextCompat.registerReceiver(app, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    fun onScreenOff() {
        if (awaySince == null) awaySince = clock()
    }

    /**
     * A notification waking the screen onto the lock screen does not end the
     * absence; only coming back past the keyguard does.
     */
    fun onScreenOn(keyguardLocked: Boolean) {
        if (!keyguardLocked) awaySince = null
    }

    fun onUserPresent() {
        awaySince = null
        lastUnlockAt = clock()
    }

    @Synchronized
    fun markHandled(notificationKey: String) {
        handledKeys[notificationKey] = clock()
    }

    @Synchronized
    fun wasHandled(notificationKey: String): Boolean = notificationKey in handledKeys

    private companion object {
        const val MAX_HANDLED_KEYS = 256
    }
}

class AndroidDeviceStateSource(
    context: Context,
    private val tracker: DeviceActivityTracker
) : DeviceStateSource {
    private val keyguardManager =
        context.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
    private val powerManager =
        context.getSystemService(Context.POWER_SERVICE) as PowerManager

    override fun isKeyguardLocked(): Boolean = keyguardManager.isKeyguardLocked

    override fun isInteractive(): Boolean = powerManager.isInteractive

    override fun awaySinceMillis(): Long? = tracker.awaySinceMillis

    override fun lastUnlockAtMillis(): Long? = tracker.lastUnlockAtMillis

    override fun wasHandledByUser(notificationKey: String): Boolean =
        tracker.wasHandled(notificationKey)
}

class DeviceStateChecker(
    private val source: DeviceStateSource,
    private val clock: () -> Long = System::currentTimeMillis
) {
    /** True when the user is probably not looking at the phone. */
    fun isLockedOrScreenOff(): Boolean = source.isKeyguardLocked() || !source.isInteractive()

    /** Locked or screen off, and for at least [minAwayMillis] when that is positive. */
    fun isAway(minAwayMillis: Long = 0): Boolean {
        if (!isLockedOrScreenOff()) return false
        if (minAwayMillis <= 0) return true
        val since = source.awaySinceMillis() ?: return false
        return clock() - since >= minAwayMillis
    }

    /** Whether the user unlocked the phone or acted on the notification after [postedAt]. */
    fun userEngagedSince(postedAt: Long, notificationKey: String?): Boolean {
        val unlockedAfter = source.lastUnlockAtMillis()?.let { it >= postedAt } == true
        val handled = notificationKey != null && source.wasHandledByUser(notificationKey)
        return unlockedAfter || handled
    }
}
