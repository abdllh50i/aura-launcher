package com.abdllh.aura.phone

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import com.abdllh.aura.BuildConfig
import com.abdllh.aura.R
import com.abdllh.aura.media.AuraNotificationListener
import com.abdllh.aura.system.Device
import com.abdllh.aura.system.Notices
import com.abdllh.aura.system.SystemProps

/**
 * Phone messages arriving directly over Bluetooth MAP (Message Access Profile) from the unit's
 * GOC Bluetooth service (`com.bt.bc03` / `gocsdk_8800`), requiring ZERO Wi-Fi or companion app:
 *  - Broadcast `com.nwd.ACTION_BT_SHORT_LETTER` (`key_letter_name`, `key_letter_num`, `key_letter_content`)
 *  - Binder callback `BTPIMCallback.onGetSMS(sender, content, type)` forwarded from [com.abdllh.aura.music.BtMusic]
 *
 * On iPhone, enabling Settings -> Bluetooth -> Car (i) -> Show Notifications pushes incoming SMS and iMessage
 * notifications over Bluetooth MAP straight to this receiver, which displays them through [MessageBanner].
 */
object BtMessages {
    private const val TAG = "AuraBtMessages"
    const val ACTION_SHORT_LETTER = "com.nwd.ACTION_BT_SHORT_LETTER"
    const val EXTRA_NAME = "key_letter_name"
    const val EXTRA_NUM = "key_letter_num"
    const val EXTRA_CONTENT = "key_letter_content"
    /** Debug builds: simulate a Bluetooth MAP message (`--es name ... --es num ... --es content ...`). */
    private const val ACTION_DEBUG = "com.abdllh.aura.debug.BT_SMS"
    private const val DEDUP_MS = 90_000L

    private val main = Handler(Looper.getMainLooper())
    private var app: Context? = null
    private var lastKey = ""
    private var lastAt = 0L

    /** Count of Bluetooth MAP messages received this session (useful for diagnostics). */
    @Volatile var receivedCount = 0
        private set

    fun init(ctx: Context) {
        if (app != null) return
        val c = ctx.applicationContext
        app = c
        val filter = IntentFilter(ACTION_SHORT_LETTER).apply {
            if (BuildConfig.DEBUG) addAction(ACTION_DEBUG)
        }
        try {
            c.registerReceiver(receiver, filter)
            Log.i(TAG, "listening for Bluetooth MAP messages ($ACTION_SHORT_LETTER)")
        } catch (t: Throwable) {
            Log.w(TAG, "registerReceiver: $t")
        }
    }

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (SystemProps.get(Device.DISABLED_PROP) == "1") return
            if (!Notices.showMessages) return
            try {
                val rawName = intent.getStringExtra(EXTRA_NAME) ?: intent.getStringExtra("name")
                val rawNum = intent.getStringExtra(EXTRA_NUM) ?: intent.getStringExtra("num")
                val rawContent = intent.getStringExtra(EXTRA_CONTENT) ?: intent.getStringExtra("content")
                deliver(context, rawName, rawNum, rawContent)
            } catch (t: Throwable) {
                Log.w(TAG, "onReceive: $t")
            }
        }
    }

    /** Called by [com.abdllh.aura.music.BtMusic] when `BTPIMCallback.onGetSMS(sender, content, type)` fires. */
    fun onBinderSms(ctx: Context?, sender: String?, content: String?, type: Int) {
        val c = ctx ?: app ?: return
        if (SystemProps.get(Device.DISABLED_PROP) == "1") return
        if (!Notices.showMessages) return
        deliver(c, sender, null, content)
    }

    private fun deliver(ctx: Context, rawName: String?, rawNum: String?, rawContent: String?) {
        val parsed = BtMessageParser.parse(rawName, rawNum, rawContent) ?: return
        val now = SystemClock.elapsedRealtime()
        val key = "${parsed.sender}|${parsed.text}"
        synchronized(this) {
            if (key == lastKey && now - lastAt < DEDUP_MS) return
            lastKey = key
            lastAt = now
            receivedCount++
        }
        val appLabel = try {
            com.abdllh.aura.util.LocaleHelper.wrap(ctx).getString(R.string.bt_msg_source)
        } catch (_: Throwable) {
            "الرسائل"
        }
        val msg = AuraNotificationListener.Message(
            pkg = "com.bt.bc03",
            app = appLabel,
            icon = null,
            sender = parsed.sender,
            group = null,
            text = parsed.text,
            open = null
        )
        Log.i(TAG, "Bluetooth MAP message from '${parsed.sender}' (${parsed.text.length} chars)")
        main.post { MessageBanner.show(ctx.applicationContext, msg) }
    }
}

/**
 * Pure-Kotlin parser for `com.bt.bc03` / `gocsdk_8800` Bluetooth MAP SMS fields so JVM tests exercise
 * the exact sanitization and fallback rules used on the head unit.
 */
internal object BtMessageParser {
    data class Parsed(val sender: String, val text: String)

    private val CTRL = Regex("""[\u0000-\u0008\u000B\u000C\u000E-\u001F\u007F\u00FF]+""")
    private val MULTI_WS = Regex("""\s+""")

    fun clean(raw: String?): String {
        if (raw.isNullOrEmpty()) return ""
        return MULTI_WS.replace(CTRL.replace(raw, " "), " ").trim()
    }

    /**
     * Parses `(name, number, content)` from `ACTION_BT_SHORT_LETTER` or `onGetSMS`.
     * Handles `gocsdk_8800` packed `0xFF`-delimited `YL` payloads (`[handle][read][FF][time][FF][name][FF][num][FF][body]`)
     * as well as standard 3-extra broadcasts. Returns null when both sender and body are blank.
     */
    fun parse(rawName: String?, rawNum: String?, rawContent: String?): Parsed? {
        var name = rawName.orEmpty()
        var num = rawNum.orEmpty()
        var body = rawContent.orEmpty()

        // Some firmware variants pass the raw 0xFF-delimited YL fields inside a single string.
        val ffSep = '\u00FF'
        if (body.indexOf(ffSep) >= 0 && name.isBlank() && num.isBlank()) {
            val parts = body.split(ffSep).map { clean(it) }.filter { it.isNotEmpty() }
            if (parts.size >= 3) {
                body = parts.last()
                num = parts[parts.size - 2]
                name = parts[parts.size - 3]
            }
        }

        val cName = clean(name)
        val cNum = clean(num)
        val cBody = clean(body)
        if (cName.isEmpty() && cNum.isEmpty() && cBody.isEmpty()) return null

        val sender = when {
            cName.isNotEmpty() && !cName.equals("null", ignoreCase = true) -> cName
            cNum.isNotEmpty() && !cNum.equals("null", ignoreCase = true) -> cNum
            else -> ""
        }
        return Parsed(sender = sender, text = cBody)
    }
}
