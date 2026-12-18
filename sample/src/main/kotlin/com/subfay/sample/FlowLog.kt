package com.subfay.sample

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class LogKind { CALL, OK, ERROR, INFO }

data class LogLine(val at: Date, val kind: LogKind, val text: String)

/** The log under every screen: each SDK call, its result and any error. */
object FlowLog {
    val lines = mutableStateListOf<LogLine>()

    fun write(kind: LogKind, text: String, data: Any? = null) {
        lines.add(0, LogLine(Date(), kind, if (data == null) text else "$text\n$data"))
    }

    fun clear() = lines.clear()

    /** Runs one SDK call; logs it and returns null on failure instead of throwing. */
    suspend fun <T> run(label: String, call: suspend () -> T): T? {
        write(LogKind.CALL, "→ $label")
        return try {
            val result = call()
            write(LogKind.OK, "✓ $label", if (result == null || result == Unit) "done" else result)
            result
        } catch (e: Exception) {
            write(LogKind.ERROR, "✗ $label", "${e.javaClass.simpleName}: ${e.message}")
            null
        }
    }
}

private val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.US)

@Composable
fun LogView() {
    Column(Modifier.fillMaxWidth()) {
        Row {
            Text("Log", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(vertical = 12.dp))
            Spacer(Modifier.weight(1f))
            TextButton(onClick = FlowLog::clear) { Text("Clear") }
        }
        if (FlowLog.lines.isEmpty()) Text("Calls and their results show here.", color = Color.Gray)
        FlowLog.lines.forEach { line ->
            Text(
                "${timeFormat.format(line.at)} ${line.text}",
                fontFamily = FontFamily.Monospace,
                fontSize = 12.sp,
                color = when (line.kind) {
                    LogKind.OK -> Color(0xFF2E7D32)
                    LogKind.ERROR -> Color(0xFFC62828)
                    LogKind.INFO -> Color(0xFF1565C0)
                    LogKind.CALL -> Color.Gray
                },
                modifier = Modifier.padding(vertical = 2.dp),
            )
        }
    }
}
