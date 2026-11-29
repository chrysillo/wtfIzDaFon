package com.ringme

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.*
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors
import kotlin.concurrent.thread

class MainActivity : Activity() {
    private data class Peer(val name: String, val host: String, var ringingUntil: Long = 0L)

    private lateinit var nsd: NsdManager
    private lateinit var pal: Palette
    private lateinit var peerList: LinearLayout
    private lateinit var ringingBanner: LinearLayout
    private lateinit var ringingCount: TextView
    private lateinit var batteryHint: View
    private val peers = linkedMapOf<String, Peer>()
    private val resolver = Executors.newSingleThreadExecutor() // NSD resolves one at a time
    private val ui = Handler(Looper.getMainLooper())
    private val myName = "${Build.MANUFACTURER} ${Build.MODEL}"
    private var discovering = false

    private val stateReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) = renderSelf()
    }

    private val ticker = object : Runnable {
        override fun run() {
            renderSelf()
            val now = System.currentTimeMillis()
            if (peers.values.any { it.ringingUntil != 0L }) {   // only rebuild while a countdown runs
                peers.values.filter { it.ringingUntil in 1..now }.forEach { it.ringingUntil = 0L }
                renderPeers()
            }
            ui.postDelayed(this, 500)
        }
    }

    // ---------- lifecycle ----------

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        if (Build.VERSION.SDK_INT >= 33)
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 0)
        startForegroundService(Intent(this, RingService::class.java))
        nsd = getSystemService(NsdManager::class.java)
        pal = Palette.of(this)
        window.statusBarColor = pal.bg
        window.navigationBarColor = pal.bg
        if (!pal.dark) window.decorView.systemUiVisibility =
            View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or (if (Build.VERSION.SDK_INT >= 26) View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR else 0)
        setContentView(buildLayout())
    }

    override fun onResume() {
        super.onResume()
        val filter = IntentFilter(ACTION_STATE)
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(stateReceiver, filter, RECEIVER_NOT_EXPORTED)
        else registerReceiver(stateReceiver, filter)
        batteryHint.visibility = if (isBatteryRestricted()) View.VISIBLE else View.GONE
        peers.clear(); renderPeers(); renderSelf()
        nsd.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, discovery)
        discovering = true
        ui.post(ticker)
    }

    override fun onPause() {
        super.onPause()
        unregisterReceiver(stateReceiver)
        ui.removeCallbacks(ticker)
        if (discovering) try { nsd.stopServiceDiscovery(discovery) } catch (_: Exception) {}
        discovering = false
    }

    // ---------- layout ----------

    private fun buildLayout(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(48), dp(20), dp(32))
        }

        root.addView(text("RingMe", 30f, pal.text, bold = true))
        root.addView(text("Ring your phones on this Wi-Fi", 15f, pal.muted).apply { setPadding(0, dp(2), 0, dp(20)) })

        // This phone
        root.addView(card().apply {
            addView(row().apply {
                addView(dot(pal.ok))
                addView(LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(12), 0, 0, 0)
                    addView(text(myName, 17f, pal.text, bold = true))
                    addView(text("This phone · ${wifiIp()} · listening", 13f, pal.muted))
                })
            })
        })

        // Ringing banner (only visible while this phone rings)
        ringingBanner = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(20), dp(28), dp(20), dp(24))
            background = rounded(pal.accent, 24)
            visibility = View.GONE
            addView(text("This phone is ringing", 18f, Color.WHITE, bold = true).apply { gravity = Gravity.CENTER })
            ringingCount = text("", 14f, Color.WHITE).apply { alpha = .85f; gravity = Gravity.CENTER }
            addView(ringingCount)
            addView(bigStopButton { stopThisPhone() }, LinearLayout.LayoutParams(dp(132), dp(132)).apply {
                topMargin = dp(20); bottomMargin = dp(8)
            })
            addView(text("Tap to stop", 14f, Color.WHITE).apply { alpha = .85f; gravity = Gravity.CENTER })
            setOnClickListener { stopThisPhone() }
        }
        root.addView(ringingBanner, margins(top = 12))

        // Battery hint
        batteryHint = card().apply {
            addView(text("Keep RingMe running", 15f, pal.text, bold = true))
            addView(text("Android may stop RingMe in the background. Allow it to run unrestricted so it can always ring.", 13f, pal.muted).apply { setPadding(0, dp(4), 0, dp(10)) })
            addView(pillButton("Allow", pal.text, pal.bg) { requestUnrestrictedBattery() })
        }
        root.addView(batteryHint, margins(top = 12))

        root.addView(text("OTHER PHONES", 12f, pal.muted, bold = true).apply {
            letterSpacing = .08f; setPadding(dp(4), dp(28), 0, dp(8))
        })
        peerList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(peerList)

        return ScrollView(this).apply { setBackgroundColor(pal.bg); isFillViewport = true; addView(root) }
    }

    private fun renderSelf() {
        val left = RingService.ringingUntil - System.currentTimeMillis()
        if (left > 0) {
            ringingBanner.visibility = View.VISIBLE
            ringingCount.text = "Stops automatically in ${(left + 999) / 1000}s"
        } else ringingBanner.visibility = View.GONE
    }

    private fun renderPeers() {
        peerList.removeAllViews()
        if (peers.isEmpty()) {
            peerList.addView(card().apply {
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(dp(20), dp(28), dp(20), dp(28))
                addView(ProgressBar(context).apply { isIndeterminate = true }, LinearLayout.LayoutParams(dp(28), dp(28)))
                addView(text("Searching…", 15f, pal.text, bold = true).apply { gravity = Gravity.CENTER; setPadding(0, dp(10), 0, dp(2)) })
                addView(text("Open RingMe on another phone on this Wi-Fi.", 13f, pal.muted).apply { gravity = Gravity.CENTER })
            })
            return
        }
        val now = System.currentTimeMillis()
        for (p in peers.values) {
            val ringing = p.ringingUntil > now
            peerList.addView(card(if (ringing) pal.accent else pal.line).apply {
                addView(row().apply {
                    addView(LinearLayout(context).apply {
                        orientation = LinearLayout.VERTICAL
                        addView(text(p.name, 16f, pal.text, bold = true))
                        addView(text(p.host, 13f, pal.muted))
                    }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                    if (ringing) addView(pillButton("Stop · ${(p.ringingUntil - now + 999) / 1000}s", pal.text, pal.bg) { send(p, "stop") })
                    else addView(pillButton("Ring", pal.accent, Color.WHITE) { send(p, "ring") })
                })
            }, margins(bottom = 10))
        }
    }

    // ---------- discovery ----------

    private val discovery = object : NsdManager.DiscoveryListener {
        override fun onServiceFound(s: NsdServiceInfo) {
            if (s.serviceName.replace(Regex(" \\(\\d+\\)$"), "") == myName) return
            resolver.execute {
                val lock = Object()
                synchronized(lock) {
                    @Suppress("DEPRECATION")
                    nsd.resolveService(s, object : NsdManager.ResolveListener {
                        override fun onServiceResolved(r: NsdServiceInfo) {
                            r.host?.hostAddress?.let { host ->
                                if (host == wifiIp()) return@let   // ourselves under a renamed record
                                val name = r.serviceName.replace(Regex(" \\(\\d+\\)$"), "")
                                runOnUiThread {
                                    // one entry per address; a restarted phone may be announced twice
                                    if (peers.values.none { it.host == host && it.name != name })
                                        peers[name] = peers[name]?.copy(host = host) ?: Peer(name, host)
                                    renderPeers()
                                }
                            }
                            synchronized(lock) { lock.notify() }
                        }
                        override fun onResolveFailed(r: NsdServiceInfo, e: Int) { synchronized(lock) { lock.notify() } }
                    })
                    lock.wait(5000)
                }
            }
        }
        override fun onServiceLost(s: NsdServiceInfo) { runOnUiThread {
            if (!Regex(" \\(\\d+\\)$").containsMatchIn(s.serviceName)) peers.remove(s.serviceName); renderPeers() } }
        override fun onDiscoveryStarted(t: String) {}
        override fun onDiscoveryStopped(t: String) {}
        override fun onStartDiscoveryFailed(t: String, e: Int) { discovering = false }
        override fun onStopDiscoveryFailed(t: String, e: Int) {}
    }

    private fun send(p: Peer, action: String) {
        p.ringingUntil = if (action == "ring") System.currentTimeMillis() + RING_MS else 0L
        renderPeers()
        thread {
            val ok = try {
                (URL("http://${p.host}:$PORT/$action").openConnection() as HttpURLConnection).run {
                    connectTimeout = 3000; readTimeout = 3000
                    inputStream.bufferedReader().readText(); true
                }
            } catch (_: Exception) { false }
            runOnUiThread {
                if (!ok) { p.ringingUntil = 0L; renderPeers() }
                Toast.makeText(this, if (ok) (if (action == "ring") "Ringing ${p.name}" else "Stopped ${p.name}")
                    else "Couldn't reach ${p.name}", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun stopThisPhone() =
        startService(Intent(this, RingService::class.java).setAction(ACTION_STOP))

    // ---------- helpers ----------

    /** Large white circle with a red "stop" square; shrinks slightly while pressed. */
    private fun bigStopButton(onClick: () -> Unit) = FrameLayout(this).apply {
        background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.WHITE) }
        elevation = dp(6).toFloat()
        contentDescription = "Stop ringing"
        isClickable = true; isFocusable = true
        addView(View(context).apply { background = rounded(pal.accent, 8) },
            FrameLayout.LayoutParams(dp(48), dp(48), Gravity.CENTER))
        setOnTouchListener { v, e ->
            when (e.action) {
                android.view.MotionEvent.ACTION_DOWN -> v.animate().scaleX(.92f).scaleY(.92f).setDuration(80).start()
                android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL ->
                    v.animate().scaleX(1f).scaleY(1f).setDuration(120).start()
            }
            false
        }
        setOnClickListener { onClick() }
    }

    private fun isBatteryRestricted() =
        !getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)

    @Suppress("BatteryLife")
    private fun requestUnrestrictedBattery() {
        try {
            startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
        } catch (_: Exception) {
            startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        }
    }

    @Suppress("DEPRECATION")
    private fun wifiIp(): String =
        (applicationContext.getSystemService(WIFI_SERVICE) as WifiManager).connectionInfo.ipAddress
            .let { "%d.%d.%d.%d".format(it and 255, it shr 8 and 255, it shr 16 and 255, it shr 24 and 255) }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun rounded(fill: Int, radius: Int, stroke: Int? = null) = GradientDrawable().apply {
        setColor(fill); cornerRadius = dp(radius).toFloat()
        stroke?.let { setStroke(dp(1), it) }
    }

    private fun text(s: String, size: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        text = s; textSize = size; setTextColor(color)
        if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    private fun card(border: Int = pal.line) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(18), dp(16), dp(18), dp(16))
        background = rounded(pal.card, 18, border)
    }

    private fun row() = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }

    private fun dot(color: Int) = View(this).apply {
        background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(color) }
        layoutParams = LinearLayout.LayoutParams(dp(10), dp(10))
    }

    private fun pillButton(label: String, fill: Int, textColor: Int, onClick: () -> Unit) = Button(this).apply {
        text = label; isAllCaps = false; textSize = 15f; setTextColor(textColor)
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        background = rounded(fill, 22); stateListAnimator = null
        minWidth = dp(96); minHeight = dp(44); setPadding(dp(18), 0, dp(18), 0)
        layoutParams = LinearLayout.LayoutParams(WRAP_CONTENT, dp(44))
        setOnClickListener { onClick() }
    }

    private fun margins(top: Int = 0, bottom: Int = 0) =
        LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(top); bottomMargin = dp(bottom) }

    private class Palette(val dark: Boolean) {
        val bg = if (dark) 0xFF111113.toInt() else 0xFFF5F5F7.toInt()
        val card = if (dark) 0xFF1C1C1E.toInt() else Color.WHITE
        val text = if (dark) 0xFFF5F5F7.toInt() else 0xFF1D1D1F.toInt()
        val muted = if (dark) 0xFF98989D.toInt() else 0xFF6E6E73.toInt()
        val line = if (dark) 0xFF38383A.toInt() else 0xFFE5E5EA.toInt()
        val accent = 0xFFFF3B30.toInt()
        val ok = 0xFF34C759.toInt()

        companion object {
            fun of(c: Context) = Palette(
                (c.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES)
        }
    }
}
