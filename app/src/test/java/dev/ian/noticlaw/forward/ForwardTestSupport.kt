package dev.ian.noticlaw.forward

class FakeDeviceStateSource(
    var locked: Boolean = false,
    var interactive: Boolean = true,
    var awaySince: Long? = null,
    var lastUnlockAt: Long? = null,
    val handledKeys: MutableSet<String> = mutableSetOf()
) : DeviceStateSource {
    override fun isKeyguardLocked() = locked
    override fun isInteractive() = interactive
    override fun awaySinceMillis() = awaySince
    override fun lastUnlockAtMillis() = lastUnlockAt
    override fun wasHandledByUser(notificationKey: String) = notificationKey in handledKeys
}

fun forwardMessage(
    body: String = "Your code is 123456",
    sender: String? = "10086",
    packageName: String = "com.android.messaging"
) = ForwardMessage(
    title = sender,
    body = body,
    sender = sender,
    packageName = packageName,
    appName = "Messages",
    timestamp = 1_000L
)
