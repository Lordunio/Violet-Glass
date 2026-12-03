package pl.violetglass.launcher.pet

import androidx.compose.foundation.clickable
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import pl.violetglass.launcher.R
import pl.violetglass.launcher.home.LauncherViewModel
import pl.violetglass.launcher.ui.AppIcon
import kotlin.math.roundToInt

@Composable
internal fun PetBubbleActions(model: PetViewModel, settings: PetSettings, pkg: String?, choosing: Boolean,
    frame: State<PetUiState>, statusTop: Int) {
    val launcher: LauncherViewModel = viewModel()
    val apps by launcher.state.collectAsStateWithLifecycle()
    val context = androidx.compose.ui.platform.LocalContext.current
    val store = pl.violetglass.launcher.notifications.BadgeStore
    val sources by store.petMessages.collectAsStateWithLifecycle()
    val eligible = settings.activeMessagePackages(sources)
    val byPackage = remember(apps.apps) { apps.apps.associateBy { it.component.packageName } }
    fun open(name: String) {
        model.dismissSources()
        if (name !in settings.activeMessagePackages(store.petMessages.value)) return
        if (store.listener.get()?.openMessage(name, settings.messagesOnly) == true) return
        if (byPackage[name]?.let(launcher.repository::launch) != true)
            android.widget.Toast.makeText(context, R.string.pet_open_failed, android.widget.Toast.LENGTH_SHORT).show()
    }
    if (choosing) {
        if (eligible.isEmpty()) LaunchedEffect(Unit) { model.dismissSources() }
        else AlertDialog(onDismissRequest = model::dismissSources, title = { Text(stringResource(R.string.pet_sources_title)) },
            text = { LazyColumn { items(eligible.sortedBy { byPackage[it]?.label ?: it }, key = { it }) { name ->
                val entry = byPackage[name]
                TextButton(onClick = { open(name) }, modifier = Modifier.fillMaxWidth()) {
                    AppIcon(entry, entry?.label ?: name, launcher.repository, apps.revision, size = 24.dp, showBadge = false)
                    Spacer(Modifier.width(8.dp))
                    Text(entry?.label ?: name, Modifier.weight(1f))
                }
            } } }, confirmButton = { TextButton(onClick = model::dismissSources) { Text(stringResource(R.string.close)) } })
    }
    if (pkg == null || pkg !in eligible) return
    val app = byPackage[pkg]
    val title = app?.label ?: pkg
    Layout(content = {
        Row(Modifier.widthIn(max = 180.dp).background(Color(0xF5342944), RoundedCornerShape(16.dp))
            .testTag("petOpenBubble").clickable { open(pkg) }.padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            AppIcon(app, title, launcher.repository, apps.revision, size = 18.dp, showBadge = false)
            Spacer(Modifier.width(5.dp))
            Text(title, color = Color.White, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }, modifier = Modifier.fillMaxSize()) { children, bounds ->
        val label = children.single().measure(bounds.copy(minWidth = 0, minHeight = 0))
        layout(bounds.maxWidth, bounds.maxHeight) {
            val state = frame.value
            val x = (state.feet.x - label.width / 2f).roundToInt().coerceIn(0, bounds.maxWidth - label.width)
            val y = (state.feet.y - state.sizePx - label.height).roundToInt().coerceIn(statusTop.coerceAtMost(bounds.maxHeight - label.height), bounds.maxHeight - label.height)
            label.place(x, y)
        }
    }
}

@Composable
internal fun BubbleDurationControl(seconds: Int?, save: (Int?) -> Unit) {
    var editing by rememberSaveable { mutableStateOf(false) }
    var input by rememberSaveable { mutableStateOf("") }
    Text(stringResource(R.string.pet_bubble_time), style = MaterialTheme.typography.titleSmall)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(selected = seconds == null, onClick = { save(null) },
            label = { Text(stringResource(R.string.pet_bubble_default)) })
        FilterChip(selected = seconds != null, onClick = { input = (seconds ?: 3).toString(); editing = true },
            label = { Text(if (seconds == null) stringResource(R.string.pet_bubble_custom)
                else stringResource(R.string.pet_bubble_seconds, seconds)) })
    }
    if (editing) {
        val valid = input.toIntOrNull()?.takeIf { it in 1..60 }
        AlertDialog(onDismissRequest = { editing = false }, title = { Text(stringResource(R.string.pet_bubble_time)) },
            text = { OutlinedTextField(input, { if (it.length <= 2 && it.all(Char::isDigit)) input = it },
                label = { Text(stringResource(R.string.pet_bubble_range)) }, singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)) },
            confirmButton = { TextButton(enabled = valid != null, onClick = { valid?.let(save); editing = false }) { Text(stringResource(R.string.save)) } },
            dismissButton = { TextButton(onClick = { editing = false }) { Text(stringResource(R.string.cancel)) } })
    }
}
