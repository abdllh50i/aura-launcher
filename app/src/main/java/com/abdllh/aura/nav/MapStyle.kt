package com.abdllh.aura.nav

import android.graphics.Bitmap
import android.graphics.Color
import android.util.DisplayMetrics
import com.abdllh.aura.nav.offline.KsaOutline
import com.abdllh.aura.nav.offline.PackTiles
import com.abdllh.aura.nav.offline.TileServer
import com.abdllh.aura.ui.Palette
import com.mapbox.mapboxsdk.maps.Style
import kotlin.math.hypot
import kotlin.math.pow

/**
 * The Aura map style (MapLibre style JSON) in the colours of the current theme: OpenStreetMap vector tiles from the map
 * pack or OpenFreeMap (free, no key), 3D buildings when close, labels in the UI language, and the data sources the app
 * fills (the route, the arrow of the next turn, the destination).
 *
 * A road map first (1.8): the kinds of road are told apart at a glance — main roads wider and lighter than streets, every
 * road on a casing — built-up land, parks and water each have their tone, and the places people drive to are on it:
 * shops, restaurants, fuel, mosques, hospitals... as a dot in their kind's colour with their name ([Poi]), more of them
 * the closer the map is.
 *
 * 1.12: the route is the brightest line on the map at night too, roads step down calmly below it, flyovers are drawn
 * over the roads they cross and buildings stand over the streets, and a place's dot and its name are one symbol, so
 * a dot never stands without its name.
 *
 * 2.0: the colours are the design's two palettes ([MapPalette], scripts/gen_map_palette.py), like the maps of new cars and
 * phones, with no amber road. On a unit with a pack the map reads it through [TileServer]: its fonts and its places
 * (places.mbtiles, 9 times what OpenStreetMap alone holds here). What a unit with no pack sees differs only in those two.
 */
object MapStyle {
    const val SRC_ROUTE = "aura-route"
    /**
     * While driving, the stretch of the route right ahead of the car: a short line of its own, cut again at the car
     * several times a second (the long rest, in [SRC_ROUTE], only every kilometre or so), so the line always starts
     * under the arrow instead of trailing behind it until the whole route is rebuilt.
     */
    const val SRC_ROUTE_NEAR = "aura-route-near"
    /** The next turn: a short line along the route through it and its arrow head (a polygon). */
    const val SRC_TURN = "aura-turn"
    /** What the owner added with the map editor ([MapExtras]): cameras, signals, bumps, streets with their limit. */
    const val SRC_EXTRAS = "aura-extras"
    /**
     * The destination, a point. Drawn by the map itself rather than as a view laid over it: a view is moved after the
     * map has drawn and trailed it by a frame during every flight and pan.
     */
    const val SRC_DEST = "aura-dest"
    /** The second route a place's card offers ([AuraMap.setRouteAlt]), under the chosen one. */
    const val SRC_ROUTE_ALT = "aura-route-alt"
    /** The search's rows on the map, a point each with its number `n` ([AuraMap.setResults]). */
    const val SRC_RESULTS = "aura-results"
    /** What a tap looks in for the second route, and for a row's pin. */
    val ROUTE_ALT_LAYERS = arrayOf("route-alt-casing", "route-alt")
    val RESULT_LAYERS = arrayOf("result-pin")
    /** The two seas' names: no tile holds them ([SEAS]). */
    private const val SRC_SEAS = "aura-seas"
    /** The pack's places (places.mbtiles, layer `places`), a source of its own: fields name, name:en, kind, cat, rank, id. */
    private const val SRC_PLACES = "places"

    /** The layers a tap looks in for a place ([AuraMap.onPoiTap]): the pack's, then those of the online tiles. */
    val POI_LAYERS = arrayOf("poi-holy", "poi-drive", "poi-a", "poi-b", "poi-c", "poi-d", "omt-poi-drive", "omt-poi-a", "omt-poi-b", "omt-poi-c", "omt-poi-d")

    /** The route's line layers (faded while a new route is being found). */
    val ROUTE_LAYERS = arrayOf("route-casing", "route-near-casing", "route", "route-near")

    /**
     * Hidden while the camera drives (SPEC.md section 11): the places of the browse map and every street's name. A driver needs the road, the route and the next
     * turn; dozens of shop names compete with them, and on the turning heading-up map they are placed again all the
     * time (labels flicker, and the weak CPU pays for it). [DRIVE_ONLY] take their place.
     */
    val NAV_HIDDEN = arrayOf("poi-a", "poi-b", "poi-c", "poi-d", "omt-poi-a", "omt-poi-b", "omt-poi-c", "omt-poi-d", "housenumber", "road-name", "road-name-major", "place-minor")

    /** The driving names, one layer for the big roads and one for the road of the next turn. Their filters change with the route ([AuraMap]). */
    const val DRIVE_NAME_MAJOR = "drive-name-major"
    const val DRIVE_NAME_NEXT = "drive-name-next"

    /** Shown only while the camera drives: fuel and mosques, and the names of [driveMajorFilter] and [driveNextFilter]. */
    val DRIVE_ONLY = arrayOf("poi-drive", "omt-poi-drive", DRIVE_NAME_MAJOR, DRIVE_NAME_NEXT)

    /** The big roads while the camera drives, never the one the car is on ([current]); with no route ([trip] false, `drive-free`) the primary and secondary too. */
    fun driveMajorFilter(trip: Boolean, arabic: Boolean, current: String): String {
        // (not a `match`: Expression.raw takes the list of a match's labels for an expression, and the layer then shows nothing)
        val classes = (if (trip) listOf("motorway", "trunk") else listOf("motorway", "trunk", "primary", "secondary")).joinToString(",") { """["==",["get","class"],"$it"]""" }
        val big = """["any",$classes]"""
        return if (current.isBlank()) big else """["all",$big,["!=",${roadNameOf(arabic)},${org.json.JSONObject.quote(current)}]]"""
    }

    /** The road of the next turn, whatever its class, unless it is the one the car is on. */
    fun driveNextFilter(arabic: Boolean, next: String, current: String): String =
        if (next.isBlank() || next == current) NO_FEATURE else """["==",${roadNameOf(arabic)},${org.json.JSONObject.quote(next)}]"""

    // (`["==",1,0]` reads as an old-style filter, "filter property must be a string", and the style then has no such layer at all)
    private const val NO_FEATURE = """["==",["get","class"],""]"""

    // (a motorway often has only its number)
    private fun roadNameOf(arabic: Boolean) = if (arabic) """["coalesce",["get","name:ar"],["get","name"],["get","ref"]]"""
        else """["coalesce",["get","name:en"],["get","name:latin"],["get","name"],["get","ref"]]"""

    /** The image of a place's dot ([poiDot]), drawn in each kind's colour. */
    const val POI_DOT = "poi-dot"

    /** The destination's pin ([destPin]). */
    const val DEST_PIN = "dest-pin"

    /**
     * The pack's map fonts, IBM Plex Sans Arabic as glyphs (a modified form of it, so under a name without the reserved "Plex": tools/mapbuild/NOTICE-PACK.md): make_glyphs.py's --family, with
     * " Regular" and [PACK_HEAVY] the stacks of glyphs.db. The one place to change when the UI's font changes (with a new glyphs.db).
     */
    const val PACK_FONT = "AMRI Map Sans"
    /** The heavier of the pack's two weights. */
    const val PACK_HEAVY = "SemiBold"
    /** The fonts OpenFreeMap serves, and the offline map of a unit with no pack holds. */
    const val ONLINE_FONT = "Noto Sans"
    const val ONLINE_HEAVY = "Bold"

