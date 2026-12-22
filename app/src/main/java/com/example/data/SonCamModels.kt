package com.example.data

import androidx.annotation.Keep
import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentId
import com.google.firebase.firestore.IgnoreExtraProperties
import com.google.firebase.firestore.ServerTimestamp
import java.security.MessageDigest

sealed interface UiState<out T> {
    data object Loading : UiState<Nothing>
    data class Success<T>(val data: T) : UiState<T>
    data class Error(val message: String) : UiState<Nothing>
}

enum class SessionStatus(val wireValue: String) {
    PENDING("pending"),
    APPROVED("approved"),
    ACTIVE("active"),
    REJECTED("rejected"),
    ENDED("ended");

    val isTerminal: Boolean
        get() = this == REJECTED || this == ENDED

    val isLiveOrReady: Boolean
        get() = this == APPROVED || this == ACTIVE

    companion object {
        fun fromWire(raw: String): SessionStatus =
            entries.firstOrNull { it.wireValue == raw } ?: PENDING
    }
}

enum class SessionDirection(val wireValue: String) {
    VIEW_REQUEST("VIEW_REQUEST"),
    SHARE_OFFER("SHARE_OFFER");

    companion object {
        fun fromWire(raw: String): SessionDirection =
            entries.firstOrNull { it.wireValue == raw } ?: VIEW_REQUEST
    }
}

@Keep
@IgnoreExtraProperties
data class UserProfile(
    @DocumentId val id: String = "",
    val userId: String = "",
    val shareCode: String = "",
    val displayName: String = "",
    val email: String? = null,
    val photoUrl: String? = null,
    val allowIncomingRequests: Boolean = true,
    val requireAudioConsent: Boolean = true,
    val frontCameraDefault: Boolean = true,
    val showSessionIndicatorBanner: Boolean = true,
    val autoEndMinutes: Long = 30L,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class DirectoryEntry(
    @DocumentId val id: String = "",
    val userId: String = "",
    val shareCode: String = "",
    val displayName: String = "",
    val acceptingRequests: Boolean = true,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class CameraSession(
    @DocumentId val id: String = "",
    val hostUid: String = "",
    val viewerUid: String = "",
    val initiatorUid: String = "",
    val participantUids: List<String> = emptyList(),
    val hostShareCode: String = "",
    val hostName: String = "",
    val viewerShareCode: String = "",
    val viewerName: String = "",
    val direction: String = SessionDirection.VIEW_REQUEST.wireValue,
    val note: String? = null,
    val status: String = SessionStatus.PENDING.wireValue,
    val audioEnabled: Boolean = false,
    val consentTimestamp: Timestamp? = null,
    val offerSdp: String? = null,
    val answerSdp: String? = null,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
) {
    val parsedStatus: SessionStatus
        get() = SessionStatus.fromWire(status)

    val parsedDirection: SessionDirection
        get() = SessionDirection.fromWire(direction)

    fun isHost(currentUid: String): Boolean = hostUid == currentUid
    fun isViewer(currentUid: String): Boolean = viewerUid == currentUid
    fun isIncomingFor(currentUid: String): Boolean =
        parsedStatus == SessionStatus.PENDING && initiatorUid != currentUid
    fun isOutgoingFor(currentUid: String): Boolean =
        parsedStatus == SessionStatus.PENDING && initiatorUid == currentUid
    fun peerName(currentUid: String): String =
        if (isHost(currentUid)) viewerName else hostName
    fun peerShareCode(currentUid: String): String =
        if (isHost(currentUid)) viewerShareCode else hostShareCode
}

@Keep
@IgnoreExtraProperties
data class IceCandidateRecord(
    @DocumentId val id: String = "",
    val senderUid: String = "",
    val role: String = "host",
    val participantUids: List<String> = emptyList(),
    val sdpMid: String = "",
    val sdpMLineIndex: Long = 0L,
    val candidate: String = "",
    @ServerTimestamp val createdAt: Timestamp? = null
)

private const val SHARE_CODE_ALPHABET = "23456789ABCDEFGHJKLMNPQRSTUVWXYZ"

/**
 * Derives a stable, collision-resistant, human-readable SON CAM ID from the Firebase Auth UID.
 * Format: SC-XXXXXX (6 Base32-like unambiguous characters).
 */
fun generateShareCode(uid: String): String {
    val digest = MessageDigest.getInstance("SHA-256").digest(uid.toByteArray(Charsets.UTF_8))
    val chars = CharArray(6) { idx ->
        val value = (digest[idx].toInt() and 0xFF) % SHARE_CODE_ALPHABET.length
        SHARE_CODE_ALPHABET[value]
    }
    return "SC-${String(chars)}"
}

fun normalizeShareCode(raw: String): String =
    raw.trim().uppercase().replace(Regex("[^A-Z0-9\\-]"), "")
