package dev.ghost.nearbyim.next

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import dev.ghost.nearbyim.AndroidText
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

internal data class ChatCalendar(val zone: ZoneId, val today: LocalDate) {
    fun day(time: Long): LocalDate? =
        if (time > 0) Instant.ofEpochMilli(time).atZone(zone).toLocalDate() else null

    companion object {
        fun current(): ChatCalendar = ZoneId.systemDefault().let { ChatCalendar(it, LocalDate.now(it)) }
    }
}

@Composable
internal fun rememberChatCalendar(): ChatCalendar {
    val context = LocalContext.current
    val calendar = remember { mutableStateOf(ChatCalendar.current()) }
    DisposableEffect(context) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                calendar.value = ChatCalendar.current()
            }
        }
        val changes = IntentFilter(Intent.ACTION_DATE_CHANGED).apply {
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
            addAction(Intent.ACTION_TIME_CHANGED)
        }
        ContextCompat.registerReceiver(context, receiver, changes, ContextCompat.RECEIVER_NOT_EXPORTED)
        onDispose { context.unregisterReceiver(receiver) }
    }
    return calendar.value
}

@Composable
internal fun ChatDayHeading(time: Long, day: LocalDate, today: LocalDate) {
    val context = LocalContext.current
    val label = when (day) {
        today -> t("today")
        today.minusDays(1) -> t("yesterday")
        else -> remember(context, time, day) { AndroidText.date(context, time, "yMMMd") }
    }
    Box(Modifier.fillMaxWidth().padding(vertical = 8.dp), contentAlignment = Alignment.Center) {
        Text(label, Modifier.semantics { heading() }, style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
