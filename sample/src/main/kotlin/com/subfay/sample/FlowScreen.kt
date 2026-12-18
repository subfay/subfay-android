package com.subfay.sample

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Divider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

/** One flow per screen: what it does, its inputs and buttons, and the log underneath. */
@Composable
fun FlowScreen(title: String, explanation: String, content: @Composable () -> Unit) {
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(title, style = MaterialTheme.typography.headlineSmall)
        Text(explanation, color = Color.Gray)
        content()
        Divider(Modifier.padding(vertical = 8.dp))
        LogView()
    }
}

/** A button that runs one flow and is disabled while it runs. */
@Composable
fun ActionButton(label: String, onClick: suspend () -> Unit) {
    val scope = rememberCoroutineScope()
    var running by remember { mutableStateOf(false) }
    Button(
        enabled = !running,
        modifier = Modifier.fillMaxWidth(),
        onClick = {
            running = true
            scope.launch {
                try {
                    onClick()
                } finally {
                    running = false
                }
            }
        },
    ) { Text(label) }
}
