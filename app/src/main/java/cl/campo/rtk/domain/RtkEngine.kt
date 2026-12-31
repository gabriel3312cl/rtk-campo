package cl.campo.rtk.domain

import kotlin.math.*

/**
 * Motor RTK de línea base corta: dobles diferencias de código y fase, filtro de Kalman
 * (solución flotante) y resolución entera LAMBDA (solución fija).
 *
 * Estado: línea base ECEF (3) + una ambigüedad de simple diferencia (ciclos) por satélite/señal.
 * Geometría: efemérides de difusión si hay; si no, azimut/elevación del receptor (aproximado, sin fijo).
 */
class RtkEngine(
    private val elMaskDeg: Double = 12.0,
    private val ratioThreshold: Double = 3.0,
    private val maxAgeSec: Double = 10.0,
    // Apagado por defecto: con mediciones reales de los teléfonos (bajo techo, 26-12-2026) empeoró la cota.
    private val dopplerSmoothing: Boolean = false,
    smoothingWindow: Int = 50,
) {
    private class Sd(
        val key: String, val group: String, val sat: String, val lambda: Double, val el: Double,
        val y: Double, val codeOk: Boolean, val varP: Double,
        val z: Double, val phaseOk: Boolean, val varL: Double,
        val slip: Boolean, val halfOk: Boolean,
        val h0: Double, val g: DoubleArray,
    )

    private class Row(
        val v: Double, val hb: DoubleArray, val iPlus: Int, val iMinus: Int, val coef: Double,
        val varOwn: Double, val varRef: Double, val grp: String, val key: String, val refKey: String,
    )

    private val ambKeys = ArrayList<String>()
    private var x = DoubleArray(3)
    private var p = Mat(3, 3)
    private var initialized = false
    private var lastT = 0L
    private var mode: GeomMode? = null
    private val lock = HashMap<String, Int>()
    private var base: Epoch? = null
    private var prevBase: Epoch? = null
    private val pendingBaseSlip = HashSet<String>()
    private var fixStreak = 0
    private val baseSm = DopplerSmoother(smoothingWindow)
    private val roverSm = DopplerSmoother(smoothingWindow)

    fun reset() {
        baseSm.reset(); roverSm.reset()
        ambKeys.clear(); x = DoubleArray(3); p = Mat(3, 3); initialized = false
        lock.clear(); pendingBaseSlip.clear(); fixStreak = 0; base = null; prevBase = null; mode = null
    }

    /** Debe llamarse con cada época de la base, en orden, para no perder saltos de ciclo. */
    fun onBaseEpoch(raw: Epoch) {
        val e = if (dopplerSmoothing) baseSm.apply(raw) else raw
        val now = HashSet<String>()
        for (o in e.obs) { now.add(o.key); if (o.slip || !o.adrValid) pendingBaseSlip.add(o.key) }
        base?.obs?.forEach { if (it.key !in now) pendingBaseSlip.add(it.key) }
        prevBase = base
        base = e
    }

    fun process(rawRover: Epoch, basePos: DoubleArray, eph: EphStore?, approxRover: DoubleArray? = null): Solution? {
        val rover = if (dopplerSmoothing) roverSm.apply(rawRover) else rawRover
        val b = base ?: return null
        val age = (rover.tRxNanos - b.tRxNanos) / 1e9
        if (abs(age) > maxAgeSec) return null
        val lla = Geo.ecefToLla(basePos)

        if (!initialized) {
            x = DoubleArray(3)
            p = Mat(3, 3)
            val s0 = if (approxRover != null) {
                for (i in 0..2) x[i] = approxRover[i] - basePos[i]
                if (sqrt(x[0] * x[0] + x[1] * x[1] + x[2] * x[2]) > 20000.0) x = DoubleArray(3)
                50.0
            } else 1000.0
            for (i in 0..2) p[i, i] = s0 * s0
            ambKeys.clear(); lock.clear()
        } else {
            val dt = ((rover.tRxNanos - lastT) / 1e9).coerceIn(0.0, 10.0)
            for (i in 0..2) p[i, i] = p[i, i] + PROCESS_Q * dt
            for (i in 3 until x.size) p[i, i] = p[i, i] + 1e-8 * dt
        }
        lastT = rover.tRxNanos

        val b0 = doubleArrayOf(x[0], x[1], x[2])
        var sds = if (eph != null) buildEph(rover, b, basePos, lla, b0, eph) else emptyList()
        var newMode = GeomMode.EPH
        if (sds.filter { it.codeOk }.map { it.sat }.toSet().size < 5) {
            if (abs(age) > 3.0) return null
            sds = buildAzEl(rover, b, lla, b0, age)
            newMode = GeomMode.AZEL
        }
        pendingBaseSlip.clear()
        if (mode != null && mode != newMode) dropAllAmbiguities()
        mode = newMode

        fun pred(s: Sd) = s.h0 + s.g[0] * (x[0] - b0[0]) + s.g[1] * (x[1] - b0[1]) + s.g[2] * (x[2] - b0[2])

        // 1) Actualización con código
        val sigB = sqrt(p[0, 0] + p[1, 1] + p[2, 2])
        val gate = if (sigB < 10.0) 30.0 else 1e9
        val codeRows = ArrayList<Row>()
        val usedSats = HashSet<String>()
        for ((grp, list) in sds.filter { it.codeOk }.groupBy { it.group }) {
            if (list.size < 2) continue
            val ref = list.maxByOrNull { it.el }!!
            for (s in list) {
                if (s === ref) continue
                val v = (s.y - ref.y) - (pred(s) - pred(ref))
                if (abs(v) > gate) continue
                codeRows.add(Row(v, diff(s.g, ref.g), -1, -1, 0.0, s.varP, ref.varP, "P$grp", s.key, ref.key))
                usedSats.add(s.sat); usedSats.add(ref.sat)
            }
        }
        if (codeRows.size >= 3 || initialized) update(codeRows)
        if (codeRows.size < 3 && !initialized) return null
        initialized = true

        // 2) Gestión de ambigüedades
        val byKey = sds.associateBy { it.key }
        val drop = ambKeys.filter { k -> val s = byKey[k]; s == null || !s.phaseOk || s.slip }
        removeAmbiguities(drop)
        lock.keys.retainAll(ambKeys.toSet())
        initAmbiguities(sds, ::pred)

        // 3) Actualización con fase (con una pasada de detección de saltos no señalados)
        var phaseRows = buildPhaseRows(sds, ::pred)
        val bad = phaseRows.filter { r ->
            val s = rowVar(r)
            (lock[r.key] ?: 0) > 0 && r.v * r.v > 25.0 * s && abs(r.v) > 0.05
        }.map { it.key }
        if (bad.isNotEmpty()) {
            removeAmbiguities(bad)
            bad.forEach { lock.remove(it) }
            initAmbiguities(sds, ::pred)
            phaseRows = buildPhaseRows(sds, ::pred)
        }
        update(phaseRows)
        for (k in ambKeys) lock[k] = (lock[k] ?: 0) + 1

        // 4) Resolución entera
        var bSol = doubleArrayOf(x[0], x[1], x[2])
        var pSol = Mat(3, 3).also { for (i in 0..2) for (j in 0..2) it[i, j] = p[i, j] }
        var ratio = 0.0
        var fixed = false
        if (newMode == GeomMode.EPH) {
            val f = tryFix(phaseRows, byKey)
            if (f != null) {
                ratio = f.ratio
                if (f.ratio >= ratioThreshold) {
                    fixStreak++
                    if (fixStreak >= FIX_STREAK) { fixed = true; bSol = f.b; pSol = f.p }
                } else fixStreak = 0
            } else fixStreak = 0
        } else fixStreak = 0

        val status = when {
            fixed -> FixStatus.FIX
            phaseRows.size >= 4 -> FixStatus.FLOAT
            codeRows.size >= 3 -> FixStatus.DGPS
            else -> return null
        }
        val enu = Geo.ecefToEnu(bSol, lla[0], lla[1])
        val r = Geo.enuRows(lla[0], lla[1])
        val sig = DoubleArray(3) { k ->
            var s = 0.0
            for (i in 0..2) for (j in 0..2) s += r[k][i] * pSol[i, j] * r[k][j]
            sqrt(max(s, 0.0))
        }
        val pos = Geo.ecefToLla(doubleArrayOf(basePos[0] + bSol[0], basePos[1] + bSol[1], basePos[2] + bSol[2]))
        return Solution(status, enu, sig, usedSats.size, phaseRows.size, ratio, age, newMode, pos[0], pos[1], pos[2])
    }

    // ---- construcción de simples diferencias ----

    private fun weights(o: SatObs, bo: SatObs, el: Double): DoubleArray {
        val cn0 = min(o.cn0, bo.cn0)
        val f = 10.0.pow((35.0 - cn0) / 20.0).coerceIn(0.5, 4.0)
        val sinEl = max(sin(Math.toRadians(el)), 0.17)
        val sp = (if (o.band < 1300) 1.5 else 3.0) * f
        val sl = 0.004 * f / sinEl
        // Con suavizado Doppler el ruido de código baja con el número de épocas acumuladas,
        // y se suma la deriva del Doppler integrado.
        val nR = if (dopplerSmoothing) roverSm.count(o.key) else 1
        val nB = if (dopplerSmoothing) baseSm.count(o.key) else 1
        val varP = sp * sp * (1.0 / nR + 1.0 / nB) + 0.0075 * (nR + nB - 2)
        return doubleArrayOf(varP, sl, cn0)
    }

    private fun buildEph(rover: Epoch, b: Epoch, basePos: DoubleArray, lla: DoubleArray, b0: DoubleArray, eph: EphStore): List<Sd> {
        val baseMap = b.obs.associateBy { it.key }
        val xr = doubleArrayOf(basePos[0] + b0[0], basePos[1] + b0[1], basePos[2] + b0[2])
        val out = ArrayList<Sd>()
        for (o in rover.obs) {
            val bo = baseMap[o.key] ?: continue
            val e = eph.select(o.sys, o.prn, o.tTxNanos * 1e-9) ?: continue
            val sR = e.compute(o.tTxNanos * 1e-9)
            val sB = e.compute(bo.tTxNanos * 1e-9)
            val rhoR = range(xr, sR); val rhoB = range(basePos, sB)
            val d = doubleArrayOf(xr[0] - sR.x, xr[1] - sR.y, xr[2] - sR.z)
            val nd = sqrt(d[0] * d[0] + d[1] * d[1] + d[2] * d[2])
            val g = doubleArrayOf(d[0] / nd, d[1] / nd, d[2] / nd)
            val enu = Geo.ecefToEnu(doubleArrayOf(sB.x - basePos[0], sB.y - basePos[1], sB.z - basePos[2]), lla[0], lla[1])
            val el = Math.toDegrees(atan2(enu[2], hypot(enu[0], enu[1])))
            if (el < elMaskDeg) continue
            val w = weights(o, bo, el)
            out.add(Sd(o.key, o.group, "${o.sys}${o.prn}", o.lambda, el,
                o.pr - bo.pr, o.prValid && bo.prValid && w[2] >= 18.0, w[0],
                o.adr - bo.adr, o.adrValid && bo.adrValid && w[2] >= 22.0, 2 * w[1] * w[1],
                o.slip || o.key in pendingBaseSlip, o.halfOk && bo.halfOk,
                rhoR - rhoB - C_LIGHT * (sR.clk - sB.clk), g))
        }
        return out
    }

    private fun buildAzEl(rover: Epoch, b: Epoch, lla: DoubleArray, b0: DoubleArray, dt: Double): List<Sd> {
        val baseMap = b.obs.associateBy { it.key }
        val prevMap = prevBase?.obs?.associateBy { it.key }
        val dtPrev = prevBase?.let { (b.tRxNanos - it.tRxNanos) / 1e9 } ?: 0.0
        val bl = sqrt(b0[0] * b0[0] + b0[1] * b0[1] + b0[2] * b0[2])
        val out = ArrayList<Sd>()
        for (o in rover.obs) {
            val bo = baseMap[o.key] ?: continue
            val az = if (o.az.isNaN()) bo.az else o.az
            val el = if (o.el.isNaN()) bo.el else o.el
            if (az.isNaN() || el.isNaN() || el < elMaskDeg) continue
            val a = Math.toRadians(az); val e = Math.toRadians(el)
            val los = Geo.enuToEcef(doubleArrayOf(sin(a) * cos(e), cos(a) * cos(e), sin(e)), lla[0], lla[1])
            val g = doubleArrayOf(-los[0], -los[1], -los[2])
            // Lleva la medición de la base al instante del rover con la tasa de la propia fase
            val po = prevMap?.get(o.key)
            val rate = if (po != null && po.adrValid && bo.adrValid && !bo.slip && dtPrev in 0.2..3.0)
                (bo.adr - po.adr) / dtPrev else bo.prr
            val w = weights(o, bo, el)
            val sl = w[1] + 0.03 + 0.005 * bl + 0.1 * abs(dt)
            out.add(Sd(o.key, o.group, "${o.sys}${o.prn}", o.lambda, el,
                o.pr - (bo.pr + rate * dt), o.prValid && bo.prValid && w[2] >= 18.0, w[0],
                o.adr - (bo.adr + rate * dt), o.adrValid && bo.adrValid && w[2] >= 22.0, 2 * sl * sl,
                o.slip || o.key in pendingBaseSlip, o.halfOk && bo.halfOk,
                g[0] * b0[0] + g[1] * b0[1] + g[2] * b0[2], g))
        }
        return out
    }

    /** Distancia geométrica con corrección de Sagnac. */
    private fun range(r: DoubleArray, s: SatState): Double {
        val dx = r[0] - s.x; val dy = r[1] - s.y; val dz = r[2] - s.z
        return sqrt(dx * dx + dy * dy + dz * dz) + OMGE * (s.x * r[1] - s.y * r[0]) / C_LIGHT
    }

    private fun diff(a: DoubleArray, b: DoubleArray) = doubleArrayOf(a[0] - b[0], a[1] - b[1], a[2] - b[2])

    // ---- ambigüedades ----

    private fun dropAllAmbiguities() { removeAmbiguities(ambKeys.toList()); lock.clear(); fixStreak = 0 }

    private fun removeAmbiguities(keys: Collection<String>) {
        if (keys.isEmpty()) return
        val rm = keys.toSet()
        val keep = ArrayList<Int>()
        for (i in 0..2) keep.add(i)
        val newKeys = ArrayList<String>()
        for ((i, k) in ambKeys.withIndex()) if (k !in rm) { keep.add(3 + i); newKeys.add(k) }
        val n = keep.size
        val nx = DoubleArray(n) { x[keep[it]] }
        val np = Mat(n, n)
        for (i in 0 until n) for (j in 0 until n) np[i, j] = p[keep[i], keep[j]]
        x = nx; p = np
        ambKeys.clear(); ambKeys.addAll(newKeys)
        fixStreak = 0
    }

    private fun addAmbiguity(key: String, value: Double, variance: Double) {
        val n = x.size
        val np = Mat(n + 1, n + 1)
        for (i in 0 until n) for (j in 0 until n) np[i, j] = p[i, j]
        np[n, n] = variance
        x = x.copyOf(n + 1).also { it[n] = value }
        p = np
        ambKeys.add(key)
        lock[key] = 0
    }

    private fun initAmbiguities(sds: List<Sd>, pred: (Sd) -> Double) {
        val varB = p[0, 0] + p[1, 1] + p[2, 2]
        for ((_, list) in sds.filter { it.phaseOk }.groupBy { it.group }) {
            val sorted = list.sortedByDescending { it.el }
            for (s in sorted) {
                if (ambKeys.contains(s.key)) continue
                val offs = sorted.mapNotNull { j ->
                    val idx = ambKeys.indexOf(j.key)
                    if (idx < 0) null else j.z - pred(j) - j.lambda * x[3 + idx]
                }.sorted()
                val n0 = if (offs.isNotEmpty()) (s.z - pred(s) - offs[offs.size / 2]) / s.lambda
                else if (s.codeOk) (s.z - s.y) / s.lambda else 0.0
                addAmbiguity(s.key, n0, (varB + 0.25) / (s.lambda * s.lambda))
            }
        }
    }

    private fun buildPhaseRows(sds: List<Sd>, pred: (Sd) -> Double): List<Row> {
        val rows = ArrayList<Row>()
        for ((grp, list) in sds.filter { it.phaseOk && ambKeys.contains(it.key) }.groupBy { it.group }) {
            if (list.size < 2) continue
            val ref = list.maxWithOrNull(compareBy<Sd> { min(lock[it.key] ?: 0, 5) }.thenBy { it.el })!!
            val ir = 3 + ambKeys.indexOf(ref.key)
            for (s in list) {
                if (s === ref) continue
                val i = 3 + ambKeys.indexOf(s.key)
                val v = (s.z - ref.z) - (pred(s) - pred(ref)) - s.lambda * (x[i] - x[ir])
                rows.add(Row(v, diff(s.g, ref.g), i, ir, s.lambda, s.varL, ref.varL, "L$grp", s.key, ref.key))
            }
        }
        return rows
    }

    private fun rowVar(r: Row): Double {
        val n = x.size
        val h = DoubleArray(n)
        for (k in 0..2) h[k] = r.hb[k]
        if (r.iPlus >= 0) { h[r.iPlus] = r.coef; h[r.iMinus] = -r.coef }
        var s = r.varOwn + r.varRef
        for (i in 0 until n) { if (h[i] == 0.0) continue; for (j in 0 until n) s += h[i] * p[i, j] * h[j] }
        return s
    }

    private fun update(rows: List<Row>) {
        val m = rows.size
        if (m == 0) return
        val n = x.size
        val h = Mat(m, n); val r = Mat(m, m); val v = Mat(m, 1)
        for ((i, row) in rows.withIndex()) {
            for (k in 0..2) h[i, k] = row.hb[k]
            if (row.iPlus >= 0) { h[i, row.iPlus] = row.coef; h[i, row.iMinus] = -row.coef }
            v[i, 0] = row.v
            for ((j, o) in rows.withIndex()) {
                if (i == j) r[i, j] = row.varOwn + row.varRef
                else if (o.grp == row.grp) r[i, j] = row.varRef
            }
        }
        val pht = p * h.t()
        val si = (h * pht + r).inv() ?: return
        val k = pht * si
        val dx = k * v
        for (i in 0 until n) x[i] += dx[i, 0]
        p = (Mat.eye(n) - k * h) * p
        p.symmetrize()
    }

    private class FixResult(val b: DoubleArray, val p: Mat, val ratio: Double)

    private fun tryFix(rows: List<Row>, byKey: Map<String, Sd>): FixResult? {
        val cand = rows.filter { r ->
            (lock[r.key] ?: 0) >= MIN_LOCK && (lock[r.refKey] ?: 0) >= MIN_LOCK &&
                byKey[r.key]?.halfOk == true && byKey[r.refKey]?.halfOk == true &&
                (byKey[r.key]?.el ?: 0.0) >= 15.0
        }.sortedByDescending { byKey[it.key]?.el ?: 0.0 }.take(24)
        val nd = cand.size
        if (nd < 4) return null
        val n = x.size
        val d = Mat(nd, n)
        for ((i, r) in cand.withIndex()) { d[i, r.iPlus] = 1.0; d[i, r.iMinus] = -1.0 }
        val a = DoubleArray(nd) { x[cand[it].iPlus] - x[cand[it].iMinus] }
        val pdt = p * d.t()
        val qdd = d * pdt
        qdd.symmetrize()
        val res = Lambda.solve(a, qdd, 2) ?: return null
        if (res.s[0] <= 0.0) return null
        val qi = qdd.inv() ?: return null
        val qb = Mat(3, nd)
        for (i in 0..2) for (j in 0 until nd) qb[i, j] = pdt[i, j]
        val gain = qb * qi
        val da = Mat(nd, 1)
        for (i in 0 until nd) da[i, 0] = a[i] - res.candidates[0][i]
        val corr = gain * da
        val bFix = DoubleArray(3) { x[it] - corr[it, 0] }
        val pbb = Mat(3, 3)
        for (i in 0..2) for (j in 0..2) pbb[i, j] = p[i, j]
        val pFix = pbb - gain * qb.t()
        return FixResult(bFix, pFix, res.s[1] / res.s[0])
    }

    companion object {
        private const val OMGE = 7.2921151467e-5
        private const val PROCESS_Q = 1.0   // m²/s: rover a pie
        private const val MIN_LOCK = 5
        private const val FIX_STREAK = 5
    }
}
