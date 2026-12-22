package com.example.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CallEnd
import androidx.compose.material.icons.filled.Cameraswitch
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.VideocamOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.CameraSession
import com.example.data.SessionStatus
import com.example.data.SonCamRepository
import com.example.data.UserProfile
import com.example.ui.components.PulsingDot
import com.example.ui.theme.MonoFontFamily
import com.example.webrtc.WebRtcConnectionState
import com.example.webrtc.WebRtcEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.webrtc.RendererCommon
import org.webrtc.SurfaceViewRenderer
import org.webrtc.VideoTrack

@Composable
fun LiveVideoScreen(
    sessionId: String,
    currentUserId: String,
    repository: SonCamRepository,
    profile: UserProfile?,
    onBack: () -> Unit,
    onSessionEnded: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var session by remember { mutableStateOf<CameraSession?>(null) }
    var statusError by remember { mutableStateOf<String?>(null) }
    var permissionWarning by remember { mutableStateOf<String?>(null) }
    var hasCreatedOffer by remember { mutableStateOf(false) }
    var hasProcessedOffer by remember { mutableStateOf(false) }
    var hasProcessedAnswer by remember { mutableStateOf(false) }
    var elapsedSeconds by remember { mutableLongStateOf(0L) }

    val webRtcEngine = remember(sessionId) {
        WebRtcEngine(
            context = context,
            onLocalIceCandidate = { sdpMid, sdpMLineIndex, candidate ->
                val activeSession = session ?: return@WebRtcEngine
                if (activeSession.parsedStatus.isTerminal) return@WebRtcEngine
                val role = if (activeSession.isHost(currentUserId)) "host" else "viewer"
                scope.launch {
                    repository.addIceCandidate(activeSession, role, sdpMid, sdpMLineIndex, candidate)
                }
            },
            onOfferCreated = { offerSdp ->
                val activeSession = session ?: return@WebRtcEngine
                scope.launch {
                    repository.publishOfferSdp(
                        sessionId = activeSession.id,
                        sdp = offerSdp,
                        audioEnabled = activeSession.audioEnabled
                    )
                }
            },
            onAnswerCreated = { answerSdp ->
                val activeSession = session ?: return@WebRtcEngine
                scope.launch {
                    repository.publishAnswerSdp(activeSession.id, answerSdp)
                }
            },
            onError = { err -> statusError = err }
        )
    }

    val localTrack by webRtcEngine.localVideoTrack.collectAsStateWithLifecycle()
    val remoteTrack by webRtcEngine.remoteVideoTrack.collectAsStateWithLifecycle()
    val connectionState by webRtcEngine.connectionState.collectAsStateWithLifecycle()
    val isCapturing by webRtcEngine.isCapturing.collectAsStateWithLifecycle()
    val isFrontCamera by webRtcEngine.isUsingFrontCamera.collectAsStateWithLifecycle()
    val isMicActive by webRtcEngine.isMicActive.collectAsStateWithLifecycle()
    val isEngineReady by webRtcEngine.isReady.collectAsStateWithLifecycle()

    LaunchedEffect(webRtcEngine) {
        withContext(Dispatchers.Default) {
            webRtcEngine.initialize()
        }
    }

    DisposableEffect(webRtcEngine) {
        onDispose {
            webRtcEngine.dispose()
        }
    }

    // Observe the live session document
    LaunchedEffect(sessionId, currentUserId) {
        repository.observeSession(sessionId, currentUserId)
            .catch { error ->
                statusError = error.localizedMessage ?: "Connection to session lost."
            }
            .collect { updated ->
                session = updated
                if (updated?.parsedStatus?.isTerminal == true) {
                    webRtcEngine.stopLocalCamera()
                }
            }
    }

    // Handle WebRTC SDP handshake only once the background engine is ready
    LaunchedEffect(session, isEngineReady, currentUserId) {
        val updated = session ?: return@LaunchedEffect
        if (!isEngineReady || updated.parsedStatus.isTerminal) return@LaunchedEffect

        if (updated.isHost(currentUserId)) {
            val answer = updated.answerSdp
            if (!answer.isNullOrBlank() && !hasProcessedAnswer) {
                if (webRtcEngine.setRemoteAnswer(answer)) {
                    hasProcessedAnswer = true
                }
            }
        } else {
            val offer = updated.offerSdp
            if (!offer.isNullOrBlank() && !hasProcessedOffer) {
                if (webRtcEngine.setRemoteOfferAndAnswer(offer)) {
                    hasProcessedOffer = true
                }
            }
        }
    }

    // Observe trickle ICE candidates from peer
    LaunchedEffect(sessionId, currentUserId) {
        repository.observeIceCandidates(sessionId, currentUserId)
            .catch { /* Handled via FirestoreErrorHandler */ }
            .collect { candidates ->
                candidates
                    .filter { it.senderUid != currentUserId }
                    .forEach { rec ->
                        webRtcEngine.addRemoteIceCandidate(
                            rec.sdpMid,
                            rec.sdpMLineIndex.toInt(),
                            rec.candidate
                        )
                    }
            }
    }

    // Elapsed timer & optional auto-end privacy timeout
    LaunchedEffect(isCapturing, connectionState, profile?.autoEndMinutes) {
        if (!isCapturing && connectionState != WebRtcConnectionState.CONNECTED) {
            return@LaunchedEffect
        }
        val autoEndSeconds = (profile?.autoEndMinutes ?: 0L) * 60L
        while (true) {
            delay(1000L)
            elapsedSeconds += 1L
            if (autoEndSeconds > 0L && elapsedSeconds >= autoEndSeconds && session?.isHost(currentUserId) == true) {
                webRtcEngine.stopLocalCamera()
                repository.endSession(sessionId)
                onSessionEnded()
                break
            }
        }
    }

    val startCameraWithConsent: () -> Unit = {
        val activeSession = session
        if (activeSession != null && activeSession.isHost(currentUserId) && !activeSession.parsedStatus.isTerminal) {
            val hasAudio = ContextCompat.checkSelfPermission(
                context, Manifest.permission.RECORD_AUDIO
            ) == PackageManager.PERMISSION_GRANTED
            val started = webRtcEngine.startLocalCamera(
                useFrontCamera = profile?.frontCameraDefault ?: true,
                includeAudio = activeSession.audioEnabled && hasAudio,
                hasAudioPermission = hasAudio
            )
            if (started && !hasCreatedOffer) {
                hasCreatedOffer = true
                webRtcEngine.createOffer()
            }
        }
    }

    val cameraPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            permissionWarning = null
            startCameraWithConsent()
        } else {
            permissionWarning = "Camera permission denied. Your camera remains completely off."
        }
    }

    val audioPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            permissionWarning = null
            webRtcEngine.enableLocalAudio(true)
        } else {
            permissionWarning = "Microphone permission denied. Streaming video without audio."
        }
    }

    val endAndLeave: () -> Unit = {
        webRtcEngine.stopLocalCamera()
        scope.launch {
            if (session != null && session?.parsedStatus?.isTerminal == false) {
                repository.endSession(sessionId)
            }
            onSessionEnded()
        }
    }

    BackHandler {
        if (isCapturing) {
            webRtcEngine.stopLocalCamera()
        }
        onBack()
    }

    val activeSession = session
    val isHost = activeSession?.isHost(currentUserId) ?: false
    val isTerminal = activeSession?.parsedStatus?.isTerminal ?: false
    val displayedTrack: VideoTrack? = if (isHost) localTrack else remoteTrack

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surfaceContainerLowest)
    ) {
        // Full-bleed WebRTC Video Renderer
        val currentEgl = if (isEngineReady) webRtcEngine.eglBase else null
        if (displayedTrack != null && currentEgl != null && !isTerminal) {
            WebRtcVideoSurface(
                eglBase = currentEgl,
                videoTrack = displayedTrack,
                mirror = isHost && isFrontCamera,
                modifier = Modifier.fillMaxSize()
            )
        } else {
            StandbyVideoBackdrop(
                isHost = isHost,
                isTerminal = isTerminal,
                sessionStatus = activeSession?.parsedStatus,
                connectionState = connectionState,
                permissionWarning = permissionWarning,
                statusError = statusError,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 32.dp)
            )
        }

        // Top subtle gradient scrim for readability
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(140.dp)
                .background(
                    Brush.verticalGradient(
                        listOf(
                            MaterialTheme.colorScheme.surfaceContainerLowest.copy(alpha = 0.88f),
                            MaterialTheme.colorScheme.surfaceContainerLowest.copy(alpha = 0.0f)
                        )
                    )
                )
        )

        // Bottom gradient scrim for controls
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(210.dp)
                .align(Alignment.BottomCenter)
                .background(
                    Brush.verticalGradient(
                        listOf(
                            MaterialTheme.colorScheme.surfaceContainerLowest.copy(alpha = 0.0f),
                            MaterialTheme.colorScheme.surfaceContainerLowest.copy(alpha = 0.94f)
                        )
                    )
                )
        )

        // Top Status Overlay
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(horizontal = 12.dp, vertical = 10.dp)
                .align(Alignment.TopCenter),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            IconButton(
                onClick = {
                    if (isCapturing) webRtcEngine.stopLocalCamera()
                    onBack()
                },
                modifier = Modifier.testTag("live_back_button")
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "Back",
                    tint = MaterialTheme.colorScheme.onBackground
                )
            }

            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    text = activeSession?.peerName(currentUserId) ?: "Encrypted Session",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                    color = MaterialTheme.colorScheme.onBackground
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.Lock,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(12.dp)
                    )
                    Text(
                        text = if (isCapturing || connectionState == WebRtcConnectionState.CONNECTED) {
                            "${connectionState.label} • ${formatTimer(elapsedSeconds)}"
                        } else {
                            connectionState.label
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            // Visible camera-sharing indicator pill
            Surface(
                shape = RoundedCornerShape(50),
                color = when {
                    isTerminal -> MaterialTheme.colorScheme.surfaceContainerHighest
                    isCapturing || (!isHost && remoteTrack != null) -> MaterialTheme.colorScheme.errorContainer
                    else -> MaterialTheme.colorScheme.surfaceContainerHigh
                },
                border = BorderStroke(
                    1.dp,
                    when {
                        isCapturing || (!isHost && remoteTrack != null) -> MaterialTheme.colorScheme.error
                        else -> MaterialTheme.colorScheme.outlineVariant
                    }
                ),
                modifier = Modifier.testTag("live_indicator_pill")
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    if (isCapturing || (!isHost && remoteTrack != null)) {
                        PulsingDot(color = MaterialTheme.colorScheme.error, size = 7.dp)
                    }
                    Text(
                        text = when {
                            isTerminal -> "OFF"
                            isCapturing -> "SHARING"
                            !isHost && remoteTrack != null -> "LIVE"
                            else -> "SAFE"
                        },
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFamily = MonoFontFamily,
                            fontWeight = FontWeight.Bold
                        ),
                        color = MaterialTheme.colorScheme.onBackground
                    )
                }
            }
        }

        // Bottom Controls Dock
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.BottomCenter)
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(horizontal = 20.dp, vertical = 18.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            if (isHost && !isTerminal) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Button(
                        onClick = {
                            val granted = ContextCompat.checkSelfPermission(
                                context, Manifest.permission.CAMERA
                            ) == PackageManager.PERMISSION_GRANTED
                            if (granted) {
                                permissionWarning = null
                                startCameraWithConsent()
                            } else {
                                cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
                            }
                        },
                        enabled = isEngineReady && !isCapturing,
                        modifier = Modifier
                            .weight(1f)
                            .height(52.dp)
                            .testTag("start_camera_button"),
                        shape = RoundedCornerShape(16.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.secondary,
                            contentColor = MaterialTheme.colorScheme.onSecondary
                        )
                    ) {
                        Icon(Icons.Filled.Videocam, contentDescription = null, modifier = Modifier.size(20.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Start Camera", style = MaterialTheme.typography.labelLarge)
                    }
                    Button(
                        onClick = { webRtcEngine.stopLocalCamera() },
                        enabled = isCapturing,
                        modifier = Modifier
                            .weight(1f)
                            .height(52.dp)
                            .testTag("stop_camera_button"),
                        shape = RoundedCornerShape(16.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                            contentColor = MaterialTheme.colorScheme.onSurface
                        )
                    ) {
                        Icon(Icons.Filled.VideocamOff, contentDescription = null, modifier = Modifier.size(20.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Stop Camera", style = MaterialTheme.typography.labelLarge)
                    }
                }
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(18.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (isHost && !isTerminal) {
                    FilledTonalIconButton(
                        onClick = {
                            if (isMicActive) {
                                webRtcEngine.enableLocalAudio(false)
                            } else {
                                val granted = ContextCompat.checkSelfPermission(
                                    context, Manifest.permission.RECORD_AUDIO
                                ) == PackageManager.PERMISSION_GRANTED
                                if (granted) {
                                    webRtcEngine.enableLocalAudio(true)
                                } else {
                                    audioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                }
                            }
                        },
                        enabled = isCapturing,
                        modifier = Modifier
                            .size(54.dp)
                            .testTag("toggle_mic_button"),
                        colors = IconButtonDefaults.filledTonalIconButtonColors(
                            containerColor = if (isMicActive) {
                                MaterialTheme.colorScheme.primaryContainer
                            } else {
                                MaterialTheme.colorScheme.surfaceContainerHigh
                            }
                        )
                    ) {
                        Icon(
                            imageVector = if (isMicActive) Icons.Filled.Mic else Icons.Filled.MicOff,
                            contentDescription = if (isMicActive) "Mute microphone" else "Unmute microphone",
                            tint = if (isMicActive) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                        )
                    }

                    FilledTonalIconButton(
                        onClick = { webRtcEngine.switchCamera() },
                        enabled = isCapturing,
                        modifier = Modifier
                            .size(54.dp)
                            .testTag("switch_camera_button")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Cameraswitch,
                            contentDescription = "Switch camera lens"
                        )
                    }
                }

                Button(
                    onClick = endAndLeave,
                    modifier = Modifier
                        .height(54.dp)
                        .testTag("end_sharing_button"),
                    shape = CircleShape,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    )
                ) {
                    Icon(
                        imageVector = Icons.Filled.CallEnd,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = if (isTerminal) "Close Session" else "End Sharing",
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                    )
                }
            }
        }
    }
}

