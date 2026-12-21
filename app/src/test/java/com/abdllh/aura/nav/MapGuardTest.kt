package com.abdllh.aura.nav

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** What a mark "the map was up" left by a process that is gone may mean: only the same boot, the same install and a short life are the map's fault. */
class MapGuardTest {
    private val boot = "3583a007"
    private val app = 1_766_000_000_000L
    private fun counts(mark: String, now: Long = 5_030_000, install: Long = app) = MapGuard.liveMarkCounts(mark, boot, now, install)

    @Test fun goneSoonAfterItCameUp() = assertTrue(counts("$boot 5000000 $app", 5_030_000))

    @Test fun justInsideTheWindow() = assertTrue(counts("$boot 5000000 $app", 5_180_000))

    @Test fun aMapThatLivedLongerIsNotCounted() = assertFalse(counts("$boot 5000000 $app", 5_180_001))

    @Test fun aCarLosingItsPowerIsAnotherBoot() = assertFalse(counts("aaaaaaaa 5000000 $app", 5_030_000))

    @Test fun aClockFromAnotherLifeIsNotCounted() = assertFalse(counts("$boot 5000000 $app", 4_000_000))

    @Test fun whatCannotBeReadIsNotCounted() {
        assertFalse(counts(""))
        assertFalse(counts(boot))
        assertFalse(counts("$boot soon $app"))
    }

    @Test fun aNewlineAtTheEndIsNothing() = assertTrue(counts("$boot 5000000 $app\n", 5_030_000))

    /** An update ends the process with the map up: twice of that kept the map off the home screen for weeks. */
    @Test fun anUpdateIsNotTheMapsFault() {
        assertFalse(counts("$boot 5000000 $app", install = app + 60_000))
        assertFalse("a mark from before marks named their install", counts("$boot 5000000"))
    }

    @Test fun theCountIsOfOneBootOneInstallAndHalfADay() {
        val at = 5_000_000L
        assertTrue(MapGuard.liveCountStands(sameBoot = true, sameInstall = true, at = at, now = at + 60_000))
        assertFalse(MapGuard.liveCountStands(sameBoot = false, sameInstall = true, at = at, now = at + 60_000))
        assertFalse(MapGuard.liveCountStands(sameBoot = true, sameInstall = false, at = at, now = at + 60_000))
        assertTrue(MapGuard.liveCountStands(sameBoot = true, sameInstall = true, at = at, now = at + 12 * 3_600_000L))
        assertFalse("a unit that only ever sleeps gets its map back", MapGuard.liveCountStands(sameBoot = true, sameInstall = true, at = at, now = at + 12 * 3_600_000L + 1))
    }
}
