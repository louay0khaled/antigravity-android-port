package com.louay.agyport

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat

/**
 * Foreground service that keeps the Antigravity Remote Control daemon alive.
 *
 * `antigravity remote-control start` either runs in the foreground (we stream
 * its output to the log) or registers and exits quickly (we then poll
 * `remote-control status` to confirm it is Online).
 */
class AgyService : Service() {

    companion object {
        const val ACTION_START = "com.louay.agyport.START_DAEMON"
        const val ACTION_STOP = "com.louay.agyport.STOP_DAEMON"
        const val CHANNEL_ID = "agy_daemon"
        const val NOTIF_ID = 1
        private const val TAG = "AgyService"

        @Volatile
        var state: String = "stopped" // stopped | starting | running | error
            private set

        @Volatile
        var stateDetail: String = ""
            private set
    }

    @Volatile
    private var shouldRun = false
    private var worker: Thread? = null
    private var proc: Process? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> startDaemon()
            ACTION_STOP -> stopDaemon()
        }
        return START_STICKY
    }

    private fun startDaemon() {
        if (shouldRun) return
        shouldRun = true
        state = "starting"
        stateDetail = "Starting Remote Control daemon…"
        startForeground(NOTIF_ID, buildNotification("Starting Antigravity daemon…"))
        worker = Thread({ daemonLoop() }, "agy-daemon").apply {
            isDaemon = true
            start()
        }
    }

    private fun stopDaemon() {
        shouldRun = false
        try { proc?.destroy() } catch (_: Exception) { }
        worker?.interrupt()
        state = "stopped"
        stateDetail = ""
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun daemonLoop() {
        var restarts = 0
        while (shouldRun) {
            try {
                val name = "${Build.MANUFACTURER}-${Build.MODEL}"
                    .replace("\\s+".toRegex(), "-")
                AgyEngine.appendLog(this, "Launching: remote-control start --name $name")
                val pb = AgyEngine.processBuilder(
                    this, listOf("remote-control", "start", "--name", name)
                )
                val p = pb.start()
                proc = p
                state = "running"
                stateDetail = "Daemon running ($name)"
                updateNotification("Antigravity Remote Control is running")
                p.inputStream.bufferedReader().forEachLine { line ->
                    AgyEngine.appendLog(this, line)
                }
                val code = p.waitFor()
                proc = null
                AgyEngine.appendLog(this, "Daemon process exited with code $code")
                if (!shouldRun) break

                if (code == 0) {
                    // It may have registered a detached daemon; check status.
                    var online = false
                    repeat(3) {
                        if (!shouldRun) return@repeat
                        val (sc, out) = AgyEngine.runShort(
                            this, listOf("remote-control", "status"), 20000
                        )
                        AgyEngine.appendLog(
                            this, "remote-control status (exit $sc): ${out.trim().take(300)}"
                        )
                        if (out.contains("online", ignoreCase = true)) {
                            online = true
                            return@repeat
                        }
                        Thread.sleep(5000)
                    }
                    if (online) {
                        state = "running"
                        stateDetail = "Daemon registered (Online)"
                        while (shouldRun) {
                            Thread.sleep(60000)
                            val (_, out) = AgyEngine.runShort(
                                this, listOf("remote-control", "status"), 20000
                            )
                            stateDetail = "Last check: ${out.trim().take(120)}"
                        }
                        break
                    }
                }

                restarts++
                if (restarts > 5) {
                    state = "error"
                    stateDetail = "Daemon keeps exiting. See log."
                    updateNotification("Antigravity daemon failed — see log")
                    shouldRun = false
                    break
                }
                stateDetail = "Daemon exited (code $code), restarting in 5s… ($restarts)"
                Thread.sleep(5000)
            } catch (e: InterruptedException) {
                break
            } catch (e: Exception) {
                Log.e(TAG, "daemon loop error", e)
                AgyEngine.appendLog(this, "ERROR: ${e.message}")
                state = "error"
                stateDetail = e.message ?: "Unknown error"
                shouldRun = false
                break
            }
        }
        if (!shouldRun) {
            state = "stopped"
            stateDetail = ""
        }
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun createChannel() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = NotificationChannel(
            CHANNEL_ID, "Antigravity daemon", NotificationManager.IMPORTANCE_LOW
        )
        nm.createNotificationChannel(channel)
    }

    private fun buildNotification(text: String): Notification {
        val intent = Intent(this, MainActivity::class.java)
        val pending = PendingIntent.getActivity(
            this, 0, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Antigravity Port")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentIntent(pending)
            .setOngoing(true)
            .build()
    }

    private fun updateNotification(text: String) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIF_ID, buildNotification(text))
    }
}
