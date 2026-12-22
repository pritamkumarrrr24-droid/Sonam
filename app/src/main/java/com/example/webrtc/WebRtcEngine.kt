package com.example.webrtc

import android.content.Context
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.webrtc.AudioSource
import org.webrtc.AudioTrack
import org.webrtc.Camera1Enumerator
import org.webrtc.Camera2Enumerator
import org.webrtc.CameraVideoCapturer
import org.webrtc.DataChannel
import org.webrtc.DefaultVideoDecoderFactory
import org.webrtc.DefaultVideoEncoderFactory
import org.webrtc.EglBase
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RtpReceiver
import org.webrtc.RtpTransceiver
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.webrtc.SurfaceTextureHelper
import org.webrtc.VideoCapturer
import org.webrtc.VideoSource
import org.webrtc.VideoTrack

enum class WebRtcConnectionState(val label: String) {
    IDLE("Standby"),
    CONNECTING("Encrypting link..."),
    CONNECTED("Connected • DTLS-SRTP"),
    DISCONNECTED("Reconnecting..."),
    FAILED("Connection failed"),
    CLOSED("Ended")
}

/**
 * Manages real WebRTC PeerConnection with mandatory DTLS-SRTP encryption.
 * Camera hardware is NEVER initialized or opened until [startLocalCamera] is explicitly invoked
 * after both user session consent and Android runtime CAMERA permission.
 */
