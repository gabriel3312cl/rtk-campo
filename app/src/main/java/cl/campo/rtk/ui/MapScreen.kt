package cl.campo.rtk.ui

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Point
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CenterFocusStrong
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import cl.campo.rtk.Role
import cl.campo.rtk.UiState
import cl.campo.rtk.domain.FixStatus
import cl.campo.rtk.domain.Geo
import cl.campo.rtk.domain.SurveyPoint
import cl.campo.rtk.domain.Terrain
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.BoundingBox
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.CustomZoomButtonsController
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.CopyrightOverlay
import org.osmdroid.views.overlay.Overlay
import org.osmdroid.views.overlay.Polygon
import org.osmdroid.views.overlay.Polyline

private fun statusColor(s: FixStatus) = when (s) {
    FixStatus.FIX -> Color.rgb(0, 150, 70)
    FixStatus.FLOAT -> Color.rgb(230, 140, 0)
    else -> Color.rgb(200, 40, 40)
}

/** Dibuja base, rover en vivo y puntos con su nombre y cota. */
private class SurveyOverlay(density: Float) : Overlay() {
    var points: List<SurveyPoint> = emptyList()
    var cotaBase = 0.0
    var base: GeoPoint? = null
    var rover: GeoPoint? = null
    var roverStatus = FixStatus.NONE
    private val d = density
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2 * d; color = Color.WHITE }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 13 * d; color = Color.BLACK; isFakeBoldText = true }
    private val halo = Paint(text).apply { style = Paint.Style.STROKE; strokeWidth = 4 * d; color = Color.WHITE }
    private val px = Point()

    private fun label(c: Canvas, s: String, x: Float, y: Float) { c.drawText(s, x, y, halo); c.drawText(s, x, y, text) }

    override fun draw(c: Canvas, map: MapView, shadow: Boolean) {
        if (shadow) return
        val proj = map.projection
        for (p in points) {
            proj.toPixels(GeoPoint(p.lat, p.lon), px)
            fill.color = statusColor(p.status)
            c.drawCircle(px.x.toFloat(), px.y.toFloat(), 7 * d, fill); c.drawCircle(px.x.toFloat(), px.y.toFloat(), 7 * d, stroke)
            label(c, "${p.name}  ${fmt(cotaBase + p.u)} m", px.x + 10 * d, px.y + 5 * d)
        }
        base?.let {
            proj.toPixels(it, px)
            val x = px.x.toFloat(); val y = px.y.toFloat(); val r = 11 * d
            val tri = Path().apply { moveTo(x, y - r); lineTo(x + r, y + r * 0.8f); lineTo(x - r, y + r * 0.8f); close() }
            fill.color = Color.rgb(30, 60, 160)
            c.drawPath(tri, fill); c.drawPath(tri, stroke)
            label(c, "Base", x + 13 * d, y + 5 * d)
        }
        rover?.let {
            proj.toPixels(it, px)
            fill.color = statusColor(roverStatus); fill.alpha = 70
            c.drawCircle(px.x.toFloat(), px.y.toFloat(), 18 * d, fill)
            fill.alpha = 255
            c.drawCircle(px.x.toFloat(), px.y.toFloat(), 6 * d, fill); c.drawCircle(px.x.toFloat(), px.y.toFloat(), 6 * d, stroke)
            label(c, "Rover", px.x + 12 * d, px.y - 10 * d)
        }
    }
}

