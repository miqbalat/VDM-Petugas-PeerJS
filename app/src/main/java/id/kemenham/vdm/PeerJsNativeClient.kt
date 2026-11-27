package id.kemenham.vdm

import android.content.Context
import org.json.JSONObject
import org.webrtc.*
import okhttp3.*
import java.nio.ByteBuffer
import java.util.UUID
import java.util.concurrent.TimeUnit

/** PeerJS 1.5.4 signaling adapter. Data and media use separate RTCPeerConnections,
 * matching PeerJS peer.connect() and peer.call() behavior in the supplied HTML. */
class PeerJsNativeClient(
    private val context: Context,
    private val room: String,
    private val personName: String,
    private val micLabel: String,
    private val micIsBluetooth: Boolean,
    private val micBrand: String,
    private val onStatus: (String) -> Unit,
    private val onState: (Boolean) -> Unit,
    private val onKicked: () -> Unit,
    private val onMicLevel: (Int) -> Unit
) {
    companion object {
        private const val HOST = "0.peerjs.com"
        private const val PORT = 443
        private const val KEY = "peerjs"
        private const val PEERJS_VERSION = "1.5.4"
        private const val PFX = "vdm-"
    }

    private val http = OkHttpClient.Builder().callTimeout(20, TimeUnit.SECONDS).build()
    private val wsClient = OkHttpClient.Builder().pingInterval(5, TimeUnit.SECONDS).build()
    private var ws: WebSocket? = null
    private var peerId = ""
    private var token = randomToken()
    private var factory: PeerConnectionFactory? = null
    private var audioDevice: JavaAudioDeviceModule? = null
    private var audioSource: AudioSource? = null
    private var audioTrack: AudioTrack? = null
    private var dataPc: PeerConnection? = null
    private var mediaPc: PeerConnection? = null
    private var dataChannel: DataChannel? = null
    private var heartbeat: Runnable? = null
    private val pendingDataCandidates = mutableListOf<IceCandidate>()
    private val pendingMediaCandidates = mutableListOf<IceCandidate>()
    @Volatile private var stopped = false
    @Volatile private var wsReady = false
    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())

    fun start() {
        stopped = false
        onStatus("Menginisialisasi audio...")
        initWebRtc()
        Thread {
            try {
                val url = "https://$HOST:$PORT/$KEY/id?ts=${System.currentTimeMillis()}${Math.random()}&version=$PEERJS_VERSION"
                val request = Request.Builder().url(url).get().build()
                http.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) error("PeerJS ID HTTP ${response.code}")
                    peerId = response.body?.string()?.trim().orEmpty()
                    if (peerId.isBlank()) error("PeerJS tidak memberikan Peer ID")
                }
                openSocket()
            } catch (e: Exception) {
                postStatus("Gagal menghubungi PeerJS: ${e.message}")
            }
        }.start()
    }

    private fun initWebRtc() {
        PeerConnectionFactory.initialize(
            PeerConnectionFactory.InitializationOptions.builder(context.applicationContext).createInitializationOptions()
        )
        audioDevice = JavaAudioDeviceModule.builder(context.applicationContext)
            .setUseHardwareAcousticEchoCanceler(true)
            .setUseHardwareNoiseSuppressor(true)
            .createAudioDeviceModule()
        factory = PeerConnectionFactory.builder()
            .setAudioDeviceModule(audioDevice)
            .createPeerConnectionFactory()
        val constraints = MediaConstraints().apply {
            mandatory.add(MediaConstraints.KeyValuePair("googEchoCancellation", "true"))
            mandatory.add(MediaConstraints.KeyValuePair("googNoiseSuppression", "true"))
            mandatory.add(MediaConstraints.KeyValuePair("googAutoGainControl", "false"))
        }
        audioSource = factory!!.createAudioSource(constraints)
        audioTrack = factory!!.createAudioTrack("vdm-audio", audioSource)
        audioTrack?.setEnabled(true)
    }

    private fun openSocket() {
        val url = "wss://$HOST:$PORT/peerjs?key=$KEY&id=$peerId&token=$token&version=$PEERJS_VERSION"
        val request = Request.Builder().url(url).build()
        ws = wsClient.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                postStatus("Terhubung ke layanan PeerJS. Menunggu room...")
            }
            override fun onMessage(webSocket: WebSocket, text: String) {
                try { handleServerMessage(JSONObject(text)) }
                catch (e: Exception) { postStatus("Pesan signaling tidak valid: ${e.message}") }
            }
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (!stopped) postStatus("Signaling gagal: ${t.message}")
            }
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (!stopped) postStatus("Signaling terputus: $reason")
            }
        })
    }

    private fun handleServerMessage(msg: JSONObject) {
        when (msg.optString("type")) {
            "OPEN" -> {
                wsReady = true
                scheduleHeartbeat()
                postStatus("PeerJS aktif. Menghubungkan ke room ${room.uppercase()}...")
                createDataOffer()
                createMediaOffer()
            }
            "ANSWER" -> {
                val p = msg.optJSONObject("payload") ?: return
                val id = p.optString("connectionId")
                val pc = if (id.startsWith("dc_")) dataPc else mediaPc
                val sdp = p.optJSONObject("sdp") ?: return
                pc?.setRemoteDescription(object : SimpleSdpObserver() {
                    override fun onSetSuccess() {
                        val pending = if (id.startsWith("dc_")) pendingDataCandidates else pendingMediaCandidates
                        pending.toList().forEach { pc?.addIceCandidate(it) }
                        pending.clear()
                        postStatus("Negosiasi WebRTC berlangsung...")
                    }
                    override fun onSetFailure(error: String) { postStatus("SDP answer gagal: $error") }
                }, SessionDescription(SessionDescription.Type.ANSWER, sdp.optString("sdp")))
            }
            "CANDIDATE" -> {
                val p = msg.optJSONObject("payload") ?: return
                val id = p.optString("connectionId")
                val c = p.optJSONObject("candidate") ?: return
                val candidate = IceCandidate(c.optString("sdpMid"), c.optInt("sdpMLineIndex"), c.optString("candidate"))
                val pc = if (id.startsWith("dc_")) dataPc else mediaPc
                if (pc?.remoteDescription != null) pc.addIceCandidate(candidate)
                else (if (id.startsWith("dc_")) pendingDataCandidates else pendingMediaCandidates).add(candidate)
            }
            "ERROR", "ID-TAKEN", "INVALID-KEY", "EXPIRE" -> postStatus("PeerJS: ${msg.optString("type")} ${msg.optJSONObject("payload")?.optString("msg", "")}")
            "LEAVE" -> postStatus("Peer tujuan menutup koneksi")
        }
    }

    private fun configuration(): PeerConnection.RTCConfiguration {
        val stun1 = PeerConnection.IceServer.builder("stun:stun.l.google.com:19302").createIceServer()
        val stun2 = PeerConnection.IceServer.builder("stun:stun1.l.google.com:19302").createIceServer()
        return PeerConnection.RTCConfiguration(listOf(stun1, stun2)).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
        }
    }

    private fun createPc(isData: Boolean): PeerConnection? {
        val observer = object : PeerConnection.Observer {
            override fun onSignalingChange(state: PeerConnection.SignalingState) {}
            override fun onStandardizedIceConnectionChange(state: PeerConnection.IceConnectionState) {}
            override fun onConnectionChange(state: PeerConnection.PeerConnectionState) {}
            override fun onSelectedCandidatePairChanged(event: CandidatePairChangeEvent) {}
            override fun onIceConnectionChange(state: PeerConnection.IceConnectionState) {
                if (state == PeerConnection.IceConnectionState.CONNECTED || state == PeerConnection.IceConnectionState.COMPLETED) {
                    postStatus(if (dataChannel?.state() == DataChannel.State.OPEN) "Terhubung · mikrofon aktif" else "Koneksi audio tersambung")
                } else if (state == PeerConnection.IceConnectionState.FAILED || state == PeerConnection.IceConnectionState.DISCONNECTED) {
                    postStatus("Koneksi WebRTC terputus. Periksa jaringan.")
                }
            }
            override fun onIceConnectionReceivingChange(receiving: Boolean) {}
            override fun onIceGatheringChange(state: PeerConnection.IceGatheringState) {}
            override fun onIceCandidate(candidate: IceCandidate) {
                val payload = JSONObject().put("candidate", JSONObject()
                    .put("candidate", candidate.sdp)
                    .put("sdpMid", candidate.sdpMid)
                    .put("sdpMLineIndex", candidate.sdpMLineIndex))
                    .put("type", if (isData) "data" else "media")
                    .put("connectionId", if (isData) dataConnectionId else mediaConnectionId)
                sendSignal(JSONObject().put("type", "CANDIDATE").put("payload", payload).put("dst", PFX + room.uppercase()))
            }
            override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>) {}
            override fun onAddStream(stream: MediaStream) {}
            override fun onRemoveStream(stream: MediaStream) {}
            override fun onDataChannel(channel: DataChannel) {}
            override fun onRenegotiationNeeded() {}
            override fun onAddTrack(receiver: RtpReceiver, streams: Array<out MediaStream>) {}
            override fun onTrack(transceiver: RtpTransceiver) {}
        }
        return factory?.createPeerConnection(configuration(), observer)
    }

    private val dataConnectionId = "dc_${randomToken()}"
    private val mediaConnectionId = "mc_${randomToken()}"

    private fun createDataOffer() {
        dataPc = createPc(true) ?: run { postStatus("Gagal membuat koneksi data"); return }
        val init = DataChannel.Init().apply { ordered = true }
        dataChannel = dataPc!!.createDataChannel(dataConnectionId, init)
        dataChannel?.registerObserver(object : DataChannel.Observer {
            override fun onBufferedAmountChange(previousAmount: Long) {}
            override fun onStateChange() {
                if (dataChannel?.state() == DataChannel.State.OPEN) {
                    sendData(JSONObject().put("type", "mic").put("bt", micIsBluetooth)
                        .put("label", micLabel).put("brand", micBrand)
                        .put("deviceId", if (micIsBluetooth) "android-bluetooth" else "android-default"))
                    postStatus("Koneksi data aktif · menunggu audio")
                }
            }
            override fun onMessage(buffer: DataChannel.Buffer) {
                val bytes = ByteArray(buffer.data.remaining()); buffer.data.get(bytes)
                handleDataMessage(String(bytes, Charsets.UTF_8))
            }
        })
        dataPc!!.createOffer(object : SimpleSdpObserver() {
            override fun onCreateSuccess(desc: SessionDescription) {
                dataPc?.setLocalDescription(object : SimpleSdpObserver() {
                    override fun onSetSuccess() {
                        val payload = JSONObject().put("sdp", JSONObject().put("type", "offer").put("sdp", desc.description))
                            .put("type", "data").put("connectionId", dataConnectionId)
                            .put("metadata", JSONObject.NULL).put("label", dataConnectionId)
                            .put("reliable", true).put("serialization", "json")
                        sendSignal(JSONObject().put("type", "OFFER").put("payload", payload).put("dst", PFX + room.uppercase()))
                    }
                    override fun onSetFailure(error: String) { postStatus("Gagal menyiapkan data SDP: $error") }
                }, desc)
            }
            override fun onCreateFailure(error: String) { postStatus("Gagal membuat offer data: $error") }
        }, MediaConstraints())
    }

    private fun createMediaOffer() {
        mediaPc = createPc(false) ?: run { postStatus("Gagal membuat koneksi media"); return }
        val track = audioTrack ?: return
        mediaPc?.addTrack(track, listOf("vdm-stream"))
        mediaPc?.createOffer(object : SimpleSdpObserver() {
            override fun onCreateSuccess(desc: SessionDescription) {
                mediaPc?.setLocalDescription(object : SimpleSdpObserver() {
                    override fun onSetSuccess() {
                        val payload = JSONObject().put("sdp", JSONObject().put("type", "offer").put("sdp", desc.description))
                            .put("type", "media").put("connectionId", mediaConnectionId)
                            .put("metadata", JSONObject().put("name", personName))
                        sendSignal(JSONObject().put("type", "OFFER").put("payload", payload).put("dst", PFX + room.uppercase()))
                        postStatus("Menawarkan audio ke Operator...")
                    }
                    override fun onSetFailure(error: String) { postStatus("Gagal menyiapkan media SDP: $error") }
                }, desc)
            }
            override fun onCreateFailure(error: String) { postStatus("Gagal membuat offer audio: $error") }
        }, MediaConstraints())
    }

    private fun handleDataMessage(raw: String) {
        try {
            val d = JSONObject(raw)
            when (d.optString("type")) {
                "ping" -> sendData(JSONObject().put("type", "pong").put("t", d.optDouble("t")))
                "state" -> onState(d.optBoolean("onair"))
                "kick" -> { onKicked(); stop() }
            }
        } catch (_: Exception) { }
    }

    fun sendData(data: JSONObject) {
        val bytes = data.toString().toByteArray(Charsets.UTF_8)
        dataChannel?.takeIf { it.state() == DataChannel.State.OPEN }?.send(DataChannel.Buffer(ByteBuffer.wrap(bytes), true))
    }

    private fun sendSignal(json: JSONObject) {
        if (wsReady) ws?.send(json.toString())
    }

    private fun scheduleHeartbeat() {
        val task = object : Runnable {
            override fun run() {
                if (stopped || !wsReady) return
                sendSignal(JSONObject().put("type", "HEARTBEAT"))
                mainHandler.postDelayed(this, 5000)
            }
        }
        heartbeat = task
        mainHandler.postDelayed(task, 5000)
    }

    fun setMicEnabled(enabled: Boolean) { audioTrack?.setEnabled(enabled) }

    fun pollMicLevel() {
        val pc = mediaPc ?: return
        pc.getStats { report ->
            var level = 0.0
            report.statsMap.values.forEach { stat ->
                if (stat.type == "outbound-rtp") {
                    val v = stat.members["audioLevel"]
                    if (v is Number) level = maxOf(level, v.toDouble())
                }
            }
            onMicLevel((level * 100).toInt().coerceIn(0, 100))
        }
    }

    private fun postStatus(s: String) = mainHandler.post { if (!stopped) onStatus(s) }

    fun stop() {
        stopped = true; wsReady = false
        heartbeat?.let { mainHandler.removeCallbacks(it) }
        try { ws?.close(1000, "Petugas disconnect") } catch (_: Exception) {}
        try { dataChannel?.close() } catch (_: Exception) {}
        try { dataPc?.close() } catch (_: Exception) {}
        try { mediaPc?.close() } catch (_: Exception) {}
        try { audioTrack?.setEnabled(false); audioTrack?.dispose() } catch (_: Exception) {}
        try { audioSource?.dispose() } catch (_: Exception) {}
        try { dataChannel?.dispose(); dataPc?.dispose(); mediaPc?.dispose() } catch (_: Exception) {}
        try { factory?.dispose(); audioDevice?.release() } catch (_: Exception) {}
        pendingDataCandidates.clear(); pendingMediaCandidates.clear()
        dataChannel = null; dataPc = null; mediaPc = null; audioTrack = null; audioSource = null; factory = null; audioDevice = null
    }

    private fun randomToken(): String = UUID.randomUUID().toString().replace("-", "").take(16).lowercase()
}

open class SimpleSdpObserver : SdpObserver {
    override fun onCreateSuccess(desc: SessionDescription) {}
    override fun onSetSuccess() {}
    override fun onCreateFailure(error: String) {}
    override fun onSetFailure(error: String) {}
}
