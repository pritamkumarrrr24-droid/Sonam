package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.MarkEmailUnread
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.Outbox
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SecondaryTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.data.CameraSession
import com.example.data.SessionDirection
import com.example.data.UiState
import com.example.data.UserProfile
import com.example.ui.components.EmptyStateCard
import com.example.ui.components.SessionStatusPill
import com.example.ui.theme.MonoFontFamily

@Composable
fun RequestsScreen(
    currentUserId: String,
    profile: UserProfile?,
    sessionsState: UiState<List<CameraSession>>,
    isBusy: Boolean,
    onApprove: (CameraSession, Boolean, (String) -> Unit) -> Unit,
    onReject: (String) -> Unit,
    onEndSession: (String) -> Unit,
    onOpenLive: (String) -> Unit,
    onDeleteHistory: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    var selectedTab by remember { mutableIntStateOf(0) }
    var reviewingSession by remember { mutableStateOf<CameraSession?>(null) }

    val allSessions = (sessionsState as? UiState.Success)?.data.orEmpty()
    val incoming = allSessions.filter { it.isIncomingFor(currentUserId) }
    val outgoing = allSessions.filter { it.isOutgoingFor(currentUserId) }
    val history = allSessions.filter { it.parsedStatus.isTerminal }

    val tabTitles = listOf(
        "Incoming (${incoming.size})",
        "Sent (${outgoing.size})",
        "History"
    )

    Column(
        modifier = modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 640.dp)
        ) {
            Text(
                text = "Sharing Requests",
                style = MaterialTheme.typography.headlineMedium,
                color = MaterialTheme.colorScheme.onBackground,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 16.dp)
            )

            SecondaryTabRow(
                selectedTabIndex = selectedTab,
                containerColor = MaterialTheme.colorScheme.background,
                contentColor = MaterialTheme.colorScheme.primary
            ) {
                tabTitles.forEachIndexed { index, title ->
                    Tab(
                        selected = selectedTab == index,
                        onClick = { selectedTab = index },
                        text = {
                            Text(
                                text = title,
                                style = MaterialTheme.typography.labelLarge,
                                maxLines = 1
                            )
                        },
                        modifier = Modifier.testTag("requests_tab_$index")
                    )
                }
            }

            if (sessionsState is UiState.Loading) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
            } else if (sessionsState is UiState.Error) {
                Box(modifier = Modifier.padding(20.dp)) {
                    EmptyStateCard(
                        title = "Error loading requests",
                        subtitle = sessionsState.message
                    )
                }
            } else {
                val list = when (selectedTab) {
                    0 -> incoming
                    1 -> outgoing
                    else -> history
                }

                if (list.isEmpty()) {
                    val (icon, title, subtitle) = when (selectedTab) {
                        0 -> Triple(
                            Icons.Filled.MarkEmailUnread,
                            "No incoming requests",
                            "When someone asks to view or share a camera, their consent request appears here."
                        )
                        1 -> Triple(
                            Icons.Filled.Outbox,
                            "No pending sent requests",
                            "Requests you send wait here until the other user explicitly approves or rejects."
                        )
                        else -> Triple(
                            Icons.Filled.History,
                            "No session history yet",
                            "Ended and rejected requests are logged here so you can audit past activity."
                        )
                    }
                    Box(modifier = Modifier.padding(20.dp)) {
                        EmptyStateCard(icon = icon, title = title, subtitle = subtitle)
                    }
                } else {
                    LazyColumn(
                        contentPadding = PaddingValues(20.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        items(list, key = { it.id }) { session ->
                            when (selectedTab) {
                                0 -> IncomingRequestCard(
                                    session = session,
                                    currentUserId = currentUserId,
                                    isBusy = isBusy,
                                    onReview = { reviewingSession = session },
                                    onReject = { onReject(session.id) }
                                )
                                1 -> SentRequestCard(
                                    session = session,
                                    currentUserId = currentUserId,
                                    isBusy = isBusy,
                                    onCancel = { onEndSession(session.id) }
                                )
                                else -> HistorySessionCard(
                                    session = session,
                                    currentUserId = currentUserId,
                                    onDelete = { onDeleteHistory(session.id) }
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    reviewingSession?.let { session ->
        ExplicitConsentDialog(
            session = session,
            currentUserId = currentUserId,
            defaultAudioOff = profile?.requireAudioConsent ?: true,
            isBusy = isBusy,
            onDismiss = { reviewingSession = null },
            onReject = {
                reviewingSession = null
                onReject(session.id)
            },
            onApprove = { audioEnabled ->
                reviewingSession = null
                onApprove(session, audioEnabled) { approvedId ->
                    onOpenLive(approvedId)
                }
            }
        )
    }
}

@Composable
private fun IncomingRequestCard(
    session: CameraSession,
    currentUserId: String,
    isBusy: Boolean,
    onReview: () -> Unit,
    onReject: () -> Unit
) {
    val isHost = session.isHost(currentUserId)
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("incoming_request_card_${session.id}"),
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.tertiary.copy(alpha = 0.5f))
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = session.peerName(currentUserId),
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = session.peerShareCode(currentUserId),
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFontFamily),
                        color = MaterialTheme.colorScheme.primary
                    )
                }
                SessionStatusPill(status = session.parsedStatus)
            }
            Spacer(modifier = Modifier.height(10.dp))
            Text(
                text = if (isHost) {
                    "Requests explicit permission to view YOUR live camera."
                } else {
                    "Invites you to view THEIR live camera stream."
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            if (!session.note.isNullOrBlank()) {
                Spacer(modifier = Modifier.height(6.dp))
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh
                ) {
                    Text(
                        text = "\"${session.note}\"",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                    )
                }
            }
            Spacer(modifier = Modifier.height(14.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedButton(
                    onClick = onReject,
                    enabled = !isBusy,
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.outlinedButtonColors(
                        contentColor = MaterialTheme.colorScheme.error
                    ),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.6f)),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("reject_request_button_${session.id}")
                ) {
                    Icon(Icons.Filled.Close, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Reject")
                }
                Button(
                    onClick = onReview,
                    enabled = !isBusy,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .weight(1.3f)
                        .testTag("review_consent_button_${session.id}")
                ) {
                    Icon(Icons.Filled.Shield, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Review Consent")
                }
            }
        }
    }
}

@Composable
private fun SentRequestCard(
    session: CameraSession,
    currentUserId: String,
    isBusy: Boolean,
    onCancel: () -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Row(
            modifier = Modifier.padding(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = session.peerName(currentUserId),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = "${session.peerShareCode(currentUserId)} • ${
                        if (session.parsedDirection == SessionDirection.VIEW_REQUEST) "Waiting for their consent"
                        else "Camera invite sent"
                    }",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            TextButton(
                onClick = onCancel,
                enabled = !isBusy,
                modifier = Modifier.testTag("cancel_sent_button_${session.id}")
            ) {
                Text("Cancel", color = MaterialTheme.colorScheme.error)
            }
        }
    }
}

