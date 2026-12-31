package cl.campo.rtk.domain

import kotlin.math.floor
import kotlin.math.sqrt

/**
 * Estimación entera por mínimos cuadrados (LAMBDA / MLAMBDA, Teunissen 1995; Chang et al. 2005).
 * Devuelve los [m] mejores candidatos enteros y sus residuos cuadráticos, ordenados.
 */
object Lambda {
    class Result(val candidates: Array<DoubleArray>, val s: DoubleArray)

    private fun round(x: Double) = floor(x + 0.5)
    private fun sgn(x: Double) = if (x <= 0.0) -1.0 else 1.0

    fun solve(a: DoubleArray, q: Mat, m: Int = 2): Result? {
        val n = a.size
        if (n == 0) return null
        val l = Mat(n, n); val d = DoubleArray(n)
        if (!ld(n, q, l, d)) return null
        val z = Mat.eye(n)
        reduction(n, l, d, z)
        // zs = Z' a
        val zs = DoubleArray(n) { j -> var s = 0.0; for (k in 0 until n) s += z[k, j] * a[k]; s }
        val zn = Array(m) { DoubleArray(n) }
        val s = DoubleArray(m)
        if (!search(n, m, l, d, zs, zn, s)) return null
        // a = (Z')^-1 z
        val zti = z.t().inv() ?: return null
        val out = Array(m) { c ->
            DoubleArray(n) { i -> var v = 0.0; for (k in 0 until n) v += zti[i, k] * zn[c][k]; round(v) }
        }
        return Result(out, s)
    }

    /** Q = L' diag(D) L */
    private fun ld(n: Int, q: Mat, l: Mat, d: DoubleArray): Boolean {
        val a = q.copy()
        for (i in n - 1 downTo 0) {
            d[i] = a[i, i]
            if (d[i] <= 0.0) return false
            val s = sqrt(d[i])
            for (j in 0..i) l[i, j] = a[i, j] / s
            for (j in 0 until i) for (k in 0..j) a[j, k] = a[j, k] - l[i, k] * l[i, j]
            for (j in 0..i) l[i, j] = l[i, j] / l[i, i]
        }
        return true
    }

    private fun gauss(n: Int, l: Mat, z: Mat, i: Int, j: Int) {
        val mu = round(l[i, j])
        if (mu != 0.0) {
            for (k in i until n) l[k, j] = l[k, j] - mu * l[k, i]
            for (k in 0 until n) z[k, j] = z[k, j] - mu * z[k, i]
        }
    }

    private fun perm(n: Int, l: Mat, d: DoubleArray, j: Int, del: Double, z: Mat) {
        val eta = d[j] / del
        val lam = d[j + 1] * l[j + 1, j] / del
        d[j] = eta * d[j + 1]; d[j + 1] = del
        for (k in 0 until j) {
            val a0 = l[j, k]; val a1 = l[j + 1, k]
            l[j, k] = -l[j + 1, j] * a0 + a1
            l[j + 1, k] = eta * a0 + lam * a1
        }
        l[j + 1, j] = lam
        for (k in j + 2 until n) { val t = l[k, j]; l[k, j] = l[k, j + 1]; l[k, j + 1] = t }
        for (k in 0 until n) { val t = z[k, j]; z[k, j] = z[k, j + 1]; z[k, j + 1] = t }
    }

    private fun reduction(n: Int, l: Mat, d: DoubleArray, z: Mat) {
        var j = n - 2; var k = n - 2
        while (j >= 0) {
            if (j <= k) for (i in j + 1 until n) gauss(n, l, z, i, j)
            val del = d[j] + l[j + 1, j] * l[j + 1, j] * d[j + 1]
            if (del + 1e-6 < d[j + 1]) { perm(n, l, d, j, del, z); k = j; j = n - 2 } else j--
        }
    }

    private fun search(n: Int, m: Int, l: Mat, d: DoubleArray, zs: DoubleArray, zn: Array<DoubleArray>, s: DoubleArray): Boolean {
        var nn = 0; var imax = 0
        var maxDist = 1e99
        val sm = Mat(n, n)
        val dist = DoubleArray(n); val zb = DoubleArray(n); val z = DoubleArray(n); val step = DoubleArray(n)
        var k = n - 1
        dist[k] = 0.0
        zb[k] = zs[k]
        z[k] = round(zb[k]); var y = zb[k] - z[k]; step[k] = sgn(y)
        var c = 0
        while (c < 10000) {
            c++
            val newDist = dist[k] + y * y / d[k]
            if (newDist < maxDist) {
                if (k != 0) {
                    k--
                    dist[k] = newDist
                    for (i in 0..k) sm[k, i] = sm[k + 1, i] + (z[k + 1] - zb[k + 1]) * l[k + 1, i]
                    zb[k] = zs[k] + sm[k, k]
                    z[k] = round(zb[k]); y = zb[k] - z[k]; step[k] = sgn(y)
                } else {
                    if (nn < m) {
                        if (nn == 0 || newDist > s[imax]) imax = nn
                        for (i in 0 until n) zn[nn][i] = z[i]
                        s[nn++] = newDist
                    } else {
                        if (newDist < s[imax]) {
                            for (i in 0 until n) zn[imax][i] = z[i]
                            s[imax] = newDist
                            imax = 0
                            for (i in 0 until m) if (s[imax] < s[i]) imax = i
                        }
                        maxDist = s[imax]
                    }
                    z[0] += step[0]; y = zb[0] - z[0]; step[0] = -step[0] - sgn(step[0])
                }
            } else {
                if (k == n - 1) break
                k++
                z[k] += step[k]; y = zb[k] - z[k]; step[k] = -step[k] - sgn(step[k])
            }
        }
        if (nn < m) return false
        for (i in 0 until m - 1) for (j in i + 1 until m) {
            if (s[i] < s[j]) continue
            val t = s[i]; s[i] = s[j]; s[j] = t
            val tz = zn[i]; zn[i] = zn[j]; zn[j] = tz
        }
        return c < 10000
    }
}
