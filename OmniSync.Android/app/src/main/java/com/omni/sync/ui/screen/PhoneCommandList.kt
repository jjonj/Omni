package com.omni.sync.ui.screen

import android.text.format.DateFormat
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.omni.sync.logic.terminal.PhoneCommandEntry
import omni.ui.*
import java.util.Date

/** Lines of output shown before "Show all". */
private const val PREVIEW_LINES = 12

/** One row of the list: a command typed here, or a run of agent commands in between. */
private sealed interface CommandRow {
    data class Typed(val entry: PhoneCommandEntry) : CommandRow
    data class Agents(val entries: List<PhoneCommandEntry>) : CommandRow
}

/** Newest first. Neighbouring agent commands are joined, because an agent easily sends dozens. */
private fun rowsOf(entries: List<PhoneCommandEntry>): List<CommandRow> {
    val rows = mutableListOf<CommandRow>()
    entries.asReversed().forEach { entry ->
        val last = rows.lastOrNull()
        when {
            !entry.fromAgent -> rows += CommandRow.Typed(entry)
            last is CommandRow.Agents -> rows[rows.lastIndex] = CommandRow.Agents(last.entries + entry)
            else -> rows += CommandRow.Agents(listOf(entry))
        }
    }
    return rows
}

/**
 * Commands run on this phone with their output, newest first (Commands screen, "Local phone").
 * [onStop] gets a command ID. [onClear] gets one too, or null for the whole list.
 */
@Composable
fun PhoneCommandList(
    entries: List<PhoneCommandEntry>,
    onRun: (String) -> Unit,
    onEdit: (String) -> Unit,
    onStop: (String) -> Unit,
    onClear: (String?) -> Unit,
    modifier: Modifier = Modifier
) {
    val clipboard = LocalClipboardManager.current
    val listState = rememberLazyListState()
    val rows = remember(entries) { rowsOf(entries) }
    val typed = entries.filterNot { it.fromAgent }

    // Jump to a command that was just typed. Agent commands leave the scroll position alone.
    LaunchedEffect(typed.lastOrNull()?.id) { listState.scrollToItem(0) }

    if (entries.isEmpty()) {
        Column(modifier.padding(top = OmniSpace.S6), verticalArrangement = Arrangement.spacedBy(OmniSpace.S3)) {
            Text("Output of commands on this phone appears here.", color = OmniColors.Muted,
                style = MaterialTheme.typography.bodyMedium)
            OmniButton(onClick = { onRun("help") }) { Text("Show available commands") }
        }
        return
    }

    Column(modifier) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            SectionLabel("Output", Modifier.weight(1f))
            OmniButton(
                onClick = {
                    clipboard.setText(AnnotatedString(typed.joinToString("\n\n") { "$ ${it.command}\n${it.output.trimEnd()}" }))
                },
                variant = OmniButtonVariant.Ghost,
                enabled = typed.isNotEmpty(),
                contentPadding = PaddingValues(horizontal = OmniSpace.S3)
            ) {
                Icon(Icons.Outlined.ContentCopy, null, Modifier.size(18.dp))
                Spacer(Modifier.width(OmniSpace.S2))
                Text("Copy all")
            }
            OmniButton(
                onClick = { onClear(null) },
                variant = OmniButtonVariant.Ghost,
                enabled = entries.any { !it.active },
                contentPadding = PaddingValues(horizontal = OmniSpace.S3)
            ) {
                Icon(Icons.Outlined.DeleteSweep, null, Modifier.size(18.dp))
                Spacer(Modifier.width(OmniSpace.S2))
                Text("Clear")
            }
        }
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxWidth().weight(1f),
            contentPadding = PaddingValues(vertical = OmniSpace.S2),
            verticalArrangement = Arrangement.spacedBy(OmniSpace.S2)
        ) {
            items(rows, key = {
                // The oldest command names a run of agent commands, so it keeps its key while it grows.
                when (it) { is CommandRow.Typed -> it.entry.id; is CommandRow.Agents -> it.entries.last().id }
            }) { row ->
                when (row) {
                    is CommandRow.Typed -> TypedCommand(row.entry, onRun, onEdit, onStop, onClear) {
                        clipboard.setText(AnnotatedString(it))
                    }
                    is CommandRow.Agents -> AgentCommands(row.entries, onStop)
                }
            }
        }
    }
}

