package us.alumino.worktime.map

import kotlin.math.pow

/**
 * RSSI -> distance with the log-distance path-loss model:
 * r = 10^((P0 − rssi) / (10 · n)). [P0_DBM] and [PATH_LOSS_EXPONENT] are tuning
 * knobs (AP transmit power and walls vary a lot), not measured truths.
 */
object Radio {
    /** Received power at 1 m. */
    const val P0_DBM = -40.0
    /** 2 = free space; 2.5–3.5 is typical indoors. */
    const val PATH_LOSS_EXPONENT = 2.7
    const val MIN_DISTANCE_M = 1.0
    const val MAX_DISTANCE_M = 80.0

    /** Estimated distance (metres) from the phone to an AP heard at [rssi] dBm. */
    fun distanceM(rssi: Int): Double =
        10.0.pow((P0_DBM - rssi) / (10.0 * PATH_LOSS_EXPONENT))
            .coerceIn(MIN_DISTANCE_M, MAX_DISTANCE_M)
}