class WebRtcEngine(
    private val context: Context,
    private val onLocalIceCandidate: (sdpMid: String, sdpMLineIndex: Int, candidate: String) -> Unit,
    private val onOfferCreated: (String) -> Unit,
    private val onAnswerCreated: (String) -> Unit,
    private val onError: (String) -> Unit
) {
    private val appContext = context.applicationContext
    private val initLock = Any()

    @Volatile
    var eglBase: EglBase? = null
        private set

    private var peerConnectionFactory: PeerConnectionFactory? = null
    private var peerConnection: PeerConnection? = null
    private var surfaceTextureHelper: SurfaceTextureHelper? = null
    private var videoCapturer: VideoCapturer? = null
    private var videoSource: VideoSource? = null
    private var audioSource: AudioSource? = null
    private var localAudioTrack: AudioTrack? = null

    private val _localVideoTrack = MutableStateFlow<VideoTrack?>(null)
    val localVideoTrack: StateFlow<VideoTrack?> = _localVideoTrack.asStateFlow()

    private val _remoteVideoTrack = MutableStateFlow<VideoTrack?>(null)
    val remoteVideoTrack: StateFlow<VideoTrack?> = _remoteVideoTrack.asStateFlow()

    private val _connectionState = MutableStateFlow(WebRtcConnectionState.IDLE)
    val connectionState: StateFlow<WebRtcConnectionState> = _connectionState.asStateFlow()

    private val _isCapturing = MutableStateFlow(false)
    val isCapturing: StateFlow<Boolean> = _isCapturing.asStateFlow()

    private val _isUsingFrontCamera = MutableStateFlow(true)
    val isUsingFrontCamera: StateFlow<Boolean> = _isUsingFrontCamera.asStateFlow()

    private val _isMicActive = MutableStateFlow(false)
    val isMicActive: StateFlow<Boolean> = _isMicActive.asStateFlow()

    private val _isReady = MutableStateFlow(false)
    val isReady: StateFlow<Boolean> = _isReady.asStateFlow()

    private val addedIceCandidates = mutableSetOf<String>()
    private var pendingRemoteCandidates = mutableListOf<IceCandidate>()
    private var remoteDescriptionSet = false
    private var isDisposed = false

    private val iceServers = listOf(
        PeerConnection.IceServer.builder("stun:stun.l.google.com:19302").createIceServer(),
        PeerConnection.IceServer.builder("stun:stun1.l.google.com:19302").createIceServer()
    )

    @Volatile
    private var isInitialized = false

    /**
     * Loads native WebRTC libraries and creates the PeerConnection off the main thread.
     */
    fun initialize() {
        synchronized(initLock) {
            if (isDisposed || isInitialized) return
            initializeFactory()
            createPeerConnection()
            isInitialized = peerConnectionFactory != null && peerConnection != null
            _isReady.value = isInitialized
        }
    }

    private fun initializeFactory() {
        try {
            val egl = EglBase.create()
            eglBase = egl

            val initOptions = PeerConnectionFactory.InitializationOptions.builder(appContext)
                .setEnableInternalTracer(false)
                .createInitializationOptions()
            PeerConnectionFactory.initialize(initOptions)

            val encoderFactory = DefaultVideoEncoderFactory(egl.eglBaseContext, true, true)
            val decoderFactory = DefaultVideoDecoderFactory(egl.eglBaseContext)

            peerConnectionFactory = PeerConnectionFactory.builder()
                .setVideoEncoderFactory(encoderFactory)
                .setVideoDecoderFactory(decoderFactory)
                .createPeerConnectionFactory()
        } catch (e: Exception) {
            Log.e(TAG, "Failed to initialize WebRTC factory", e)
            onError("WebRTC initialization failed on this device: ${e.localizedMessage}")
        }
    }

    private fun createPeerConnection() {
        val factory = peerConnectionFactory ?: return
        val rtcConfig = PeerConnection.RTCConfiguration(iceServers).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
            continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY
        }

        peerConnection = factory.createPeerConnection(rtcConfig, object : PeerConnection.Observer {
            override fun onSignalingChange(state: PeerConnection.SignalingState?) = Unit

            override fun onIceConnectionChange(state: PeerConnection.IceConnectionState?) {
                Log.d(TAG, "ICE state -> $state")
                when (state) {
                    PeerConnection.IceConnectionState.CHECKING ->
                        _connectionState.value = WebRtcConnectionState.CONNECTING
                    PeerConnection.IceConnectionState.CONNECTED,
                    PeerConnection.IceConnectionState.COMPLETED ->
                        _connectionState.value = WebRtcConnectionState.CONNECTED
                    PeerConnection.IceConnectionState.DISCONNECTED ->
                        _connectionState.value = WebRtcConnectionState.DISCONNECTED
                    PeerConnection.IceConnectionState.FAILED ->
                        _connectionState.value = WebRtcConnectionState.FAILED
                    PeerConnection.IceConnectionState.CLOSED ->
                        _connectionState.value = WebRtcConnectionState.CLOSED
                    else -> Unit
                }
            }

            override fun onIceConnectionReceivingChange(receiving: Boolean) = Unit
            override fun onIceGatheringChange(state: PeerConnection.IceGatheringState?) = Unit

            override fun onIceCandidate(candidate: IceCandidate?) {
                if (candidate != null && !isDisposed) {
                    onLocalIceCandidate(
                        candidate.sdpMid ?: "0",
                        candidate.sdpMLineIndex,
                        candidate.sdp
                    )
                }
            }

            override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>?) = Unit
            override fun onAddStream(stream: MediaStream?) = Unit
            override fun onRemoveStream(stream: MediaStream?) = Unit
            override fun onDataChannel(dataChannel: DataChannel?) = Unit
            override fun onRenegotiationNeeded() = Unit
            override fun onAddTrack(receiver: RtpReceiver?, streams: Array<out MediaStream>?) {
                val track = receiver?.track()
                if (track is VideoTrack) {
                    Log.d(TAG, "Remote video track attached")
                    _remoteVideoTrack.value = track
                }
            }

            override fun onTrack(transceiver: RtpTransceiver?) {
                val track = transceiver?.receiver?.track()
                if (track is VideoTrack) {
                    _remoteVideoTrack.value = track
                }
            }
        })
    }

    /**
     * Explicitly starts camera capture and attaches the video track to the encrypted PeerConnection.
     * Call ONLY after explicit user tap AND granted CAMERA permission.
     */
    fun startLocalCamera(
        useFrontCamera: Boolean,
        includeAudio: Boolean,
        hasAudioPermission: Boolean
    ): Boolean {
        if (isDisposed) return false
        val factory = peerConnectionFactory ?: run {
            onError("WebRTC media engine unavailable.")
            return false
        }
        val pc = peerConnection ?: return false

        stopLocalCamera()

        val capturer = createCameraCapturer(useFrontCamera) ?: run {
            onError("No available camera found on this device.")
            return false
        }

        val egl = eglBase ?: run {
            onError("WebRTC graphics context is still initializing.")
            return false
        }
        return try {
            _isUsingFrontCamera.value = useFrontCamera
            videoCapturer = capturer
            surfaceTextureHelper = SurfaceTextureHelper.create("SonCamCapture", egl.eglBaseContext)
            val source = factory.createVideoSource(capturer.isScreencast)
            videoSource = source
            capturer.initialize(surfaceTextureHelper, appContext, source.capturerObserver)
            capturer.startCapture(1280, 720, 30)

            val track = factory.createVideoTrack("SONCAM_VIDEO", source).apply {
                setEnabled(true)
            }
            _localVideoTrack.value = track
            pc.addTrack(track, listOf("SONCAM_STREAM"))

            if (includeAudio && hasAudioPermission) {
                enableLocalAudio(true)
            }

            _isCapturing.value = true
            _connectionState.value = WebRtcConnectionState.CONNECTING
            true
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start local camera", e)
            stopLocalCamera()
            onError("Could not start camera: ${e.localizedMessage}")
            false
        }
    }

    fun stopLocalCamera() {
        _isCapturing.value = false
        try {
            videoCapturer?.stopCapture()
        } catch (e: Exception) {
            Log.w(TAG, "stopCapture warning: ${e.message}")
        }
        try {
            videoCapturer?.dispose()
        } catch (_: Exception) {
        }
        videoCapturer = null

        try {
            _localVideoTrack.value?.setEnabled(false)
            _localVideoTrack.value?.dispose()
        } catch (_: Exception) {
        }
        _localVideoTrack.value = null

        try {
            videoSource?.dispose()
        } catch (_: Exception) {
        }
        videoSource = null

        try {
            surfaceTextureHelper?.dispose()
        } catch (_: Exception) {
        }
        surfaceTextureHelper = null

        enableLocalAudio(false)
    }

    fun switchCamera() {
        val camCapturer = videoCapturer as? CameraVideoCapturer ?: return
        camCapturer.switchCamera(object : CameraVideoCapturer.CameraSwitchHandler {
            override fun onCameraSwitchDone(isFrontCamera: Boolean) {
                _isUsingFrontCamera.value = isFrontCamera
            }

            override fun onCameraSwitchError(errorDescription: String?) {
                Log.w(TAG, "Camera switch error: $errorDescription")
            }
        })
    }

    fun enableLocalAudio(enable: Boolean) {
        if (!enable) {
            try {
                localAudioTrack?.setEnabled(false)
            } catch (_: Exception) {
            }
            _isMicActive.value = false
            return
        }
        val factory = peerConnectionFactory ?: return
        val pc = peerConnection ?: return
        if (localAudioTrack == null) {
            val source = factory.createAudioSource(MediaConstraints())
            audioSource = source
            val track = factory.createAudioTrack("SONCAM_AUDIO", source)
            localAudioTrack = track
            pc.addTrack(track, listOf("SONCAM_STREAM"))
        }
        localAudioTrack?.setEnabled(true)
        _isMicActive.value = true
    }

    fun createOffer() {
        val pc = peerConnection ?: return
        val constraints = MediaConstraints().apply {
            mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveVideo", "false"))
            mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveAudio", "false"))
        }
        pc.createOffer(object : SimpleSdpObserver("createOffer") {
            override fun onCreateSuccess(desc: SessionDescription?) {
                if (desc == null || isDisposed) return
                pc.setLocalDescription(SimpleSdpObserver("setLocalOffer"), desc)
                onOfferCreated(desc.description)
            }
        }, constraints)
    }

    fun setRemoteOfferAndAnswer(offerSdp: String): Boolean {
        val pc = peerConnection ?: return false
        if (remoteDescriptionSet) return true
        _connectionState.value = WebRtcConnectionState.CONNECTING
        val remoteDesc = SessionDescription(SessionDescription.Type.OFFER, offerSdp)
        pc.setRemoteDescription(object : SimpleSdpObserver("setRemoteOffer") {
            override fun onSetSuccess() {
                if (isDisposed) return
                remoteDescriptionSet = true
                flushPendingIceCandidates()
                val constraints = MediaConstraints().apply {
                    mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveVideo", "true"))
                    mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveAudio", "true"))
                }
                pc.createAnswer(object : SimpleSdpObserver("createAnswer") {
                    override fun onCreateSuccess(answer: SessionDescription?) {
                        if (answer == null || isDisposed) return
                        pc.setLocalDescription(SimpleSdpObserver("setLocalAnswer"), answer)
                        onAnswerCreated(answer.description)
                    }
                }, constraints)
            }
        }, remoteDesc)
        return true
    }

    fun setRemoteAnswer(answerSdp: String): Boolean {
        val pc = peerConnection ?: return false
        if (remoteDescriptionSet) return true
        val remoteDesc = SessionDescription(SessionDescription.Type.ANSWER, answerSdp)
        pc.setRemoteDescription(object : SimpleSdpObserver("setRemoteAnswer") {
            override fun onSetSuccess() {
                remoteDescriptionSet = true
                flushPendingIceCandidates()
            }
        }, remoteDesc)
        return true
    }

    fun addRemoteIceCandidate(sdpMid: String, sdpMLineIndex: Int, candidateSdp: String) {
        val key = "$sdpMid:$sdpMLineIndex:$candidateSdp"
        if (!addedIceCandidates.add(key)) return
        val ice = IceCandidate(sdpMid, sdpMLineIndex, candidateSdp)
        if (remoteDescriptionSet) {
            peerConnection?.addIceCandidate(ice)
        } else {
            pendingRemoteCandidates.add(ice)
        }
    }

    private fun flushPendingIceCandidates() {
        val pc = peerConnection ?: return
        pendingRemoteCandidates.forEach { pc.addIceCandidate(it) }
        pendingRemoteCandidates.clear()
    }

    private fun createCameraCapturer(preferFront: Boolean): VideoCapturer? {
        val enumerator = if (Camera2Enumerator.isSupported(appContext)) {
            Camera2Enumerator(appContext)
        } else {
            Camera1Enumerator(true)
        }
        val names = enumerator.deviceNames
        if (names.isEmpty()) return null

        val preferred = names.firstOrNull {
            if (preferFront) enumerator.isFrontFacing(it) else enumerator.isBackFacing(it)
        }
        val fallback = names.firstOrNull()
        val chosen = preferred ?: fallback ?: return null
        return enumerator.createCapturer(chosen, null)
    }

    fun dispose() {
        synchronized(initLock) {
            if (isDisposed) return
            isDisposed = true
            stopLocalCamera()
            try {
                localAudioTrack?.dispose()
                audioSource?.dispose()
            } catch (_: Exception) {
            }
            localAudioTrack = null
            audioSource = null
            _remoteVideoTrack.value = null
            try {
                peerConnection?.close()
                peerConnection?.dispose()
            } catch (_: Exception) {
            }
            peerConnection = null
            try {
                peerConnectionFactory?.dispose()
            } catch (_: Exception) {
            }
            peerConnectionFactory = null
            try {
                eglBase?.release()
            } catch (_: Exception) {
            }
            eglBase = null
            isInitialized = false
            _isReady.value = false
            _connectionState.value = WebRtcConnectionState.CLOSED
        }
    }

    private open class SimpleSdpObserver(private val label: String) : SdpObserver {
        override fun onCreateSuccess(desc: SessionDescription?) = Unit
        override fun onSetSuccess() = Unit
        override fun onCreateFailure(error: String?) {
            Log.w(TAG, "$label create failure: $error")
        }

        override fun onSetFailure(error: String?) {
            Log.w(TAG, "$label set failure: $error")
        }
    }

    private companion object {
        const val TAG = "SonCamWebRTC"
    }
}
