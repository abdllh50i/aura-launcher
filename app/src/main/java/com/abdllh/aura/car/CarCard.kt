package com.abdllh.aura.car

import android.content.Context
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import com.abdllh.aura.R
import com.abdllh.aura.home.Screens
import com.abdllh.aura.system.CarLink
import com.abdllh.aura.system.DriveState
import com.abdllh.aura.ui.AText
import com.abdllh.aura.ui.Fonts
import com.abdllh.aura.ui.IconButton
import com.abdllh.aura.ui.Palette
import com.abdllh.aura.ui.PressGesture
import com.abdllh.aura.ui.Surface
import com.abdllh.aura.ui.SurfaceCard
import com.abdllh.aura.ui.Tones
import com.abdllh.aura.ui.Type
import com.abdllh.aura.ui.at
import com.abdllh.aura.ui.box
import com.abdllh.aura.ui.label
import com.abdllh.aura.ui.look
import com.abdllh.aura.ui.withUnit
import com.abdllh.aura.util.Prefs

/**
 * What the car says, on one card where Home's map and song stand: the owner's car from above with its doors as they are, at each wheel its pressure and its warmth, and under it the battery, the fuel
 * and the way to the service, each only if the car sends it; what of the row is left says how far and how long he has driven today ([CarDay]). A tap on the car opens it and closes it ([com.abdllh.aura.home.HomePanel]). A tap on a pressure changes psi to bar and back; one on the
 * fuel looks for a station. Coordinates are the card's.
 */
internal class CarCard(ctx: Context, private val say: (Int) -> Unit, onClose: () -> Unit) : FrameLayout(ctx) {
    private val ar = Fonts.arabicUi
    private val card = SurfaceCard(ctx, Surface.CARD).apply { solid = true }
    private val title: AText = ctx.label(TITLE, { titleInk() })
    /** The car and its numbers, moved as one; the car itself a little smaller than its picture, for the air round it. */
    private val group = FrameLayout(ctx)
    private val picture = CarPicture(ctx).apply { scaleX = CAR_SCALE; scaleY = CAR_SCALE }
    private val bars = Array(4) { ctx.label(PRESSURE, { Palette.ink }, gravity = Gravity.CENTER_HORIZONTAL or Gravity.TOP) }
    private val warmth = Array(4) { ctx.label(Type.rowHint, { Palette.ink2 }, gravity = Gravity.CENTER_HORIZONTAL or Gravity.TOP) }
    private val taps = Array(4) { View(ctx) }
    private val line = View(ctx).look { setBackgroundColor(Palette.line) }
    private val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
    private val battery = Stat(ctx, R.string.car_battery)
    private val fuel = Stat(ctx, R.string.car_fuel)
    private val service = Stat(ctx, R.string.car_service)
    private val odometer = Stat(ctx, R.string.car_odometer)
    private val today = Stat(ctx, R.string.car_today)
    private val hours = Stat(ctx, R.string.car_today_time)
    private val note: AText = ctx.label(Type.rowHint, { Palette.ink2 }, lines = 2, gravity = Gravity.CENTER_HORIZONTAL or Gravity.TOP)
    private var weight = 0
    private var bare = false
    /** The car has not sent anything since AMRI came up. */
    private var silent = false
    private var little = false // (the fuel, as the chip under the date says it)
    private var shown = List(4) { CarNews.Wheel.NONE }

    /** Every touch on it: Home counts from the last one before it puts its map back in a drive. */
    var onTouched: (() -> Unit)? = null

