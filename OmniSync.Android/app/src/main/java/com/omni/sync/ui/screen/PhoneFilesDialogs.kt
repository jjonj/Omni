package com.omni.sync.ui.screen

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.text.format.DateUtils
import android.webkit.MimeTypeMap
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.core.content.FileProvider
import com.omni.sync.viewmodel.*
import omni.ui.*
import java.io.File

// Dialogs, text editor and Android intents of the phone tab. The explorer itself is PhoneFilesScreen.kt.

/** Only one dialog is open at a time. */
internal sealed interface PhoneDialog {
    data class Name(val title: String, val action: String, val start: String, val done: (String) -> Unit) : PhoneDialog
    data class Delete(val files: List<File>) : PhoneDialog
    data class Extract(val file: File) : PhoneDialog
    data class Details(val items: List<PhoneItem>) : PhoneDialog
}

@Composable
internal fun PhoneDialogs(vm: PhoneFilesViewModel, open: PhoneDialog, onClose: () -> Unit) = when (open) {
    is PhoneDialog.Name -> NameDialog(vm, open, onClose)
    is PhoneDialog.Details -> DetailsDialog(vm, open.items, onClose)
    is PhoneDialog.Extract -> ConfirmDialog("Extract ${open.file.name}?", "The files go into a new folder next to it.",
        "Extract", OmniButtonVariant.Primary, onClose) { vm.unzip(open.file) }
    is PhoneDialog.Delete -> ConfirmDialog(
        if (open.files.size == 1) "Delete ${open.files[0].name}?" else "Delete ${open.files.size} items?",
        "This can't be undone. Folders are deleted with everything in them.",
        "Delete", OmniButtonVariant.Danger, onClose) { vm.delete(open.files) }
}

@Composable
private fun ConfirmDialog(
    title: String, body: String, action: String, variant: OmniButtonVariant,
    onClose: () -> Unit, onConfirm: () -> Unit
) = AlertDialog(
    onDismissRequest = onClose,
    title = { Text(title) },
    text = { Text(body) },
    confirmButton = { OmniButton(onClick = { onClose(); onConfirm() }, variant = variant) { Text(action) } },
    dismissButton = { OmniButton(onClick = onClose, variant = OmniButtonVariant.Ghost) { Text("Cancel") } }
)

@Composable
private fun NameDialog(vm: PhoneFilesViewModel, open: PhoneDialog.Name, onClose: () -> Unit) {
    var name by remember { mutableStateOf(open.start) }
    val problem = vm.nameProblem(name)
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(open.title) },
        text = { OmniTextField(name, { name = it }, "Name", error = problem.takeIf { name.isNotEmpty() }) },
        confirmButton = {
            OmniButton(onClick = { onClose(); open.done(name.trim()) }, variant = OmniButtonVariant.Primary,
                enabled = problem == null) { Text(open.action) }
        },
        dismissButton = { OmniButton(onClick = onClose, variant = OmniButtonVariant.Ghost) { Text("Cancel") } }
    )
}

@Composable
private fun DetailsDialog(vm: PhoneFilesViewModel, items: List<PhoneItem>, onClose: () -> Unit) {
    val context = LocalContext.current
    val total by produceState<PhoneDetails?>(null) { value = vm.details(items.map { it.file }) }
    val single = items.singleOrNull()
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(single?.name ?: "${items.size} items") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(OmniSpace.S3)) {
                DetailLine("Size", total?.let { sizeText(it.size) } ?: "Counting")
                if (single == null || single.isFolder) total?.let {
                    // A single folder counts itself too.
                    DetailLine("Contains", "${it.files} files and ${it.folders - if (single != null) 1 else 0} folders")
                }
                if (single != null) {
                    DetailLine("Changed", dateOf(context, single.modified))
                    DetailLine("Path", single.file.path)
                }
            }
        },
        confirmButton = { OmniButton(onClick = onClose) { Text("Close") } }
    )
}

@Composable
private fun DetailLine(label: String, value: String) = Column {
    SectionLabel(label)
    Text(value, color = OmniColors.Text, style = MaterialTheme.typography.bodyMedium)
}

