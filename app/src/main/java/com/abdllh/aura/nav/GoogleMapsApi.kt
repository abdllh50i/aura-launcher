package com.abdllh.aura.nav

import android.util.Log
import com.abdllh.aura.nav.route.RouteRequest
import com.abdllh.aura.util.Prefs
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.roundToInt

/**
 * Official Google Maps Platform integration (using the owner's own Google Cloud API key — free $200/month credit
 * covers personal car navigation) plus live OpenStreetMap Nominatim Arabic search fallback when no key is set.
 *
 * Uses strictly documented official APIs:
 *  - **Google Routes API v2** (`routes.googleapis.com/directions/v2:computeRoutes`, `TRAFFIC_AWARE_OPTIMAL`)
 *  - **Google Places API (New)** (`places.googleapis.com/v1/places:searchText`)
 *  - **Google Map Tiles API** (`tile.googleapis.com/v1/createSession` + `/v1/2dtiles/{z}/{x}/{y}`)
 *  - **OpenStreetMap Nominatim** (`nominatim.openstreetmap.org/search`) as live free Arabic POI supplement
 */
object GoogleMapsApi {
    private const val TAG = "AuraGoogleMaps"
    private const val PREF_KEY = "googleMapsApiKey"
    private const val PREF_LIVE_MAP = "liveMapOnline"

    private const val ROUTES_URL = "https://routes.googleapis.com/directions/v2:computeRoutes"
    private const val PLACES_URL = "https://places.googleapis.com/v1/places:searchText"
    private const val TILES_SESSION_URL = "https://tile.googleapis.com/v1/createSession"
    private const val TILES_2D_URL = "https://tile.googleapis.com/v1/2dtiles"

    private data class TileSession(val token: String, val expiryMs: Long)
    private val sessions = ConcurrentHashMap<String, TileSession>()

    @Volatile var onConfigChanged: (() -> Unit)? = null