    private const val TILES = "https://tiles.openfreemap.org/planet"
    private const val GLYPHS = "https://tiles.openfreemap.org/fonts/{fontstack}/{range}.pbf"
    /** The credit while OpenFreeMap's tiles draw: online, or from the offline map they were downloaded for. */
    const val ATTRIBUTION_ONLINE = "© OpenStreetMap · OpenFreeMap"
    /** The credit while the pack draws (tools/mapbuild/NOTICE-PACK.md, the manifest's attribution). */
    const val ATTRIBUTION_PACK = "© OpenStreetMap contributors · © OpenMapTiles · Overture Maps"

    /** Whose tiles are drawn around [at] (the middle of the map; null: not known yet, the car's place is not either). */
    fun attribution(at: LatLon?): String = when {
        !PackTiles.present -> ATTRIBUTION_ONLINE
        at == null || KsaOutline.contains(at.lat, at.lon) || TileServer.offline -> ATTRIBUTION_PACK
        else -> ATTRIBUTION_ONLINE
    }

    // (the design's two palettes, read by no code but this: a change of them is one command)
    private fun colors(): MapColors = if (Palette.dark) MapPalette.NIGHT else MapPalette.DAY

    private fun hex(c: Int) = String.format(java.util.Locale.ROOT, "#%06X", c and 0xFFFFFF)

    /** The style's own tones as colours, for what stands in for the map before it has drawn ([com.abdllh.aura.ui.MapBackdropView]). */
    class Tones(val land: Int, val block: Int, val park: Int, val water: Int, val road: Int, val major: Int, val casing: Int)

    fun tones(): Tones {
        val c = colors()
        return Tones(Color.parseColor(c.land), Color.parseColor(c.building), Color.parseColor(c.park), Color.parseColor(c.water),
            Color.parseColor(c.minor), Color.parseColor(c.primary), Color.parseColor(c.casing))
    }

    /**
     * The colour of the route (and of the turn arrow, the car on it and the destination): the guidance colour,
     * [Guide.color], so the map and the sign over it are one colour. It is the owner's accent when that reads as a
     * route on this map — blue, cyan or violet — else the default blue. Red is the cameras', green the parks' and
     * graphite the roads' own: a route in those would sink into the map. The rest of the UI keeps the accent.
     */
    fun routeBase(): Int = Guide.color()

    // the default accent draws in the design's blue and its casing (the sign takes the design's tokens with the shell); only an
    // accent the owner picked is worked out from it, line and sign in one colour as before
    private fun ownAccent() = routeBase() != Palette.DEFAULT_ACCENT

    /** The route as drawn: at night a lighter blue, so it is the brightest line among the dark roads. */
    fun routeColor(): Int = when {
        !ownAccent() -> Color.parseColor(colors().route)
        Palette.dark -> Palette.mix(routeBase(), 0xFFFFFFFF.toInt(), 0.32f)
        else -> routeBase()
    }

    /**
     * A white disc as a signed distance field (the alpha falls from 0.75 at the edge to 0 eight pixels out, as MapLibre
     * reads SDF images): one image the map tints per kind of place and rings with a halo, at any size.
     */
    fun poiDot(): Bitmap {
        val r = 6f
        val buffer = 8f
        val size = ((r + buffer) * 2).toInt()
        val px = IntArray(size * size)
        val mid = size / 2f
        for (y in 0 until size) for (x in 0 until size) {
            val d = hypot(x + 0.5f - mid, y + 0.5f - mid) - r // signed: negative inside
            val a = (1f - (d / buffer + 0.25f)).coerceIn(0f, 1f)
            px[y * size + x] = ((a * 255).toInt() shl 24) or 0xFFFFFF
        }
        return Bitmap.createBitmap(px, size, size, Bitmap.Config.ARGB_8888).apply { density = DisplayMetrics.DENSITY_DEFAULT }
    }

