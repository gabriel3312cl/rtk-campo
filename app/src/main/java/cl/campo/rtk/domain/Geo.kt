package cl.campo.rtk.domain

import kotlin.math.*

/** Conversiones geodésicas WGS84. Ángulos en grados, distancias en metros. */
object Geo {
    const val A = 6378137.0
    private const val F = 1.0 / 298.257223563
    private const val E2 = F * (2 - F)

    fun llaToEcef(latDeg: Double, lonDeg: Double, h: Double): DoubleArray {
        val lat = Math.toRadians(latDeg); val lon = Math.toRadians(lonDeg)
        val n = A / sqrt(1 - E2 * sin(lat) * sin(lat))
        return doubleArrayOf(
            (n + h) * cos(lat) * cos(lon),
            (n + h) * cos(lat) * sin(lon),
            (n * (1 - E2) + h) * sin(lat))
    }

    fun ecefToLla(p: DoubleArray): DoubleArray {
        val x = p[0]; val y = p[1]; val z = p[2]
        val lon = atan2(y, x)
        val r = hypot(x, y)
        var lat = atan2(z, r * (1 - E2))
        var h = 0.0
        repeat(8) {
            val n = A / sqrt(1 - E2 * sin(lat) * sin(lat))
            h = r / cos(lat) - n
            lat = atan2(z, r * (1 - E2 * n / (n + h)))
        }
        return doubleArrayOf(Math.toDegrees(lat), Math.toDegrees(lon), h)
    }

    /** Filas E, N, U de la rotación ECEF→ENU en (lat, lon). */
    fun enuRows(latDeg: Double, lonDeg: Double): Array<DoubleArray> {
        val lat = Math.toRadians(latDeg); val lon = Math.toRadians(lonDeg)
        val sl = sin(lat); val cl = cos(lat); val so = sin(lon); val co = cos(lon)
        return arrayOf(
            doubleArrayOf(-so, co, 0.0),
            doubleArrayOf(-sl * co, -sl * so, cl),
            doubleArrayOf(cl * co, cl * so, sl))
    }

    fun ecefToEnu(d: DoubleArray, latDeg: Double, lonDeg: Double): DoubleArray {
        val r = enuRows(latDeg, lonDeg)
        return DoubleArray(3) { r[it][0] * d[0] + r[it][1] * d[1] + r[it][2] * d[2] }
    }

    fun enuToEcef(enu: DoubleArray, latDeg: Double, lonDeg: Double): DoubleArray {
        val r = enuRows(latDeg, lonDeg)
        return DoubleArray(3) { r[0][it] * enu[0] + r[1][it] * enu[1] + r[2][it] * enu[2] }
    }
}
