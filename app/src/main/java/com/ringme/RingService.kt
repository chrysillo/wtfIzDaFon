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
const val ACTION_STOP = "com.ringme.STOP"
private const val LISTEN_ID = 1
const val ACTION_STATE = "com.ringme.STATE"
const val RING_MS = 30_000L
private const val RINGING_ID = 2

class RingService : Service() {
    companion object {
        /** Wall-clock time the current ring ends, or 0 when silent. Read by the UI. */
        @Volatile var ringingUntil = 0L
            private set
    }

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

    override fun onStartCommand(i: Intent?, flags: Int, startId: Int): Int {
        if (i?.action == ACTION_STOP) stopRing()
        return START_STICKY
    }

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("ring", "RingMe", NotificationManager.IMPORTANCE_LOW))
        nm.createNotificationChannel(NotificationChannel("ringing", "Ringing", NotificationManager.IMPORTANCE_HIGH).apply {
            setSound(null, null)  // the alarm itself is the sound
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        })
        val n = Notification.Builder(this, "ring")
            .setContentTitle("RingMe is listening")
            .setContentText("Port $PORT")
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .build()
        startForeground(LISTEN_ID, n)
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
        handler.postDelayed(autoStop, RING_MS)
        ringingUntil = System.currentTimeMillis() + RING_MS
        broadcastState()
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
        vibrator()?.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 800, 400), 0))
        showRingingNotification()
    }

    private fun showRingingNotification() {
        val stop = PendingIntent.getService(this, 0,
            Intent(this, RingService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val small = android.widget.RemoteViews(packageName, R.layout.notif_ringing)
            .apply { setOnClickPendingIntent(R.id.stop, stop) }
        val big = android.widget.RemoteViews(packageName, R.layout.notif_ringing_big)
            .apply { setOnClickPendingIntent(R.id.stop, stop) }
        val n = Notification.Builder(this, "ringing")
            .setContentTitle("RingMe is ringing")
            .setContentText("Tap to stop")
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setCategory(Notification.CATEGORY_ALARM)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setOngoing(true)
            .setContentIntent(stop)
            .setDeleteIntent(stop)
            .setStyle(Notification.DecoratedCustomViewStyle())
            .setCustomContentView(small)
            .setCustomHeadsUpContentView(small)
            .setCustomBigContentView(big)
            .build()
        getSystemService(NotificationManager::class.java).notify(RINGING_ID, n)
    }

    private fun broadcastState() = sendBroadcast(Intent(ACTION_STATE).setPackage(packageName))

    @Suppress("DEPRECATION")
    private fun vibrator(): Vibrator? =
        if (Build.VERSION.SDK_INT >= 31) getSystemService(VibratorManager::class.java)?.defaultVibrator
        else getSystemService(Vibrator::class.java)

    @Synchronized private fun stopRing() {
        handler.removeCallbacks(autoStop)
        player?.run { if (isPlaying) stop(); release() }
        player = null
        vibrator()?.cancel()
        getSystemService(NotificationManager::class.java).cancel(RINGING_ID)
        if (ringingUntil != 0L) { ringingUntil = 0L; broadcastState() }
    }

    override fun onDestroy() {
        try { getSystemService(NsdManager::class.java).unregisterService(regListener) } catch (_: Exception) {}
        stopRing(); server?.close(); wakeLock?.release(); multicastLock?.release()
        super.onDestroy()
    }
}
