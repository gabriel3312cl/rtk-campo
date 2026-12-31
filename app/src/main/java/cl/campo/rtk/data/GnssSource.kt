package cl.campo.rtk.data

import android.annotation.SuppressLint
import android.content.Context
import android.location.GnssMeasurement
import android.location.GnssMeasurementRequest
import android.location.GnssMeasurementsEvent
import android.location.GnssStatus
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.location.LocationRequest
import cl.campo.rtk.domain.C_LIGHT
import cl.campo.rtk.domain.Epoch
import cl.campo.rtk.domain.SatObs
import java.util.concurrent.Executor

/** Adaptador de mediciones GNSS crudas de Android al modelo del dominio. */
class GnssSource(context: Context, private val executor: Executor) {
    private val lm = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
    var onEpoch: ((Epoch) -> Unit)? = null
    var onLocation: ((Location) -> Unit)? = null
    var onUnsupported: (() -> Unit)? = null

    private val azEl = HashMap<Int, FloatArray>()
    private var fullBias0 = 0L
    private var bias0 = 0.0
    private var hasBias = false
    private var lastDisc = -1
    private var running = false

    private val statusCb = object : GnssStatus.Callback() {
        override fun onSatelliteStatusChanged(status: GnssStatus) {
            for (i in 0 until status.satelliteCount)
                azEl[status.getConstellationType(i) * 1000 + status.getSvid(i)] =
                    floatArrayOf(status.getAzimuthDegrees(i), status.getElevationDegrees(i))
        }
    }

    private val measCb = object : GnssMeasurementsEvent.Callback() {
        override fun onGnssMeasurementsReceived(event: GnssMeasurementsEvent) {
            convert(event)?.let { onEpoch?.invoke(it) }
        }
    }

    private val locCb = LocationListener { onLocation?.invoke(it) }

    @SuppressLint("MissingPermission")
    fun start() {
        if (running) return
        running = true
        hasBias = false
        val req = GnssMeasurementRequest.Builder().setFullTracking(true).build()
        if (!lm.registerGnssMeasurementsCallback(req, executor, measCb)) onUnsupported?.invoke()
        lm.registerGnssStatusCallback(executor, statusCb)
        lm.requestLocationUpdates(LocationManager.GPS_PROVIDER,
            LocationRequest.Builder(1000L).setQuality(LocationRequest.QUALITY_HIGH_ACCURACY).build(), executor, locCb)
    }

    fun stop() {
        if (!running) return
        running = false
        lm.unregisterGnssMeasurementsCallback(measCb)
        lm.unregisterGnssStatusCallback(statusCb)
        lm.removeUpdates(locCb)
    }

    private fun convert(event: GnssMeasurementsEvent): Epoch? {
        val clock = event.clock
        if (!clock.hasFullBiasNanos()) return null
        var forceSlip = false
        val disc = clock.hardwareClockDiscontinuityCount
        // El sesgo se congela para que código y fase compartan el mismo reloj (continuidad de fase).
        if (!hasBias || disc != lastDisc) {
            fullBias0 = clock.fullBiasNanos
            bias0 = if (clock.hasBiasNanos()) clock.biasNanos else 0.0
            hasBias = true; lastDisc = disc; forceSlip = true
        }
        val tRxTrue = clock.timeNanos - clock.fullBiasNanos
        val tRxHw = clock.timeNanos - fullBias0
        val obs = ArrayList<SatObs>(event.measurements.size)
        for (m in event.measurements) {
            val sys = when (m.constellationType) {
                GnssStatus.CONSTELLATION_GPS -> 'G'
                GnssStatus.CONSTELLATION_GALILEO -> 'E'
                GnssStatus.CONSTELLATION_BEIDOU -> 'C'
                else -> continue
            }
            if (sys == 'C' && (m.svid <= 5 || m.svid >= 59)) continue
            val freq = if (m.hasCarrierFrequencyHz()) m.carrierFrequencyHz.toDouble() else 1575.42e6
            val band = (freq / 1e6).toInt()
            val frac = m.timeOffsetNanos - bias0
            val tow = Math.floorMod(tRxHw - (if (sys == 'C') 14_000_000_000L else 0L), WEEK)
            val st = m.state
            val towKnown = st and (GnssMeasurement.STATE_TOW_DECODED or GnssMeasurement.STATE_TOW_KNOWN) != 0
            var prValid = true
            val dNs: Long
            if (towKnown) {
                var d = tow - m.receivedSvTimeNanos
                if (d > WEEK / 2) d -= WEEK
                if (d < -WEEK / 2) d += WEEK
                dNs = d
            } else if (sys == 'E' && st and GnssMeasurement.STATE_GAL_E1C_2ND_CODE_LOCK != 0) {
                dNs = Math.floorMod(Math.floorMod(tow, MS100) - Math.floorMod(m.receivedSvTimeNanos, MS100), MS100)
            } else { dNs = 0; prValid = false }
            val codeLock = st and (GnssMeasurement.STATE_CODE_LOCK or GnssMeasurement.STATE_GAL_E1BC_CODE_LOCK or
                GnssMeasurement.STATE_GAL_E1C_2ND_CODE_LOCK) != 0
            val pr = (dNs + frac) * C_LIGHT * 1e-9
            prValid = prValid && codeLock && m.receivedSvTimeUncertaintyNanos < 500 && pr > 1e6 && pr < 1e8
            if (!prValid) continue
            val a = m.accumulatedDeltaRangeState
            val adrValid = a and GnssMeasurement.ADR_STATE_VALID != 0
            val slip = forceSlip || a and (GnssMeasurement.ADR_STATE_RESET or GnssMeasurement.ADR_STATE_CYCLE_SLIP) != 0
            val halfOk = a and GnssMeasurement.ADR_STATE_HALF_CYCLE_REPORTED == 0 ||
                a and GnssMeasurement.ADR_STATE_HALF_CYCLE_RESOLVED != 0
            var flags = SatObs.F_PR
            if (adrValid) flags = flags or SatObs.F_ADR
            if (slip) flags = flags or SatObs.F_SLIP
            if (halfOk) flags = flags or SatObs.F_HALF
            val ae = azEl[m.constellationType * 1000 + m.svid]
            obs.add(SatObs(sys, m.svid, band, freq, Math.floorMod(tow - dNs, WEEK), pr,
                m.accumulatedDeltaRangeMeters, flags, m.cn0DbHz, m.pseudorangeRateMetersPerSecond,
                ae?.get(0)?.toDouble() ?: Double.NaN, ae?.get(1)?.toDouble() ?: Double.NaN))
        }
        return Epoch(tRxTrue, obs)
    }

    companion object {
        private const val WEEK = 604_800_000_000_000L
        private const val MS100 = 100_000_000L
    }
}
