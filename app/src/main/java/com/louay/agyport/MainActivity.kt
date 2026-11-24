package com.louay.agyport

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat

/**
 * v1 UI: install the official engine, sign in with Google (headless OAuth),
 * start/stop the Remote Control daemon, open the web dashboard, view the log.
 */
class MainActivity : AppCompatActivity() {

    private lateinit var tvEngineStatus: TextView
    private lateinit var tvDaemonStatus: TextView
    private lateinit var tvWorkspace: TextView
    private lateinit var btnInstall: Button
    private lateinit var btnSignIn: Button
    private lateinit var btnStart: Button
    private lateinit var btnStop: Button
    private lateinit var btnDashboard: Button
    private lateinit var btnRefreshLog: Button
    private lateinit var btnClearLog: Button
    private lateinit var tvLog: TextView

    private lateinit var llSignIn: View
    private lateinit var tvAuthUrl: TextView
    private lateinit var btnOpenUrl: Button
    private lateinit var etCode: EditText
    private lateinit var btnSendCode: Button
    private lateinit var btnCancelSignIn: Button

    private val handler = Handler(Looper.getMainLooper())
    private var statusPoller: Runnable? = null

    @Volatile
    private var signInProc: Process? = null
    private var authUrl: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        tvEngineStatus = findViewById(R.id.tvEngineStatus)
        tvDaemonStatus = findViewById(R.id.tvDaemonStatus)
        tvWorkspace = findViewById(R.id.tvWorkspace)
        btnInstall = findViewById(R.id.btnInstall)
        btnSignIn = findViewById(R.id.btnSignIn)
        btnStart = findViewById(R.id.btnStart)
        btnStop = findViewById(R.id.btnStop)
        btnDashboard = findViewById(R.id.btnDashboard)
        btnRefreshLog = findViewById(R.id.btnRefreshLog)
        btnClearLog = findViewById(R.id.btnClearLog)
        tvLog = findViewById(R.id.tvLog)

        llSignIn = findViewById(R.id.llSignIn)
        tvAuthUrl = findViewById(R.id.tvAuthUrl)
        btnOpenUrl = findViewById(R.id.btnOpenUrl)
        etCode = findViewById(R.id.etCode)
        btnSendCode = findViewById(R.id.btnSendCode)
        btnCancelSignIn = findViewById(R.id.btnCancelSignIn)

        tvWorkspace.text = "Workspace: ${AgyEngine.workspaceDir(this).absolutePath}"

