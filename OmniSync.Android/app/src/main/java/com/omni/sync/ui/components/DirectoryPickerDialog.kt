package com.omni.sync.ui.components

import omni.ui.OmniSwitch
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.omni.sync.data.model.FileSystemEntry
import com.omni.sync.data.repository.SignalRClient
import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers
import io.reactivex.rxjava3.schedulers.Schedulers
import omni.ui.OmniButton
import omni.ui.OmniButtonVariant

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DirectoryPickerDialog(
    signalRClient: SignalRClient,
    isConnected: Boolean,
    initialTerminalMode: Boolean = false,
    onDismiss: () -> Unit,
    onConfirm: (String, Boolean) -> Unit
) {
    var currentPath by remember { mutableStateOf("") }
    var entries by remember { mutableStateOf<List<FileSystemEntry>>(emptyList()) }
    var isLoading by remember { mutableStateOf(false) }
    var isTerminalMode by remember { mutableStateOf(initialTerminalMode) }

    LaunchedEffect(currentPath, isConnected) {
        if (!isConnected) return@LaunchedEffect
        
        isLoading = true
        signalRClient.listDirectory(currentPath)
            ?.subscribeOn(Schedulers.io())
            ?.observeOn(AndroidSchedulers.mainThread())
            ?.subscribe({ result ->
                entries = result
                isLoading = false
            }, {
                isLoading = false
            })
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Select Destination Folder") },
        text = {
            Column(modifier = Modifier.fillMaxWidth().height(400.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp)
                ) {
                    Text("Terminal Mode", modifier = Modifier.weight(1f))
                    OmniSwitch(checked = isTerminalMode, onCheckedChange = { isTerminalMode = it })
                }

                Text(
                    text = if (currentPath.isEmpty()) "/" else currentPath,
                    style = MaterialTheme.typography.labelSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(bottom = 8.dp)
                )
                
                if (isLoading) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }

                Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                    LazyColumn(modifier = Modifier.fillMaxSize()) {
                        if (currentPath.isNotEmpty()) {
                            item {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            currentPath = getParentPath(currentPath)
                                        }
                                        .padding(vertical = 12.dp)
                                ) {
                                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null)
                                    Spacer(Modifier.width(12.dp))
                                    Text("..", style = MaterialTheme.typography.bodyLarge)
                                }
                            }
                        }
                        
                        items(entries.filter { it.isDirectory && it.name != ".." }) { entry ->
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        currentPath = entry.path
                                    }
                                    .padding(vertical = 12.dp)
                            ) {
                                Icon(Icons.Default.Folder, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                                Spacer(Modifier.width(12.dp))
                                Text(entry.name, style = MaterialTheme.typography.bodyLarge)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            OmniButton(
                onClick = { onConfirm(currentPath, isTerminalMode) },
                enabled = currentPath.isNotEmpty() || entries.isNotEmpty(), // Allow selecting root if we can see it
                variant = OmniButtonVariant.Primary
            ) {
                Text("Select Current")
            }
        },
        dismissButton = {
            OmniButton(onClick = onDismiss, variant = OmniButtonVariant.Ghost) {
                Text("Cancel")
            }
        }
    )
}

private fun getParentPath(path: String): String {
    if (path.isEmpty()) return ""
    val separator = if (path.contains("/")) "/" else "\\"
    if (path.length <= 3 && path.contains(":")) return ""
    val lastIndex = path.lastIndexOf(separator)
    if (lastIndex > 0) {
        val parent = path.substring(0, lastIndex)
        if (parent.endsWith(":")) return parent + separator
        return parent
    }
    return ""
}
