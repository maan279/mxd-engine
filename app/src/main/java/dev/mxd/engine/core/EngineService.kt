package dev.mxd.engine.core

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.app.ServiceCompat
import dev.mxd.engine.App
import dev.mxd.engine.MainActivity
import dev.mxd.engine.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.NonCancellable
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Keeps the engine alive: starts it as root, waits for Docker, watches it, shuts it down cleanly. */
class EngineService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val engine get() = (application as App).engine
    private val root by lazy { Root(File(applicationInfo.nativeLibraryDir, "libmxd.so"), engine.dir) }
    private var main: Job? = null
    @Volatile private var process: Process? = null
    @Volatile private var stopping = false
    private lateinit var wakeLock: PowerManager.WakeLock

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(CHANNEL, "Engine", NotificationManager.IMPORTANCE_LOW))
        wakeLock = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "mxd:engine")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Android requires this promptly after every startForegroundService call.
        ServiceCompat.startForeground(this, 1, notification("Starting"), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        if (intent?.action == ACTION_STOP) {
            if (!stopping) scope.launch { shutDown() }
        } else if (main?.isActive != true) {
            stopping = false
            main = scope.launch { runEngine() }
        }
        return START_STICKY
    }

    private suspend fun runEngine() {
        wakeLock.acquire()
        try {
            val files = EngineFiles(this, engine.dir)
            step("Asking for root access")
            root.ask()
            step("Preparing")
            // The phone may have closed the app while the engine kept running.
            val p = (if (files.isCurrent()) root.attach() else null) ?: run {
                files.install(::step)
                files.prepareDisk(engine.settings.diskGb)
                files.writeConfig(engine.settings)
                step("Starting the engine")
                // Also ends an engine that was left over from before.
                root.start(engine.logFile)
            }
            process = p
            waitForDocker(p)
            watch(p, files)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "engine failed", e)
            process?.let(root::askToStop)
            finish(EngineState.Failed(e.message ?: "The engine stopped unexpectedly"))
        }
    }

    private suspend fun waitForDocker(p: Process) {
        val started = System.currentTimeMillis()
        while (true) {
            checkAlive(p)
            val s = runCatching { engine.api.status() }.getOrNull()
            if (s != null) step("Starting Docker")
            if (s?.ready == true) {
                engine.mutableState.value = EngineState.Running(s)
                notify("Running")
                return
            }
            if (System.currentTimeMillis() - started > START_LIMIT_MS) {
                throw IOException("Docker did not start within 3 minutes. The engine log on the Engine tab shows why.")
            }
            delay(1500)
        }
    }

    private suspend fun watch(p: Process, files: EngineFiles) {
        while (true) {
            checkAlive(p)
            // The phone may have moved to another network, or the sharing switch may have changed.
            runCatching { files.writeConfig(engine.settings) }.onFailure { Log.w(TAG, "settings", it) }
            runCatching { engine.api.ports() }.onSuccess { engine.mutablePorts.value = it }
            runCatching { engine.api.status() }.getOrNull()?.takeIf { it.ready && !stopping }?.let {
                engine.mutableState.value = EngineState.Running(it)
            }
            delay(3000)
        }
    }

    private fun checkAlive(p: Process) {
        if (p.isAlive || stopping) return
        throw IOException(stopReason(engine.log(), p.exitValue()))
    }

    private suspend fun shutDown() {
        stopping = true
        engine.mutableState.value = EngineState.Stopping
        notify("Stopping")
        main?.cancelAndJoin()
        withContext(NonCancellable) {
            process?.let { p ->
                root.askToStop(p)
                if (!p.waitFor(45, TimeUnit.SECONDS)) root.forceStop()
            }
            finish(EngineState.Stopped)
        }
    }

    private fun finish(state: EngineState) {
        process = null
        engine.mutablePorts.value = emptyList()
        engine.mutableState.value = state
        if (wakeLock.isHeld) wakeLock.release()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        // Not a stop by the user, so the engine starts this service again.
        process?.let { runCatching { it.outputStream.close() } }
        if (wakeLock.isHeld) wakeLock.release()
        scope.cancel()
        super.onDestroy()
    }

    private fun step(text: String) {
        if (stopping) return
        val next = EngineState.Starting(text)
        if (engine.mutableState.value != next) { engine.mutableState.value = next; notify(text) }
    }

    private fun notify(text: String) = getSystemService(NotificationManager::class.java).notify(1, notification(text))

    private fun notification(text: String): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(
            this, 1, Intent(this, EngineService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE,
        )
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat).setContentTitle("MXD Engine").setContentText(text)
            .setContentIntent(open).setOngoing(true)
            .addAction(Notification.Action.Builder(null, "Stop", stop).build())
            .build()
    }

    companion object {
        const val ACTION_STOP = "stop"
        private const val CHANNEL = "engine"
        private const val TAG = "MxdEngine"
        private const val START_LIMIT_MS = 180_000L

        /** Picks the line that says why. */
        fun stopReason(log: String, code: Int): String {
            val lines = log.lines().filter { it.isNotBlank() }
            val fatal = lines.lastOrNull { "FATAL" in it }?.substringAfter("FATAL ")?.trim()
            return when {
                fatal != null -> "The engine stopped: $fatal"
                lines.isNotEmpty() -> "The engine stopped: ${lines.last().trim()}"
                else -> "The engine stopped (code $code)"
            }
        }
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val engine = (context.applicationContext as App).engine
        if (intent.action == Intent.ACTION_BOOT_COMPLETED && engine.settings.startOnBoot) engine.start()
    }
}
