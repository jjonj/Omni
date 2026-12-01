package com.omni.sync.ui.screen

import com.omni.sync.ui.components.OmniFormField
import com.omni.sync.ui.components.OmniPanel
import omni.ui.OmniIconButton

import android.widget.Toast
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.omni.sync.viewmodel.FilesViewModel
import java.text.SimpleDateFormat
import java.util.Locale
import omni.ui.OmniButton
import omni.ui.OmniButtonVariant

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun DownloadedVideosScreen(
    modifier: Modifier = Modifier,
    filesViewModel: FilesViewModel = viewModel(),
    onBack: () -> Unit
) {
    val downloadedVideos by filesViewModel.downloadedVideos.collectAsState()
    val context = LocalContext.current
    
    var selectedVideo by remember { mutableStateOf<com.omni.sync.data.model.DownloadedVideo?>(null) }
    var showPasswordDialog by remember { mutableStateOf(false) }
    var showDeleteDialog by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Downloaded Videos") },
                navigationIcon = {
                    OmniIconButton(onClick = onBack) {
                        Icon(Icons.Filled.ArrowBack, "Back")
                    }
                }
            )
        },
        modifier = modifier
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .padding(innerPadding)
                .fillMaxSize()
        ) {
            if (downloadedVideos.isEmpty()) {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    Text("No downloaded videos")
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                ) {
                    items(downloadedVideos) { video ->
                        OmniPanel(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 4.dp)
                                .combinedClickable(
                                    onClick = {
                                        if (video.isEncrypted) {
                                            selectedVideo = video
                                            showPasswordDialog = true
                                        } else {
                                            filesViewModel.openDownloadedFile(video)
                                        }
                                    },
                                    onLongClick = {
                                        selectedVideo = video
                                        showDeleteDialog = true
                                    }
                                ),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(16.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = Icons.Default.PlayArrow,
                                    contentDescription = "Video",
                                    modifier = Modifier.size(40.dp)
                                )
                                Spacer(Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(
                                            text = video.fileName,
                                            style = MaterialTheme.typography.bodyLarge
                                        )
                                        if (video.isEncrypted) {
                                            Spacer(Modifier.width(8.dp))
                                            Icon(
                                                imageVector = Icons.Default.Lock,
                                                contentDescription = "Encrypted",
                                                modifier = Modifier.size(16.dp),
                                                tint = MaterialTheme.colorScheme.primary
                                            )
                                        }
                                    }
                                    Spacer(Modifier.height(4.dp))
                                    Text(
                                        text = String.format("%.2f MB", video.fileSize / 1024.0 / 1024.0),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    Text(
                                        text = SimpleDateFormat("MMM dd, yyyy HH:mm", Locale.getDefault()).format(video.downloadDate),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                OmniIconButton(
                                    onClick = {
                                        selectedVideo = video
                                        showDeleteDialog = true
                                    }
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Delete,
                                        contentDescription = "Delete",
                                        tint = MaterialTheme.colorScheme.error
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // Password dialog for encrypted videos
    if (showPasswordDialog && selectedVideo != null) {
        var password by remember { mutableStateOf("") }
        
        AlertDialog(
            onDismissRequest = { showPasswordDialog = false },
            title = { Text("Enter Password") },
            text = {
                OmniFormField(
                    value = password,
                    onValueChange = { password = it },
                    label = { Text("Password") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                OmniButton(
                    onClick = {
                        showPasswordDialog = false
                        filesViewModel.openDownloadedFile(selectedVideo!!, password)
                        password = ""
                    },
                    variant = OmniButtonVariant.Primary
                ) {
                    Text("Play")
                }
            },
            dismissButton = {
                OmniButton(onClick = { 
                    showPasswordDialog = false
                    password = ""
                },
                    variant = OmniButtonVariant.Ghost) {
                    Text("Cancel")
                }
            }
        )
    }

    // Delete confirmation dialog
    if (showDeleteDialog && selectedVideo != null) {
        AlertDialog(
            onDismissRequest = { showDeleteDialog = false },
            title = { Text("Delete Video") },
            text = { Text("Are you sure you want to delete '${selectedVideo!!.fileName}'? This cannot be undone.") },
            confirmButton = {
                OmniButton(
                    onClick = {
                        filesViewModel.deleteDownloadedVideo(selectedVideo!!)
                        showDeleteDialog = false
                        Toast.makeText(context, "Video deleted", Toast.LENGTH_SHORT).show()
                    },
                    variant = OmniButtonVariant.Danger) {
                    Text("Delete")
                }
            },
            dismissButton = {
                OmniButton(onClick = { showDeleteDialog = false }, variant = OmniButtonVariant.Ghost) {
                    Text("Cancel")
                }
            }
        )
    }
}