@Composable
private fun HistorySessionCard(
    session: CameraSession,
    currentUserId: String,
    onDelete: () -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Row(
            modifier = Modifier.padding(start = 16.dp, end = 6.dp, top = 12.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = session.peerName(currentUserId),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = "${session.peerShareCode(currentUserId)} • ${if (session.isHost(currentUserId)) "Your camera" else "Viewed feed"}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            SessionStatusPill(status = session.parsedStatus)
            IconButton(
                onClick = onDelete,
                modifier = Modifier.testTag("delete_history_button_${session.id}")
            ) {
                Icon(
                    imageVector = Icons.Filled.DeleteOutline,
                    contentDescription = "Remove from history",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp)
                )
            }
        }
    }
}

/**
 * Unmistakable explicit permission & consent dialog required before any camera access begins.
 */
@Composable
private fun ExplicitConsentDialog(
    session: CameraSession,
    currentUserId: String,
    defaultAudioOff: Boolean,
    isBusy: Boolean,
    onDismiss: () -> Unit,
    onReject: () -> Unit,
    onApprove: (Boolean) -> Unit
) {
    val isHost = session.isHost(currentUserId)
    var allowAudio by remember { mutableStateOf(!defaultAudioOff) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        icon = {
            Icon(
                imageVector = if (isHost) Icons.Filled.Videocam else Icons.Filled.Shield,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(32.dp)
            )
        },
        title = {
            Text(
                text = if (isHost) "Camera Access Request" else "View Camera Invite",
                style = MaterialTheme.typography.titleLarge
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    text = if (isHost) {
                        "${session.viewerName} (${session.viewerShareCode}) is asking to view your live camera."
                    } else {
                        "${session.hostName} (${session.hostShareCode}) invited you to view their live camera stream."
                    },
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.4f))
                ) {
                    Text(
                        text = if (isHost) {
                            "Your camera will NOT turn on automatically. After approving, you stay in control with Start Camera, Stop Camera, and instant End Sharing buttons."
                        } else {
                            "Only approved participants receive this DTLS-SRTP encrypted WebRTC feed. No video is recorded or stored."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.padding(12.dp)
                    )
                }

                if (isHost) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = if (allowAudio) Icons.Filled.Mic else Icons.Filled.MicOff,
                                contentDescription = null,
                                tint = if (allowAudio) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(20.dp)
                            )
                            Text(
                                text = "Include microphone audio",
                                style = MaterialTheme.typography.bodyMedium
                            )
                        }
                        Switch(
                            checked = allowAudio,
                            onCheckedChange = { allowAudio = it },
                            modifier = Modifier.testTag("consent_audio_switch")
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onApprove(if (isHost) allowAudio else false) },
                enabled = !isBusy,
                modifier = Modifier.testTag("consent_approve_button")
            ) {
                Text(if (isHost) "Approve & Continue" else "Accept & View")
            }
        },
        dismissButton = {
            TextButton(
                onClick = onReject,
                enabled = !isBusy,
                modifier = Modifier.testTag("consent_reject_button")
            ) {
                Text("Reject", color = MaterialTheme.colorScheme.error)
            }
        }
    )
}