@Composable
private fun TypedCommand(
    entry: PhoneCommandEntry,
    onRun: (String) -> Unit,
    onEdit: (String) -> Unit,
    onStop: (String) -> Unit,
    onClear: (String?) -> Unit,
    onCopy: (String) -> Unit
) {
    val context = LocalContext.current
    var showAll by remember(entry.id) { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    val output = entry.output.trimEnd()
    val lines = remember(output) { output.lines() }
    val long = lines.size > PREVIEW_LINES
    val shape = MaterialTheme.shapes.large

    Column(Modifier.fillMaxWidth().clip(shape).background(OmniColors.Surface).border(1.dp, OmniColors.Border, shape)) {
        Row(Modifier.fillMaxWidth().padding(start = OmniSpace.S3), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(vertical = OmniSpace.S2)) {
                Text(entry.command, fontFamily = FontFamily.Monospace, color = OmniColors.Text,
                    style = MaterialTheme.typography.bodyMedium, maxLines = 3, overflow = TextOverflow.Ellipsis)
                Text(DateFormat.getTimeFormat(context).format(Date(entry.sentAt)),
                    color = OmniColors.Faint, style = MaterialTheme.typography.bodySmall)
            }
            CommandStatus(entry)
            if (entry.active) {
                OmniIconButton(onClick = { onStop(entry.id) }) { Icon(Icons.Outlined.Stop, "Stop command") }
            }
            Box {
                OmniIconButton(onClick = { menu = true }) { Icon(Icons.Outlined.MoreVert, "Command options") }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    @Composable fun option(label: String, enabled: Boolean = true, action: () -> Unit) =
                        DropdownMenuItem(text = { Text(label) }, enabled = enabled, onClick = { menu = false; action() })
                    option("Copy output", output.isNotEmpty()) { onCopy(output) }
                    option("Copy command") { onCopy(entry.command) }
                    option("Run again") { onRun(entry.command) }
                    option("Edit and run") { onEdit(entry.command) }
                    option("Remove", !entry.active) { onClear(entry.id) }
                }
            }
        }
        if (output.isNotEmpty()) {
            HorizontalDivider(color = OmniColors.Border)
            // While a command runs, its latest lines matter. Afterwards the first ones do.
            val shown = when {
                showAll || !long -> output
                entry.active -> lines.takeLast(PREVIEW_LINES).joinToString("\n")
                else -> lines.take(PREVIEW_LINES).joinToString("\n")
            }
            SelectionContainer(Modifier.fillMaxWidth().padding(OmniSpace.S3)) {
                Text(shown, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall,
                    color = if (entry.state == "Failed") OmniColors.Bad else OmniColors.Muted)
            }
            if (long) {
                Text(
                    if (showAll) "Show less" else "Show all ${lines.size} lines",
                    color = OmniColors.AccentText,
                    style = MaterialTheme.typography.labelMedium,
                    modifier = Modifier.fillMaxWidth().clickable { showAll = !showAll }
                        .heightIn(min = OmniControlHeight).wrapContentHeight().padding(horizontal = OmniSpace.S3)
                )
            }
        }
    }
}

/** Only says something when there is something to say: a finished command needs no badge. */
@Composable
private fun CommandStatus(entry: PhoneCommandEntry) = when (entry.state) {
    "Completed" -> Unit
    "Failed" -> StatusBadge(entry.exitCode?.takeIf { it > 0 }?.let { "Failed, exit $it" } ?: "Failed", Tone.Bad)
    "Stopped" -> StatusBadge("Stopped", Tone.Warn)
    "Running" -> StatusBadge("Running", Tone.Info)
    else -> StatusBadge("Waiting", Tone.Neutral)
}

/** Agent commands only have a name here, their output went to the agent. Tap for the separate commands. */
@Composable
private fun AgentCommands(entries: List<PhoneCommandEntry>, onStop: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val names = entries.asReversed().map { it.command }.distinct().joinToString(", ")
    val failed = entries.count { it.state == "Failed" }
    val current = entries.lastOrNull { it.active }

    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().clickable { open = !open }.heightIn(min = OmniControlHeight)
                .padding(horizontal = OmniSpace.S3),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(OmniSpace.S2)
        ) {
            Text(
                if (entries.size == 1) "Agent command: $names" else "${entries.size} agent commands: $names",
                Modifier.weight(1f), color = OmniColors.Muted, style = MaterialTheme.typography.bodySmall,
                maxLines = 1, overflow = TextOverflow.Ellipsis
            )
            if (failed > 0) StatusBadge("$failed failed", Tone.Bad)
            if (current != null) {
                StatusBadge("Running", Tone.Info)
                OmniIconButton(onClick = { onStop(current.id) }) { Icon(Icons.Outlined.Stop, "Stop agent command") }
            }
        }
        if (open) entries.forEach { entry ->
            Row(
                Modifier.fillMaxWidth().padding(start = OmniSpace.S6, end = OmniSpace.S3, top = OmniSpace.S1, bottom = OmniSpace.S1),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(OmniSpace.S2)
            ) {
                Text(DateFormat.getTimeFormat(context).format(Date(entry.sentAt)), color = OmniColors.Faint,
                    style = MaterialTheme.typography.bodySmall)
                Text(entry.command, Modifier.weight(1f), color = OmniColors.Muted, fontFamily = FontFamily.Monospace,
                    style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                CommandStatus(entry)
            }
        }
    }
}