@Composable
fun MapScreen(state: UiState) {
    val basePt: GeoPoint? = when (state.role) {
        Role.BASE -> state.base.lat?.let { GeoPoint(it, state.base.lon ?: 0.0) }
        else -> state.rover.base?.let { val l = Geo.ecefToLla(it.ecef); GeoPoint(l[0], l[1]) }
    }
    val sol = state.rover.solution
    val roverPt: GeoPoint? = when (state.role) {
        Role.BASE -> state.base.rover?.let { GeoPoint(it.lat, it.lon) }
        Role.ROVER -> if (sol != null) GeoPoint(sol.lat, sol.lon) else state.gnss.lat?.let { GeoPoint(it, state.gnss.lon ?: 0.0) }
        Role.NONE -> null
    }
    val roverStatus = when (state.role) { Role.BASE -> state.base.rover?.status; else -> sol?.status } ?: FixStatus.NONE
    val all = state.points.map { GeoPoint(it.lat, it.lon) } + listOfNotNull(basePt, roverPt)

    var mapRef by remember { mutableStateOf<MapView?>(null) }
    var centered by remember { mutableStateOf(false) }
    var staticKey by remember { mutableStateOf<Any?>(null) }

    fun fit(map: MapView) {
        if (all.isEmpty()) return
        if (all.size == 1) { map.controller.setZoom(19.0); map.controller.setCenter(all[0]); return }
        val box = BoundingBox.fromGeoPoints(all)
        // OpenStreetMap publica teselas hasta el nivel 19: se encuadra ahí para que el fondo cargue;
        // después se puede acercar más con los dedos.
        map.post {
            map.zoomToBoundingBox(box.increaseByScale(1.6f), false)
            if (map.zoomLevelDouble > 19.0) { map.controller.setZoom(19.0); map.controller.setCenter(box.centerWithDateLine) }
        }
    }

    Box(Modifier.fillMaxSize()) {
        AndroidView(modifier = Modifier.fillMaxSize(), factory = { ctx ->
            MapView(ctx).apply {
                setTileSource(TileSourceFactory.MAPNIK)
                setMultiTouchControls(true)
                zoomController.setVisibility(CustomZoomButtonsController.Visibility.NEVER)
                maxZoomLevel = 23.0
                isTilesScaledToDpi = true
                controller.setZoom(4.0); controller.setCenter(GeoPoint(-33.45, -70.66))
                overlays.add(CopyrightOverlay(ctx))
                overlays.add(SurveyOverlay(ctx.resources.displayMetrics.density))
                mapRef = this
            }
        }, update = { map ->
            val so = map.overlays.filterIsInstance<SurveyOverlay>().first()
            val key = state.points to state.cotaBase
            if (key != staticKey) {
                staticKey = key
                map.overlays.removeAll { it is Polygon || it is Polyline }
                val pts = state.points
                val tris = Terrain.triangles(pts)
                if (tris.isNotEmpty()) {
                    val minU = pts.minOf { it.u }; val range = pts.maxOf { it.u } - minU
                    var at = 0
                    for (t in tris) {
                        val c = Terrain.rgb(if (range > 0) (t.sumOf { pts[it].u } / 3 - minU) / range else 0.5)
                        map.overlays.add(at++, Polygon(map).apply {
                            points = (t.toList() + t[0]).map { GeoPoint(pts[it].lat, pts[it].lon) }
                            fillPaint.color = Color.argb(120, c[0], c[1], c[2])
                            outlinePaint.color = Color.argb(90, 255, 255, 255); outlinePaint.strokeWidth = 1.5f
                            setOnClickListener { _, _, _ -> false }
                        })
                    }
                    for (ct in Terrain.contours(pts, tris, state.cotaBase)) {
                        val c = Terrain.rgb(ct.t)
                        for (g in ct.segments) map.overlays.add(at++, Polyline(map).apply {
                            setPoints(listOf(GeoPoint(g[1], g[0]), GeoPoint(g[3], g[2])))
                            outlinePaint.color = Color.rgb(c[0] * 2 / 3, c[1] * 2 / 3, c[2] * 2 / 3); outlinePaint.strokeWidth = 4f
                            setOnClickListener { _, _, _ -> false }
                        })
                    }
                }
            }
            so.points = state.points; so.cotaBase = state.cotaBase
            so.base = basePt; so.rover = roverPt; so.roverStatus = roverStatus
            if (!centered && all.isNotEmpty()) { centered = true; fit(map) }
            map.invalidate()
        }, onRelease = { it.onDetach() })

        Surface(Modifier.align(Alignment.TopStart).padding(12.dp), shape = MaterialTheme.shapes.small, tonalElevation = 2.dp,
            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.92f)) {
            Column(Modifier.padding(horizontal = 10.dp, vertical = 6.dp)) {
                Text(when (state.role) {
                    Role.BASE -> if (state.base.rover != null) "Rover en vivo: ${roverStatus.label}" else "Esperando al rover"
                    Role.ROVER -> "Solución: ${roverStatus.label}"
                    Role.NONE -> "Sin medición activa"
                }, style = MaterialTheme.typography.labelLarge)
                Text("${state.projectName} · ${state.points.size} puntos", style = MaterialTheme.typography.labelMedium)
                Text("Verde fijo, naranja flotante, rojo DGPS", style = MaterialTheme.typography.labelSmall)
            }
        }
        SmallFloatingActionButton(onClick = { mapRef?.let { fit(it) } }, modifier = Modifier.align(Alignment.TopEnd).padding(12.dp)) {
            Icon(Icons.Filled.CenterFocusStrong, contentDescription = "Centrar el mapa en el levantamiento")
        }
    }
}
