package cl.campo.rtk.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.DirectionsWalk
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import cl.campo.rtk.Role
import cl.campo.rtk.RtkController
import cl.campo.rtk.UiState
import cl.campo.rtk.data.Station
import cl.campo.rtk.domain.Protocol

@Composable
fun LinkScreen(state: UiState, controller: RtkController, withPermission: (() -> Unit) -> Unit) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        when (state.role) {
            Role.NONE -> RoleChooser(state, controller, withPermission)
            Role.BASE -> BasePanel(state, controller)
            Role.ROVER -> RoverPanel(state, controller)
        }
    }
}

@Composable
private fun RoleChooser(state: UiState, controller: RtkController, withPermission: (() -> Unit) -> Unit) {
    var name by rememberSaveable { mutableStateOf(state.base.name) }
    Text("¿Qué hará este teléfono?", style = MaterialTheme.typography.headlineSmall)
    Text("Un teléfono queda fijo como estación y el otro recorre el terreno como rover. Ambos deben estar en la misma red Wi‑Fi o en el hotspot de uno de ellos.",
        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    ElevatedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.CellTower, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(12.dp))
                Text("Estación base", style = MaterialTheme.typography.titleLarge)
            }
            Text("Queda inmóvil, a cielo abierto, y envía sus mediciones al rover.", style = MaterialTheme.typography.bodyMedium)
            OutlinedTextField(name, { name = it.take(30) }, label = { Text("Nombre de la estación") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            Button(onClick = { withPermission { controller.startBase(name) } }, modifier = Modifier.fillMaxWidth()) { Text("Iniciar estación") }
        }
    }
    ElevatedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.AutoMirrored.Filled.DirectionsWalk, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(12.dp))
                Text("Rover", style = MaterialTheme.typography.titleLarge)
            }
            Text("Busca la estación en la red, se conecta y marca puntos con su cota.", style = MaterialTheme.typography.bodyMedium)
            Button(onClick = { withPermission { controller.startRover() } }, modifier = Modifier.fillMaxWidth()) { Text("Iniciar rover") }
        }
    }
}

@Composable
private fun GnssCard(state: UiState) {
    val g = state.gnss
    SectionCard("Receptor GNSS") {
        if (g.unsupported) Notice("Este teléfono no entrega mediciones GNSS crudas.", Icons.Filled.Warning)
        else if (g.epochs == 0L) Row(verticalAlignment = Alignment.CenterVertically) {
            CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
            Spacer(Modifier.width(12.dp))
            Text("Esperando satélites. Sal a cielo abierto.", style = MaterialTheme.typography.bodyMedium)
        }
        LabelValue("Satélites", "${g.sats}")
        LabelValue("Señales con fase portadora", "${g.phase} de ${g.signals}")
        LabelValue("Señales en L5/E5", "${g.l5}")
        g.accuracy?.let { LabelValue("Precisión autónoma", "±${fmt(it.toDouble(), 1)} m") }
    }
}

