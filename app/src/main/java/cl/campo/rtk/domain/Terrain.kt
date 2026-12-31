package cl.campo.rtk.domain

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow

/** Superficie y curvas de nivel derivadas de los puntos; la usan el KMZ y el mapa. */
object Terrain {
    class Contour(val level: Double, val t: Double, val segments: List<DoubleArray>) // lon1, lat1, lon2, lat2

    fun triangles(points: List<SurveyPoint>): List<IntArray> =
        Tin.delaunay(DoubleArray(points.size) { points[it].e }, DoubleArray(points.size) { points[it].n })

    /** Color de azul (bajo) a rojo (alto): componentes r, g, b en 0..255. */
    fun rgb(t: Double): IntArray {
        val x = t.coerceIn(0.0, 1.0)
        val r: Double; val g: Double; val b: Double
        when {
            x < 0.33 -> { val k = x / 0.33; r = 0.0; g = k; b = 1 - k }
            x < 0.66 -> { val k = (x - 0.33) / 0.33; r = k; g = 1.0; b = 0.0 }
            else -> { val k = (x - 0.66) / 0.34; r = 1.0; g = 1 - k; b = 0.0 }
        }
        return intArrayOf((r * 255).toInt(), (g * 255).toInt(), (b * 255).toInt())
    }

    fun contourInterval(range: Double): Double {
        if (range <= 0) return 1.0
        val raw = range / 8
        val mag = 10.0.pow(floor(log10(raw)))
        val n = raw / mag
        return (if (n < 1.5) 1.0 else if (n < 3.5) 2.0 else if (n < 7.5) 5.0 else 10.0) * mag
    }

    fun contours(points: List<SurveyPoint>, tris: List<IntArray>, cotaBase: Double): List<Contour> {
        if (points.isEmpty() || tris.isEmpty()) return emptyList()
        val minU = points.minOf { it.u }; val maxU = points.maxOf { it.u }
        val range = maxU - minU
        if (range <= 0) return emptyList()
        val step = contourInterval(range)
        val out = ArrayList<Contour>()
        var level = ceil((cotaBase + minU) / step) * step
        while (level <= cotaBase + maxU + 1e-9) {
            val u = level - cotaBase
            val segs = ArrayList<DoubleArray>()
            for (t in tris) {
                val cut = ArrayList<DoubleArray>()
                for (k in 0..2) {
                    val a = points[t[k]]; val b = points[t[(k + 1) % 3]]
                    if ((a.u - u) * (b.u - u) < 0 || (a.u == u && b.u != u)) {
                        val w = (u - a.u) / (b.u - a.u)
                        cut.add(doubleArrayOf(a.lon + w * (b.lon - a.lon), a.lat + w * (b.lat - a.lat)))
                    }
                }
                if (cut.size >= 2) segs.add(doubleArrayOf(cut[0][0], cut[0][1], cut[1][0], cut[1][1]))
            }
            if (segs.isNotEmpty()) out.add(Contour(level, (u - minU) / range, segs))
            level += step
        }
        return out
    }
}
