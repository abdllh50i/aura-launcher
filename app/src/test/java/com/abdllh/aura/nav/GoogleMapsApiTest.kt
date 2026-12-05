package com.abdllh.aura.nav

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GoogleMapsApiTest {

    @Test
    fun decodesStandardGoogleEncodedPolyline() {
        // Canonical Google polyline example: (38.5, -120.2), (40.7, -120.95), (43.252, -126.453)
        val pts = GoogleMapsApi.decodePolyline("_p~iF~ps|U_ulLnnqC_mqNvxq`@")
        assertEquals(3, pts.size)
        assertEquals(38.5, pts[0].lat, 1e-4)
        assertEquals(-120.2, pts[0].lon, 1e-4)
        assertEquals(40.7, pts[1].lat, 1e-4)
        assertEquals(-120.95, pts[1].lon, 1e-4)
        assertEquals(43.252, pts[2].lat, 1e-4)
        assertEquals(-126.453, pts[2].lon, 1e-4)
    }

    @Test
    fun mapsGoogleManeuversToOsrmVocabulary() {
        assertEquals("turn" to "right", GoogleMapsApi.mapManeuver("TURN_RIGHT"))
        assertEquals("turn" to "slight left", GoogleMapsApi.mapManeuver("TURN_SLIGHT_LEFT"))
        assertEquals("turn" to "uturn", GoogleMapsApi.mapManeuver("UTURN_LEFT"))
        assertEquals("off ramp" to "right", GoogleMapsApi.mapManeuver("RAMP_RIGHT"))
        assertEquals("roundabout" to "right", GoogleMapsApi.mapManeuver("ROUNDABOUT_RIGHT"))
        assertEquals("depart" to "straight", GoogleMapsApi.mapManeuver("DEPART"))
    }

    @Test
    fun parsesGoogleDurationStrings() {
        assertEquals(1423.0, GoogleMapsApi.parseDurationSeconds("1423s"), 0.01)
        assertEquals(12.5, GoogleMapsApi.parseDurationSeconds("12.5s"), 0.01)
        assertEquals(0.0, GoogleMapsApi.parseDurationSeconds(""), 0.01)
    }

    @Test
    fun extractsArabicAndEnglishRoadNamesFromInstructions() {
        assertEquals("طريق الملك فهد", GoogleMapsApi.extractRoadName("اتجه شمالاً على طريق الملك فهد"))
        assertEquals("طريق خريص", GoogleMapsApi.extractRoadName("انعطف يميناً إلى طريق خريص"))
        assertEquals("King Fahd Rd", GoogleMapsApi.extractRoadName("Turn right onto King Fahd Rd"))
    }

    @Test
    fun buildsTrafficScaledRouteWithStepsAndArrive() {
        val pts = GoogleMapsApi.decodePolyline("_p~iF~ps|U_ulLnnqC_mqNvxq`@")
        val rawSteps = listOf(
            GoogleMapsApi.RawStep("DEPART", "اتجه شمالاً على طريق الملك فهد", pts[0], 5000.0, 400.0),
            GoogleMapsApi.RawStep("TURN_RIGHT", "انعطف يميناً إلى طريق خريص", pts[1], 9500.0, 600.0)
        )
        // Live traffic total is 1200s vs static 1000s (1.2x traffic factor)
        val route = GoogleMapsApi.buildRoute(pts, 14500.0, 1200.0, rawSteps, prepareSteps = false)
        assertNotNull(route)
        assertEquals(1200.0, route!!.duration, 0.1)
        assertEquals(14500.0, route.distance, 0.1)
        assertEquals("arrive", route.steps.last().type)
        assertEquals(480.0, route.steps[0].duration, 0.1)
        assertEquals(720.0, route.steps[1].duration, 0.1)
        assertEquals("طريق الملك فهد", route.steps[0].name)
        assertTrue(route.steps.any { it.type == "turn" && it.modifier == "right" && it.name == "طريق خريص" })
    }
}
