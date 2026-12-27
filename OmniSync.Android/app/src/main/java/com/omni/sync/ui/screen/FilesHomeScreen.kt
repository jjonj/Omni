package com.omni.sync.ui.screen

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.omni.sync.viewmodel.FilesViewModel
import omni.ui.OmniColors

/** The Files screen: the PC's files (through the Hub) or this phone's own storage. */
@Composable
fun FilesHomeScreen(filesViewModel: FilesViewModel, parentPadding: PaddingValues = PaddingValues(0.dp)) {
    val main = filesViewModel.mainViewModel
    val onPhone by main.filesOnPhone.collectAsState()
    // The insets are used up here, so the PC screen's own top bar doesn't add them again.
    Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.statusBars)) {
        TabRow(selectedTabIndex = if (onPhone) 1 else 0) {
            listOf(false to "PC", true to "Phone").forEach { (phone, label) ->
                Tab(selected = onPhone == phone, onClick = { main.showPhoneFiles(phone) }, text = { Text(label) },
                    selectedContentColor = OmniColors.Text, unselectedContentColor = OmniColors.Muted)
            }
        }
        Box(Modifier.weight(1f)) {
            if (onPhone) PhoneFilesScreen(main, parentPadding)
            else FilesScreen(filesViewModel = filesViewModel, parentPadding = parentPadding)
        }
    }
}
