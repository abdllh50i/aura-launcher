package com.abdllh.aura.system

/**
 * An air conditioning that is not there, for the emulator ([CarAir.played]): it does what its buttons ask and answers when it is asked, through the same bytes as the real one. Its own knobs are turned
 * by `am broadcast -a com.abdllh.aura.debug.CAR --es air <FAN_UP and the others>`. `setprop debug.aura.air.dumb 1`: it stands at the same whatever is pressed, as a box would that is wrong about the car;
 * `debug.aura.air.step 2`: whole degrees; `debug.aura.air.nopower 1`: its power button does nothing; `debug.aura.air.nosaid 1`: nor do the orders by number.
 */
internal object PlayedAir {
    private var now = AirNow(temp = 11, fan = 0, way = 0, bits = ClimateRule.INSIDE)
    private var blew = 3

    @Synchronized fun press(key: CarAir.Key) {
        if (SystemProps.get("debug.aura.air.dumb") == "1") return
        val stops = listOf(0) + (1..29 step (SystemProps.get("debug.aura.air.step").toIntOrNull() ?: 1)) + ClimateRule.HOTTEST
        fun flip(bit: Int) = now.copy(bits = now.bits xor bit)
        now = when (key) {
            CarAir.Key.POWER -> if (SystemProps.get("debug.aura.air.nopower") == "1") now else if (now.fan > 0) { blew = now.fan; now.copy(fan = 0) } else now.copy(fan = blew)
            CarAir.Key.FAN_UP -> now.copy(fan = (now.fan + 1).coerceAtMost(7))
            CarAir.Key.FAN_DOWN -> now.copy(fan = (now.fan - 1).coerceAtLeast(0))
            CarAir.Key.WARMER -> now.copy(temp = stops.first { it > now.temp || it == ClimateRule.HOTTEST })
            CarAir.Key.COLDER -> now.copy(temp = stops.last { it < now.temp || it == 0 })
            CarAir.Key.COOL -> flip(ClimateRule.COOL)
            CarAir.Key.INSIDE -> flip(ClimateRule.INSIDE)
            CarAir.Key.FRONT -> flip(ClimateRule.FRONT)
            CarAir.Key.WAY -> now.copy(way = (now.way + 1) % 5)
        }
    }

    @Synchronized fun say(what: CarAir.Said) {
        if (SystemProps.get("debug.aura.air.dumb") == "1" || SystemProps.get("debug.aura.air.nosaid") == "1" || (now.fan > 0) == (what == CarAir.Said.ON)) return
        now = if (what == CarAir.Said.ON) now.copy(fan = blew) else { blew = now.fan; now.copy(fan = 0) }
    }

    @Synchronized fun answer() = CarLink.asIfSaid(CarWire.makeRawAir(now))
}