    init {
        addView(card, Surface.CARD.at(X, Y, W, H))
        group.addView(picture, LayoutParams(CarAbove.WIDTH, CarAbove.HEIGHT))
        for (i in 0..3) {
            val left = (i % 2 == 0)
            val x = if (left) 6 else W - 6 - COLUMN
            val top = if (i < 2) FRONT_Y else REAR_Y
            group.addView(bars[i], PRESSURE.box(x, top, COLUMN))
            group.addView(warmth[i], Type.rowHint.box(x, top + 38, COLUMN))
            group.addView(taps[i].apply {
                isClickable = true
                val g = PressGesture(bars[i], PressGesture.CONTROL)
                setOnTouchListener { _, e -> g.onTouch(e); false }
                setOnClickListener {
                    Tones.tick(context)
                    if (CarLink.tyres == null) say(if (silent) R.string.car_nothing_yet else R.string.car_no_tyres)
                    else {
                        Prefs.tyreBar = !Prefs.tyreBar
                        tyres()
                    }
                }
            }, at(if (left) 0 else W - 116, top - 8, 116, 84))
        }
        card.addView(group, at(0, PICTURE_Y, CarAbove.WIDTH, CarAbove.HEIGHT))
        card.addView(title, TITLE.box(if (ar) 72 else 20, 16, TITLE_W))
        card.addView(IconButton(ctx, R.drawable.ic_close, 22, 64, 64, IconButton.Kind.TONAL, PressGesture.ICON, plateW = 44, plateH = 44, plateRadius = 16, plateToken = { Palette.fill }).apply {
            contentDescription = ctx.getString(R.string.notices_close)
            setOnClickListener { onClose() }
        }, at(if (ar) 2 else W - 66, 2, 64, 64))
        card.addView(line, at(20, ROW_Y - 9, W - 40, 1))
        for (s in listOf(battery, fuel, service, odometer, today, hours)) row.addView(s, LinearLayout.LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
        card.addView(row, at(10, ROW_Y, W - 20, 66))
        card.addView(note, at(28, ROW_Y + 2, W - 56, 60))
        fuel.isClickable = true
        fuel.setOnClickListener { Screens.mapsSearch(context, context.getString(R.string.place_fuel)) }
        val press = PressGesture(fuel, PressGesture.CONTROL)
        fuel.setOnTouchListener { _, e -> press.onTouch(e); false }
        look { sync(false) }
    }

    override fun hasOverlappingRendering() = false

    override fun dispatchTouchEvent(e: MotionEvent): Boolean {
        val took = super.dispatchTouchEvent(e)
        if (took && e.actionMasked == MotionEvent.ACTION_DOWN) onTouched?.invoke()
        return took
    }

    /** The indicators, as they blink. */
    fun blink(bits: Int) = picture.setBlink(bits)

    /** As the car says it now. */
    fun sync(animate: Boolean) {
        val bits = CarLink.open
        picture.setOpen(bits ?: 0, animate)
        shown = CarNews.wheels(CarLink.tyres)
        val open = CarNews.open(context, bits ?: 0)
        val worst = CarNews.worst(shown)
        val left = CarNews.fuel(CarLink.fuel)
        val km = CarNews.service(CarLink.serviceKm)
        little = CarNews.lowFuel(left, Prefs.carFuelSeen, little) != null
        weight = when {
            open != null -> if (DriveState.moving) 2 else 1
            worst != null -> if (shown[worst] == CarNews.Wheel.EMPTY) 2 else 1
            else -> 0
        }
        title.fit(when {
            open != null -> open
            worst != null -> CarNews.wheel(context, worst, shown[worst])
            little -> context.getString(R.string.car_fuel_little)
            CarLink.esc == false -> context.getString(R.string.car_esc_off)
            km != null && km <= SERVICE_NEAR -> context.getString(R.string.car_service_near)
            bits != null && CarLink.tyres != null -> context.getString(R.string.car_all_fine)
            bits != null -> context.getString(R.string.car_all_shut)
            else -> context.getString(R.string.car_title)
        }, TITLE, TITLE_W, 19f)
        title.setTextColor(titleInk())
        val volts = CarNews.volts(CarLink.volts)
        battery.show(volts?.let { "%.1f".format(java.util.Locale.ENGLISH, it) }, R.string.car_volts, false)
        fuel.show(left?.let { "$it" }, 0, little || left != null && left <= CarNews.FUEL_LOW)
        service.show(km?.let { "%,d".format(java.util.Locale.ENGLISH, it) }, R.string.car_km, km != null && km <= SERVICE_NEAR)
        val odo = CarLink.odoKm
        odometer.show(odo?.takeIf { listOf(volts, left, km).count { it != null } < 3 }?.let { "%,d".format(java.util.Locale.ENGLISH, it) }, R.string.car_km, false)
        val day = CarDay.now()
        val room = 3 - listOf(volts, left, km, odo).count { it != null }
        today.show(day?.takeIf { room > 0 }?.let { DayDrive.km(it.km) }, R.string.car_km, false)
        val m = maxOf(1, day?.minutes ?: 0) // (three hundred metres are not no time at all)
        hours.show(if (day == null || room < 2) null else if (m < 60) "$m" else DayDrive.hours(m), if (m < 60) R.string.car_minutes else R.string.car_hours, false)
        silent = bits == null && CarLink.tyres == null && volts == null && left == null && km == null
        val any = volts != null || left != null || km != null || odo != null || day != null
        row.visibility = if (any) VISIBLE else INVISIBLE
        line.visibility = row.visibility
        note.visibility = if (!any && CarLink.tyres == null) VISIBLE else INVISIBLE
        note.setText(if (bits == null) R.string.car_nothing_yet else R.string.car_no_tyres)
        bare = note.visibility == VISIBLE
        tyres()
        // (with nothing under it the car stands in the middle of what is left)
        group.translationY = if (any || note.visibility == VISIBLE) 0f else ALONE_DY
    }

    private fun tyres() {
        val t = CarLink.tyres
        shown = CarNews.wheels(t)
        val inBar = Prefs.tyreBar
        val unit = context.getString(if (inBar) R.string.car_unit_bar else R.string.car_unit_psi)
        for (i in 0..3) {
            // (a car that never spoke of its tyres: only the car, and a tap where its wheels are says so. One wheel it does not know of has a dash)
            for (v in arrayOf<View>(bars[i], warmth[i])) v.visibility = if (t == null) INVISIBLE else VISIBLE
            taps[i].visibility = if (bare) INVISIBLE else VISIBLE
            val b = t?.getOrNull(i)?.bar
            val c = t?.getOrNull(i)?.celsius
            bars[i].setTextColor(if (b == null) Palette.ink3 else CarPicture.inkOf(shown[i]))
            bars[i].text = if (b == null) "—" else withUnit(CarNews.pressure(b, inBar), unit, Type.rowHint, Palette.ink2)
            warmth[i].text = if (c == null) "" else "$c°"
            warmth[i].setTextColor(if (shown[i] == CarNews.Wheel.HOT) CarPicture.inkOf(shown[i]) else Palette.ink2)
        }
        picture.setWheels(shown)
    }

    private fun titleInk(): Int = when (weight) { 2 -> Palette.redInk; else -> Palette.ink }

    /** One number of the row under the car. */
    private class Stat(ctx: Context, private val name: Int) : LinearLayout(ctx) {
        private val value: AText = ctx.label(VALUE, { Palette.ink }, gravity = Gravity.CENTER)
        private val what: AText = ctx.label(Type.rowHint, { Palette.ink2 }, gravity = Gravity.CENTER)

        init {
            orientation = VERTICAL
            addView(value, LayoutParams(LayoutParams.MATCH_PARENT, 36))
            addView(what.apply { setText(name) }, LayoutParams(LayoutParams.MATCH_PARENT, 30))
        }

        fun show(v: String?, unit: Int, low: Boolean) {
            visibility = if (v == null) GONE else VISIBLE
            if (v == null) return
            value.setTextColor(if (low) CarPicture.amberInk() else Palette.ink)
            value.text = if (unit == 0) "$v%" else withUnit(v, context.getString(unit), Type.rowHint, Palette.ink2)
        }
    }

    companion object {
        private const val X = 16
        private const val Y = 48
        private const val W = 364
        private const val H = 460
        private const val TITLE_W = 272
        private const val PICTURE_Y = 30
        private const val CAR_SCALE = .94f
        private const val ALONE_DY = 24f
        private const val COLUMN = 104
        private const val FRONT_Y = 62
        private const val REAR_Y = 256
        private const val ROW_Y = 386
        private const val SERVICE_NEAR = 500
        private val TITLE = Type.Role("carTitle", 26, 600, 36, 24)
        private val PRESSURE = Type.Role("carPressure", 32, 500, 40, 32)
        private val VALUE = Type.Role("carValue", 24, 600, 32, 24)
    }
}