    /** Owner's Google Maps Platform API key (empty = disabled, uses free live OpenFreeMap + Nominatim + Valhalla). */
    var apiKey: String
        get() = try { Prefs.raw.getString(PREF_KEY, "")?.trim().orEmpty() } catch (_: Throwable) { "" }
        set(v) {
            val clean = v.trim()
            Prefs.raw.edit().putString(PREF_KEY, clean).apply()
            sessions.clear()
            onConfigChanged?.invoke()
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                try { AuraMap.reloadStyles() } catch (_: Throwable) { }
            }
        }

    val hasKey: Boolean get() = apiKey.length >= 20

    /** Masked preview for remote/settings UI without ever leaking the raw key. */
    val maskedKey: String
        get() {
            val k = apiKey
            return if (k.length < 10) "" else "${k.take(6)}…${k.takeLast(4)}"
        }

    /**
     * When true (default), online drives pull fresh weekly OpenFreeMap vector tiles inside KSA as well
     * instead of staying pinned to an older offline pack, falling back cleanly to the pack offline.
     */
    var liveMapOnline: Boolean
        get() = try { Prefs.raw.getBoolean(PREF_LIVE_MAP, true) } catch (_: Throwable) { true }
        set(v) {
            Prefs.raw.edit().putBoolean(PREF_LIVE_MAP, v).apply()
            onConfigChanged?.invoke()
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                try { AuraMap.reloadStyles() } catch (_: Throwable) { }
            }
        }

    // ------------------------------------------------------------------------------------------ Google Routes API v2
    /**
     * Computes live-traffic fastest-time driving routes via official Google Routes API v2.
     * Returns empty list on missing key, network failure, or quota/auth error so [RouteChain] falls back cleanly.
     */
    fun computeRoutes(req: RouteRequest): List<Route> {
        val key = apiKey
        if (key.length < 20) return emptyList()
        return try {
            val body = JSONObject().apply {
                put("origin", waypointJson(req.from, req.heading))
                put("destination", waypointJson(req.to, null))
                if (req.via.isNotEmpty()) {
                    val mids = JSONArray()
                    for (v in req.via) mids.put(waypointJson(v.pos, null, via = !v.stop))
                    put("intermediates", mids)
                }
                put("travelMode", "DRIVE")
                put("routingPreference", "TRAFFIC_AWARE_OPTIMAL")
                put("computeAlternativeRoutes", req.alternates > 0)
                put("languageCode", if (req.arabic) "ar" else "en-US")
                put("units", "METRIC")
            }
            val fieldMask = "routes.duration,routes.distanceMeters,routes.polyline.encodedPolyline," +
                "routes.legs.steps.navigationInstruction,routes.legs.steps.distanceMeters," +
                "routes.legs.steps.staticDuration,routes.legs.steps.startLocation,routes.legs.steps.endLocation"
            val raw = postJson(ROUTES_URL, body.toString(), mapOf("X-Goog-Api-Key" to key, "X-Goog-FieldMask" to fieldMask), 7000)
                ?: return emptyList()
            parseRoutesResponse(raw)
        } catch (t: Throwable) {
            Log.w(TAG, "computeRoutes: $t")
            emptyList()
        }
    }

    private fun waypointJson(p: LatLon, heading: Double?, via: Boolean = false): JSONObject = JSONObject().apply {
        put("location", JSONObject().apply {
            put("latLng", JSONObject().put("latitude", p.lat).put("longitude", p.lon))
            if (heading != null) put("heading", heading.roundToInt().coerceIn(0, 359))
        })
        if (via) put("via", true)
    }

    /** Pure-Kotlin parser for Google Routes API v2 JSON into AMRI [Route]s sorted fastest-first. */
    fun parseRoutesResponse(json: String): List<Route> {
        val root = JSONObject(json)
        val arr = root.optJSONArray("routes") ?: return emptyList()
        val out = ArrayList<Route>(arr.length())
        for (i in 0 until arr.length()) {
            val r = arr.optJSONObject(i) ?: continue
            val encoded = r.optJSONObject("polyline")?.optString("encodedPolyline").orEmpty()
            val pts = decodePolyline(encoded)
            if (pts.size < 2) continue
            val totalDist = r.optDouble("distanceMeters", 0.0)
            val totalDur = parseDurationSeconds(r.optString("duration"))

            val parsedSteps = ArrayList<RawStep>()
            val legs = r.optJSONArray("legs")
            if (legs != null) {
                for (l in 0 until legs.length()) {
                    val legSteps = legs.optJSONObject(l)?.optJSONArray("steps") ?: continue
                    for (sIdx in 0 until legSteps.length()) {
                        val st = legSteps.optJSONObject(sIdx) ?: continue
                        val startLatLng = st.optJSONObject("startLocation")?.optJSONObject("latLng")
                        val loc = if (startLatLng != null) {
                            LatLon(startLatLng.optDouble("latitude", pts.first().lat), startLatLng.optDouble("longitude", pts.first().lon))
                        } else pts.first()
                        val nav = st.optJSONObject("navigationInstruction")
                        parsedSteps.add(RawStep(
                            googleManeuver = nav?.optString("maneuver").orEmpty(),
                            instructions = nav?.optString("instructions").orEmpty(),
                            location = loc,
                            distanceMeters = st.optDouble("distanceMeters", 0.0),
                            staticDurationSec = parseDurationSeconds(st.optString("staticDuration"))
                        ))
                    }
                }
            }
            buildRoute(pts, totalDist, totalDur, parsedSteps)?.let { out.add(it) }
        }
        return out.sortedBy { it.duration }
    }

    internal data class RawStep(
        val googleManeuver: String,
        val instructions: String,
        val location: LatLon,
        val distanceMeters: Double,
        val staticDurationSec: Double
    )

    /** Pure-Kotlin builder turning decoded polyline + raw Google steps into an AMRI [Route] with traffic-scaled ETA. */
    internal fun buildRoute(
        pts: List<LatLon>,
        totalDistMeters: Double,
        totalDurationSec: Double,
        rawSteps: List<RawStep>,
        prepareSteps: Boolean = true
    ): Route? {
        if (pts.size < 2) return null
        val line = Polyline(pts)
        val totalDist = totalDistMeters.takeIf { it > 0.0 } ?: line.length
        val steps = ArrayList<Step>(rawSteps.size + 1)
        var rawStepsDur = 0.0
        for (st in rawSteps) {
            val (type, mod) = mapManeuver(st.googleManeuver, isFirst = steps.isEmpty())
            val roadName = extractRoadName(st.instructions)
            rawStepsDur += st.staticDurationSec
            steps.add(Step(type, mod, exit = 0, name = roadName, ref = "", location = st.location, distance = st.distanceMeters, duration = st.staticDurationSec))
        }
        if (totalDurationSec > 0.0 && rawStepsDur > 1.0) {
            val scale = totalDurationSec / rawStepsDur
            for (k in steps.indices) {
                val s = steps[k]
                steps[k] = Step(s.type, s.modifier, s.exit, s.name, s.ref, s.location, s.distance, s.duration * scale)
            }
        }
        steps.add(Step("arrive", "", 0, "", "", pts.last(), 0.0, 0.0))
        var seg = 0
        for (s in steps) {
            val snap = line.snap(s.location, seg, 0, line.points.size) ?: continue
            s.at = snap.along
            seg = snap.segment
        }
        steps.lastOrNull()?.let { it.at = line.length }
        if (prepareSteps) Router.prepare(line, steps)
        val dur = if (totalDurationSec > 0.0) totalDurationSec else steps.sumOf { it.duration }
        return Route(line, steps, totalDist, dur)
    }

    /** Decodes Google's precision-5 Encoded Polyline format into [LatLon] points. */
    fun decodePolyline(encoded: String): List<LatLon> {
        if (encoded.isEmpty()) return emptyList()
        val pts = ArrayList<LatLon>(encoded.length / 3)
        var index = 0
        var lat = 0
        var lng = 0
        val len = encoded.length
        while (index < len) {
            var b: Int
            var shift = 0
            var result = 0
            do {
                if (index >= len) break
                b = encoded[index++].code - 63
                result = result or ((b and 0x1f) shl shift)
                shift += 5
            } while (b >= 0x20)
            lat += if ((result and 1) != 0) (result shr 1).inv() else (result shr 1)

            shift = 0
            result = 0
            do {
                if (index >= len) break
                b = encoded[index++].code - 63
                result = result or ((b and 0x1f) shl shift)
                shift += 5
            } while (b >= 0x20)
            lng += if ((result and 1) != 0) (result shr 1).inv() else (result shr 1)

            val p = LatLon(lat / 1e5, lng / 1e5)
            if (pts.isEmpty() || Geo.distance(pts.last(), p) > 0.3) pts.add(p)
        }
        return pts
    }

    /** Parses Google Protobuf Duration strings like `"1423s"` or `"12.5s"`. */
    fun parseDurationSeconds(s: String?): Double {
        if (s.isNullOrBlank()) return 0.0
        return s.trim().removeSuffix("s").toDoubleOrNull()?.coerceAtLeast(0.0) ?: 0.0
    }

    /** Maps Google Routes API v2 maneuver enum to AMRI's OSRM maneuver `(type, modifier)` vocabulary. */
    fun mapManeuver(googleManeuver: String, isFirst: Boolean = false): Pair<String, String> = when (googleManeuver) {
        "DEPART" -> "depart" to "straight"
        "STRAIGHT" -> if (isFirst) "depart" to "straight" else "continue" to "straight"
        "TURN_SLIGHT_LEFT" -> "turn" to "slight left"
        "TURN_LEFT" -> "turn" to "left"
        "TURN_SHARP_LEFT" -> "turn" to "sharp left"
        "TURN_SLIGHT_RIGHT" -> "turn" to "slight right"
        "TURN_RIGHT" -> "turn" to "right"
        "TURN_SHARP_RIGHT" -> "turn" to "sharp right"
        "UTURN_LEFT", "UTURN_RIGHT" -> "turn" to "uturn"
        "RAMP_LEFT" -> "off ramp" to "left"
        "RAMP_RIGHT" -> "off ramp" to "right"
        "FORK_LEFT" -> "fork" to "slight left"
        "FORK_RIGHT" -> "fork" to "slight right"
        "MERGE" -> "merge" to "straight"
        "ROUNDABOUT_LEFT", "ROUNDABOUT_RIGHT" -> "roundabout" to "right"
        "NAME_CHANGE" -> "new name" to "straight"
        else -> if (isFirst) "depart" to "straight" else "continue" to "straight"
    }

    internal fun extractRoadName(instructions: String): String {
        if (instructions.isBlank()) return ""
        val firstLine = instructions.lineSequence().firstOrNull()?.trim().orEmpty()
        // Extract street name after common Arabic/English prepositions when concise
        for (marker in listOf("على ", "إلى ", "باتجاه ", "onto ", "toward ")) {
            val idx = firstLine.indexOf(marker, ignoreCase = true)
            if (idx >= 0) {
                val tail = firstLine.substring(idx + marker.length).trim()
                if (tail.isNotEmpty() && tail.length <= 48) return tail
            }
        }
        return firstLine.take(48)
    }

    // ------------------------------------------------------------------------------------------ Google Places API (New)
    fun searchPlaces(query: String, near: LatLon?, arabic: Boolean): List<Place>? {
        val key = apiKey
        if (key.length < 20 || query.isBlank()) return null
        return try {
            val body = JSONObject().apply {
                put("textQuery", query.trim())
                put("languageCode", if (arabic) "ar" else "en")
                put("maxResultCount", 10)
                if (near != null) {
                    put("locationBias", JSONObject().put("circle", JSONObject().apply {
                        put("center", JSONObject().put("latitude", near.lat).put("longitude", near.lon))
                        put("radius", 35000.0)
                    }))
                }
            }
            val mask = "places.displayName,places.formattedAddress,places.shortFormattedAddress,places.location"
            val raw = postJson(PLACES_URL, body.toString(), mapOf("X-Goog-Api-Key" to key, "X-Goog-FieldMask" to mask), 5500)
                ?: return null
            parsePlacesResponse(raw)
        } catch (t: Throwable) {
            Log.w(TAG, "searchPlaces: $t")
            null
        }
    }

    /** Pure-Kotlin parser for Google Places API (New) `places:searchText` response JSON. */
    fun parsePlacesResponse(json: String): List<Place> {
        val arr = JSONObject(json).optJSONArray("places") ?: return emptyList()
        val out = ArrayList<Place>(arr.length())
        for (i in 0 until arr.length()) {
            val p = arr.optJSONObject(i) ?: continue
            val name = p.optJSONObject("displayName")?.optString("text")?.trim().orEmpty()
            val loc = p.optJSONObject("location") ?: continue
            val lat = loc.optDouble("latitude", Double.NaN)
            val lon = loc.optDouble("longitude", Double.NaN)
            if (name.isEmpty() || lat.isNaN() || lon.isNaN()) continue
            val detail = p.optString("shortFormattedAddress").ifBlank { p.optString("formattedAddress") }.trim()
            out.add(Place(name, detail, LatLon(lat, lon)))
        }
        return out
    }

    // ------------------------------------------------------------------------------------------ Nominatim Live Arabic Search (Free)
    /**
     * Queries OpenStreetMap Nominatim live API (free, no key) to complement Photon with freshly mapped
     * Saudi Arabic POIs, businesses, and neighborhoods.
     */
    fun searchNominatim(query: String, near: LatLon?, arabic: Boolean): List<Place> {
        if (query.isBlank()) return emptyList()
        return try {
            val q = URLEncoder.encode(query.trim(), "UTF-8")
            val lang = if (arabic) "ar,en" else "en,ar"
            val viewbox = near?.let {
                val d = 0.65
                String.format(Locale.ROOT, "&viewbox=%.4f,%.4f,%.4f,%.4f&bounded=0", it.lon - d, it.lat + d, it.lon + d, it.lat - d)
            }.orEmpty()
            val url = "https://nominatim.openstreetmap.org/search?q=$q&format=jsonv2&addressdetails=1&limit=8&accept-language=$lang$viewbox"
            val raw = Places.get(url)
            parseNominatimResponse(raw, arabic)
        } catch (_: Throwable) {
            emptyList()
        }
    }

    /** Pure-Kotlin parser for OpenStreetMap Nominatim `jsonv2` responses. */
    fun parseNominatimResponse(json: String, arabic: Boolean): List<Place> {
        val arr = JSONArray(json)
        val out = ArrayList<Place>(arr.length())
        val comma = if (arabic) "، " else ", "
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val lat = o.optString("lat").toDoubleOrNull() ?: continue
            val lon = o.optString("lon").toDoubleOrNull() ?: continue
            val display = o.optString("display_name").trim()
            val name = o.optString("name").trim().ifEmpty { display.substringBefore(',').trim() }
            if (name.isEmpty()) continue
            val addr = o.optJSONObject("address")
            val detail = if (addr != null) {
                listOf("road", "suburb", "neighbourhood", "city", "town", "state")
                    .mapNotNull { addr.optString(it).takeIf { s -> s.isNotBlank() && s != name } }
                    .distinct()
                    .take(3)
                    .joinToString(comma)
            } else {
                display.substringAfter(',', "").trim().take(72)
            }
            out.add(Place(name, detail, LatLon(lat, lon)))
        }
        return out
    }

    // ------------------------------------------------------------------------------------------ Official Google Map Tiles API
    /**
     * Fetches a 2D roadmap PNG tile from the official Google Map Tiles API using a cached session token.
     * Returns null if no key is configured or offline (allowing TileServer to return 204 so offline vector tiles show).
     */
    fun fetchMapTile(z: Int, x: Int, y: Int, dark: Boolean, arabic: Boolean): ByteArray? {
        val key = apiKey
        if (key.length < 20) return null
        val session = ensureTileSession(key, dark, arabic) ?: return null
        val url = "$TILES_2D_URL/$z/$x/$y?session=${URLEncoder.encode(session, "UTF-8")}&key=${URLEncoder.encode(key, "UTF-8")}"
        var c: HttpURLConnection? = null
        return try {
            c = URL(url).openConnection() as HttpURLConnection
            c.connectTimeout = 4500
            c.readTimeout = 7000
            c.setRequestProperty("User-Agent", Places.USER_AGENT)
            when (c.responseCode) {
                200 -> c.inputStream.use { it.readBytes() }
                401, 403 -> {
                    sessions.remove(sessionKey(dark, arabic))
                    null
                }
                else -> null
            }
        } catch (_: Throwable) {
            null
        } finally {
            c?.disconnect()
        }
    }

    private fun sessionKey(dark: Boolean, arabic: Boolean) = "${if (dark) "d" else "l"}_${if (arabic) "ar" else "en"}"

    private fun ensureTileSession(key: String, dark: Boolean, arabic: Boolean): String? {
        val sk = sessionKey(dark, arabic)
        val now = System.currentTimeMillis()
        sessions[sk]?.let { if (it.expiryMs - 60_000L > now) return it.token }
        synchronized(sessions) {
            sessions[sk]?.let { if (it.expiryMs - 60_000L > now) return it.token }
            return try {
                val body = JSONObject().apply {
                    put("mapType", "roadmap")
                    put("language", if (arabic) "ar" else "en-US")
                    put("region", "SA")
                    put("scale", "scaleFactor2x")
                    put("highDpi", true)
                    if (dark) put("styles", nightMapStyles())
                }
                val url = "$TILES_SESSION_URL?key=${URLEncoder.encode(key, "UTF-8")}"
                val raw = postJson(url, body.toString(), emptyMap(), 6000) ?: return null
                val o = JSONObject(raw)
                val token = o.optString("session")
                if (token.isBlank()) return null
                val expirySec = o.optString("expiry").toLongOrNull() ?: ((now / 1000L) + 3600L)
                val ts = TileSession(token, expirySec * 1000L)
                sessions[sk] = ts
                token
            } catch (t: Throwable) {
                Log.w(TAG, "createSession: $t")
                null
            }
        }
    }

    /** Clean dark automotive palette for official Google Map Tiles API night mode. */
    private fun nightMapStyles(): JSONArray = JSONArray(
        """[
          {"elementType":"geometry","stylers":[{"color":"#161b26"}]},
          {"elementType":"labels.text.fill","stylers":[{"color":"#b6c2d6"}]},
          {"elementType":"labels.text.stroke","stylers":[{"color":"#12161f"}]},
          {"featureType":"road","elementType":"geometry","stylers":[{"color":"#273142"}]},
          {"featureType":"road.arterial","elementType":"geometry","stylers":[{"color":"#334157"}]},
          {"featureType":"road.highway","elementType":"geometry","stylers":[{"color":"#3f5170"}]},
          {"featureType":"road.highway","elementType":"geometry.stroke","stylers":[{"color":"#1f293b"}]},
          {"featureType":"water","elementType":"geometry","stylers":[{"color":"#0d1a2d"}]},
          {"featureType":"poi.park","elementType":"geometry","stylers":[{"color":"#172921"}]}
        ]"""
    )

    private fun postJson(url: String, jsonBody: String, headers: Map<String, String>, timeoutMs: Int): String? {
        var c: HttpURLConnection? = null
        return try {
            c = URL(url).openConnection() as HttpURLConnection
            c.requestMethod = "POST"
            c.doOutput = true
            c.connectTimeout = timeoutMs
            c.readTimeout = timeoutMs
            c.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            c.setRequestProperty("User-Agent", Places.USER_AGENT)
            for ((k, v) in headers) c.setRequestProperty(k, v)
            c.outputStream.use { it.write(jsonBody.toByteArray(Charsets.UTF_8)) }
            if (c.responseCode in 200..299) {
                c.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
            } else {
                Log.w(TAG, "POST $url -> HTTP ${c.responseCode}")
                null
            }
        } finally {
            c?.disconnect()
        }
    }
}