@Composable
private fun BasePanel(state: UiState, controller: RtkController) {
    val b = state.base
    Text("Estación «${b.name}»", style = MaterialTheme.typography.headlineSmall)
    SectionCard("Posición de la base") {
        if (b.samples == 0) {
            Text("Esperando la primera posición…", style = MaterialTheme.typography.bodyMedium)
            LinearProgressIndicator(Modifier.fillMaxWidth())
        } else {
            if (!b.fixed) {
                Text("Promediando: ${b.samples} de ${RtkController.AUTO_FIX_SAMPLES} muestras", style = MaterialTheme.typography.bodyMedium)
                LinearProgressIndicator(progress = { b.samples / RtkController.AUTO_FIX_SAMPLES.toFloat() }, modifier = Modifier.fillMaxWidth())
            } else Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.CheckCircle, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(8.dp))
                Text("Posición fijada con ${b.samples} muestras", style = MaterialTheme.typography.bodyMedium)
            }
            LabelValue("Latitud", fmt(b.lat ?: 0.0, 7))
            LabelValue("Longitud", fmt(b.lon ?: 0.0, 7))
            LabelValue("Altura elipsoidal", "${fmt(b.h ?: 0.0)} m")
            if (!b.fixed) FilledTonalButton(onClick = controller::fixBasePosition) { Text("Fijar ahora") }
            else TextButton(onClick = controller::restartBaseAverage) { Text("Volver a promediar") }
        }
        Text("No muevas el teléfono mientras el rover mide.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    SectionCard("Enlace") {
        LabelValue("Rovers conectados", "${b.clients}")
        LabelValue("Dirección", if (b.address.isEmpty()) "Sin red Wi‑Fi" else "${b.address}:${b.port}")
        Text("El rover la detecta solo. Si no aparece, ingresa esta dirección a mano.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    GnssCard(state)
    OutlinedButton(onClick = controller::stop, modifier = Modifier.fillMaxWidth()) { Text("Detener estación") }
}

@Composable
private fun RoverPanel(state: UiState, controller: RtkController) {
    val r = state.rover
    var manual by rememberSaveable { mutableStateOf(false) }
    Text("Rover", style = MaterialTheme.typography.headlineSmall)
    if (r.target == null) {
        SectionCard("Estaciones en la red") {
            if (r.stations.isEmpty()) Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(12.dp))
                Text("Buscando estaciones…", style = MaterialTheme.typography.bodyMedium)
            }
            for (s in r.stations) ListItem(
                headlineContent = { Text(s.name) },
                supportingContent = { Text("${s.host}:${s.port}") },
                leadingContent = { Icon(Icons.Filled.CellTower, contentDescription = null) },
                trailingContent = { Button(onClick = { controller.connect(s) }) { Text("Conectar") } },
                colors = ListItemDefaults.colors(containerColor = androidx.compose.ui.graphics.Color.Transparent))
            TextButton(onClick = { manual = true }) { Text("Conectar por dirección IP") }
        }
    } else {
        SectionCard("Estación «${r.base?.name ?: r.target.name}»") {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(if (r.connected) Icons.Filled.Link else Icons.Filled.LinkOff, contentDescription = null,
                    tint = if (r.connected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error)
                Spacer(Modifier.width(8.dp))
                Text(if (r.connected) "Conectado a ${r.target.host}" else "Sin conexión. Reintentando…", style = MaterialTheme.typography.bodyMedium)
            }
            if (r.connected && r.base != null && !r.base.fixed)
                Notice("La base aún promedia su posición (${r.base.samples} muestras). Las cotas relativas ya son válidas.")
            if (r.connected && r.baseSilentSec > 5) Notice("Sin datos de la base hace ${r.baseSilentSec} s.", Icons.Filled.Warning)
            r.solution?.let { Row(verticalAlignment = Alignment.CenterVertically) { Text("Solución: ", style = MaterialTheme.typography.bodyMedium); StatusChip(it.status) } }
            OutlinedButton(onClick = controller::disconnect) { Text("Desconectar") }
        }
    }
    SectionCard("Efemérides") {
        if (state.ephSats > 0) LabelValue("Órbitas precisas", "${state.ephSats} satélites")
        else Notice("Sin efemérides: se usa geometría aproximada y no habrá solución fija. Conecta datos móviles unos segundos.", Icons.Filled.Warning)
    }
    GnssCard(state)
    OutlinedButton(onClick = controller::stop, modifier = Modifier.fillMaxWidth()) { Text("Salir del modo rover") }

    if (manual) {
        var host by rememberSaveable { mutableStateOf("") }
        var port by rememberSaveable { mutableStateOf(Protocol.DEFAULT_PORT.toString()) }
        AlertDialog(
            onDismissRequest = { manual = false },
            title = { Text("Conectar por dirección IP") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedTextField(host, { host = it.trim() }, label = { Text("Dirección de la estación") }, placeholder = { Text("192.168.1.20") }, singleLine = true)
                    OutlinedTextField(port, { port = it.filter(Char::isDigit).take(5) }, label = { Text("Puerto") }, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                }
            },
            confirmButton = { TextButton(enabled = host.isNotEmpty() && port.isNotEmpty(), onClick = {
                controller.connect(Station(host, host, port.toInt())); manual = false }) { Text("Conectar") } },
            dismissButton = { TextButton(onClick = { manual = false }) { Text("Cancelar") } })
    }
}
