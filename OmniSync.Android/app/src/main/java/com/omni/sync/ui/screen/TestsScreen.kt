package com.omni.sync.ui.screen

import android.content.Intent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.omni.sync.CallAudioProbeActivity
import omni.ui.OmniButton
import omni.ui.OmniButtonVariant

/** A persistent home for opt-in experiments and disposable diagnostic tools. */
@Composable
fun TestsScreen() {
    val context = LocalContext.current
    var showSwipePrototype by remember { mutableStateOf(false) }
    if (showSwipePrototype) {
        SwipePrototypeScreen(onBack = { showSwipePrototype = false })
        return
    }
    Column(Modifier.fillMaxSize().padding(20.dp)) {
        Text("Prototypes")
        Text("Experimental features and diagnostics. Nothing runs automatically.")
        OmniButton(onClick = { showSwipePrototype = true }, variant = OmniButtonVariant.Primary) {
            Text("English swipe / Danish tap keyboard")
        }
        OmniButton(onClick = { context.startActivity(Intent(context, CallAudioProbeActivity::class.java)) }, variant = OmniButtonVariant.Primary) {
            Text("Call audio capture probe")
        }
    }
}