    /**
     * The destination's pin, 40 x 52, as a signed distance field like [poiDot]: the map tints it and rings it with a halo, and icons in colours once drew black on the unit's tilted map.
     * The boundary as a polygon, 3,808 pixels against 63 sides, once.
     */
    fun destPin(): Bitmap = pin ?: run {
        val buffer = 8
        val w = 40 + 2 * buffer
        val h = 52 + 2 * buffer
        val cx = w / 2.0
        val r = 20.0
        val cy = buffer + r
        val tipY = buffer + 52.0
        // the circle, from where the tip's tangents touch it round over the top, then the tip
        val alpha = Math.acos(r / (tipY - cy))
        val n = 62
        val xs = DoubleArray(n + 1)
        val ys = DoubleArray(n + 1)
        for (i in 0 until n) {
            val a = Math.PI / 2 + alpha + (2 * Math.PI - 2 * alpha) * i / (n - 1)
            xs[i] = cx + r * Math.cos(a)
            ys[i] = cy + r * Math.sin(a)
        }
        xs[n] = cx
        ys[n] = tipY
        val px = IntArray(w * h)
        for (y in 0 until h) for (x in 0 until w) {
            val mx = x + 0.5
            val my = y + 0.5
            var best = Double.MAX_VALUE
            var inside = false
            var j = n
            for (i in 0..n) {
                val ax = xs[j]; val ay = ys[j]; val bx = xs[i]; val by = ys[i]
                val dx = bx - ax; val dy = by - ay
                val t = (((mx - ax) * dx + (my - ay) * dy) / (dx * dx + dy * dy)).coerceIn(0.0, 1.0)
                val d = hypot(mx - (ax + t * dx), my - (ay + t * dy))
                if (d < best) best = d
                if ((ay > my) != (by > my) && mx < ax + (my - ay) / dy * dx) inside = !inside
                j = i
            }
            val signed = if (inside) -best else best
            val a = (1.0 - (signed / buffer + 0.25)).coerceIn(0.0, 1.0)
            px[y * w + x] = ((a * 255).toInt() shl 24) or 0xFFFFFF
        }
        Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888).apply { density = DisplayMetrics.DENSITY_DEFAULT }.also { pin = it }
    }

    private var pin: Bitmap? = null

    /** 3D buildings when zoomed in (fill-extrusion). */
    @JvmField var buildings3d = true

    // A road width: interpolated exponentially between stops (zoom, width), as MapLibre does, so a road drawn by other
    // layers (a bridge, a tunnel) can be given exactly the width of its class at any zoom.
    private class W(vararg val stops: Pair<Double, Double>) {
        fun at(z: Double): Double {
            if (z <= stops.first().first) return stops.first().second
            if (z >= stops.last().first) return stops.last().second
            val i = stops.indexOfLast { it.first <= z }
            val (z0, w0) = stops[i]
            val (z1, w1) = stops[i + 1]
            val t = (1.5.pow(z - z0) - 1) / (1.5.pow(z1 - z0) - 1)
            return w0 + (w1 - w0) * t
        }
    }

    private fun num(v: Double) = String.format(java.util.Locale.ROOT, "%.2f", v).trimEnd('0').trimEnd('.')

    /**
     * The two seas' names, which no tile holds: they are drawn over the blue at the zooms where the Kingdom fills the screen.
     * Fixed points on the water, by the widest part of each sea; the further ones only once the map is close enough
     * to need them (a name's [minz]).
     */
    private class Sea(val lat: Double, val lon: Double, val ar: String, val en: String, val minz: Int)
    private val SEAS = listOf(
        Sea(27.20, 50.95, "الخليج العربي", "Arabian Gulf", 0), Sea(28.95, 49.75, "الخليج العربي", "Arabian Gulf", 7), Sea(25.95, 53.20, "الخليج العربي", "Arabian Gulf", 7),
        Sea(20.70, 38.45, "البحر الأحمر", "Red Sea", 0), Sea(25.05, 35.95, "البحر الأحمر", "Red Sea", 7), Sea(17.85, 40.25, "البحر الأحمر", "Red Sea", 7)
    )

    private fun seas(arabic: Boolean) = SEAS.joinToString(",", """{"type":"geojson","data":{"type":"FeatureCollection","features":[""", "]}}") {
        """{"type":"Feature","properties":{"name":"${if (arabic) it.ar else it.en}","minz":${it.minz}},"geometry":{"type":"Point","coordinates":[${it.lon},${it.lat}]}}"""
    }

    /** Style JSON for the current theme and accent; [arabic] picks Arabic names (falling back to the local name). */
    fun json(arabic: Boolean): String {
        val c = colors()
        val dark = Palette.dark
        val own = ownAccent()
        val base = routeBase()
        val route = hex(routeColor())
        val routeCasing = if (own) hex(Palette.mix(base, 0xFF000000.toInt(), if (dark) 0.62f else 0.38f)) else c.routeCasing
        val turnCasing = if (own) hex(Palette.mix(base, 0xFF000000.toInt(), 0.62f)) else c.turnCasing
        val name = if (arabic) """["coalesce",["get","name:ar"],["get","name"]]"""
        else """["coalesce",["get","name:en"],["get","name:latin"],["get","name"]]"""
        // (a motorway often has only its number)
        val roadName = if (arabic) """["coalesce",["get","name:ar"],["get","name"],["get","ref"]]"""
        else """["coalesce",["get","name:en"],["get","name:latin"],["get","name"],["get","ref"]]"""
        // On the pack, a minor road in Arabic says its name in Arabic or nothing: the build gave name:ar to every Latin name it could read (tools/mapbuild/arabic_names.py), and a Latin name left means it could not
        // (name:nonlatin: the tile's own field, the name when it is not in Latin letters). SPEC section 11. Online tiles have had no such build: they keep their Latin names. A motorway keeps its Latin name ([roadName]).
        val minorName = if (arabic && TileServer.running && PackTiles.present) """["coalesce",["get","name:ar"],["get","name:nonlatin"],""]""" else name
        // tiles and glyphs through the unit's own tile server (the pack, the offline map, else OpenFreeMap), OpenFreeMap directly
        // only if that server could not start
        val local = TileServer.running
        val pack = local && PackTiles.present
        // the fonts of whoever serves the glyphs: OpenFreeMap has no others, the pack no others
        val font = if (local && PackTiles.hasFonts) PACK_FONT else ONLINE_FONT
        val regular = """["$font Regular"]"""
        val bold = """["$font ${if (font == PACK_FONT) PACK_HEAVY else ONLINE_HEAVY}"]"""
        // Arabic letters read about a size smaller than Latin ones at the same pixel size: every label is a little
        // larger in Arabic, so both read alike
        fun ts(v: Double) = num(if (arabic) v * 1.12 else v)
        fun size(vararg zs: Pair<Number, Double>) =
            """["interpolate",["linear"],["zoom"],${zs.joinToString(",") { "${it.first},${ts(it.second)}" }}]"""

        fun width(vararg zw: Pair<Number, Number>) =
            """["interpolate",["exponential",1.5],["zoom"],${zw.joinToString(",") { "${it.first},${it.second}" }}]"""
        fun width(w: W, extra: Double = 0.0) = """["interpolate",["exponential",1.5],["zoom"],${w.stops.joinToString(",") { "${num(it.first)},${num(it.second + extra)}" }}]"""

        // (a colour, or an expression that picks one: [byClass])
        fun road(id: String, filter: String, color: String, w: String, minzoom: Int = 0, cap: String = "round") =
            """{"id":"$id","type":"line","source":"omt","source-layer":"transportation","minzoom":$minzoom,"filter":$filter,
               "layout":{"line-cap":"$cap","line-join":"round"},
               "paint":{"line-color":${if (color.startsWith("[")) color else "\"$color\""},"line-width":$w}}"""

        // on the ground: neither a bridge (drawn over the roads it crosses) nor a tunnel (faint, under them)
        val ground = """["!",["match",["get","brunnel"],["bridge","tunnel"],true,false]]"""
        fun cls(vararg names: String) = """["match",["get","class"],[${names.joinToString(",") { "\"$it\"" }}],true,false]"""
        fun sub(vararg names: String) = """["match",["get","subclass"],[${names.joinToString(",") { "\"$it\"" }}],true,false]"""
        fun all(vararg f: String) = """["all",${f.joinToString(",")}]"""
        fun fill(id: String, layer: String, filter: String, color: String, opacity: Double = 1.0) =
            """{"id":"$id","type":"fill","source":"omt","source-layer":"$layer","filter":$filter,
               "paint":{"fill-color":"$color","fill-opacity":$opacity}}"""

        // wide enough to read while driving: this screen has about one pixel per dp
        val wMotor = W(5.0 to 1.2, 10.0 to 3.0, 14.0 to 7.5, 16.0 to 16.0, 18.0 to 34.0)
        val wPrimary = W(7.0 to 0.8, 10.0 to 2.0, 14.0 to 6.0, 16.0 to 13.0, 18.0 to 28.0)
        val wSecondary = W(9.0 to 0.7, 12.0 to 1.8, 14.0 to 4.4, 16.0 to 10.0, 18.0 to 23.0)
        val wTertiary = W(11.0 to 0.6, 14.0 to 3.2, 16.0 to 8.0, 18.0 to 19.0)
        val wMinor = W(12.0 to 0.5, 14.0 to 2.2, 16.0 to 6.0, 18.0 to 15.0)
        val wService = W(14.0 to 0.6, 16.0 to 2.4, 18.0 to 8.0)
        // A slip road is a single lane: drawn at 60 % of its motorway, not as a second motorway beside it. A casing is a thin
        // edge at any zoom: far out, at its street-level width, a dual carriageway was two grey bands with a thread of white in each.
        fun edge(z: Double, extra: Double) = if (extra == 0.0) 0.0 else extra * (0.3 + 0.7 * ((z - 5.0) / 7.0)).coerceAtMost(1.0)
        fun motorWidth(extra: Double) = """["interpolate",["exponential",1.5],["zoom"],${wMotor.stops.joinToString(",") {
            """${num(it.first)},["+",["*",["case",["==",["get","ramp"],1],0.6,1],${num(it.second)}],${num(edge(it.first, extra))}]""" }}]"""
        // A road drawn by its class in one layer (bridges, main tunnels): each class at the width of its own layer, a
        // slip road too (most of an interchange's ramps are flyovers: at motorway width they swelled on every bridge).
        // Stops from zoom 5, where the motorways start, so a viaduct shows wherever its class does.
        fun classWidth(extra: Double) = """["interpolate",["exponential",1.5],["zoom"],${listOf(5.0, 7.0, 9.0, 10.0, 12.0, 14.0, 16.0, 18.0).joinToString(",") { z ->
            """${num(z)},["match",["get","class"],["motorway","trunk"],["+",["*",["case",["==",["get","ramp"],1],0.6,1],${num(wMotor.at(z))}],${num(edge(z, extra))}],""" +
            """"primary",${num(wPrimary.at(z) + edge(z, extra))},"secondary",${num(wSecondary.at(z) + edge(z, extra))},"tertiary",${num(wTertiary.at(z) + edge(z, extra))},""" +
            """["service","track"],${num(wService.at(z) + edge(z, extra))},${num(wMinor.at(z) + edge(z, extra))}]""" }}]"""
        fun byClass(motorway: String, primary: String, secondary: String, tertiary: String, service: String, other: String) =
            """["match",["get","class"],["motorway","trunk"],"$motorway","primary","$primary","secondary","$secondary","tertiary","$tertiary",""" +
            """["service","track"],"$service","$other"]"""

        // The route is wider than the road it is on at driving zoom (a stripe down the middle of a wider road read as
        // a detail, not as "your road"), and stays a clear line when the map is far out.
        val wRoute = W(8.0 to 5.0, 12.0 to 7.0, 14.0 to 10.0, 16.0 to 15.0, 17.0 to 18.0, 18.0 to 22.0)
        val wTurn = W(8.0 to 3.0, 14.0 to 5.4, 16.0 to 8.0, 17.0 to 9.5, 18.0 to 11.5)

        // ---- places: a dot and its name as one symbol per band of importance, more bands the closer the map. One symbol,
        // so the two collide together: until 1.11 the dots were circle layers, which never give way, and every name that did
        // left an unnamed dot behind.
        fun poi(id: String, source: String, dot: String, text: String, label: String, minzoom: Double, filter: String) =
            """{"id":"$id","type":"symbol",$source,"minzoom":$minzoom,"filter":$filter,
                   "layout":{"icon-image":"$POI_DOT","icon-size":["interpolate",["linear"],["zoom"],14,0.6,17,1.05],
                   "icon-pitch-alignment":"viewport","text-field":$label,"text-font":$regular,"text-size":${size(14 to 12.5, 17 to 15.0)},
                   "text-anchor":"top","text-offset":[0,0.7],"text-max-width":8,"text-padding":6},
                   "paint":{"icon-color":$dot,"icon-halo-color":"${c.poiStroke}","icon-halo-width":1.6,
                   "icon-opacity":["interpolate",["linear"],["zoom"],$minzoom,0,${minzoom + 0.4},1],
                   "text-color":$text,"text-halo-color":"${c.roadHalo}","text-halo-width":1.5,
                   "text-opacity":["interpolate",["linear"],["zoom"],$minzoom,0,${minzoom + 0.4},1]}}"""
        // The online tiles' places (rank: the lower the more important); on a unit with a pack only outside the Kingdom,
        // where its tiles hold no poi layer.
        fun rank(above: Int, upTo: Int) = when {
            above <= 0 -> """["<=",["get","rank"],$upTo]"""
            upTo <= 0 -> """[">",["get","rank"],$above]"""
            else -> all("""[">",["get","rank"],$above]""", """["<=",["get","rank"],$upTo]""")
        }
        val omtSource = """"source":"omt","source-layer":"poi""""
        val omtDot = Poi.matchClass(c.dots)
        val omtText = Poi.matchClass(c.texts)
        fun omtPoi(id: String, minzoom: Double, r: String) = poi(id, omtSource, omtDot, omtText, name, minzoom, all("""["has","name"]""", r))
        // (the least important band first: a layer further down the list places its names first)
        // (only while the camera drives: fuel and mosques. SPEC.md section 11)
        fun hidden(json: String) = json.replaceFirst(""""layout":{""", """"layout":{"visibility":"none",""")
        val omtDrive = all(rank(0, 12), """["match",["get","class"],["fuel","place_of_worship"],true,false]""")
        val omtPois = if (pack) listOf(omtPoi("omt-poi-d", 17.0, rank(40, 0)), omtPoi("omt-poi-c", 16.0, rank(12, 40)), omtPoi("omt-poi-b", 15.0, rank(3, 12)), omtPoi("omt-poi-a", 13.6, rank(0, 3)), hidden(omtPoi("omt-poi-drive", 13.6, omtDrive)))
            else listOf(omtPoi("poi-d", 17.0, rank(40, 0)), omtPoi("poi-c", 16.0, rank(12, 40)), omtPoi("poi-b", 15.0, rank(3, 12)), omtPoi("poi-a", 13.6, rank(0, 3)), hidden(omtPoi("poi-drive", 13.6, omtDrive)))
        // The pack's places (rank: 1 to 100, the higher the more important; a dense z14 tile holds 420 of them, about
        // 40 above 60), and already thinned by the tiles at z12 and z13. The very top show earlier: from z14 band a is
        // the shop on the corner, at z13 only a hospital, a mall or a big hotel. (zoom in a filter: per tile, so a whole number.)
        val packPois = if (local && PackTiles.hasPlaces) {
            val source = """"source":"$SRC_PLACES","source-layer":"places""""
            val dot = Poi.matchKind(c.dots)
            val text = Poi.matchKind(c.texts)
            val label = if (arabic) """["get","name"]""" else """["coalesce",["get","name:en"],["get","name"]]"""
            fun band(above: Int, upTo: Int) = all("""[">=",["get","rank"],$above]""", """["<",["get","rank"],$upTo]""")
            listOf(
                poi("poi-d", source, dot, text, label, 17.0, """["<",["get","rank"],30]"""),
                poi("poi-c", source, dot, text, label, 16.0, band(30, 45)),
                poi("poi-b", source, dot, text, label, 15.0, band(45, 60)),
                poi("poi-a", source, dot, text, label, 12.6, """[">=",["get","rank"],["step",["zoom"],80,14,60]]"""),
                // Fuel (kind 4) and mosques (kind 7), and in Arabic only those with an Arabic name: a name compares by its letters, so one that starts at the Arabic block's first letter or after.
                // Band b's rank too: while driving these are the only places on the map, and most stations are under band a.
                hidden(poi("poi-drive", source, dot, text, label, 13.0, all("""[">=",["get","rank"],45]""", """["match",["get","kind"],[4,7],true,false]""",
                    if (arabic) """[">=",["get","name"],"ء"]""" else """["has","name"]""")))
            )
        } else emptyList()
        val pois = omtPois + packPois
        // The Two Holy Mosques by their names, placed before the words around them: by rank the Grand Mosque is under band a (52 and 50) and a dot and its name are one symbol, so
        // al-Masjid an-Nabawi lost its place to the district's name at every zoom while the hotels around it showed. (Only these rows hold these names, at rank 50 or more: tools/mapbuild tests.)
        val holy = if (local && PackTiles.hasPlaces) poi("poi-holy", """"source":"$SRC_PLACES","source-layer":"places"""", Poi.matchKind(c.dots), Poi.matchKind(c.texts),
            if (arabic) """["get","name"]""" else """["coalesce",["get","name:en"],["get","name"]]""", 13.0,
            all("""["match",["get","name"],["المسجد الحرام","المسجد النبوي"],true,false]""", """[">=",["get","rank"],50]""")) else null

        // Buildings: flat footprints at every zoom from 13 (cheap, and under the 3D ones when those show), 3D only
        // from zoom 17 — closer in than guidance drives (15.2 to 17), so a tilted map while driving never pays for
        // fill-extrusions, the most expensive layer this GPU draws. Drawn after the roads: a street in front of a
        // building passes behind its walls instead of being painted across them.
        val building = """{"id":"building","type":"fill","source":"omt","source-layer":"building","minzoom":13,
               "paint":{"fill-color":"${c.building}","fill-outline-color":"${c.buildingLine}","fill-opacity":["interpolate",["linear"],["zoom"],13,0,14,1]}}"""
        val building3d = if (buildings3d) """{"id":"building-3d","type":"fill-extrusion","source":"omt","source-layer":"building","minzoom":17,
               "paint":{"fill-extrusion-color":"${c.building3d}","fill-extrusion-height":["coalesce",["get","render_height"],8],
               "fill-extrusion-base":["coalesce",["get","render_min_height"],0],
               "fill-extrusion-opacity":["interpolate",["linear"],["zoom"],17,0,17.6,0.85]}}"""
        else """{"id":"building-outline","type":"line","source":"omt","source-layer":"building","minzoom":15,
               "paint":{"line-color":"${c.buildingLine}","line-width":1}}"""

        val layers = listOfNotNull(
            """{"id":"background","type":"background","paint":{"background-color":"${c.land}"}}""",
            // (the desert is the land's own colour in the palettes: a layer of it would be one more fill of the same)
            if (c.sand != c.land) fill("landcover-sand", "landcover", cls("sand"), c.sand) else null,
            fill("landuse-built", "landuse", cls("residential", "suburb", "neighbourhood", "quarter"), c.built),
            fill("landuse-commercial", "landuse", cls("commercial", "retail"), c.commercial),
            fill("landuse-industrial", "landuse", cls("industrial", "railway", "garages", "quarry"), c.industrial),
            fill("landuse-care", "landuse", cls("hospital", "school", "university", "college", "kindergarten"), c.care),
            fill("landcover-wood", "landcover", cls("wood", "forest"), c.wood, 0.8),
            // Green is for what is green. The tiles call a Saudi plain "scrub" and a salt flat "wetland", both class-level
            // neighbours of a real park: painted, half the Eastern Province came out as a lawn. So by subclass: gardens and
            // fields only.
            fill("landcover-park", "landcover", all(cls("grass"), sub("park", "garden", "recreation_ground", "golf_course", "grass", "meadow", "village_green", "allotments", "flowerbed")), c.park, 0.9),
            fill("landcover-farm", "landcover", cls("farmland"), c.park, 0.45),
            // The tiles' park layer is no park: reserves the size of countries, and the Haram's boundary, which came through
            // with a class of its own and painted all of Makkah green (protection_title: any word a mapper wrote). So
            // only classes named here: a forest is green; a reserve is a faint tint while the map is far out, where it
            // says where the reserve is, and nothing by the time the roads inside it show.
            """{"id":"park-forest","type":"fill","source":"omt","source-layer":"park","filter":${cls("forest")},"paint":{"fill-color":"${c.park}","fill-opacity":0.7}}""",
            """{"id":"park-reserve","type":"fill","source":"omt","source-layer":"park","maxzoom":11,
               "filter":${all(cls("national_park", "nature_reserve", "protected_area", "protected_site"), """["==",["geometry-type"],"Polygon"]""")},
               "paint":{"fill-color":"${c.park}","fill-opacity":["interpolate",["linear"],["zoom"],9,0.09,11,0]}}""",
            fill("landuse-green", "landuse", cls("cemetery", "stadium", "pitch", "playground", "track"), c.park, 0.7),
            // A river here is a dry wadi: thousands of them laid a blue web over the desert at the zooms of a long drive. They
            // come in with the small roads. (Nor is a drain beside a street a river on a driver's map.)
            """{"id":"waterway","type":"line","source":"omt","source-layer":"waterway","minzoom":10.5,"filter":["!",${cls("drain", "ditch")}],
               "paint":{"line-color":"${c.waterway}","line-opacity":["interpolate",["linear"],["zoom"],10.5,0,12,0.8],"line-width":${width(8 to 0.5, 14 to 2.0, 18 to 6.0)}}}""",
            // (a dry lake or a seasonal pool is not the sea's colour; drawn on its own, or all water would lose the opaque pass)
            """{"id":"water","type":"fill","source":"omt","source-layer":"water","filter":["!=",["get","intermittent"],1],"paint":{"fill-color":"${c.water}"}}""",
            """{"id":"water-seasonal","type":"fill","source":"omt","source-layer":"water","filter":["==",["get","intermittent"],1],"paint":{"fill-color":"${c.water}","fill-opacity":0.45}}""",
            """{"id":"aeroway","type":"line","source":"omt","source-layer":"aeroway","minzoom":11,"filter":${cls("runway", "taxiway")},
               "paint":{"line-color":"${c.minor}","line-width":${width(11 to 1.0, 15 to 12.0, 18 to 40.0)}}}""",
            building,
            // (not the lines at sea: the tiles carry the maritime borders, which crossed the Gulf and the causeway; a region's
            // border fainter than the country's, and gone before the streets come)
            """{"id":"boundary-region","type":"line","source":"omt","source-layer":"boundary","minzoom":5,"maxzoom":11,"filter":${all("""[">",["get","admin_level"],2]""", """["<=",["get","admin_level"],4]""", """["!=",["get","maritime"],1]""")},
               "paint":{"line-color":"${c.boundary}","line-width":0.8,"line-opacity":0.6,"line-dasharray":[2,2]}}""",
            """{"id":"boundary","type":"line","source":"omt","source-layer":"boundary","filter":${all("""["<=",["get","admin_level"],2]""", """["!=",["get","maritime"],1]""")},
               "paint":{"line-color":"${c.boundary}","line-width":1.2,"line-dasharray":[3,2]}}""",
            // tunnels, under everything on the ground: the main roads as a quiet band of their own width (a main road
            // seemed to break at every underpass as a thin dashed line), the small ones dashed
            """{"id":"tunnel-major","type":"line","source":"omt","source-layer":"transportation","minzoom":10,
               "filter":${all("""["==",["get","brunnel"],"tunnel"]""", cls("motorway", "trunk", "primary", "secondary"))},
               "layout":{"line-join":"round"},"paint":{"line-color":"${c.tunnel}","line-opacity":0.55,"line-width":${classWidth(0.0)}}}""",
            """{"id":"tunnel","type":"line","source":"omt","source-layer":"transportation","minzoom":12,
               "filter":${all("""["==",["get","brunnel"],"tunnel"]""", cls("tertiary", "minor"))},
               "layout":{"line-join":"round"},"paint":{"line-color":"${c.minor}","line-opacity":0.45,"line-width":${width(wMinor)},"line-dasharray":[1,1]}}""",
            // casings (butt ends: round ones would show as beads where a road is cut into pieces)
            road("road-service-casing", all(ground, cls("service", "track")), c.casing, width(wService, 1.4), 15, "butt"),
            road("road-minor-casing", all(ground, cls("minor")), c.casing, width(wMinor, 1.8), 13, "butt"),
            road("road-tertiary-casing", all(ground, cls("tertiary")), c.casing, width(wTertiary, 1.8), 12, "butt"),
            road("road-secondary-casing", all(ground, cls("secondary")), c.casing, width(wSecondary, 2.0), 10, "butt"),
            road("road-primary-casing", all(ground, cls("primary")), c.primaryCasing, """["interpolate",["exponential",1.5],["zoom"],${wPrimary.stops.joinToString(",") { "${num(it.first)},${num(it.second + edge(it.first, 2.2))}" }}]""", 8, "butt"),
            road("road-motorway-casing", all(ground, cls("motorway", "trunk")), c.motorwayCasing, motorWidth(2.4), 5, "butt"),
            // fills, the bigger roads over the smaller ones
            road("road-service", all(ground, cls("service", "track")), c.service, width(wService), 14),
            road("road-minor", all(ground, cls("minor")), c.minor, width(wMinor), 12),
            road("road-tertiary", all(ground, cls("tertiary")), c.tertiary, width(wTertiary), 11),
            road("road-secondary", all(ground, cls("secondary")), c.secondary, width(wSecondary), 9),
            road("road-primary", all(ground, cls("primary")), c.primary, width(wPrimary), 7),
            road("road-motorway", all(ground, cls("motorway", "trunk")), c.motorway, motorWidth(0.0), 5),
            // bridges over all of them: a flyover crosses the motorway under it instead of being cut by it
            road("bridge-casing", all("""["==",["get","brunnel"],"bridge"]""", cls("motorway", "trunk", "primary", "secondary", "tertiary", "minor", "service", "track")),
                byClass(c.motorwayCasing, c.primaryCasing, c.casing, c.casing, c.casing, c.casing), classWidth(2.4), 5, "butt"),
            road("bridge", all("""["==",["get","brunnel"],"bridge"]""", cls("motorway", "trunk", "primary", "secondary", "tertiary", "minor", "service", "track")),
                byClass(c.motorway, c.primary, c.secondary, c.tertiary, c.service, c.minor), classWidth(0.0), 5),
            """{"id":"rail","type":"line","source":"omt","source-layer":"transportation","minzoom":12,"filter":${cls("rail", "transit")},
               "paint":{"line-color":"${c.rail}","line-width":${width(12 to 0.6, 18 to 2.5)},"line-dasharray":[4,3]}}""",
            building3d,
            // The names while the camera drives (SPEC.md section 11): one size, a wider halo, far apart, and under the route, so a name never lies across it. Their filters come with the route.
            driveName(DRIVE_NAME_MAJOR, c.motorLabel, c.roadHalo, regular, arabic),
            driveName(DRIVE_NAME_NEXT, c.motorLabel, c.roadHalo, bold, arabic),
            // Official Google Map Tiles API overlay when owner configured their Google API key: sits above vector base
            // and directly below routes, turn arrows, destination pins, and Saher cameras (returns 204 offline so offline vector shows).
            if (local && GoogleMapsApi.hasKey) """{"id":"google-base","type":"raster","source":"google-tiles","paint":{"raster-fade-duration":120}}""" else null,
            // our route, under the labels (the arrow of the next turn is over them, further down the list)
            // (the second route, quieter and under the chosen one, a little narrower: where they share a road only the chosen one shows)
            """{"id":"route-alt-casing","type":"line","source":"$SRC_ROUTE_ALT","layout":{"line-cap":"round","line-join":"round"},
               "paint":{"line-color":"${c.routeAltCasing}","line-width":${width(wRoute, 2.5)}}}""",
            """{"id":"route-alt","type":"line","source":"$SRC_ROUTE_ALT","layout":{"line-cap":"round","line-join":"round"},
               "paint":{"line-color":"${c.routeAlt}","line-width":${width(wRoute, -1.0)}}}""",
            // (both casings under both lines: the two parts join without a seam)
            """{"id":"route-casing","type":"line","source":"$SRC_ROUTE","layout":{"line-cap":"round","line-join":"round"},
               "paint":{"line-color":"$routeCasing","line-width":${width(wRoute, 4.5)}}}""",
            """{"id":"route-near-casing","type":"line","source":"$SRC_ROUTE_NEAR","layout":{"line-cap":"round","line-join":"round"},
               "paint":{"line-color":"$routeCasing","line-width":${width(wRoute, 4.5)}}}""",
            """{"id":"route","type":"line","source":"$SRC_ROUTE","layout":{"line-cap":"round","line-join":"round"},
               "paint":{"line-color":"$route","line-width":${width(wRoute)}}}""",
            """{"id":"route-near","type":"line","source":"$SRC_ROUTE_NEAR","layout":{"line-cap":"round","line-join":"round"},
               "paint":{"line-color":"$route","line-width":${width(wRoute)}}}"""
        ) + pois + extras(dark, c.roadHalo, bold) + listOf(
            // labels
            // (the big bays and straits are in the tiles from z8 only, the seas in no tile: [SEAS])
            """{"id":"sea-name","type":"symbol","source":"$SRC_SEAS","maxzoom":9,"filter":[">=",["zoom"],["get","minz"]],
               "layout":{"text-field":["get","name"],"text-font":$regular,"text-size":${size(4 to 13.0, 8 to 17.0)},"text-max-width":12${if (arabic) "" else ""","text-letter-spacing":0.08"""}},
               "paint":{"text-color":"${c.waterLabel}","text-halo-color":"${c.water}","text-halo-width":1}}""",
            """{"id":"water-name","type":"symbol","source":"omt","source-layer":"water_name","minzoom":8,
               "layout":{"text-field":$name,"text-font":$regular,"text-size":${ts(13.0)},"text-max-width":8},
               "paint":{"text-color":"${c.waterLabel}","text-halo-color":"${c.water}","text-halo-width":1}}""",
            """{"id":"housenumber","type":"symbol","source":"omt","source-layer":"housenumber","minzoom":17.5,
               "layout":{"text-field":["get","housenumber"],"text-font":$regular,"text-size":${ts(11.0)}},
               "paint":{"text-color":"${c.minorPlace}","text-halo-color":"${c.land}","text-halo-width":1}}""",
            // Street names stand up to the viewer on the tilted map (lying flat they were squashed to about 60 % of
            // their height while driving, the very moment they are read).
            """{"id":"road-name","type":"symbol","source":"omt","source-layer":"transportation_name","minzoom":13,
               "filter":${cls("primary", "secondary", "tertiary", "minor", "service")},
               "layout":{"symbol-placement":"line","text-field":$minorName,"text-font":$regular,"symbol-spacing":320,
               "text-size":${size(13 to 12.5, 16 to 14.5, 18 to 17.0)},"text-max-angle":30,"text-padding":8,
               "text-rotation-alignment":"map","text-pitch-alignment":"viewport"},
               "paint":{"text-color":"${c.roadLabel}","text-halo-color":"${c.roadHalo}","text-halo-width":1.8}}""",
            // (from z11, and far apart while far out: at z10 they outshouted the towns they join)
            """{"id":"road-name-major","type":"symbol","source":"omt","source-layer":"transportation_name","minzoom":11,
               "filter":${cls("motorway", "trunk")},
               "layout":{"symbol-placement":"line","text-field":$roadName,"text-font":$bold,"symbol-spacing":["interpolate",["linear"],["zoom"],11,800,14,380],
               "text-size":${size(11 to 12.0, 14 to 14.0, 18 to 17.5)},"text-max-angle":30,"text-padding":5,
               "text-rotation-alignment":"map","text-pitch-alignment":"viewport"},
               "paint":{"text-color":"${c.motorLabel}","text-halo-color":"${c.roadHalo}","text-halo-width":1.8}}""",
            // (the tiles' park layer brings a point with each name: a reserve is named while it can be seen as one)
            """{"id":"park-name","type":"symbol","source":"omt","source-layer":"park","minzoom":7,"maxzoom":11,
               "filter":${all(cls("national_park", "nature_reserve", "protected_area", "protected_site"), """["==",["geometry-type"],"Point"]""")},
               "layout":{"text-field":$name,"text-font":$regular,"text-size":${size(7 to 12.0, 11 to 13.5)},"text-max-width":9,"text-padding":24},
               "paint":{"text-color":"${c.texts[11]}","text-halo-color":"${c.placeHalo}","text-halo-width":1.2}}""",
            """{"id":"airport","type":"symbol","source":"omt","source-layer":"aerodrome_label","minzoom":9,
               "layout":{"text-field":$name,"text-font":$regular,"text-size":${ts(13.0)},"text-max-width":9},
               "paint":{"text-color":"${c.minorPlace}","text-halo-color":"${c.placeHalo}","text-halo-width":1.4}}""",
            // The regions under the cities, quiet: bold and larger they were the loudest words of the map far out, over Riyadh
            // and Jeddah, and first in this list (the last is placed first) so that a town keeps its name beside one. (The tiles
            // have them as state and as province.)
            """{"id":"place-region","type":"symbol","source":"omt","source-layer":"place","minzoom":5,"maxzoom":8,"filter":${cls("state", "province")},
               "layout":{"text-field":$name,"text-font":$regular,"text-size":${size(5 to 12.0, 8 to 14.0)},"text-max-width":7,"text-padding":12},
               "paint":{"text-color":"${c.minorPlace}","text-halo-color":"${c.placeHalo}","text-halo-width":1.2}}""",
            """{"id":"place-minor","type":"symbol","source":"omt","source-layer":"place","minzoom":11,
               "filter":${cls("suburb", "quarter", "neighbourhood", "hamlet", "isolated_dwelling", "island")},
               "layout":{"text-field":$name,"text-font":$regular,"text-size":${size(11 to 12.0, 16 to 15.5)},"text-max-width":8},
               "paint":{"text-color":"${c.minorPlace}","text-halo-color":"${c.placeHalo}","text-halo-width":1.5}}""",
            """{"id":"place-village","type":"symbol","source":"omt","source-layer":"place","minzoom":9,"filter":${cls("village")},
               "layout":{"text-field":$name,"text-font":$regular,"text-size":${size(9 to 12.0, 15 to 16.0)},"text-max-width":8},
               "paint":{"text-color":"${c.place}","text-halo-color":"${c.placeHalo}","text-halo-width":1.5}}""",
            """{"id":"place-town","type":"symbol","source":"omt","source-layer":"place","minzoom":6,"filter":${cls("town")},
               "layout":{"text-field":$name,"text-font":$bold,"text-size":${size(6 to 12.0, 14 to 18.0)},"text-max-width":8},
               "paint":{"text-color":"${c.place}","text-halo-color":"${c.placeHalo}","text-halo-width":1.7}}""",
            """{"id":"place-city","type":"symbol","source":"omt","source-layer":"place","minzoom":3,"maxzoom":15,"filter":${cls("city")},
               "layout":{"text-field":$name,"text-font":$bold,"text-size":${size(4 to 13.0, 12 to 22.0)},"text-max-width":8},
               "paint":{"text-color":"${c.place}","text-halo-color":"${c.placeHalo}","text-halo-width":1.9}}""",
            // (the country's own name only where the Kingdom is small)
            """{"id":"place-country","type":"symbol","source":"omt","source-layer":"place","maxzoom":5,"filter":${cls("country")},
               "layout":{"text-field":$name,"text-font":$bold,"text-size":${size(2 to 12.0, 5 to 16.0)},"text-max-width":7},
               "paint":{"text-color":"${c.minorPlace}","text-halo-color":"${c.placeHalo}","text-halo-width":1.6}}"""
        ) + listOfNotNull(holy) + listOf(
            // The arrow of the next turn over every label: a name never collides with a line, and a place's name
            // sitting on the turn hid its head (the one thing on the map the driver must see).
            """{"id":"turn-casing","type":"line","source":"$SRC_TURN","filter":["==","${'$'}type","LineString"],
               "layout":{"line-cap":"round","line-join":"round"},
               "paint":{"line-color":"$turnCasing","line-width":${width(wTurn, 3.4)}}}""",
            """{"id":"turn-head-casing","type":"line","source":"$SRC_TURN","filter":["==","${'$'}type","Polygon"],
               "layout":{"line-join":"round"},"paint":{"line-color":"$turnCasing","line-width":3.4}}""",
            """{"id":"turn","type":"line","source":"$SRC_TURN","filter":["==","${'$'}type","LineString"],
               "layout":{"line-cap":"round","line-join":"round"},
               "paint":{"line-color":"${c.turn}","line-width":${width(wTurn)}}}""",
            """{"id":"turn-head","type":"fill","source":"$SRC_TURN","filter":["==","${'$'}type","Polygon"],
               "paint":{"fill-color":"${c.turn}"}}"""
        ) + dest(route, c.destRing, regular, c.place, c.placeHalo) + resultPins(bold, route)
        val empty ="""{"type":"geojson","data":{"type":"FeatureCollection","features":[]}}"""
        val source = if (local) """"tiles":["${TileServer.tilesUrl}"],"minzoom":0,"maxzoom":14"""
            else """"url":"$TILES""""
        val glyphs = if (local) TileServer.glyphsUrl else GLYPHS
        val credit = if (local && GoogleMapsApi.hasKey) "Google · $ATTRIBUTION_ONLINE" else if (pack) ATTRIBUTION_PACK else ATTRIBUTION_ONLINE
        val places = if (packPois.isEmpty()) "" else """"$SRC_PLACES":{"type":"vector","tiles":["${TileServer.placesUrl}"],"minzoom":12,"maxzoom":14,"attribution":"$ATTRIBUTION_PACK"},"""
        val googleSrc = if (local && GoogleMapsApi.hasKey) """"google-tiles":{"type":"raster","tiles":["${TileServer.googleTilesUrl(dark, arabic)}"],"tileSize":256,"minzoom":0,"maxzoom":20},""" else ""
        // a softer light at night: lit roofs no brighter than the roads around them
        return """{"version":8,"name":"Aura","glyphs":"$glyphs",
          "light":{"anchor":"viewport","intensity":${c.light}},
          "sources":{"omt":{"type":"vector",$source,"attribution":"$credit"},$places$googleSrc
            "$SRC_ROUTE":$empty,"$SRC_ROUTE_NEAR":$empty,"$SRC_ROUTE_ALT":$empty,"$SRC_RESULTS":$empty,"$SRC_TURN":$empty,"$SRC_EXTRAS":$empty,"$SRC_DEST":$empty,"$SRC_SEAS":${seas(arabic)}},
          "layers":[${layers.joinToString(",")}]}"""
    }

    /**
     * Once the style is up. The pack's tiles are on the disk already: as "volatile" sources MapLibre does not store them a
     * second time in its own cache (files/mbgl-offline.db, packed again and written to the eMMC, tile by tile). No header
     * says that: 10.3.7 reads max-age and must-revalidate, and no-store is not in its code. It also means online tiles
     * outside the Kingdom are not kept on a unit with a pack: it asks for them again after a restart.
     */
    fun afterLoad(s: Style) {
        if (!PackTiles.present) return
        try {
            s.getSource("omt")?.setVolatile(true)
            s.getSource(SRC_PLACES)?.setVolatile(true)
        } catch (_: Throwable) {
        }
    }

    /** A driving name: 21 px in Arabic, 20 in Latin, halo 2.2, spacing 900. Hidden until the camera drives; its filter comes with the route. */
    private fun driveName(id: String, color: String, halo: String, font: String, arabic: Boolean) =
        """{"id":"$id","type":"symbol","source":"omt","source-layer":"transportation_name","minzoom":11,"filter":$NO_FEATURE,
           "layout":{"visibility":"none","symbol-placement":"line","text-field":${roadNameOf(arabic)},"text-font":$font,"symbol-spacing":900,
           "text-size":${if (arabic) 21 else 20},"text-max-angle":30,"text-padding":8,"text-rotation-alignment":"map","text-pitch-alignment":"viewport"},
           "paint":{"text-color":"$color","text-halo-color":"$halo","text-halo-width":2.2}}"""

    /**
     * The destination over everything else (SPEC.md section 11): a plain pin, 40 x 52, in the route's colour with a ring, its tip on the place, a white eye in it, and the place's name
     * at 22 px above it, ignoring collisions, so the name stays on screen wherever the car is.
     */
    private fun dest(route: String, ring: String, font: String, name: String, halo: String): List<String> = listOf(
        """{"id":"dest-pin","type":"symbol","source":"$SRC_DEST",
           "layout":{"icon-image":"$DEST_PIN","icon-anchor":"bottom","icon-offset":[0,8],"icon-allow-overlap":true,"icon-ignore-placement":true,"icon-pitch-alignment":"viewport","icon-rotation-alignment":"viewport",
           "text-field":["coalesce",["get","name"],""],"text-font":$font,"text-size":22,"text-anchor":"bottom","text-offset":[0,-2.5],"text-allow-overlap":true,"text-ignore-placement":true,"text-max-width":14},
           "paint":{"icon-color":"$route","icon-halo-color":"$ring","icon-halo-width":1.6,"text-color":"$name","text-halo-color":"$halo","text-halo-width":2.2}}""",
        """{"id":"dest-eye","type":"symbol","source":"$SRC_DEST",
           "layout":{"icon-image":"$POI_DOT","icon-anchor":"center","icon-offset":[0,-32],"icon-size":1.0,"icon-allow-overlap":true,"icon-ignore-placement":true,"icon-pitch-alignment":"viewport","icon-rotation-alignment":"viewport"},
           "paint":{"icon-color":"#FFFFFF"}}"""
    )

    /**
     * The rows of a search on the map, as symbols so that labels dodge them (SPEC.md section 6.3): the disc of [poiDot] at the size of the
     * mockup's pin, ringed by its halo, and the row's number on it. `resultPin` is the route's colour in both palettes, its ring and number white in both.
     */
    private fun resultPins(bold: String, pin: String): List<String> = listOf(
        """{"id":"result-pin","type":"symbol","source":"$SRC_RESULTS",
           "layout":{"icon-image":"$POI_DOT","icon-size":2.5,"icon-allow-overlap":true,"icon-ignore-placement":true,
             "text-field":["get","n"],"text-font":$bold,"text-size":18,"text-allow-overlap":true,"text-ignore-placement":true},
           "paint":{"icon-color":"$pin","icon-halo-color":"#FFFFFF","icon-halo-width":2.5,"text-color":"#FFFFFF"}}"""
    )

    /**
     * The owner's additions, drawn without icons like the places (icon images once drew black on the unit's tilted
     * map): only circles and words, upright on the screen whichever way the map is turned or tilted.
     *  - A camera (ساهر): a red badge with a soft red glow round it, a white ring (on either theme), and a camera's lens
     *    in the middle (a white disc with a dark pupil), its word under it; it grows with the zoom.
     *  - A traffic signal: a traffic light — a dark capsule with a white outline (circles laid one over the next) and its
     *    three lamps, red over amber over green.
     *  - A bump: an amber dot with its word.
     * Since 1.14 a street's limit is no longer written along it (the owner found the numbers cluttered the map): it shows
     * as the sign in the speed card while driving that street.
     */
    private fun extras(dark: Boolean, halo: String, bold: String): List<String> {
        fun kind(k: String) = """["==",["get","kind"],"$k"]"""
        val ring = if (dark) "#14171B" else "#FFFFFF"
        fun dot(id: String, k: String, minzoom: Double, color: String, radius: String, dy: Double = 0.0, opacity: Double = 1.0, stroke: String = "") =
            """{"id":"extras-$id","type":"circle","source":"$SRC_EXTRAS","minzoom":$minzoom,"filter":${kind(k)},
               "paint":{"circle-color":"$color","circle-radius":$radius,"circle-opacity":$opacity,
               "circle-translate":[0,$dy],"circle-translate-anchor":"viewport"$stroke}}"""
        fun word(id: String, k: String, color: String, minzoom: Double, size: String, dy: Double) =
            """{"id":"extras-$id-name","type":"symbol","source":"$SRC_EXTRAS","minzoom":$minzoom,"filter":${kind(k)},
               "layout":{"text-field":["get","label"],"text-font":$bold,"text-size":$size,"text-anchor":"top","text-offset":[0,$dy],
               "text-allow-overlap":true,"text-ignore-placement":true},
               "paint":{"text-color":"$color","text-halo-color":"$halo","text-halo-width":2.0}}"""
        fun zoomed(vararg stops: Pair<Double, Double>) =
            """["interpolate",["linear"],["zoom"],${stops.joinToString(",") { "${it.first},${it.second}" }}]"""
        // the traffic light: its outline, its body, its lamps (each a circle; overlapping ones make the capsule)
        val body = listOf(-9.0, -4.5, 0.0, 4.5, 9.0)
        // (a white edge in both themes: on the dark map the light's dark body needs it to stand out from the road)
        val outline = body.mapIndexed { i, dy -> dot("signal-edge-$i", "signal", 14.0, "#FFFFFF", "8.6", dy) }
        val case = body.mapIndexed { i, dy -> dot("signal-body-$i", "signal", 14.0, "#1E2228", "7", dy) }
        val lamps = listOf("#FF4D52" to -9.0, "#FFB020" to 0.0, "#34D67F" to 9.0)
            .mapIndexed { i, (c, dy) -> dot("signal-lamp-$i", "signal", 14.0, c, "4.4", dy) }
        val camera = listOf(
            dot("camera-glow", "camera", 11.0, "#E5484D", zoomed(11.0 to 7.0, 14.0 to 13.0, 17.0 to 19.0), opacity = 0.22),
            dot("camera", "camera", 10.0, "#E5484D", zoomed(10.0 to 4.5, 14.0 to 9.5, 17.0 to 13.0),
                stroke = ""","circle-stroke-color":"#FFFFFF","circle-stroke-width":2.5"""),
            dot("camera-lens", "camera", 12.5, "#FFFFFF", zoomed(12.5 to 2.6, 14.0 to 4.2, 17.0 to 5.8)),
            dot("camera-pupil", "camera", 12.5, "#3A0D10", zoomed(12.5 to 1.2, 14.0 to 2.0, 17.0 to 2.8))
        )
        return outline + case + lamps + listOf(
            """{"id":"extras-bump","type":"circle","source":"$SRC_EXTRAS","minzoom":13.5,"filter":${kind("bump")},
               "paint":{"circle-color":"#F5A524","circle-radius":["interpolate",["linear"],["zoom"],13.5,4,17,7.5],
               "circle-stroke-color":"$ring","circle-stroke-width":2}}"""
        ) + camera + listOf(
            word("bump", "bump", if (dark) "#F7BE5C" else "#9A6200", 15.0, "12.5", 0.75),
            word("camera", "camera", if (dark) "#FF8A8E" else "#C9272D", 12.5, zoomed(12.5 to 13.0, 17.0 to 16.0), 1.15)
        )
    }
}
