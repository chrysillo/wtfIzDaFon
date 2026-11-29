package com.ringme

import android.app.Activity
import android.content.Intent
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.widget.*
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors
import kotlin.concurrent.thread

class MainActivity : Activity() {
    private lateinit var nsd: NsdManager
    private lateinit var peerList: LinearLayout
    private lateinit var status: TextView
    private val peers = linkedMapOf<String, String>()      // name -> host
    private val resolver = Executors.newSingleThreadExecutor() // resolve one at a time
    private val myName = "${Build.MANUFACTURER} ${Build.MODEL}"

    private val discovery = object : NsdManager.DiscoveryListener {
        override fun onServiceFound(s: NsdServiceInfo) {
            if (s.serviceName == myName) return
            resolver.execute {
                val lock = Object()
                synchronized(lock) {
                    @Suppress("DEPRECATION")
                    nsd.resolveService(s, object : NsdManager.ResolveListener {
                        override fun onServiceResolved(r: NsdServiceInfo) {
                            val host = r.host?.hostAddress ?: return
                            runOnUiThread { peers[r.serviceName] = host; render() }
                            synchronized(lock) { lock.notify() }
                        }
                        override fun onResolveFailed(r: NsdServiceInfo, e: Int) { synchronized(lock) { lock.notify() } }
                    })
                    lock.wait(5000)
                }
            }
        }
        override fun onServiceLost(s: NsdServiceInfo) { runOnUiThread { peers.remove(s.serviceName); render() } }
        override fun onDiscoveryStarted(t: String) {}
        override fun onDiscoveryStopped(t: String) {}
        override fun onStartDiscoveryFailed(t: String, e: Int) {}
        override fun onStopDiscoveryFailed(t: String, e: Int) {}
    }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        if (Build.VERSION.SDK_INT >= 33)
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 0)
        startForegroundService(Intent(this, RingService::class.java))
        nsd = getSystemService(NsdManager::class.java)

        val ip = (applicationContext.getSystemService(WIFI_SERVICE) as WifiManager)
            .connectionInfo.ipAddress.let { "%d.%d.%d.%d".format(it and 255, it shr 8 and 255, it shr 16 and 255, it shr 24 and 255) }

        status = TextView(this).apply { textSize = 16f }
        peerList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        setContentView(ScrollView(this).apply { addView(LinearLayout(this@MainActivity).apply {
            orientation = LinearLayout.VERTICAL; setPadding(48, 96, 48, 48)
            addView(TextView(this@MainActivity).apply { textSize = 20f; text = "$myName\n$ip  (listening)" })
            addView(TextView(this@MainActivity).apply { text = "\nPhones found on your Wi-Fi:" })
            addView(peerList)
            addView(status)
        }) })
        render()
    }

    override fun onResume() { super.onResume(); peers.clear(); render()
        nsd.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, discovery) }
    override fun onPause() { super.onPause()
        try { nsd.stopServiceDiscovery(discovery) } catch (_: Exception) {} }

    private fun render() {
        peerList.removeAllViews()
        if (peers.isEmpty()) peerList.addView(TextView(this).apply { text = "Searching… (open RingMe on the other phone)" })
        for ((name, host) in peers) {
            peerList.addView(LinearLayout(this).apply {
                addView(Button(this@MainActivity).apply { text = "Ring $name"; setOnClickListener { send(host, "ring") } })
                addView(Button(this@MainActivity).apply { text = "Stop"; setOnClickListener { send(host, "stop") } })
            })
        }
    }

    private fun send(host: String, path: String) = thread {
        val msg = try {
            (URL("http://$host:$PORT/$path").openConnection() as HttpURLConnection).run {
                connectTimeout = 3000; readTimeout = 3000
                inputStream.bufferedReader().readText()
            }
        } catch (e: Exception) { "Failed: ${e.message}" }
        runOnUiThread { status.text = msg }
    }
}
