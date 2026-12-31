package cl.campo.rtk.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import cl.campo.rtk.Role
import cl.campo.rtk.RtkController
import cl.campo.rtk.UiState
import cl.campo.rtk.domain.FixStatus
import cl.campo.rtk.domain.GeomMode
import kotlin.math.hypot

@Composable
fun MeasureScreen(state: UiState, controller: RtkController) {
    if (state.role == Role.BASE) { EmptyState(Icons.Filled.CellTower, "Este teléfono es la estación", "Los puntos se marcan desde el teléfono rover."); return }
    if (state.role != Role.ROVER || state.rover.target == null) {
        EmptyState(Icons.Filled.LinkOff, "Sin estación", "En Enlace, inicia el modo rover y conéctate a una estación para empezar a medir."); return
    }
    val sol = state.rover.solution
    val st = statusStyle(sol?.status)
    val num = MaterialTheme.typography.headlineSmall.merge(TextStyle(fontFeatureSettings = "tnum"))
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp).padding(bottom = 88.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Surface(color = st.container, contentColor = st.content, shape = MaterialTheme.shapes.large,
            modifier = Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite }) {
            Row(Modifier.padding(20.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(st.icon, contentDescription = null, modifier = Modifier.size(40.dp))
                Spacer(Modifier.width(16.dp))
                Column {
                    Text((sol?.status ?: FixStatus.NONE).label, style = MaterialTheme.typography.headlineMedium)
                    Text(if (sol == null) (if (state.rover.connected) "Esperando satélites comunes con la base" else "Sin conexión con la base")
                        else "±${fmt(hypot(sol.sigmaEnu[0], sol.sigmaEnu[1]))} m horizontal · ±${fmt(sol.sigmaEnu[2])} m vertical",
                        style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
        state.capture?.let { c ->
            SectionCard("Midiendo ${c.name}") {
                LinearProgressIndicator(progress = { c.done / c.total.toFloat() }, modifier = Modifier.fillMaxWidth())
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("${c.done} de ${c.total} s. Mantén el teléfono quieto.", style = MaterialTheme.typography.bodyMedium)
                    TextButton(onClick = controller::cancelCapture) { Text("Cancelar") }
                }
            }
        }
        if (sol != null) {
            SectionCard("Respecto de la base") {
                Row(Modifier.fillMaxWidth()) {
                    Column(Modifier.weight(1f)) { Text("Desnivel", style = MaterialTheme.typography.labelLarge); Text("${signed(sol.enu[2])} m", style = num) }
                    Column(Modifier.weight(1f)) { Text("Cota", style = MaterialTheme.typography.labelLarge); Text("${fmt(state.cotaBase + sol.enu[2])} m", style = num) }
                }
                HorizontalDivider()
                LabelValue("Este", "${signed(sol.enu[0])} m")
                LabelValue("Norte", "${signed(sol.enu[1])} m")
                LabelValue("Distancia horizontal", "${fmt(hypot(sol.enu[0], sol.enu[1]))} m")
            }
            SectionCard("Calidad") {
                LabelValue("Satélites usados", "${sol.nSat}")
                LabelValue("Dobles diferencias de fase", "${sol.nPhase}")
                LabelValue("Razón de ambigüedades", if (sol.ratio > 0) fmt(sol.ratio, 1) + " (fijo desde 3.0)" else "—")
                LabelValue("Edad de la corrección", "${fmt(sol.ageSec, 1)} s")
                LabelValue("Geometría", if (sol.mode == GeomMode.EPH) "Efemérides" else "Aproximada")
            }
            if (sol.mode == GeomMode.AZEL) Notice("Geometría aproximada: no habrá solución fija. Revisa las efemérides en Enlace.", Icons.Filled.Warning)
            if (sol.status == FixStatus.FLOAT) Notice("En flotante la precisión mejora con los minutos. Evita tapar el teléfono y mantenlo a cielo abierto.")
        }
        if (state.rover.baseSilentSec > 5) Notice("Sin datos de la base hace ${state.rover.baseSilentSec} s.", Icons.Filled.Warning)
    }
}

@Composable
fun CaptureDialog(defaultName: String, onDismiss: () -> Unit, onConfirm: (String, Int) -> Unit) {
    var name by rememberSaveable { mutableStateOf(defaultName) }
    val options = listOf(3, 5, 10, 30)
    var sel by rememberSaveable { mutableIntStateOf(1) }
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Filled.AddLocationAlt, contentDescription = null) },
        title = { Text("Marcar punto") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                OutlinedTextField(name, { name = it.take(24) }, label = { Text("Nombre") }, singleLine = true)
                Text("Tiempo de promedio", style = MaterialTheme.typography.labelLarge)
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    options.forEachIndexed { i, s ->
                        SegmentedButton(selected = sel == i, onClick = { sel = i }, shape = SegmentedButtonDefaults.itemShape(i, options.size)) { Text("$s s") }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { onConfirm(name, options[sel]) }) { Text("Medir") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancelar") } })
}
