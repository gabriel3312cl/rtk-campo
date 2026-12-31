package cl.campo.rtk.domain

import kotlin.math.abs
import kotlin.math.min

/**
 * Suavizado del código con Doppler (filtro de Hatch): la pseudodistancia ruidosa se promedia
 * a lo largo del tiempo usando la variación de distancia integrada desde el Doppler.
 * Sirve cuando el receptor no entrega fase portadora.
 */
class DopplerSmoother(private val window: Int = 50) {
    private class St(var ps: Double, var prr: Double, var t: Long, var n: Int)
    private val st = HashMap<String, St>()

    fun reset() = st.clear()
    fun count(key: String): Int = st[key]?.n ?: 1

    fun apply(e: Epoch): Epoch {
        val seen = HashSet<String>()
        val out = e.obs.map { o ->
            if (!o.prValid) return@map o
            seen.add(o.key)
            val s = st[o.key]
            val dt = if (s == null) 0.0 else (e.tRxNanos - s.t) / 1e9
            val pred = if (s == null) 0.0 else s.ps + 0.5 * (s.prr + o.prr) * dt
            if (s == null || dt <= 0.0 || dt > 3.0 || abs(o.pr - pred) > RESET_M) {
                st[o.key] = St(o.pr, o.prr, e.tRxNanos, 1)
                o
            } else {
                s.n = min(s.n + 1, window)
                s.ps = o.pr / s.n + pred * (s.n - 1) / s.n
                s.prr = o.prr; s.t = e.tRxNanos
                SatObs(o.sys, o.prn, o.band, o.freqHz, o.tTxNanos, s.ps, o.adr, o.flags, o.cn0, o.prr, o.az, o.el)
            }
        }
        st.keys.retainAll(seen)
        return Epoch(e.tRxNanos, out)
    }

    companion object { private const val RESET_M = 25.0 }
}
