package cl.campo.rtk.domain

import kotlin.math.abs

/** Triangulación de Delaunay (Bowyer–Watson) sobre coordenadas planas locales. */
object Tin {
    fun delaunay(px: DoubleArray, py: DoubleArray): List<IntArray> {
        val n = px.size
        if (n < 3) return emptyList()
        val minX = px.min(); val maxX = px.max(); val minY = py.min(); val maxY = py.max()
        val d = maxOf(maxX - minX, maxY - minY, 1.0) * 20
        val cx = (minX + maxX) / 2; val cy = (minY + maxY) / 2
        val xs = px + doubleArrayOf(cx - d, cx, cx + d)
        val ys = py + doubleArrayOf(cy - d, cy + d, cy - d)
        var tris = ArrayList<IntArray>()
        tris.add(intArrayOf(n, n + 1, n + 2))
        for (i in 0 until n) {
            val bad = tris.filter { inCircle(xs, ys, it, xs[i], ys[i]) }
            val edges = HashMap<Long, IntArray>()
            for (t in bad) for (k in 0..2) {
                val a = t[k]; val b = t[(k + 1) % 3]
                val key = minOf(a, b).toLong() * 100000 + maxOf(a, b)
                if (edges.remove(key) == null) edges[key] = intArrayOf(a, b)
            }
            val next = ArrayList<IntArray>(tris.filter { it !in bad })
            for (e in edges.values) next.add(intArrayOf(e[0], e[1], i))
            tris = next
        }
        return tris.filter { t -> t.all { it < n } && abs(area2(xs, ys, t)) > 1e-9 }
    }

    private fun area2(x: DoubleArray, y: DoubleArray, t: IntArray) =
        (x[t[1]] - x[t[0]]) * (y[t[2]] - y[t[0]]) - (x[t[2]] - x[t[0]]) * (y[t[1]] - y[t[0]])

    private fun inCircle(x: DoubleArray, y: DoubleArray, t: IntArray, qx: Double, qy: Double): Boolean {
        val ax = x[t[0]] - qx; val ay = y[t[0]] - qy
        val bx = x[t[1]] - qx; val by = y[t[1]] - qy
        val cx = x[t[2]] - qx; val cy = y[t[2]] - qy
        val det = (ax * ax + ay * ay) * (bx * cy - cx * by) -
            (bx * bx + by * by) * (ax * cy - cx * ay) +
            (cx * cx + cy * cy) * (ax * by - bx * ay)
        return if (area2(x, y, t) > 0) det > 0 else det < 0
    }
}
