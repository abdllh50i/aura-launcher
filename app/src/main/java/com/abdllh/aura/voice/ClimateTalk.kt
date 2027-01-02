package com.abdllh.aura.voice

import android.content.Context
import com.abdllh.aura.R
import com.abdllh.aura.system.CarAir
import com.abdllh.aura.system.CarClimate
import com.abdllh.aura.system.ClimateRule
import java.util.Locale

/**
 * What is asked of the air conditioning by voice. Where the car says what it stands at ([CarClimate]) it is done by that, and the answer is what the car says afterwards: "المكيف على 21 درجة". Where it
 * does not, the buttons are pressed as they were asked for ([blind]) and nothing more is claimed.
 */
internal object ClimateTalk {
    /** The button of it (on and off have none here: they are orders of their own, [CarAir.Said]), and what is said when nobody can tell what came of it. */
    private fun plain(ask: Command.AirAsk): Pair<CarAir.Key?, Int>? = when (ask) {
        Command.AirAsk.ON -> null to R.string.amri_air_on
        Command.AirAsk.OFF -> null to R.string.amri_air_off
        Command.AirAsk.WARMER -> CarAir.Key.WARMER to R.string.amri_air_warmer
        Command.AirAsk.COLDER -> CarAir.Key.COLDER to R.string.amri_air_colder
        Command.AirAsk.FAN_UP -> CarAir.Key.FAN_UP to R.string.amri_air_fan_up
        Command.AirAsk.FAN_DOWN -> CarAir.Key.FAN_DOWN to R.string.amri_air_fan_down
        Command.AirAsk.COOL -> CarAir.Key.COOL to R.string.amri_air_cool
        Command.AirAsk.INSIDE -> CarAir.Key.INSIDE to R.string.amri_air_inside
        Command.AirAsk.FRONT -> CarAir.Key.FRONT to R.string.amri_air_front
        Command.AirAsk.WAY -> CarAir.Key.WAY to R.string.amri_air_way
        Command.AirAsk.SET, Command.AirAsk.FAN_SET, Command.AirAsk.ASK -> null
    }

    /** The car says nothing of it: the button, as often as was asked for. What to answer, and whether that is a refusal. */
    fun blind(c: Context, cmd: Command.Air): Pair<String, Boolean> {
        val (key, said) = plain(cmd.ask) ?: return c.getString(R.string.amri_air_ask) to true
        if (key != null) CarAir.press(c, key, cmd.times) else CarAir.say(c, if (cmd.ask == Command.AirAsk.ON) CarAir.Said.ON else CarAir.Said.OFF)
        return c.getString(said) to false
    }

