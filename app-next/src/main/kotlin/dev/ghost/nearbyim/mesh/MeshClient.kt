package dev.ghost.nearbyim.mesh

import android.content.Context
import android.content.Intent
import android.os.SystemClock
import androidx.core.content.ContextCompat
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map

/** UI-facing commands only. MeshService exclusively owns processes, radios, and workers. */
object MeshClient {
    private val mutableState = MutableStateFlow(MeshSnapshot())
    val state: StateFlow<MeshSnapshot> = mutableState.asStateFlow()
    private val gate = Any()
    private var request = 0L
    private var sendSequence = SystemClock.elapsedRealtimeNanos() / 1_000

    internal fun selectMode(context: Context, mode: String) {
        if (start(context, mode)) MeshReception.selectMode(context, mode)
    }

    private fun start(context: Context, mode: String): Boolean = synchronized(gate) {
        val snapshot = mutableState.value
        if ((snapshot.running || snapshot.starting) && snapshot.mode == mode) return@synchronized true
        val error = MeshAndroidPlatform.guard(context, mode)
        if (error != null) {
            mutableState.value = snapshot.copy(error = error)
            return@synchronized false
        }
        val token = request + 1
        val accepted = try {
            ContextCompat.startForegroundService(context, Intent(context, MeshService::class.java)
                .setAction(MeshService.START).putExtra(MeshService.TOKEN, token)
                .putExtra(MeshService.MODE, mode)) != null
        } catch (_: RuntimeException) {
            false
        }
        if (!accepted) {
            // Preserve the current radio and service generation if Android refuses the new start.
            mutableState.value = snapshot.copy(error = "mesh_service_unavailable")
            return@synchronized false
        }
        request = token
        mutableState.value = snapshot.copy(running = false, starting = true, mode = mode, relay = true,
            localKey = "", neighbors = emptyList(), error = "", notice = "mesh_hardware_pending", rejectedRequest = null)
        true
    }

    internal suspend fun restoreReception(context: Context, radios: Flow<Unit>) {
        // The caller is the resumed Activity. Runtime reconnection within a running radio stays with the service.
        val availability = combine(MeshReception.modes(context), radios) { mode, _ ->
            mode to mode?.let { MeshAndroidPlatform.guard(context, it) }
        }.distinctUntilChanged()
        var retries = 0
        var lastAvailability: Pair<String?, String?>? = null
        combine(
            availability,
            state.map { it.running to it.starting }.distinctUntilChanged(),
        ) { available, phase -> available to phase }.collectLatest { (available, phase) ->
            val (mode, blocked) = available
            val (running, starting) = phase
            if (running || available != lastAvailability) retries = 0
            lastAvailability = available
            if (mode == null || running || starting || retries >= 4) return@collectLatest
            if (blocked != null) {
                if (!running && !starting) synchronized(gate) {
                    val snapshot = mutableState.value
                    if (!snapshot.running && !snapshot.starting) mutableState.value = snapshot.copy(mode = mode, error = blocked)
                }
                return@collectLatest
            }
            if (retries > 0) delay(2_000L shl (retries - 1))
            if (MeshReception.mode(context) != mode || state.value.running || state.value.starting) return@collectLatest
            retries++
            start(context, mode)
        }
    }

    fun send(context: Context, text: String, nickname: String): String? = send(context, text, nickname, null)

    internal suspend fun reply(context: Context, text: String, nickname: String, token: Long?): Boolean {
        if (token == null || !isCurrent(token)) return false
        val request = send(context, text, nickname, token) ?: return false
        return kotlinx.coroutines.withTimeoutOrNull(5_000) {
            val result = state.first { snapshot -> !isCurrent(token) || !snapshot.running ||
                snapshot.rejectedRequest == request || snapshot.messages.any { it.sendRequest == request } }
            result.messages.any { it.sendRequest == request }
        } ?: false
    }

    private fun send(context: Context, text: String, nickname: String, expected: Long?): String? {
        val body = MeshText.withNickname(text, nickname)
        if (text.isBlank() || !MeshText.validBody(body)) {
            synchronized(gate) { mutableState.value = mutableState.value.copy(error = "mesh_send_invalid") }
            return null
        }
        val sendRequest = synchronized(gate) { "s${++sendSequence}" }
        return if (command(context, MeshService.SEND, expected) {
            putExtra(MeshService.TEXT, body)
            putExtra(MeshService.SEND_REQUEST, sendRequest)
        }) sendRequest else null
    }

    private fun command(context: Context, action: String, expected: Long? = null, extras: Intent.() -> Unit): Boolean {
        val token = synchronized(gate) {
            if (!mutableState.value.running || expected != null && request != expected) return false
            request
        }
        val started = try {
            context.startService(Intent(context, MeshService::class.java).setAction(action)
                .putExtra(MeshService.TOKEN, token).apply(extras)) != null
        } catch (_: RuntimeException) {
            false
        }
        if (!started) synchronized(gate) {
            if (token == request) mutableState.value = mutableState.value.copy(error = "mesh_service_unavailable")
        }
        return started
    }

    internal fun isCurrent(token: Long): Boolean = synchronized(gate) { token == request }
    internal fun publish(token: Long, snapshot: MeshSnapshot) {
        synchronized(gate) { if (token == request) mutableState.value = snapshot }
    }
    internal fun serviceEnded(token: Long) {
        synchronized(gate) { if (token == request) mutableState.value = stopped(mutableState.value) }
    }
    private fun stopped(snapshot: MeshSnapshot): MeshSnapshot = snapshot.copy(running = false, starting = false,
        relay = false, neighbors = emptyList(), messages = snapshot.messages.map {
            if (it.own && it.state == "queued") it.copy(state = "stopped_unconfirmed") else it
        })
}
