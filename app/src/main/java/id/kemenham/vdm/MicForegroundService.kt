package id.kemenham.vdm

import android.app.*
import android.content.Context
import android.content.Intent
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Binder
import android.os.Build
import android.os.IBinder

class MicForegroundService : Service() {
    companion object {
        const val ACTION_START = "id.kemenham.vdm.START"
        const val ACTION_STOP = "id.kemenham.vdm.STOP"
        const val ACTION_MUTE = "id.kemenham.vdm.MUTE"
        const val ACTION_DEVICE = "id.kemenham.vdm.DEVICE"
        const val EVENT = "id.kemenham.vdm.EVENT"
        const val EXTRA_STATUS = "status"
        const val EXTRA_ONAIR = "onair"
        const val EXTRA_LEVEL = "level"
        const val EXTRA_DEVICE_ID = "device_id"
        private const val CHANNEL = "vdm_mic_channel"
        private const val NOTIFICATION_ID = 7142
    }

    inner class LocalBinder : Binder() { fun service() = this@MicForegroundService }
    private val binder = LocalBinder()
    private var client: PeerJsNativeClient? = null
    private var audioManager: AudioManager? = null
    private var muted = false
    private val meterHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val meterTask = object : Runnable {
        override fun run() {
            client?.pollMicLevel()
            if (client != null) meterHandler.postDelayed(this, 400)
        }
    }

    override fun onCreate() {
        super.onCreate()
        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                val notification = buildNotification("Menyiapkan mikrofon...")
                if (Build.VERSION.SDK_INT >= 29) startForeground(NOTIFICATION_ID, notification, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
                else startForeground(NOTIFICATION_ID, notification)
                val room = intent.getStringExtra("room").orEmpty()
                val name = intent.getStringExtra("name").orEmpty()
                val micLabel = intent.getStringExtra("micLabel") ?: "Mikrofon Android"
                val micBt = intent.getBooleanExtra("micBt", false)
                val micBrand = intent.getStringExtra("micBrand") ?: "Android"
                client?.stop()
                client = PeerJsNativeClient(this, room, name, micLabel, micBt, micBrand,
                    onStatus = { status -> broadcast(EXTRA_STATUS, status); updateNotification(status) },
                    onState = { onair -> broadcast(EXTRA_ONAIR, onair) },
                    onKicked = { broadcast(EXTRA_STATUS, "Operator mengeluarkan Anda"); stopSession() },
                    onMicLevel = { level -> broadcast(EXTRA_LEVEL, level) }
                ).also { it.start() }
                meterHandler.removeCallbacks(meterTask); meterHandler.postDelayed(meterTask, 500)
            }
            ACTION_MUTE -> {
                muted = intent.getBooleanExtra("muted", false)
                client?.setMicEnabled(!muted)
            }
            ACTION_DEVICE -> {
                val id = intent.getIntExtra(EXTRA_DEVICE_ID, -1)
                if (Build.VERSION.SDK_INT >= 31) {
                    val device = audioManager?.availableCommunicationDevices?.firstOrNull { it.id == id }
                    if (device != null) audioManager?.setCommunicationDevice(device)
                }
            }
            ACTION_STOP -> stopSession()
        }
        return START_STICKY
    }

    private fun stopSession() {
        meterHandler.removeCallbacks(meterTask)
        client?.stop(); client = null
        if (Build.VERSION.SDK_INT >= 31) audioManager?.clearCommunicationDevice()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun broadcast(key: String, value: Any) {
        val i = Intent(EVENT).setPackage(packageName)
        when (value) {
            is String -> i.putExtra(key, value)
            is Boolean -> i.putExtra(key, value)
            is Int -> i.putExtra(key, value)
        }
        sendBroadcast(i)
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            val channel = NotificationChannel(CHANNEL, "VDM Microphone", NotificationManager.IMPORTANCE_LOW)
            channel.description = "Menjaga mikrofon petugas tetap aktif selama sesi mixer"
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    private fun buildNotification(text: String): Notification {
        val stop = Intent(this, MicForegroundService::class.java).setAction(ACTION_STOP)
        val pending = PendingIntent.getService(this, 1, stop, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL)
            .setContentTitle("VDM Petugas · Mikrofon aktif")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(android.R.drawable.ic_media_pause, "Putuskan", pending).build())
            .build()
    }

    private fun updateNotification(text: String) {
        val nm = getSystemService(NotificationManager::class.java)
        nm.notify(NOTIFICATION_ID, buildNotification(text))
    }

    override fun onBind(intent: Intent?): IBinder = binder
    override fun onDestroy() { meterHandler.removeCallbacks(meterTask); client?.stop(); client = null; super.onDestroy() }
}