        btnInstall.setOnClickListener { installEngine() }
        btnSignIn.setOnClickListener { startSignIn() }
        btnStart.setOnClickListener { startDaemon() }
        btnStop.setOnClickListener { stopDaemon() }
        btnDashboard.setOnClickListener { openDashboard() }
        btnRefreshLog.setOnClickListener { refreshLog() }
        btnClearLog.setOnClickListener {
            AgyEngine.logFile(this).delete()
            refreshLog()
        }
        btnOpenUrl.setOnClickListener {
            authUrl?.let { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(it))) }
        }
        btnSendCode.setOnClickListener { sendAuthCode() }
        btnCancelSignIn.setOnClickListener { cancelSignIn() }

        refreshEngineStatus()
        refreshLog()
        checkSignInStatus()
    }

    override fun onResume() {
        super.onResume()
        val poller = object : Runnable {
            override fun run() {
                updateDaemonStatus()
                handler.postDelayed(this, 3000)
            }
        }
        statusPoller = poller
        handler.post(poller)
    }

    override fun onPause() {
        super.onPause()
        statusPoller?.let { handler.removeCallbacks(it) }
    }

    private fun refreshEngineStatus() {
        if (AgyEngine.isInstalled(this)) {
            val v = AgyEngine.installedVersion(this) ?: "?"
            tvEngineStatus.text = "Engine: installed (v$v)"
        } else {
            tvEngineStatus.text = "Engine: not installed"
        }
    }

    private fun updateDaemonStatus() {
        val s = AgyService.state
        val d = AgyService.stateDetail
        tvDaemonStatus.text = if (d.isNotEmpty()) "Daemon: $s — $d" else "Daemon: $s"
    }

    private fun refreshLog() {
        tvLog.text = AgyEngine.readLogTail(this)
    }

    private fun installEngine() {
        btnInstall.isEnabled = false
        tvEngineStatus.text = "Engine: installing…"
        Thread {
            try {
                val version = AgyEngine.installEngine(this) { progress ->
                    runOnUiThread { tvEngineStatus.text = "Engine: $progress" }
                }
                // Verify the binary actually runs.
                val (code, out) = AgyEngine.runShort(this, listOf("--version"), 30000)
                AgyEngine.appendLog(this, "--version exit=$code: ${out.trim().take(300)}")
                runOnUiThread {
                    refreshEngineStatus()
                    refreshLog()
                    Toast.makeText(
                        this,
                        if (code == 0) "Engine v$version ready." else "Installed, but --version failed (see log).",
                        Toast.LENGTH_LONG
                    ).show()
                }
            } catch (e: Exception) {
                AgyEngine.appendLog(this, "Install failed: ${e.message}")
                runOnUiThread {
                    refreshEngineStatus()
                    refreshLog()
                    Toast.makeText(this, "Install failed: ${e.message}", Toast.LENGTH_LONG).show()
                }
            } finally {
                runOnUiThread { btnInstall.isEnabled = true }
            }
        }.start()
    }

    private fun checkSignInStatus() {
        if (!AgyEngine.isInstalled(this)) return
        Thread {
            val (_, out) = AgyEngine.runShort(
                this, listOf("remote-control", "status"), 30000
            )
            runOnUiThread {
                btnSignIn.text = if (out.contains("not signed in", ignoreCase = true)) {
                    "Sign in with Google"
                } else {
                    "Signed in (re-check)"
                }
            }
        }.start()
    }

    private fun startSignIn() {
        if (!AgyEngine.isInstalled(this)) {
            Toast.makeText(this, "Install the engine first.", Toast.LENGTH_SHORT).show()
            return
        }
        btnSignIn.isEnabled = false
        llSignIn.visibility = View.VISIBLE
        tvAuthUrl.text = "Waiting for the sign-in link… (watch the log)"
        etCode.text.clear()
        authUrl = null
        Thread {
            try {
                val proc = AgyEngine.processBuilder(this, emptyList()).start()
                signInProc = proc
                val urlRegex = Regex("https://accounts\\.google\\.com/[^\\s\"'<>]+")
                proc.inputStream.bufferedReader().forEachLine { line ->
                    AgyEngine.appendLog(this, line)
                    if (authUrl == null) {
                        urlRegex.find(line)?.let { match ->
                            authUrl = match.value
                            runOnUiThread {
                                tvAuthUrl.text = match.value
                                Toast.makeText(
                                    this,
                                    "Sign-in link ready — open it in your browser.",
                                    Toast.LENGTH_LONG
                                ).show()
                            }
                        }
                    }
                }
                val code = proc.waitFor()
                AgyEngine.appendLog(this, "Sign-in process exited with code $code")
                runOnUiThread {
                    llSignIn.visibility = View.GONE
                    btnSignIn.isEnabled = true
                    refreshLog()
                    checkSignInStatus()
                    Toast.makeText(this, "Sign-in finished (exit $code).", Toast.LENGTH_SHORT).show()
                }
            } catch (e: Exception) {
                AgyEngine.appendLog(this, "Sign-in error: ${e.message}")
                runOnUiThread {
                    llSignIn.visibility = View.GONE
                    btnSignIn.isEnabled = true
                    refreshLog()
                }
            } finally {
                signInProc = null
            }
        }.start()
    }

    private fun sendAuthCode() {
        val code = etCode.text.toString().trim()
        if (code.isEmpty()) {
            Toast.makeText(this, "Paste the code first.", Toast.LENGTH_SHORT).show()
            return
        }
        val proc = signInProc
        if (proc == null) {
            Toast.makeText(this, "Sign-in is not running.", Toast.LENGTH_SHORT).show()
            return
        }
        Thread {
            try {
                proc.outputStream.bufferedWriter().apply {
                    write(code)
                    newLine()
                    flush()
                }
                runOnUiThread {
                    Toast.makeText(this, "Code sent.", Toast.LENGTH_SHORT).show()
                }
            } catch (e: Exception) {
                runOnUiThread {
                    Toast.makeText(this, "Failed to send code: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }

    private fun cancelSignIn() {
        try { signInProc?.destroy() } catch (_: Exception) { }
        signInProc = null
        llSignIn.visibility = View.GONE
        btnSignIn.isEnabled = true
    }

    private fun startDaemon() {
        if (!AgyEngine.isInstalled(this)) {
            Toast.makeText(this, "Install the engine first.", Toast.LENGTH_SHORT).show()
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            ActivityCompat.requestPermissions(
                this, arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1
            )
        }
        val intent = Intent(this, AgyService::class.java).setAction(AgyService.ACTION_START)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(intent)
        } else {
            startService(intent)
        }
        updateDaemonStatus()
    }

    private fun stopDaemon() {
        val intent = Intent(this, AgyService::class.java).setAction(AgyService.ACTION_STOP)
        startService(intent)
        updateDaemonStatus()
    }

    private fun openDashboard() {
        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(AgyEngine.DASHBOARD_URL)))
    }
}
