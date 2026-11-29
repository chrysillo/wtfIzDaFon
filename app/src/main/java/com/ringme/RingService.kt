package com.ringme

import android.app.*
import android.content.Intent
import android.media.*
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.*
import java.net.ServerSocket
import kotlin.concurrent.thread

const val PORT = 8765
const val SERVICE_TYPE = "_ringme._tcp."

class RingService : Service() {
    private var server: ServerSocket? = null
    private var player: MediaPlayer? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var multicastLock: WifiManager.MulticastLock? = null
    private val handler = Handler(Looper.getMainLooper())
    private val autoStop = Runnable { stopRing() }
    private val deviceName = "${Build.MANUFACTURER} ${Build.MODEL}"
    private val regListener = object : NsdManager.RegistrationListener {
        override fun onServiceRegistered(i: NsdServiceInfo) {}
        override fun onRegistrationFailed(i: NsdServiceInfo, e: Int) {}
        override fun onServiceUnregistered(i: NsdServiceInfo) {}
        override fun onUnregistrationFailed(i: NsdServiceInfo, e: Int) {}
    }

    override fun onBind(i: Intent?) = null

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("ring", "RingMe", NotificationManager.IMPORTANCE_LOW))
        val n = Notification.Builder(this, "ring")
            .setContentTitle("RingMe is listening")
            .setContentText("Port $PORT")
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .build()
        startForeground(1, n)
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "RingMe::listen").apply { acquire() }
        // Keeps mDNS announcements flowing while the screen is off
        multicastLock = (applicationContext.getSystemService(WIFI_SERVICE) as WifiManager)
            .createMulticastLock("RingMe::mdns").apply { setReferenceCounted(false); acquire() }
        thread { listen() }
        // Announce this phone on the network so others find it automatically
        val info = NsdServiceInfo().apply {
            serviceName = deviceName
            serviceType = SERVICE_TYPE
            port = PORT
        }
        getSystemService(NsdManager::class.java).registerService(info, NsdManager.PROTOCOL_DNS_SD, regListener)
    }

    private fun listen() {
        try {
            server = ServerSocket(PORT)
            while (true) {
                val s = server!!.accept()
                thread {
                    s.use {
                        val line = it.getInputStream().bufferedReader().readLine() ?: ""
                        val body = when {
                            "/stop" in line -> { stopRing(); "stopped" }
                            "/ring" in line -> { ring(); "ringing" }
                            "/status" in line -> deviceName
                            else -> "RingMe: use /ring or /stop"
                        }
                        it.getOutputStream().write(
                            "HTTP/1.1 200 OK\r\nContent-Type: text/plain; charset=utf-8\r\nAccess-Control-Allow-Origin: *\r\nContent-Length: ${body.toByteArray().size}\r\nConnection: close\r\n\r\n$body".toByteArray()
                        )
                    }
                }
            }
        } catch (_: Exception) { /* socket closed */ }
    }

    @Synchronized private fun ring() {
        handler.removeCallbacks(autoStop)
        handler.postDelayed(autoStop, 30_000)
        if (player?.isPlaying == true) return
        val am = getSystemService(AudioManager::class.java)
        am.setStreamVolume(AudioManager.STREAM_ALARM, am.getStreamMaxVolume(AudioManager.STREAM_ALARM), 0)
        val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
        player = MediaPlayer().apply {
            setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
            setDataSource(this@RingService, uri)
            isLooping = true
            prepare(); start()
        }
        val vib = getSystemService(VibratorManager::class.java)?.defaultVibrator
        vib?.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 800, 400), 0))
    }

    @Synchronized private fun stopRing() {
        handler.removeCallbacks(autoStop)
        player?.run { if (isPlaying) stop(); release() }
        player = null
        getSystemService(VibratorManager::class.java)?.defaultVibrator?.cancel()
    }

    override fun onDestroy() {
        try { getSystemService(NsdManager::class.java).unregisterService(regListener) } catch (_: Exception) {}
        stopRing(); server?.close(); wakeLock?.release(); multicastLock?.release()
        super.onDestroy()
    }
}
