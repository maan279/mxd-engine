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
import android.system.Os
import android.system.OsConstants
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

/** Keeps the VM alive: starts QEMU, waits for Docker, forwards ports, shuts down cleanly. */
class EngineService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val engine get() = (application as App).engine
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
            val dir = engine.dir
            val files = EngineFiles(this, dir)
            step("Preparing")
            files.install(::step)
            endLeftover(dir)
            files.prepareDisk(engine.settings.diskGb)
            files.writeConfig(engine.settings)
            step("Starting Linux")
            val p = startQemu(dir)
            process = p
            waitForDocker(p)
            forwardPorts(p, dir)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "engine failed", e)
            process?.destroyForcibly()
            finish(EngineState.Failed(e.message ?: "The engine stopped unexpectedly"))
        }
    }

    private fun startQemu(dir: File): Process {
        val libs = File(applicationInfo.nativeLibraryDir)
        val kvm = runCatching { Os.access("/dev/kvm", OsConstants.R_OK or OsConstants.W_OK) }.getOrDefault(false)
        val command = QemuCommand.build(File(libs, "libqemu.so"), dir, engine.settings.ramMb, engine.settings.cpus, kvm)
        File(dir, "console.log").delete()
        return ProcessBuilder(command)
            .directory(dir)
            .redirectErrorStream(true)
            .redirectOutput(File(dir, "qemu.log"))
            .apply {
                environment()["LD_LIBRARY_PATH"] = libs.path
                environment()["TMPDIR"] = cacheDir.path
                environment()["HOME"] = dir.path
            }.start()
    }

    /** If Android killed the app but not the VM, the old one still holds the disk. */
    private fun endLeftover(dir: File) {
        val socket = File(dir, "qmp.sock")
        if (!socket.exists()) return
        runCatching { Qmp(socket).use { it.execute("quit") }; Thread.sleep(1500) }
        socket.delete()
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
                throw IOException("Docker did not start within 10 minutes. The engine log on the Engine tab shows why.")
            }
            delay(1500)
        }
    }

    private suspend fun forwardPorts(p: Process, dir: File) {
        Qmp(File(dir, "qmp.sock")).use { qmp ->
            var active = emptySet<Forward>()
            val failed = mutableSetOf<Forward>()
            while (true) {
                checkAlive(p)
                val ports = runCatching { engine.api.ports() }.getOrNull()
                if (ports != null) {
                    val wanted = PortPlan.wanted(ports, engine.settings.shareOnNetwork)
                    failed.retainAll(wanted)
                    val (remove, add) = PortPlan.changes(active, wanted)
                    remove.forEach { qmp.monitor(it.remove); active = active - it }
                    for (f in add) {
                        val message = qmp.monitor(f.add)
                        if (message.isEmpty()) { active = active + f; failed -= f }
                        else if (failed.add(f)) Log.w(TAG, "port ${f.phonePort}: $message")
                    }
                    engine.mutableForwards.value = active.mapNotNull { f ->
                        ports.find { it.port == f.guestPort && it.proto == f.proto }?.let { it to f }
                    }.sortedBy { it.second.phonePort }
                }
                runCatching { engine.api.status() }.getOrNull()?.takeIf { it.ready && !stopping }?.let {
                    engine.mutableState.value = EngineState.Running(it)
                }
                delay(3000)
            }
        }
    }

    private fun checkAlive(p: Process) {
        if (p.isAlive || stopping) return
        val log = engine.qemuLog().lines().lastOrNull { it.isNotBlank() }
        val fatal = engine.consoleLog().lines().lastOrNull { "FATAL" in it }?.substringAfter("FATAL ")
        throw IOException(
            when {
                p.exitValue() == 137 || p.exitValue() == 9 ->
                    "Android killed the engine to save memory or battery. On the Engine tab, lower its memory or allow it to keep running."
                fatal != null -> "The engine stopped: $fatal"
                log != null -> "The engine stopped: $log"
                else -> "The engine stopped (code ${p.exitValue()})"
            }
        )
    }

    private suspend fun shutDown() {
        stopping = true
        engine.mutableState.value = EngineState.Stopping
        notify("Stopping")
        main?.cancelAndJoin()
        withContext(NonCancellable) {
            process?.let { p ->
                val asked = runCatching { engine.api.powerOff() }.isSuccess
                if (!asked || !p.waitFor(45, TimeUnit.SECONDS)) {
                    runCatching { Qmp(File(engine.dir, "qmp.sock")).use { it.execute("quit") } }
                    if (!p.waitFor(5, TimeUnit.SECONDS)) p.destroyForcibly()
                }
            }
            finish(EngineState.Stopped)
        }
    }

    private fun finish(state: EngineState) {
        process = null
        engine.mutableForwards.value = emptyList()
        engine.mutableState.value = state
        if (wakeLock.isHeld) wakeLock.release()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        process?.destroy()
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
        private const val START_LIMIT_MS = 600_000L
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val engine = (context.applicationContext as App).engine
        if (intent.action == Intent.ACTION_BOOT_COMPLETED && engine.settings.startOnBoot) engine.start()
    }
}
