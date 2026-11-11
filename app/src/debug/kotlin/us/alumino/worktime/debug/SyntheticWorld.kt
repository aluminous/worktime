package us.alumino.worktime.debug

import us.alumino.worktime.data.SightingRow
import us.alumino.worktime.map.Radio
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * A simulated owner's Wi-Fi life, for benchmarking the map on data shaped like the real
 * thing (dense Seoul: thousands of APs, hundreds of thousands of pairs) without real data.
 *
 * Each place is a 2-D set of APs in metres; places never hear each other, except through
 * stale cached results. Weekday slots 08:00–22:30, three scans a minute apart:
 * - **Home**: an apartment block of [HOME_APS] APs within 60 m, the phone at a few spots;
 *   the owner's dual-band router is the designated "Home".
 * - **Office**: [OFFICE_APS] enterprise APs on a floor plate, each with two radios of
 *   2–4 BSSIDs in one address block (as [us.alumino.worktime.map.ApGroups] expects), plus
 *   [OFFICE_NEIGHBOURS] APs on other floors / buildings; the phone moves between desks
 *   and rooms. Hidden-SSID BSSIDs of the APs nearest the desk are the designated "Work".
 * - **Commute**: one slot each way at a random point of the day's street, walking 80 m
 *   between scans, so consecutive scans overlap and form chains.
 * - **One-off places**: lunch, a client site, an evening out: a new place each time,
 *   heard from one spot for 1–3 slots.
 * - **Hotspots**: phones and buses heard now and then anywhere (the map's singletons).
 *
 * Scans use the log-distance model of [Radio] with per-AP shadowing, per-scan fading
 * shared by the radios of one box plus a little per radio, a soft detection limit around
 * [SENSITIVITY_DBM], the strongest [MAX_RESULTS] kept, and occasionally a few results of
 * the previous place cached for over 30 s.
 *
 * Deterministic: the same preset, seed and start give the same rows.
 */
object SyntheticWorld {

    /**
     * [days] weekdays of data; [streets] distinct commute routes (each day takes one);
     * [oneOffs] the expected one-off visits per day.
     */
    enum class Preset(val days: Int, val streets: Int, val oneOffs: Double) {
        /** Unit tests: every kind of place, a few hundred scans. */
        SMALL(2, 1, 2.0),
        /** Calibrated to the real data after three weeks: ≈ 5.5 k nodes, ≈ 230 k pairs. */
        REAL(20, 2, 3.0),
        /** Growth stress test: ≈ 4× the nodes and pairs of [REAL]. */
        YEAR(80, 8, 3.6),
    }

    /** The rows, ordered by event; [home] and [work] are BSSIDs to designate for those locations. */
    class World(val rows: List<SightingRow>, val home: List<String>, val work: List<String>)

    /** Monday 2026-10-05 00:00 in Seoul (UTC+9): the default first day. */
    const val START_MS = 1_791_126_000_000L

    const val DAY_MS = 86_400_000L
    const val SLOTS_PER_DAY = 30
    const val HOME_APS = 150
    const val OFFICE_APS = 60
    const val OFFICE_NEIGHBOURS = 150
    const val STREET_M = 2_500.0
    /** APs per metre of street (both sides together). */
    const val STREET_DENSITY = 0.4
    const val MAX_RESULTS = 100
    const val SENSITIVITY_DBM = -88.0

    private const val ROLL_OFF_DB = 1.5
    /** Per-scan fading of a physical AP, shared by its radios ... */
    private const val NOISE_DB = 4.0
    /** ... plus each radio's own. */
    private const val RADIO_NOISE_DB = 1.5
    private const val HOTSPOT_P = 0.05
    private const val SHADOW_DB = 5.0
    private const val WALK_M_PER_MIN = 80.0
    private const val STALE_P = 0.1
    /** First slots of possible one-off visits (12:00, 14:30, 19:00, 20:30); each lasts up to three slots. */
    private val VISIT_SLOTS = listOf(8, 13, 22, 25)

    fun generate(preset: Preset, seed: Int = 1, startMs: Long = START_MS): World =
        Sim(preset, Random(seed), startMs).run()

    private class Ap(
        val bssid: String,
        val ssid: String,
        val x: Double,
        val y: Double,
        /** Shadowing and extra loss (walls, floors) in dB, fixed per AP. */
        val gainDb: Double,
        val frequencyMhz: Int,
        val channelWidthMhz: Int,
        /** The physical AP: radios of one box share its per-scan fading. */
        val box: Int,
    )

    private class Place(val aps: List<Ap>, val spots: List<Pair<Double, Double>>)

    private class Sim(val preset: Preset, val rnd: Random, val startMs: Long) {
        val rows = ArrayList<SightingRow>()
        val used = HashSet<String>()
        var eventId = 0L
        var boxes = 0
        /** Where the previous scan was: its results may linger in the OS cache. */
        var previous: Place? = null

        fun gaussian() = sqrt(-2 * ln(1 - rnd.nextDouble())) * cos(2 * PI * rnd.nextDouble())

        fun hex(bits: Int) = rnd.nextInt(1 shl bits)

        /** A fresh address block "aa:bb:cc:dd:ee:f" (the BSSID minus its last nibble). */
        fun block(): String {
            while (true) {
                val b = "%02x:%02x:%02x:%02x:%02x:%x".format(hex(8), hex(8), hex(8), hex(8), hex(8), hex(4))
                if (used.add(b)) return b
            }
        }

        fun band(): Pair<Int, Int> =
            if (rnd.nextDouble() < 0.5) listOf(2412, 2437, 2462)[rnd.nextInt(3)] to 20
            else listOf(5180, 5220, 5500, 5745)[rnd.nextInt(4)] to 80

        /** An ordinary single-BSSID AP. */
        fun ap(ssid: String, x: Double, y: Double, lossDb: Double = 0.0): Ap {
            val (f, w) = band()
            return Ap(block() + "%x".format(hex(4)), ssid, x, y, SHADOW_DB * gaussian() - lossDb, f, w, boxes++)
        }

        fun name(prefix: String) = if (rnd.nextDouble() < 0.15) "" else "$prefix-%04x".format(hex(16))

        /** [n] APs uniformly in a disc of [radius] metres. */
        fun disc(n: Int, radius: Double, prefix: String) = List(n) {
            val r = radius * sqrt(rnd.nextDouble())
            val a = 2 * PI * rnd.nextDouble()
            ap(name(prefix), r * cos(a), r * sin(a))
        }

        val homeRouter: List<Ap>
        val home: Place
        val work: List<String>
        val office: Place
        val streets: List<Place>
        val hotspots: List<Ap>

        init {
            // The owner's router: two radios in one block, a few metres from the sofa.
            val b = block()
            val router = boxes++
            homeRouter = listOf(
                Ap(b + "0", "home-ab12", 2.0, 1.0, 0.0, 2437, 20, router),
                Ap(b + "4", "home-ab12", 2.0, 1.0, -4.0, 5180, 80, router),
            )
            home = Place(
                homeRouter + disc(HOME_APS - 2, 60.0, "home"),
                listOf(0.0 to 0.0, 4.0 to 3.0, -3.0 to 6.0, 7.0 to -2.0),
            )

            // Office: a 10 × 6 grid on an 80 × 40 m plate.
            val ssids = listOf("", "Corp", "Guest", "IoT")
            val radios = ArrayList<Pair<Pair<Double, Double>, List<Ap>>>()
            for (k in 0 until OFFICE_APS) {
                val x = (k % 10) * 8.0 + rnd.nextDouble(-1.0, 1.0)
                val y = (k / 10) * 6.7 + rnd.nextDouble(-1.0, 1.0)
                val shadow = SHADOW_DB * gaussian()
                val ab = block()
                val box = boxes++
                val count = 2 + rnd.nextInt(3)
                val aps = (0 until count).flatMap { s ->
                    listOf(
                        Ap(ab + "%x".format(s), ssids[s], x, y, shadow + gaussian(), listOf(2412, 2437, 2462)[k % 3], 20, box),
                        Ap(ab + "%x".format(8 + s), ssids[s], x, y, shadow - 4 + gaussian(), listOf(5180, 5500, 5745)[k % 3], 80, box),
                    )
                }
                radios += (x to y) to aps
            }
            val neighbours = List(OFFICE_NEIGHBOURS) {
                ap(name("corp"), rnd.nextDouble(-60.0, 140.0), rnd.nextDouble(-50.0, 90.0), lossDb = rnd.nextDouble(6.0, 16.0))
            }
            // Desk first: most office slots are spent there.
            val spots = listOf(30.0 to 15.0, 5.0 to 5.0, 70.0 to 30.0, 50.0 to 3.0, 12.0 to 32.0, 62.0 to 12.0, 40.0 to 25.0, 75.0 to 2.0)
            office = Place(radios.flatMap { it.second } + neighbours, spots)
            val (dx, dy) = spots[0]
            work = radios.sortedBy { hypot(it.first.first - dx, it.first.second - dy) }.take(3)
                .flatMap { r -> r.second.filter { it.ssid.isEmpty() }.map { it.bssid } }

            // Streets: shops on both sides, 5–25 m from the pavement (y = 0).
            streets = List(preset.streets) {
                val n = (STREET_M * STREET_DENSITY).toInt()
                Place(List(n) {
                    val side = if (rnd.nextBoolean()) 1 else -1
                    ap(name("shop"), rnd.nextDouble(0.0, STREET_M), side * rnd.nextDouble(5.0, 25.0))
                }, emptyList())
            }
            hotspots = List(preset.days * 2) { ap(if (rnd.nextBoolean()) "" else "phone-%04x".format(hex(16)), 0.0, 0.0) }
        }

        fun oneOff(): Place {
            val radius = rnd.nextDouble(20.0, 45.0)
            return Place(disc(20 + rnd.nextInt(71), radius, "cafe"), listOf(rnd.nextDouble(-5.0, 5.0) to rnd.nextDouble(-5.0, 5.0)))
        }

        fun scan(place: Place, px: Double, py: Double, slotStartMs: Long, atMs: Long) {
            eventId++
            val heard = ArrayList<Pair<Ap, Int>>()
            val fading = HashMap<Int, Double>()
            for (ap in place.aps) {
                val d = max(hypot(ap.x - px, ap.y - py), 1.0)
                val noise = fading.getOrPut(ap.box) { NOISE_DB * gaussian() } + RADIO_NOISE_DB * gaussian()
                val rssi = Radio.P0_DBM - 10 * Radio.PATH_LOSS_EXPONENT * log10(d) + ap.gainDb + noise
                // Soft limit: results near the sensitivity are only sometimes reported.
                if (rnd.nextDouble() < 1 / (1 + exp(-(rssi - SENSITIVITY_DBM) / ROLL_OFF_DB))) heard += ap to rssi.roundToInt()
            }
            // Now and then a passing phone hotspot or bus: heard anywhere, rarely twice with the same neighbours.
            if (rnd.nextDouble() < HOTSPOT_P) heard += hotspots[rnd.nextInt(hotspots.size)] to -60 - rnd.nextInt(25)
            heard.sortByDescending { it.second }
            for ((ap, rssi) in heard.take(MAX_RESULTS)) {
                rows += SightingRow(eventId, slotStartMs, atMs, "scan", ap.bssid, ap.ssid, rssi, 0, ap.frequencyMhz, ap.channelWidthMhz)
            }
            val last = previous
            if (last != null && last !== place && rnd.nextDouble() < STALE_P) {
                for (ap in last.aps.shuffled(rnd).take(1 + rnd.nextInt(4))) {
                    val age = 35_000L + rnd.nextLong(90_000)
                    rows += SightingRow(eventId, slotStartMs, atMs, "scan", ap.bssid, ap.ssid, -60 - rnd.nextInt(25), age, ap.frequencyMhz, ap.channelWidthMhz)
                }
            }
            previous = place
        }

        /** Three scans a minute apart (pattern −1 / 0 / +1) at the spots [at] gives per scan. */
        fun slot(place: Place, slotStartMs: Long, at: (Int) -> Pair<Double, Double>) {
            for (k in 0 until 3) {
                val (x, y) = at(k)
                scan(place, x, y, slotStartMs, slotStartMs + (k - 1) * 60_000L + rnd.nextLong(5_000))
            }
        }

        fun run(): World {
            for (day in 0 until preset.days) {
                // Weekdays only: Monday-based weeks.
                val dayStart = startMs + (day + 2 * (day / 5)) * DAY_MS
                val street = streets[rnd.nextInt(streets.size)]
                // One place per slot: one-off visits first (lunch, an afternoon site, two in the
                // evening; [Preset.oneOffs] expected per day), the routine fills the rest.
                val plan = arrayOfNulls<Place>(SLOTS_PER_DAY)
                for (first in VISIT_SLOTS) {
                    if (rnd.nextDouble() >= preset.oneOffs / VISIT_SLOTS.size) continue
                    val place = oneOff()
                    for (s in first until first + 1 + rnd.nextInt(3)) plan[s] = place
                }
                for (s in 0 until SLOTS_PER_DAY) {
                    val slotStart = dayStart + 8 * 3_600_000L + s * 1_800_000L
                    val visit = plan[s]
                    when {
                        visit != null -> {
                            val (x, y) = visit.spots[0]
                            slot(visit, slotStart) { x + rnd.nextDouble(-1.0, 1.0) to y + rnd.nextDouble(-1.0, 1.0) }
                        }
                        s == 2 || s == 21 -> {
                            val dir = if (rnd.nextBoolean()) 1 else -1
                            val x0 = rnd.nextDouble(200.0, STREET_M - 200.0)
                            slot(street, slotStart) { k -> x0 + dir * k * WALK_M_PER_MIN to rnd.nextDouble(-2.0, 2.0) }
                        }
                        s in 3..20 -> {
                            // Mostly at the desk.
                            val (x, y) = if (rnd.nextDouble() < 0.5) office.spots[0] else office.spots[rnd.nextInt(office.spots.size)]
                            slot(office, slotStart) { x + rnd.nextDouble(-1.0, 1.0) to y + rnd.nextDouble(-1.0, 1.0) }
                        }
                        else -> {
                            val (x, y) = home.spots[rnd.nextInt(home.spots.size)]
                            slot(home, slotStart) { x + rnd.nextDouble(-0.5, 0.5) to y + rnd.nextDouble(-0.5, 0.5) }
                        }
                    }
                }
            }
            return World(rows, homeRouter.map { it.bssid }, work)
        }
    }
}
