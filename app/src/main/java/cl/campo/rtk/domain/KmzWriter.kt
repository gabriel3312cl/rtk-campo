package cl.campo.rtk.domain

import java.io.OutputStream
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.math.*

/**
 * Exporta el levantamiento a KMZ: puntos con cota, superficie triangulada coloreada por cota
 * y curvas de nivel. Las cotas son [cotaBase] + desnivel medido respecto de la base.
 */
object KmzWriter {
    private fun f(v: Double, dec: Int = 2) = String.format(Locale.US, "%.${dec}f", v)
    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

    fun write(out: OutputStream, title: String, base: BaseInfo?, cotaBase: Double, points: List<SurveyPoint>) {
        ZipOutputStream(out).use { zip ->
            zip.putNextEntry(ZipEntry("doc.kml"))
            zip.write(kml(title, base, cotaBase, points).toByteArray(Charsets.UTF_8))
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("puntos.csv"))
            zip.write(csv(cotaBase, points).toByteArray(Charsets.UTF_8))
            zip.closeEntry()
        }
    }

    fun csv(cotaBase: Double, points: List<SurveyPoint>): String {
        val sb = StringBuilder("nombre,latitud,longitud,altura_elipsoidal_m,este_m,norte_m,desnivel_base_m,cota_m,estado,sigma_h_m,sigma_v_m,epocas\n")
        for (p in points) sb.append(p.name.replace(',', ' ')).append(',')
            .append(f(p.lat, 8)).append(',').append(f(p.lon, 8)).append(',').append(f(p.h, 3)).append(',')
            .append(f(p.e, 3)).append(',').append(f(p.n, 3)).append(',').append(f(p.u, 3)).append(',')
            .append(f(cotaBase + p.u, 3)).append(',').append(p.status.label).append(',')
            .append(f(hypot(p.se, p.sn), 3)).append(',').append(f(p.su, 3)).append(',').append(p.epochs).append('\n')
        return sb.toString()
    }

    /** Color KML (aabbggrr) de azul (bajo) a rojo (alto). */
    fun ramp(t: Double, alpha: Int = 0xB0): String {
        val c = Terrain.rgb(t)
        return String.format("%02x%02x%02x%02x", alpha, c[2], c[1], c[0])
    }

    fun kml(title: String, base: BaseInfo?, cotaBase: Double, points: List<SurveyPoint>): String {
        val sb = StringBuilder()
        sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<kml xmlns=\"http://www.opengis.net/kml/2.2\"><Document>\n")
        sb.append("<name>").append(esc(title)).append("</name>\n")
        val minU = points.minOfOrNull { it.u } ?: 0.0
        val maxU = points.maxOfOrNull { it.u } ?: 0.0
        val range = maxU - minU
        sb.append("<description>").append(points.size).append(" puntos. Cota mínima ").append(f(cotaBase + minU))
            .append(" m, máxima ").append(f(cotaBase + maxU)).append(" m, desnivel total ").append(f(range))
            .append(" m. Cotas referidas a la base (cota base ").append(f(cotaBase)).append(" m).</description>\n")
        for ((id, color) in listOf("fix" to "ff00aa00", "float" to "ff00a5ff", "dgps" to "ff0000ff")) {
            sb.append("<Style id=\"").append(id).append("\"><IconStyle><color>").append(color)
                .append("</color><scale>0.9</scale><Icon><href>http://maps.google.com/mapfiles/kml/shapes/placemark_circle.png</href></Icon></IconStyle>")
                .append("<LabelStyle><scale>0.8</scale></LabelStyle></Style>\n")
        }
        sb.append("<Style id=\"base\"><IconStyle><scale>1.2</scale><Icon><href>http://maps.google.com/mapfiles/kml/shapes/triangle.png</href></Icon></IconStyle></Style>\n")

        if (base != null) {
            val l = Geo.ecefToLla(base.ecef)
            sb.append("<Placemark><name>Base ").append(esc(base.name)).append("</name><styleUrl>#base</styleUrl>")
                .append("<description>Cota ").append(f(cotaBase)).append(" m</description><Point><coordinates>")
                .append(f(l[1], 8)).append(',').append(f(l[0], 8)).append(",0</coordinates></Point></Placemark>\n")
        }

        sb.append("<Folder><name>Puntos</name>\n")
        for (p in points) {
            val style = when (p.status) { FixStatus.FIX -> "fix"; FixStatus.FLOAT -> "float"; else -> "dgps" }
            sb.append("<Placemark><name>").append(esc(p.name)).append(" (").append(f(cotaBase + p.u)).append(" m)</name>")
                .append("<styleUrl>#").append(style).append("</styleUrl><description><![CDATA[")
                .append("Cota: <b>").append(f(cotaBase + p.u, 3)).append(" m</b><br/>")
                .append("Desnivel respecto de la base: ").append(f(p.u, 3)).append(" m<br/>")
                .append("Sobre el punto más bajo: ").append(f(p.u - minU, 3)).append(" m<br/>")
                .append("Este ").append(f(p.e, 3)).append(" m, Norte ").append(f(p.n, 3)).append(" m<br/>")
                .append("Solución: ").append(p.status.label).append(" (σh ").append(f(hypot(p.se, p.sn), 3))
                .append(" m, σv ").append(f(p.su, 3)).append(" m, ").append(p.epochs).append(" épocas)]]></description>")
                .append("<Point><coordinates>").append(f(p.lon, 8)).append(',').append(f(p.lat, 8)).append(",0</coordinates></Point></Placemark>\n")
        }
        sb.append("</Folder>\n")

        val tris = Terrain.triangles(points)
        if (tris.isNotEmpty()) {
            sb.append("<Folder><name>Superficie (color por cota)</name>\n")
            for (t in tris) {
                val mean = t.sumOf { points[it].u } / 3
                val c = ramp(if (range > 0) (mean - minU) / range else 0.5)
                sb.append("<Placemark><name>").append(f(cotaBase + mean)).append(" m</name>")
                    .append("<Style><PolyStyle><color>").append(c).append("</color></PolyStyle><LineStyle><color>60ffffff</color><width>1</width></LineStyle></Style>")
                    .append("<Polygon><tessellate>1</tessellate><outerBoundaryIs><LinearRing><coordinates>")
                for (k in intArrayOf(0, 1, 2, 0)) { val p = points[t[k]]; sb.append(f(p.lon, 8)).append(',').append(f(p.lat, 8)).append(",0 ") }
                sb.append("</coordinates></LinearRing></outerBoundaryIs></Polygon></Placemark>\n")
            }
            sb.append("</Folder>\n")

            val contours = Terrain.contours(points, tris, cotaBase)
            if (contours.isNotEmpty()) {
                sb.append("<Folder><name>Curvas de nivel (cada ").append(f(Terrain.contourInterval(range))).append(" m)</name>\n")
                for (c in contours) {
                    sb.append("<Placemark><name>Cota ").append(f(c.level)).append(" m</name>")
                        .append("<Style><LineStyle><color>ff").append(ramp(c.t, 0xff).substring(2))
                        .append("</color><width>2</width></LineStyle></Style><MultiGeometry>")
                    for (g in c.segments) sb.append("<LineString><tessellate>1</tessellate><coordinates>")
                        .append(f(g[0], 8)).append(',').append(f(g[1], 8)).append(",0 ")
                        .append(f(g[2], 8)).append(',').append(f(g[3], 8)).append(",0</coordinates></LineString>")
                    sb.append("</MultiGeometry></Placemark>\n")
                }
                sb.append("</Folder>\n")
            }
        }
        sb.append("</Document></kml>\n")
        return sb.toString()
    }
}