    /** Does it by what the car says. [give]: what it says then, and whether it did not do it. Main thread. */
    fun ask(c: Context, cmd: Command.Air, give: (String, Boolean) -> Unit) {
        val k = CarClimate
        fun s(id: Int, vararg a: Any) = String.format(Locale.ROOT, c.getString(id), *a)
        fun deaf() = give(s(R.string.amri_air_deaf), true)
        /** [now] when it is known and believed, else only what was done. */
        fun told(now: String?) = give(now ?: plain(cmd.ask)?.let { s(it.second) } ?: s(R.string.amri_air_unsure), now == null && plain(cmd.ask) == null)
        fun degrees() = k.temp?.let { s(R.string.amri_air_at, degrees(c, it)) }
        fun blows() = if (k.running == false) s(R.string.amri_air_is_off) else k.fan?.let { s(R.string.amri_air_fan_at, it) }
        /** Nothing of it does anything while it is off. */
        fun awake(then: () -> Unit) { if (k.running == false) k.power(c, true) { on -> if (on == false) deaf() else then() } else then() }
        when (cmd.ask) {
            Command.AirAsk.ASK -> told(if (k.running == false) s(R.string.amri_air_is_off) else k.temp?.let { t ->
                k.fan?.let { f -> s(R.string.amri_air_at_fan, degrees(c, t), f) } ?: degrees()
            })
            Command.AirAsk.ON -> if (k.running == true) told(degrees()) else k.power(c, true) { on -> if (on == false) deaf() else told(k.temp?.let { s(R.string.amri_air_on_at, degrees(c, it)) }) }
            Command.AirAsk.OFF -> if (k.running == false) told(s(R.string.amri_air_is_off)) else k.power(c, false) { on -> if (on == true) deaf() else told(null) }
            Command.AirAsk.SET -> awake { k.reach(c, ClimateRule.step(cmd.to ?: return@awake told(degrees()))) { ok -> if (ok) told(degrees()) else deaf() } }
            Command.AirAsk.WARMER, Command.AirAsk.COLDER -> awake {
                val up = cmd.ask == Command.AirAsk.WARMER
                val now = k.temp
                // (degrees were meant, and some cars go by halves of them; "على الأخير": to its end)
                if (now == null) k.press(c, if (up) CarAir.Key.WARMER else CarAir.Key.COLDER, cmd.times) { told(degrees()) }
                else k.reach(c, if (cmd.times >= ALL) { if (up) ClimateRule.HOTTEST else 0 } else now + (if (up) 2 else -2) * cmd.times) { ok -> if (ok) told(degrees()) else deaf() }
            }
            Command.AirAsk.FAN_SET -> awake { k.reachFan(c, cmd.to?.toInt() ?: 1) { told(blows()) } }
            Command.AirAsk.FAN_UP -> awake { k.press(c, CarAir.Key.FAN_UP, cmd.times) { told(blows()) } }
            // (down to its last step: what was asked for is less of it, not none)
            Command.AirAsk.FAN_DOWN -> {
                val n = k.fan?.let { minOf(cmd.times, it - 1) } ?: cmd.times
                if (n <= 0) told(blows()) else k.press(c, CarAir.Key.FAN_DOWN, n) { told(blows()) }
            }
            Command.AirAsk.COOL -> awake { k.turn(c, CarAir.Key.COOL, ClimateRule.COOL, cmd.to?.let { it > 0 }) { told(it?.let { on -> s(if (on) R.string.amri_air_cool_on else R.string.amri_air_cool_off) }) } }
            Command.AirAsk.INSIDE -> k.turn(c, CarAir.Key.INSIDE, ClimateRule.INSIDE, cmd.to?.let { it > 0 }) { told(it?.let { on -> s(if (on) R.string.amri_air_inside_on else R.string.amri_air_inside_off) }) }
            Command.AirAsk.FRONT -> k.turn(c, CarAir.Key.FRONT, ClimateRule.FRONT, cmd.to?.let { it > 0 }) { told(it?.let { on -> s(if (on) R.string.amri_air_front_on else R.string.amri_air_front_off) }) }
            Command.AirAsk.WAY -> awake { k.blow(c, cmd.to?.toInt()) { told(it?.let { w -> s(R.string.amri_air_way_at, s(WAYS[w])) }) } }
        }
    }

    /** "23 درجة", "22 درجة ونص", "أبرد شي". */
    private fun degrees(c: Context, temp: Int): String = when {
        temp <= 0 -> c.getString(R.string.amri_air_coldest)
        temp >= ClimateRule.HOTTEST -> c.getString(R.string.amri_air_hottest)
        else -> String.format(Locale.ROOT, c.getString(if (temp % 2 == 1) R.string.amri_air_degrees else R.string.amri_air_degrees_half), ClimateRule.words(temp).substringBefore('.'))
    }

    /** Where the air goes, by the box's own count ([com.abdllh.aura.system.AirNow.way]). */
    val WAYS = intArrayOf(R.string.climate_way_face, R.string.climate_way_both, R.string.climate_way_feet, R.string.climate_way_glass, R.string.climate_way_feet_glass)

    /** As many steps mean: to its end ([Command]'s "على الأخير"). */
    private const val ALL = 8
}
