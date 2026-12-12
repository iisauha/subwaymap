package com.isaiah.kewtransit

import com.google.transit.realtime.GtfsRealtime.FeedMessage
import com.google.transit.realtime.GtfsRealtime.TripUpdate
import java.net.HttpURLConnection
import java.net.URL

/**
 * One upcoming arrival.
 * [id] is the trip ID, used to animate a row smoothly as it moves up the list.
 * [detail] is an optional second line (LIRR branch).
 */
data class Arrival(
    val id: String,
    val route: String,
    val destination: String,
    val epochSec: Long,
    val detail: String = "",
)

/**
 * All MTA-specific knowledge lives here: which feeds, which stop IDs,
 * which routes. None of these feeds need an API key.
 */
object Transit {
    // ── Subway (demo): Jay St–MetroTech, northbound A/C/F toward Manhattan.
    private const val SUBWAY_STOP = "A41N"
    private val SUBWAY_FEEDS = listOf(
        "https://api-endpoint.mta.info/Dataservice/mtagtfsfeeds/nyct%2Fgtfs-ace",  // A, C
        "https://api-endpoint.mta.info/Dataservice/mtagtfsfeeds/nyct%2Fgtfs-bdfm", // F
    )
    private val SUBWAY_DEST = mapOf("A" to "Inwood–207 St", "C" to "168 St", "F" to "Jamaica–179 St")

    // ── Bus (demo): Fulton St / Hoyt St, eastbound out of Downtown Brooklyn.
    private const val BUS_STOP = "307491"
    private const val BUS_FEED = "https://gtfsrt.prod.obanyc.com/tripUpdates"
    private val BUS_DEST = mapOf(
        "B25" to "Broadway Junction",
        "B26" to "Ridgewood",
        "B38" to "Ridgewood",
        "B52" to "Ridgewood",
    )

    // ── LIRR (demo): Woodside station. Westbound trains end at Penn Station or Grand Central Madison;
    // the last stop listed in each live trip tells us which.
    private const val LIRR_STOP = "214"
    private const val LIRR_FEED = "https://api-endpoint.mta.info/Dataservice/mtagtfsfeeds/lirr%2Fgtfs-lirr"
    const val PENN = "237"
    const val GCT = "349"
    val LIRR_TERMINAL = mapOf(PENN to "Penn Station", GCT to "Grand Central")
    val LIRR_BRANCH = mapOf(
        "1" to "Babylon", "2" to "Hempstead", "3" to "Oyster Bay", "4" to "Ronkonkoma",
        "5" to "Montauk", "6" to "Long Beach", "7" to "Far Rockaway", "8" to "West Hempstead",
        "9" to "Port Washington", "10" to "Port Jefferson", "11" to "Belmont Park",
        "12" to "City Terminal", "13" to "Greenport",
    )

    fun fetchSubway(): List<Arrival> = SUBWAY_FEEDS.flatMap { url ->
        stopArrivals(download(url), SUBWAY_STOP) { route ->
            // Express variants show up as e.g. "FX"; treat them as the base line.
            val base = route.removeSuffix("X")
            if (base in SUBWAY_DEST) base else null
        }
    }.map { it.copy(destination = SUBWAY_DEST.getValue(it.route)) }.sortedBy { it.epochSec }

    fun fetchBus(): List<Arrival> =
        stopArrivals(download(BUS_FEED), BUS_STOP) { route ->
            // Bus feed may prefix IDs with an agency, e.g. "MTA NYCT_Q45".
            val r = route.substringAfterLast('_')
            if (r in BUS_DEST) r else null
        }.map { it.copy(destination = BUS_DEST.getValue(it.route)) }.sortedBy { it.epochSec }

    fun fetchLirr(): List<Arrival> {
        val feed = FeedMessage.parseFrom(download(LIRR_FEED))
        val out = ArrayList<Arrival>()
        for (e in feed.entityList) {
            if (!e.hasTripUpdate()) continue
            val tu = e.tripUpdate
            val stops = tu.stopTimeUpdateList
            val here = stops.indexOfFirst { it.stopId == LIRR_STOP }
            if (here < 0 || here == stops.lastIndex) continue
            val terminal = stops.last().stopId
            val dest = LIRR_TERMINAL[terminal] ?: continue // only Manhattan-bound trains
            val t = timeOf(stops[here], preferDeparture = true) ?: continue
            val route = tu.trip.routeId
            out += Arrival(
                id = tripKey(tu, e.id),
                route = terminal, // colour + badge come from the terminal
                destination = dest,
                epochSec = t,
                detail = LIRR_BRANCH[route]?.let { "$it Branch" } ?: "",
            )
        }
        return out.sortedBy { it.epochSec }
    }

    private inline fun stopArrivals(
        bytes: ByteArray,
        stopId: String,
        routeFilter: (String) -> String?,
    ): List<Arrival> {
        val feed = FeedMessage.parseFrom(bytes)
        val out = ArrayList<Arrival>()
        for (e in feed.entityList) {
            if (!e.hasTripUpdate()) continue
            val tu = e.tripUpdate
            val route = routeFilter(tu.trip.routeId) ?: continue
            for (stu in tu.stopTimeUpdateList) {
                if (stu.stopId.substringAfterLast('_') != stopId) continue
                val t = timeOf(stu, preferDeparture = false) ?: continue
                out += Arrival(tripKey(tu, e.id), route, "", t)
            }
        }
        return out
    }

    private fun timeOf(stu: TripUpdate.StopTimeUpdate, preferDeparture: Boolean): Long? {
        val arr = if (stu.hasArrival() && stu.arrival.time > 0) stu.arrival.time else null
        val dep = if (stu.hasDeparture() && stu.departure.time > 0) stu.departure.time else null
        return if (preferDeparture) dep ?: arr else arr ?: dep
    }

    private fun tripKey(tu: TripUpdate, entityId: String) =
        tu.trip.tripId.ifEmpty { entityId }

    private fun download(url: String): ByteArray {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 10_000
        c.readTimeout = 20_000
        c.setRequestProperty("User-Agent", "KewTransitDisplay/1.0")
        try {
            if (c.responseCode != 200) throw RuntimeException("HTTP ${c.responseCode}")
            return c.inputStream.use { it.readBytes() }
        } finally {
            c.disconnect()
        }
    }
}
