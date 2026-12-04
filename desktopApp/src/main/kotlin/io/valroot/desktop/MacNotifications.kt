package io.valroot.desktop

import com.sun.jna.Callback
import com.sun.jna.Memory
import com.sun.jna.NativeLibrary
import com.sun.jna.Pointer

/**
 * macOS: posts notifications from Valroot itself to Notification Centre, so they carry Valroot's name and icon. It uses
 * `NSUserNotificationCenter`, which needs no permission request and no signed app. That centre exists only when Valroot
 * runs as an app bundle; elsewhere [post] returns false and the caller uses another way.
 *
 * Every call goes through the Objective-C runtime with pointer and integer arguments only, matching each method's
 * declared types, because a wrong signature crashes the process instead of throwing.
 */
internal object MacNotifications {
    /** `NSUTF8StringEncoding`. */
    private const val UTF8_ENCODING = 4L
    private const val PRESENTER_CLASS = "ValrootNotificationPresenter"
    private const val SHOULD_PRESENT = "userNotificationCenter:shouldPresentNotification:"

    /** The Objective-C runtime, with Foundation loaded so its classes can be looked up. */
    private val runtime by lazy {
        NativeLibrary.getInstance("Foundation")
        NativeLibrary.getInstance("objc")
    }
    private val send by lazy { runtime.getFunction("objc_msgSend") }

    /**
     * Answers `userNotificationCenter:shouldPresentNotification:` with YES, so banners show while Valroot is in front.
     * Not private: JNA calls it through reflection.
     */
    internal fun interface ShouldPresent : Callback {
        fun invoke(
            self: Pointer?,
            selector: Pointer?,
            center: Pointer?,
            notification: Pointer?,
        ): Byte
    }

    /** Kept for the life of the process: the runtime calls it through a pointer JNA would otherwise free. */
    private val alwaysPresent = ShouldPresent { _, _, _, _ -> 1 }

    /** Valroot's notification centre with its presenter installed, or null outside an app bundle. */
    private val center: Pointer? by lazy {
        message(classNamed("NSUserNotificationCenter"), "defaultUserNotificationCenter")?.also(::installPresenter)
    }

    /** Posts [title] and [body]; false when this process has no notification centre. */
    fun post(
        title: String,
        body: String,
    ): Boolean {
        val center = center ?: return false
        val notification = message(message(classNamed("NSUserNotification"), "alloc"), "init") ?: return false
        try {
            for ((setter, text) in listOf("setTitle:" to title, "setInformativeText:" to body)) {
                val string = string(text)
                messageVoid(notification, setter, string)
                messageVoid(string, "release")
            }
            // The centre belongs to the main thread; the call keeps the notification until it is delivered.
            messageVoid(
                center,
                "performSelectorOnMainThread:withObject:waitUntilDone:",
                selector("deliverNotification:"),
                notification,
                0.toByte(),
            )
        } finally {
            messageVoid(notification, "release")
        }
        return true
    }

    /** A new `NSString` holding [text]; the caller releases it. */
    internal fun string(text: String): Pointer? {
        val bytes = text.toByteArray(Charsets.UTF_8)
        val memory = Memory(maxOf(bytes.size, 1).toLong())
        memory.write(0, bytes, 0, bytes.size)
        return message(
            message(classNamed("NSString"), "alloc"),
            "initWithBytes:length:encoding:",
            memory,
            bytes.size.toLong(),
            UTF8_ENCODING,
        )
    }

    /** [string]'s text read back through `UTF8String`. */
    internal fun text(string: Pointer?): String? = message(string, "UTF8String")?.getString(0, "UTF-8")

    internal fun release(value: Pointer?) = messageVoid(value, "release")

    private fun installPresenter(center: Pointer) {
        // The centre does not retain its delegate; this one is never released.
        val presenter = presenter() ?: return
        messageVoid(center, "performSelectorOnMainThread:withObject:waitUntilDone:", selector("setDelegate:"), presenter, 0.toByte())
    }

    /** A new presenter, which answers [SHOULD_PRESENT] through [alwaysPresent]; the caller owns it. */
    internal fun presenter(): Pointer? {
        val type = classNamed(PRESENTER_CLASS) ?: createPresenterClass() ?: return null
        return message(message(type, "alloc"), "init")
    }

    /** Whether [presenter] answers that a notification should be shown, asked as Notification Centre asks it. */
    internal fun presents(presenter: Pointer?): Boolean =
        presenter != null && (send.invokeInt(arrayOf(presenter, selector(SHOULD_PRESENT), null, null)) and 0xff) == 1

    /** A subclass of `NSObject` whose [SHOULD_PRESENT] is [alwaysPresent]. */
    private fun createPresenterClass(): Pointer? {
        val created =
            runtime.getFunction("objc_allocateClassPair").invokePointer(arrayOf(classNamed("NSObject"), PRESENTER_CLASS, 0L))
                ?: return null
        runtime.getFunction("class_addMethod").invokeInt(arrayOf(created, selector(SHOULD_PRESENT), alwaysPresent, "B@:@@"))
        runtime.getFunction("objc_registerClassPair").invokeVoid(arrayOf(created))
        return created
    }

    private fun classNamed(name: String): Pointer? = runtime.getFunction("objc_getClass").invokePointer(arrayOf(name))

    private fun selector(name: String): Pointer? = runtime.getFunction("sel_registerName").invokePointer(arrayOf(name))

    private fun message(
        receiver: Pointer?,
        selector: String,
        vararg arguments: Any?,
    ): Pointer? = receiver?.let { send.invokePointer(arrayOf(it, selector(selector), *arguments)) }

    private fun messageVoid(
        receiver: Pointer?,
        selector: String,
        vararg arguments: Any?,
    ) {
        if (receiver != null) send.invokeVoid(arrayOf(receiver, selector(selector), *arguments))
    }
}
