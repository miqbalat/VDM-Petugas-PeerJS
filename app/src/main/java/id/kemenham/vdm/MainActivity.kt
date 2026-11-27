package id.kemenham.vdm

import android.Manifest
import android.app.Activity
import android.content.*
import android.content.pm.PackageManager
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.*
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat

class MainActivity : Activity() {
    private lateinit var nameInput: EditText
    private lateinit var roomInput: EditText
    private lateinit var deviceSpinner: Spinner
    private lateinit var status: TextView
    private lateinit var liveState: TextView
    private lateinit var meter: ProgressBar
    private lateinit var connectButton: Button
    private lateinit var muteButton: Button
    private var devices: List<AudioDeviceInfo> = emptyList()
    private var connected = false
    private var muted = false
    private val audioManager by lazy { getSystemService(AUDIO_SERVICE) as AudioManager }

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when {
                intent?.hasExtra(MicForegroundService.EXTRA_STATUS) == true -> status.text = intent.getStringExtra(MicForegroundService.EXTRA_STATUS)
                intent?.hasExtra(MicForegroundService.EXTRA_ONAIR) == true -> {
                    val onair = intent.getBooleanExtra(MicForegroundService.EXTRA_ONAIR, false)
                    liveState.text = if (onair) "MIC ON AIR" else "MIC MUTED OLEH OPERATOR"
                    liveState.setBackgroundColor(if (onair) 0xFFB91C1C.toInt() else 0xFF334155.toInt())
                }
                intent?.hasExtra(MicForegroundService.EXTRA_LEVEL) == true -> meter.progress = intent.getIntExtra(MicForegroundService.EXTRA_LEVEL, 0)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = 0xFF070C18.toInt()
        window.navigationBarColor = 0xFF070C18.toInt()
        buildUi()
        refreshAudioDevices()
        ContextCompat.registerReceiver(this, receiver, IntentFilter(MicForegroundService.EVENT), ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(24, 28, 24, 24); gravity = Gravity.CENTER_HORIZONTAL
            setBackgroundColor(0xFF070C18.toInt())
        }
        fun label(text: String, size: Float = 14f) = TextView(this).apply { this.text = text; textSize = size; setTextColor(0xFFD8E2F7.toInt()); setPadding(0, 10, 0, 6) }
        val title = label("VDM PETUGAS", 25f).apply { setTypeface(null, android.graphics.Typeface.BOLD) }
        root.addView(title)
        root.addView(label("Mikrofon Android · PeerJS Cloud", 13f).apply { setTextColor(0xFF94A3B8.toInt()) })
        root.addView(label("NAMA / JABATAN"))
        nameInput = EditText(this).apply { hint = "Komandan Upacara"; setSingleLine(); setTextColor(-1); setHintTextColor(0xFF64748B.toInt()); setBackgroundColor(0xFF0F1830.toInt()); setPadding(14, 12, 14, 12) }
        root.addView(nameInput, matchWidth())
        root.addView(label("ID ROOM OPERATOR"))
        roomInput = EditText(this).apply { hint = "Contoh: A1B2C3"; setSingleLine(); setTextColor(-1); setHintTextColor(0xFF64748B.toInt()); setBackgroundColor(0xFF0F1830.toInt()); setPadding(14, 12, 14, 12); inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS }
        root.addView(roomInput, matchWidth())
        root.addView(label("INPUT MIKROFON / BLUETOOTH"))
        deviceSpinner = Spinner(this)
        root.addView(deviceSpinner, matchWidth())
        val refresh = Button(this).apply { text = "Perbarui perangkat audio"; setOnClickListener { refreshAudioDevices() } }
        root.addView(refresh, matchWidth())
        connectButton = Button(this).apply { text = "HUBUNGKAN"; setOnClickListener { if (!connected) requestPermissionsAndConnect() else disconnect() } }
        root.addView(connectButton, matchWidth())
        status = label("Belum terhubung", 13f).apply { setTextColor(0xFF94A3B8.toInt()); gravity = Gravity.CENTER; setPadding(0, 18, 0, 8) }
        root.addView(status, matchWidth())
        liveState = TextView(this).apply { text = "MENUNGGU OPERATOR"; textSize = 22f; gravity = Gravity.CENTER; setTextColor(-1); setPadding(12, 32, 12, 32); setBackgroundColor(0xFF334155.toInt()) }
        root.addView(liveState, matchWidth())
        root.addView(label("LEVEL INPUT AUDIO"))
        meter = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100; progress = 0 }
        root.addView(meter, matchWidth())
        muteButton = Button(this).apply { text = "MUTE MIKROFON"; isEnabled = false; setOnClickListener { muted = !muted; sendMute(); text = if (muted) "AKTIFKAN MIKROFON" else "MUTE MIKROFON" } }
        root.addView(muteButton, matchWidth())
        root.addView(label("Biarkan notifikasi VDM tetap aktif selama bertugas. Android akan menampilkan indikator mikrofon ketika layanan berjalan.", 12f).apply { setTextColor(0xFF94A3B8.toInt()) })
        setContentView(ScrollView(this).apply { addView(root) })
    }

    private fun matchWidth() = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = 8 }

    private fun refreshAudioDevices() {
        devices = try {
            if (Build.VERSION.SDK_INT >= 31 && ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED) {
                audioManager.availableCommunicationDevices.filter {
                    it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO || it.type == AudioDeviceInfo.TYPE_BLE_HEADSET || it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC
                }
            } else emptyList()
        } catch (_: SecurityException) { emptyList() }
        val names = mutableListOf("Mikrofon bawaan / default")
        names.addAll(devices.map { deviceName(it) })
        deviceSpinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, names)
    }

    private fun deviceName(d: AudioDeviceInfo): String = when (d.type) {
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> "Bluetooth Headset · ${d.productName}"
        AudioDeviceInfo.TYPE_BLE_HEADSET -> "Bluetooth LE Headset · ${d.productName}"
        AudioDeviceInfo.TYPE_BUILTIN_MIC -> "Mikrofon bawaan · ${d.productName}"
        else -> d.productName.toString()
    }

    private fun requestPermissionsAndConnect() {
        val needed = mutableListOf(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= 31) needed.add(Manifest.permission.BLUETOOTH_CONNECT)
        if (Build.VERSION.SDK_INT >= 33) needed.add(Manifest.permission.POST_NOTIFICATIONS)
        val missing = needed.filter { ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isNotEmpty()) ActivityCompat.requestPermissions(this, missing.toTypedArray(), 41) else connect()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 41) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                refreshAudioDevices()
                connect()
                if (Build.VERSION.SDK_INT >= 31 && ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
                    status.text = "Terhubung dengan mikrofon default. Izin Bluetooth diperlukan untuk memilih headset Bluetooth."
                }
            } else status.text = "Izin mikrofon wajib diberikan untuk memulai sesi."
        }
    }

    private fun connect() {
        val name = nameInput.text.toString().trim()
        val room = roomInput.text.toString().trim().uppercase().filter { it.isLetterOrDigit() }
        if (name.isBlank() || room.isBlank()) { status.text = "Isi nama/jabatan dan ID Room terlebih dahulu."; return }
        val selectedDevice = if (deviceSpinner.selectedItemPosition > 0) devices.getOrNull(deviceSpinner.selectedItemPosition - 1) else null
        val micLabel = selectedDevice?.let { deviceName(it) } ?: "Mikrofon Android"
        val isBluetooth = selectedDevice?.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO || selectedDevice?.type == AudioDeviceInfo.TYPE_BLE_HEADSET
        val brand = if (isBluetooth) bluetoothBrand(micLabel) else "Android"
        val intent = Intent(this, MicForegroundService::class.java).apply {
            action = MicForegroundService.ACTION_START
            putExtra("name", name); putExtra("room", room)
            putExtra("micLabel", micLabel); putExtra("micBt", isBluetooth); putExtra("micBrand", brand)
        }
        ContextCompat.startForegroundService(this, intent)
        if (Build.VERSION.SDK_INT >= 31 && deviceSpinner.selectedItemPosition > 0) {
            val d = devices.getOrNull(deviceSpinner.selectedItemPosition - 1)
            if (d != null) startService(Intent(this, MicForegroundService::class.java).apply { action = MicForegroundService.ACTION_DEVICE; putExtra(MicForegroundService.EXTRA_DEVICE_ID, d.id) })
        }
        connected = true; connectButton.text = "PUTUSKAN"; muteButton.isEnabled = true; status.text = "Memulai layanan mikrofon..."
    }

    private fun bluetoothBrand(label: String): String {
        val s = label.lowercase()
        val brands = listOf("sony" to "Sony", "jbl" to "JBL", "bose" to "Bose", "jabra" to "Jabra", "airpods" to "Apple AirPods", "apple" to "Apple", "samsung" to "Samsung", "soundcore" to "Soundcore", "anker" to "Anker", "beats" to "Beats", "sennheiser" to "Sennheiser", "huawei" to "Huawei", "xiaomi" to "Xiaomi")
        return brands.firstOrNull { s.contains(it.first) }?.second ?: "Bluetooth"
    }

    private fun sendMute() {
        startService(Intent(this, MicForegroundService::class.java).apply { action = MicForegroundService.ACTION_MUTE; putExtra("muted", muted) })
    }

    private fun disconnect() {
        startService(Intent(this, MicForegroundService::class.java).setAction(MicForegroundService.ACTION_STOP))
        connected = false; muted = false; connectButton.text = "HUBUNGKAN"; muteButton.isEnabled = false; muteButton.text = "MUTE MIKROFON"
        liveState.text = "MENUNGGU OPERATOR"; liveState.setBackgroundColor(0xFF334155.toInt()); meter.progress = 0; status.text = "Sesi diputuskan."
    }

    override fun onDestroy() {
        try { unregisterReceiver(receiver) } catch (_: Exception) {}
        super.onDestroy()
    }
}