@Composable
private fun WebRtcVideoSurface(
    eglBase: org.webrtc.EglBase,
    videoTrack: VideoTrack,
    mirror: Boolean,
    modifier: Modifier = Modifier
) {
    var rendererRef by remember { mutableStateOf<SurfaceViewRenderer?>(null) }

    DisposableEffect(videoTrack, rendererRef) {
        val renderer = rendererRef
        if (renderer != null) {
            videoTrack.addSink(renderer)
        }
        onDispose {
            if (renderer != null) {
                try {
                    videoTrack.removeSink(renderer)
                } catch (_: Exception) {
                }
            }
        }
    }

    AndroidView(
        factory = { ctx ->
            SurfaceViewRenderer(ctx).apply {
                init(eglBase.eglBaseContext, null)
                setScalingType(RendererCommon.ScalingType.SCALE_ASPECT_FILL)
                setEnableHardwareScaler(true)
                setMirror(mirror)
                rendererRef = this
            }
        },
        update = { view ->
            view.setMirror(mirror)
        },
        onRelease = { view ->
            try {
                videoTrack.removeSink(view)
            } catch (_: Exception) {
            }
            try {
                view.release()
            } catch (_: Exception) {
            }
            rendererRef = null
        },
        modifier = modifier
    )
}

@Composable
private fun StandbyVideoBackdrop(
    isHost: Boolean,
    isTerminal: Boolean,
    sessionStatus: SessionStatus?,
    connectionState: WebRtcConnectionState,
    permissionWarning: String?,
    statusError: String?,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Surface(
            shape = CircleShape,
            color = MaterialTheme.colorScheme.surfaceContainer,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            modifier = Modifier.size(88.dp)
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = if (isTerminal) Icons.Filled.VideocamOff else Icons.Filled.Videocam,
                    contentDescription = null,
                    tint = if (isTerminal) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(40.dp)
                )
            }
        }
        Spacer(modifier = Modifier.height(20.dp))
        Text(
            text = when {
                isTerminal -> "Session Ended"
                isHost -> "Camera Is Currently Off"
                sessionStatus == SessionStatus.PENDING -> "Waiting for Consent"
                else -> "Waiting for Host Camera"
            },
            style = MaterialTheme.typography.headlineMedium,
            color = MaterialTheme.colorScheme.onBackground,
            textAlign = TextAlign.Center
        )
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = when {
                isTerminal -> "Access has been revoked immediately. No video is being transmitted."
                isHost -> "Tap Start Camera below when you are ready to stream over DTLS-SRTP WebRTC."
                else -> "As soon as the host taps Start Camera, their encrypted live feed will appear here."
            },
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
        if (connectionState == WebRtcConnectionState.CONNECTING) {
            Spacer(modifier = Modifier.height(10.dp))
            Text(
                text = "Negotiating encrypted peer connection...",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary
            )
        }
        val warning = permissionWarning ?: statusError
        if (warning != null) {
            Spacer(modifier = Modifier.height(16.dp))
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.errorContainer,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.5f))
            ) {
                Text(
                    text = warning,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)
                )
            }
        }
    }
}

private fun formatTimer(totalSeconds: Long): String {
    val minutes = totalSeconds / 60
    val seconds = totalSeconds % 60
    return "%02d:%02d".format(minutes, seconds)
}
