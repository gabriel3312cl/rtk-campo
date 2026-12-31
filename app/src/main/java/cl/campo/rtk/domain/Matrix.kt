package cl.campo.rtk.domain

import kotlin.math.abs

/** Matriz densa pequeña (fila-mayor). Suficiente para el filtro: estados < 60. */
class Mat(val rows: Int, val cols: Int, val d: DoubleArray = DoubleArray(rows * cols)) {
    operator fun get(i: Int, j: Int): Double = d[i * cols + j]
    operator fun set(i: Int, j: Int, v: Double) { d[i * cols + j] = v }
    fun copy() = Mat(rows, cols, d.copyOf())

    fun t(): Mat {
        val r = Mat(cols, rows)
        for (i in 0 until rows) for (j in 0 until cols) r[j, i] = this[i, j]
        return r
    }

    operator fun times(o: Mat): Mat {
        require(cols == o.rows)
        val r = Mat(rows, o.cols)
        for (i in 0 until rows) for (k in 0 until cols) {
            val a = this[i, k]
            if (a == 0.0) continue
            for (j in 0 until o.cols) r.d[i * o.cols + j] += a * o.d[k * o.cols + j]
        }
        return r
    }

    operator fun plus(o: Mat) = Mat(rows, cols, DoubleArray(d.size) { d[it] + o.d[it] })
    operator fun minus(o: Mat) = Mat(rows, cols, DoubleArray(d.size) { d[it] - o.d[it] })

    fun symmetrize() {
        for (i in 0 until rows) for (j in i + 1 until cols) {
            val m = 0.5 * (this[i, j] + this[j, i]); this[i, j] = m; this[j, i] = m
        }
    }

    /** Inversa por Gauss-Jordan con pivoteo parcial; null si es singular. */
    fun inv(): Mat? {
        require(rows == cols)
        val n = rows
        val a = copy()
        val b = eye(n)
        for (c in 0 until n) {
            var piv = c
            for (r in c + 1 until n) if (abs(a[r, c]) > abs(a[piv, c])) piv = r
            if (abs(a[piv, c]) < 1e-14) return null
            if (piv != c) for (j in 0 until n) {
                var t = a[c, j]; a[c, j] = a[piv, j]; a[piv, j] = t
                t = b[c, j]; b[c, j] = b[piv, j]; b[piv, j] = t
            }
            val pv = a[c, c]
            for (j in 0 until n) { a[c, j] = a[c, j] / pv; b[c, j] = b[c, j] / pv }
            for (r in 0 until n) {
                if (r == c) continue
                val f = a[r, c]
                if (f == 0.0) continue
                for (j in 0 until n) { a[r, j] = a[r, j] - f * a[c, j]; b[r, j] = b[r, j] - f * b[c, j] }
            }
        }
        return b
    }

    companion object {
        fun eye(n: Int): Mat { val m = Mat(n, n); for (i in 0 until n) m[i, i] = 1.0; return m }
    }
}