/** Editor for small text files. [active] is false while another screen covers this one. */
@Composable
internal fun PhoneTextEditor(
    vm: PhoneFilesViewModel, open: PhoneText, parentPadding: PaddingValues, active: Boolean, modifier: Modifier
) {
    var content by remember(open.file) { mutableStateOf(open.original) }
    var leaving by remember { mutableStateOf(false) }
    val changed = content != open.original
    fun close() { if (changed) leaving = true else vm.closeText() }
    BackHandler(enabled = active) { close() }

    // The navigation bar's height is already left free below, so the keyboard padding must not add it again.
    Column(modifier.fillMaxWidth().consumeWindowInsets(PaddingValues(bottom = parentPadding.calculateBottomPadding())).imePadding()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = OmniSpace.S2), verticalAlignment = Alignment.CenterVertically) {
            OmniIconButton(onClick = { close() }) { Icon(Icons.Outlined.Close, "Close file") }
            Text(open.file.name, Modifier.weight(1f).padding(horizontal = OmniSpace.S2),
                style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            OmniButton(onClick = { vm.saveText(content) }, variant = OmniButtonVariant.Primary, enabled = changed) { Text("Save") }
        }
        HorizontalDivider()
        BasicTextField(
            value = content,
            onValueChange = { content = it },
            textStyle = MaterialTheme.typography.bodySmall.copy(color = OmniColors.Text, fontFamily = FontFamily.Monospace),
            cursorBrush = SolidColor(OmniColors.Accent),
            modifier = Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(OmniSpace.S4)
        )
    }
    if (leaving) ConfirmDialog("Discard your changes?", "The file stays as it was last saved.", "Discard changes",
        OmniButtonVariant.Danger, { leaving = false }) { vm.closeText() }
}

// ---- Helpers ----

internal fun sizeText(bytes: Long): String = if (bytes == 0L) "0 B" else formatBytes(bytes)

internal fun dateOf(context: Context, time: Long): String = DateUtils.formatDateTime(context, time,
    DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_YEAR or DateUtils.FORMAT_ABBREV_MONTH or DateUtils.FORMAT_SHOW_TIME)

private fun mimeOf(file: File): String =
    MimeTypeMap.getSingleton().getMimeTypeFromExtension(file.extension.lowercase()) ?: "*/*"

private val textExtensions = setOf("txt", "md", "log", "json", "xml", "csv", "ini", "cfg", "conf", "properties", "yml",
    "yaml", "toml", "js", "ts", "css", "kt", "java", "py", "sh", "ps1", "bat", "cs", "rs", "sql", "srt", "vtt")

/** Files a tap opens in the built-in editor. Any other file can still use "Open as text". */
internal fun isTextLike(file: File): Boolean = file.extension.lowercase() in textExtensions

private fun uriOf(context: Context, file: File): Uri =
    FileProvider.getUriForFile(context, context.packageName + ".fileprovider", file)

/** Opens the file in another app, which gets access to this one file only. */
internal fun openWith(context: Context, file: File, choose: Boolean = false) {
    val view = Intent(Intent.ACTION_VIEW).setDataAndType(uriOf(context, file), mimeOf(file))
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    try {
        context.startActivity(if (choose) Intent.createChooser(view, null) else view)
    } catch (_: ActivityNotFoundException) {
        Toast.makeText(context, "No app on this phone opens this kind of file", Toast.LENGTH_SHORT).show()
    }
}

internal fun share(context: Context, files: List<File>) {
    val uris = ArrayList(files.map { uriOf(context, it) })
    val send = if (uris.size == 1) Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris[0])
        else Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
    send.type = files.map(::mimeOf).distinct().singleOrNull() ?: "*/*"
    // The chosen app is only given access to files listed in the clip data.
    send.clipData = ClipData.newRawUri(null, uris[0]).apply { uris.drop(1).forEach { addItem(ClipData.Item(it)) } }
    send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    context.startActivity(Intent.createChooser(send, null))
}

/** Opens Android's "All files access" page for Omni. Needed from Android 11 on. */
internal fun askForAccess(context: Context) = try {
    context.startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:${context.packageName}")))
} catch (_: ActivityNotFoundException) {
    context.startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
}
