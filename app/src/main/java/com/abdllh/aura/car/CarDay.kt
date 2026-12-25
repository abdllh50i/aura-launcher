package com.abdllh.aura.car

import android.location.Location
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.abdllh.aura.nav.CarLocation
import com.abdllh.aura.system.DriveState
import com.abdllh.aura.util.Prefs
import java.util.Calendar

/**
 * How far and how long he has driven today, out of the unit's own receiver: the car need not say anything for it. The way is the speed between two fixes, which holds in a tunnel too; the time runs from
 * the first move to the last, with the lights in it and without the stops. Nothing of where he was is kept.
 */
internal class DayDrive(var day: Int = 0, var metres: Double = 0.0, var seconds: Double = 0.0) {
    private var fixAt = NEVER
    private var fixKmh = 0f
    private var movedAt = NEVER

    /** A fix: its day, the unit's running clock in ms, its speed. */
    fun step(day: Int, now: Long, kmh: Float) {
        if (day != this.day) {
            this.day = day
            metres = 0.0
            seconds = 0.0
        }
        val v = if (kmh < STANDS_KMH) 0f else kmh
        val gap = now - fixAt
        if (fixAt != NEVER && gap in 1..GAP_MS && (gap <= CLOSE_MS || (v > TUNNEL_KMH && fixKmh > TUNNEL_KMH))) metres += (v + fixKmh) / 2 / 3.6 * gap / 1000
        fixAt = now
        fixKmh = v
        if (v > 0f) {
            if (movedAt != NEVER && now - movedAt in 1..STOP_MS) seconds += (now - movedAt) / 1000.0
            movedAt = now
        }
    }

    val km: Double get() = metres / 1000
    val minutes: Int get() = (seconds / 60).toInt()

    override fun toString() = "$day|${metres.toLong()}|${seconds.toLong()}"

    companion object {
        private const val NEVER = Long.MIN_VALUE / 2
        private const val STANDS_KMH = 3f
        private const val TUNNEL_KMH = 20f
        private const val CLOSE_MS = 15_000L
        private const val GAP_MS = 10 * 60_000L
        /** A light, a petrol station's queue; longer is a stop. */
        private const val STOP_MS = 3 * 60_000L
        private const val DAY_BEGINS = 4

        fun of(s: String?): DayDrive {
            val p = s?.split('|') ?: return DayDrive()
            return DayDrive(p.getOrNull(0)?.toIntOrNull() ?: 0, p.getOrNull(1)?.toDoubleOrNull() ?: 0.0, p.getOrNull(2)?.toDoubleOrNull() ?: 0.0)
        }

        /** The day a moment belongs to; it begins at four in the morning, when the evening's drive is over. 0: the unit's clock is not set yet. */
        fun dayOf(ms: Long, c: Calendar = Calendar.getInstance()): Int {
            c.timeInMillis = ms - DAY_BEGINS * 3_600_000L
            val y = c.get(Calendar.YEAR)
            return if (y < 2026) 0 else y * 1000 + c.get(Calendar.DAY_OF_YEAR)
        }

        /** `4.2`, then `42`. */
        fun km(km: Double): String = if (km < 9.95) "%.1f".format(java.util.Locale.ENGLISH, km) else "%,d".format(java.util.Locale.ENGLISH, Math.round(km))

        /** `1:05`: hours and minutes. */
        fun hours(minutes: Int): String = "${minutes / 60}:${(minutes % 60).toString().padStart(2, '0')}"
    }
}

/** [DayDrive] for this car, kept over a restart. Main thread. */
internal object CarDay {
    private const val SAVE_MS = 60_000L
    /** Less is a move in the parking. */
    private const val WORTH_M = 300.0

    private val main = Handler(Looper.getMainLooper())
    private var drive: DayDrive? = null
    private var savedAt = 0L
    private var told = ""

    /** The words of [now] are others: the card, while it is up. */
    var onChange: (() -> Unit)? = null

    fun init() {
        if (drive != null) return
        drive = DayDrive.of(Prefs.carDay)
        CarLocation.addListener { l -> if (Looper.myLooper() == main.looper) take(l) else main.post { take(l) } }
        DriveState.addListener { if (DriveState.parked) save() }
    }

    /** Today's drive; null while there is none worth a word. */
    fun now(): DayDrive? = drive?.takeIf { it.metres >= WORTH_M && it.day == DayDrive.dayOf(System.currentTimeMillis()) }

    private fun take(l: Location) {
        val d = drive ?: return
        if (!l.hasSpeed() || CarLocation.simulated) return
        val day = DayDrive.dayOf(System.currentTimeMillis())
        if (day == 0) return
        d.step(day, l.elapsedRealtimeNanos / 1_000_000L, l.speed * 3.6f)
        if (SystemClock.elapsedRealtime() - savedAt > SAVE_MS) save()
        val words = DayDrive.km(d.km) + DayDrive.hours(d.minutes)
        if (words != told) {
            told = words
            onChange?.invoke()
        }
    }

    private fun save() {
        savedAt = SystemClock.elapsedRealtime()
        val s = drive.toString()
        if (s != Prefs.carDay) Prefs.carDay = s
    }
}
