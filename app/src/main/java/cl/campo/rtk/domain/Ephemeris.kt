package cl.campo.rtk.domain

import java.io.BufferedReader
import java.time.LocalDate
import kotlin.math.*

const val C_LIGHT = 299792458.0
private const val WEEK_S = 604800.0

internal fun wrapWeek(t: Double): Double {
    var x = t
    while (x > WEEK_S / 2) x -= WEEK_S
    while (x < -WEEK_S / 2) x += WEEK_S
    return x
}

class SatState(val x: Double, val y: Double, val z: Double, val clk: Double)

/** Efemérides keplerianas de difusión (GPS, Galileo, BeiDou MEO/IGSO). Tiempos en segundos de semana del sistema. */
class Eph(
    val sys: Char, val prn: Int, val tocSow: Double,
    val af0: Double, val af1: Double, val af2: Double,
    val crs: Double, val deltaN: Double, val m0: Double,
    val cuc: Double, val e: Double, val cus: Double, val sqrtA: Double,
    val toe: Double, val cic: Double, val omega0: Double, val cis: Double,
    val i0: Double, val crc: Double, val omega: Double, val omegaDot: Double,
    val idot: Double, val health: Double,
) {
    /** Posición ECEF y error de reloj del satélite para el instante de emisión [tTxSow] (reloj del satélite). */
    fun compute(tTxSow: Double): SatState {
        val mu = if (sys == 'G') 3.986005e14 else 3.986004418e14
        val omge = if (sys == 'C') 7.292115e-5 else 7.2921151467e-5
        val a = sqrtA * sqrtA
        val dtc = wrapWeek(tTxSow - tocSow)
        val clk0 = af0 + af1 * dtc + af2 * dtc * dtc
        val tk = wrapWeek(tTxSow - clk0 - toe)
        val n = sqrt(mu / (a * a * a)) + deltaN
        val m = m0 + n * tk
        var ek = m
        repeat(15) { ek -= (ek - e * sin(ek) - m) / (1 - e * cos(ek)) }
        val v = atan2(sqrt(1 - e * e) * sin(ek), cos(ek) - e)
        val phi = v + omega
        val s2 = sin(2 * phi); val c2 = cos(2 * phi)
        val u = phi + cus * s2 + cuc * c2
        val r = a * (1 - e * cos(ek)) + crs * s2 + crc * c2
        val i = i0 + idot * tk + cis * s2 + cic * c2
        val xp = r * cos(u); val yp = r * sin(u)
        val om = omega0 + (omegaDot - omge) * tk - omge * toe
        val rel = -2.0 * sqrt(mu * a) * e * sin(ek) / (C_LIGHT * C_LIGHT)
        return SatState(
            xp * cos(om) - yp * cos(i) * sin(om),
            xp * sin(om) + yp * cos(i) * cos(om),
            yp * sin(i),
            clk0 + rel)
    }
}

class EphStore(private val map: Map<String, List<Eph>>) {
    val satCount: Int get() = map.size

    /** Efeméride sana más cercana en tiempo; null si no hay o tiene más de [maxAgeS]. */
    fun select(sys: Char, prn: Int, tSow: Double, maxAgeS: Double = 6 * 3600.0): Eph? {
        val list = map["$sys$prn"] ?: return null
        var best: Eph? = null
        var bestAge = maxAgeS
        for (e in list) {
            val age = abs(wrapWeek(tSow - e.toe))
            if (age <= bestAge) { best = e; bestAge = age }
        }
        return best
    }

    companion object {
        /** Lee un archivo de navegación RINEX 3.x mixto. Ignora GLONASS, SBAS y satélites no sanos. */
        fun parseRinex(reader: BufferedReader): EphStore {
            val map = HashMap<String, ArrayList<Eph>>()
            var inHeader = true
            while (true) {
                val line = reader.readLine() ?: break
                if (inHeader) { if (line.contains("END OF HEADER")) inHeader = false; continue }
                if (line.isEmpty()) continue
                val sys = line[0]
                if (sys != 'G' && sys != 'E' && sys != 'C') continue
                val rec = ArrayList<String>(8)
                rec.add(line)
                var ok = true
                repeat(7) { val l = reader.readLine(); if (l == null) ok = false else rec.add(l) }
                if (!ok) break
                val eph = runCatching { toEph(sys, rec) }.getOrNull() ?: continue
                if (eph.health != 0.0 && sys != 'E') continue
                if (sys == 'C' && (eph.prn <= 5 || eph.prn >= 59)) continue // GEO
                if (eph.sqrtA < 1000.0) continue
                val list = map.getOrPut("$sys${eph.prn}") { ArrayList() }
                list.add(eph)
                if (list.size > 6) list.removeAt(0)
            }
            return EphStore(map)
        }

        private fun num(line: String, start: Int): Double {
            if (line.length <= start) return 0.0
            val s = line.substring(start, min(start + 19, line.length)).trim()
            if (s.isEmpty()) return 0.0
            return s.replace('D', 'E').replace('d', 'E').toDouble()
        }

        private fun toEph(sys: Char, r: List<String>): Eph {
            val l0 = r[0]
            val prn = l0.substring(1, 3).trim().toInt()
            val p = l0.substring(4, 23).trim().split(Regex("\\s+"))
            val date = LocalDate.of(p[0].toInt(), p[1].toInt(), p[2].toInt())
            val dow = date.dayOfWeek.value % 7 // domingo = 0
            val tocSow = dow * 86400.0 + p[3].toInt() * 3600.0 + p[4].toInt() * 60.0 + p[5].toDouble()
            fun f(line: Int, k: Int) = num(r[line], 4 + 19 * k)
            return Eph(
                sys, prn, tocSow,
                num(l0, 23), num(l0, 42), num(l0, 61),
                crs = f(1, 1), deltaN = f(1, 2), m0 = f(1, 3),
                cuc = f(2, 0), e = f(2, 1), cus = f(2, 2), sqrtA = f(2, 3),
                toe = f(3, 0), cic = f(3, 1), omega0 = f(3, 2), cis = f(3, 3),
                i0 = f(4, 0), crc = f(4, 1), omega = f(4, 2), omegaDot = f(4, 3),
                idot = f(5, 0), health = f(6, 1))
        }
    }
}
