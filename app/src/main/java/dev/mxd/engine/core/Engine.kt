package dev.mxd.engine.core

import android.content.Context
import android.content.Intent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File

sealed interface EngineState {
    data object Stopped : EngineState
    data class Starting(val step: String) : EngineState
    data class Running(val info: EngineStatus) : EngineState
    data object Stopping : EngineState
    data class Failed(val message: String) : EngineState
}

/** The one engine this app runs. The service changes its state, the screens read it. */
class Engine(private val context: Context) {
    val settings = Settings(context)
    val api = EngineApi(settings.token)
    val dir: File get() = File(context.filesDir, "engine")

    internal val mutableState = MutableStateFlow<EngineState>(EngineState.Stopped)
    internal val mutableForwards = MutableStateFlow<List<Pair<PublishedPort, Forward>>>(emptyList())
    val state: StateFlow<EngineState> = mutableState.asStateFlow()

    /** Ports that are open on the phone right now. */
    val forwards = mutableForwards.asStateFlow()

    fun start() {
        when (state.value) {
            is EngineState.Stopped, is EngineState.Failed ->
                context.startForegroundService(Intent(context, EngineService::class.java))
            else -> Unit
        }
    }

    fun stop() {
        if (state.value is EngineState.Running || state.value is EngineState.Starting) {
            context.startService(Intent(context, EngineService::class.java).setAction(EngineService.ACTION_STOP))
        }
    }

    fun consoleLog(): String = File(dir, "console.log").takeIf { it.exists() }?.readText()?.takeLast(20_000).orEmpty()
    fun qemuLog(): String = File(dir, "qemu.log").takeIf { it.exists() }?.readText()?.takeLast(20_000).orEmpty()
}
