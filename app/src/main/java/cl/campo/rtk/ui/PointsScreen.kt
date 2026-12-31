package cl.campo.rtk.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import cl.campo.rtk.RtkController
import cl.campo.rtk.UiState

@Composable
fun PointsScreen(state: UiState, controller: RtkController) {
    var editCota by rememberSaveable { mutableStateOf(false) }
    var showProjects by rememberSaveable { mutableStateOf(false) }
    val isBase = state.role == cl.campo.rtk.Role.BASE
    val pts = state.points
    Column(Modifier.fillMaxSize()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedCard(Modifier.fillMaxWidth()) {
                Row(Modifier.padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.Folder, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(if (isBase) "Proyecto del rover" else "Proyecto", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(state.projectName, style = MaterialTheme.typography.titleMedium)
                    }
                    if (!isBase) FilledTonalButton(onClick = { showProjects = true }) { Text("Cambiar") }
                }
            }
            OutlinedCard(Modifier.fillMaxWidth()) {
                Row(Modifier.padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Cota de la base", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text("${fmt(state.cotaBase)} m" + if (state.cotaIsDefault) " (estimada)" else "", style = MaterialTheme.typography.titleMedium)
                    }
                    if (state.role != cl.campo.rtk.Role.BASE) IconButton(onClick = { editCota = true }) { Icon(Icons.Filled.Edit, contentDescription = "Cambiar la cota de la base") }
                }
            }
            if (pts.size >= 2) {
                val lo = pts.minBy { it.u }; val hi = pts.maxBy { it.u }
                Notice("${pts.size} puntos. Desnivel total ${fmt(hi.u - lo.u)} m, entre ${lo.name} (${fmt(state.cotaBase + lo.u)} m) y ${hi.name} (${fmt(state.cotaBase + hi.u)} m).", Icons.Filled.Terrain)
            }
        }
        if (pts.isEmpty()) EmptyState(Icons.Filled.Place, "Aún no hay puntos", if (state.role == cl.campo.rtk.Role.BASE) "Los puntos que marque el rover llegan aquí en vivo, con su cota." else "Los puntos que marques en Medir aparecerán aquí con su cota, listos para exportar a KMZ.")
        else {
            val minU = pts.minOf { it.u }
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 16.dp)) {
                items(pts, key = { it.id }) { p ->
                    ListItem(
                        headlineContent = { Text("${p.name} · ${fmt(state.cotaBase + p.u)} m") },
                        supportingContent = {
                            Text("Base ${signed(p.u)} m · sobre el más bajo ${fmt(p.u - minU)} m\nE ${signed(p.e)} · N ${signed(p.n)} · ±${fmt(p.su)} m vertical")
                        },
                        leadingContent = { StatusChip(p.status) },
                        trailingContent = { if (state.role != cl.campo.rtk.Role.BASE) IconButton(onClick = { controller.deletePoint(p.id) }) { Icon(Icons.Filled.Delete, contentDescription = "Eliminar ${p.name}") } })
                    HorizontalDivider()
                }
            }
        }
    }
    if (editCota) {
        var txt by rememberSaveable { mutableStateOf(fmt(state.cotaBase)) }
        val v = txt.replace(',', '.').toDoubleOrNull()
        AlertDialog(
            onDismissRequest = { editCota = false },
            title = { Text("Cota de la base") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Si conoces la cota real del punto donde está la estación, escríbela. Todas las cotas se calculan a partir de ella.", style = MaterialTheme.typography.bodyMedium)
                    OutlinedTextField(txt, { txt = it }, label = { Text("Cota (m)") }, singleLine = true, isError = v == null,
                        supportingText = { if (v == null) Text("Escribe un número, por ejemplo 550.25") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
                }
            },
            confirmButton = { TextButton(enabled = v != null, onClick = { controller.setCotaBase(v!!); editCota = false }) { Text("Guardar") } },
            dismissButton = { TextButton(onClick = { editCota = false }) { Text("Cancelar") } })
    }
    if (showProjects) ProjectsDialog(state, controller) { showProjects = false }
}

@Composable
private fun ProjectsDialog(state: UiState, controller: RtkController, onDismiss: () -> Unit) {
    var newName by rememberSaveable { mutableStateOf("") }
    var toDelete by rememberSaveable { mutableStateOf<Long?>(null) }
    val df = remember { java.text.SimpleDateFormat("dd-MM-yyyy", java.util.Locale.getDefault()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Proyectos") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                LazyColumn(Modifier.heightIn(max = 280.dp)) {
                    items(state.projects.sortedByDescending { it.createdMs }, key = { it.id }) { p ->
                        ListItem(
                            modifier = Modifier.selectable(selected = p.id == state.projectId, role = Role.RadioButton) { controller.selectProject(p.id) },
                            headlineContent = { Text(p.name) },
                            supportingContent = { Text("${p.points} puntos · ${df.format(java.util.Date(p.createdMs))}") },
                            leadingContent = { RadioButton(selected = p.id == state.projectId, onClick = null) },
                            trailingContent = { IconButton(onClick = { toDelete = p.id }) { Icon(Icons.Filled.Delete, contentDescription = "Eliminar el proyecto ${p.name}") } },
                            colors = ListItemDefaults.colors(containerColor = androidx.compose.ui.graphics.Color.Transparent))
                    }
                }
                HorizontalDivider()
                OutlinedTextField(newName, { newName = it.take(40) }, label = { Text("Nombre del proyecto nuevo") },
                    placeholder = { Text("Proyecto ${state.projects.size + 1}") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Button(onClick = { controller.newProject(newName); newName = ""; onDismiss() }, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Filled.Add, contentDescription = null); Spacer(Modifier.width(8.dp)); Text("Crear y abrir")
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Cerrar") } })
    toDelete?.let { id ->
        val p = state.projects.firstOrNull { it.id == id }
        AlertDialog(
            onDismissRequest = { toDelete = null },
            title = { Text("¿Eliminar «${p?.name}»?") },
            text = { Text("Se borran sus ${p?.points ?: 0} puntos de este teléfono. Los KMZ ya exportados no cambian.") },
            confirmButton = { TextButton(onClick = { controller.deleteProject(id); toDelete = null }) { Text("Eliminar") } },
            dismissButton = { TextButton(onClick = { toDelete = null }) { Text("Cancelar") } })
    }
}
