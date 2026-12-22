package com.example.data

import android.content.Context
import com.example.R
import com.google.firebase.Firebase
import com.google.firebase.Timestamp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.auth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.snapshots
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.tasks.await

class SonCamRepository(
    private val db: FirebaseFirestore,
    private val auth: FirebaseAuth = Firebase.auth
) {
    constructor(context: Context) : this(
        FirebaseFirestore.getInstance(
            context.applicationContext.getString(R.string.firestore_database_id)
        )
    )

    private fun requireUserId(): String =
        auth.currentUser?.uid
            ?: throw IllegalStateException("User must be signed in with Google before accessing Firestore.")

    /**
     * Ensures the authenticated user has both a private /users/{uid} profile and a minimal
     * non-PII /directory/{shareCode} entry so peers can send consent-gated requests by ID.
     */
    suspend fun ensureUserProfile(user: FirebaseUser): Result<UserProfile> {
        val uid = user.uid
        val userPath = "users/$uid"
        return try {
            val activeUid = requireUserId()
            check(activeUid == uid) { "Authenticated user changed." }

            val userRef = db.collection("users").document(uid)
            val snapshot = userRef.get().await()
            if (snapshot.exists()) {
                val existingProfile = snapshot.toObject(
                    UserProfile::class.java,
                    DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                ) ?: UserProfile(userId = uid, shareCode = generateShareCode(uid))

                // Ensure public directory lookup exists and mirrors display name & accepting flag
                val dirRef = db.collection("directory").document(existingProfile.shareCode)
                val dirSnap = dirRef.get().await()
                if (!dirSnap.exists()) {
                    dirRef.set(
                        mapOf(
                            "userId" to uid,
                            "shareCode" to existingProfile.shareCode,
                            "displayName" to existingProfile.displayName.ifBlank { "SON CAM User" }.take(60),
                            "acceptingRequests" to existingProfile.allowIncomingRequests,
                            "createdAt" to FieldValue.serverTimestamp(),
                            "updatedAt" to FieldValue.serverTimestamp()
                        )
                    ).await()
                }
                Result.success(existingProfile)
            } else {
                val shareCode = generateShareCode(uid)
                val cleanName = (user.displayName?.trim()?.takeIf { it.isNotBlank() }
                    ?: user.email?.substringBefore("@")?.takeIf { it.isNotBlank() }
                    ?: "SON CAM User").take(60)

                val profileMap = mutableMapOf<String, Any>(
                    "userId" to uid,
                    "shareCode" to shareCode,
                    "displayName" to cleanName,
                    "allowIncomingRequests" to true,
                    "requireAudioConsent" to true,
                    "frontCameraDefault" to true,
                    "showSessionIndicatorBanner" to true,
                    "autoEndMinutes" to 30L,
                    "createdAt" to FieldValue.serverTimestamp(),
                    "updatedAt" to FieldValue.serverTimestamp()
                )
                user.email?.trim()?.takeIf { it.isNotBlank() }?.let {
                    profileMap["email"] = it.take(120)
                }
                user.photoUrl?.toString()?.takeIf { it.isNotBlank() }?.let {
                    profileMap["photoUrl"] = it.take(500)
                }

                val dirMap = mapOf(
                    "userId" to uid,
                    "shareCode" to shareCode,
                    "displayName" to cleanName,
                    "acceptingRequests" to true,
                    "createdAt" to FieldValue.serverTimestamp(),
                    "updatedAt" to FieldValue.serverTimestamp()
                )

                val batch = db.batch()
                batch.set(userRef, profileMap)
                batch.set(db.collection("directory").document(shareCode), dirMap)
                batch.commit().await()

                Result.success(
                    UserProfile(
                        id = uid,
                        userId = uid,
                        shareCode = shareCode,
                        displayName = cleanName,
                        email = user.email,
                        photoUrl = user.photoUrl?.toString(),
                        allowIncomingRequests = true,
                        requireAudioConsent = true,
                        frontCameraDefault = true,
                        showSessionIndicatorBanner = true,
                        autoEndMinutes = 30L,
                        createdAt = Timestamp.now(),
                        updatedAt = Timestamp.now()
                    )
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, userPath)
            Result.failure(e)
        }
    }

    fun observeUserProfile(userId: String): Flow<UserProfile?> = flow {
        val uid = requireUserId()
        check(uid == userId) { "Refusing cross-user profile listener." }
        val path = "users/$uid"
        emitAll(
            db.collection("users").document(uid)
                .snapshots()
                .map { snap ->
                    if (snap.exists()) {
                        snap.toObject(
                            UserProfile::class.java,
                            DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                        )
                    } else null
                }
                .catch { error ->
                    val fsError = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (fsError == null && error is CancellationException) throw error
                    if (auth.currentUser?.uid == uid) {
                        handleFirestoreError(fsError ?: error, OperationType.GET, path)
                    }
                    throw error
                }
        )
    }

    fun observeSessions(userId: String): Flow<List<CameraSession>> = flow {
        val uid = requireUserId()
        check(uid == userId) { "Refusing cross-user session listener." }
        val path = "sessions"
        emitAll(
            db.collection(path)
                .whereArrayContains("participantUids", uid)
                .snapshots()
                .map { snap ->
                    snap.toObjects(
                        CameraSession::class.java,
                        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                    ).sortedByDescending { it.updatedAt ?: it.createdAt ?: Timestamp(0, 0) }
                }
                .catch { error ->
                    val fsError = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (fsError == null && error is CancellationException) throw error
                    if (auth.currentUser?.uid == uid) {
                        handleFirestoreError(fsError ?: error, OperationType.LIST, path)
                    }
                    throw error
                }
        )
    }

    fun observeSession(sessionId: String, userId: String): Flow<CameraSession?> = flow {
        val uid = requireUserId()
        check(uid == userId) { "Refusing cross-user session listener." }
        val path = "sessions/$sessionId"
        emitAll(
            db.collection("sessions").document(sessionId)
                .snapshots()
                .map { snap ->
                    if (snap.exists()) {
                        snap.toObject(
                            CameraSession::class.java,
                            DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                        )
                    } else null
                }
                .catch { error ->
                    val fsError = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (fsError == null && error is CancellationException) throw error
                    if (auth.currentUser?.uid == uid) {
                        handleFirestoreError(fsError ?: error, OperationType.GET, path)
                    }
                    throw error
                }
        )
    }

    fun observeIceCandidates(sessionId: String, userId: String): Flow<List<IceCandidateRecord>> = flow {
        val uid = requireUserId()
        check(uid == userId) { "Refusing cross-user candidate listener." }
        val path = "sessions/$sessionId/candidates"
        emitAll(
            db.collection("sessions").document(sessionId)
                .collection("candidates")
                .whereArrayContains("participantUids", uid)
                .snapshots()
                .map { snap ->
                    snap.toObjects(
                        IceCandidateRecord::class.java,
                        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                    )
                }
                .catch { error ->
                    val fsError = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (fsError == null && error is CancellationException) throw error
                    if (auth.currentUser?.uid == uid) {
                        handleFirestoreError(fsError ?: error, OperationType.LIST, path)
                    }
                    throw error
                }
        )
    }

    suspend fun lookupShareCode(rawCode: String): Result<DirectoryEntry?> {
        val code = normalizeShareCode(rawCode)
        val path = "directory/$code"
        return try {
            requireUserId()
            require(code.length in 4..24) { "Enter a valid SON CAM ID (e.g. SC-7K4M9P)." }
            val snap = db.collection("directory").document(code).get().await()
            if (!snap.exists()) {
                Result.success(null)
            } else {
                Result.success(
                    snap.toObject(
                        DirectoryEntry::class.java,
                        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                    )
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.GET, path)
            Result.failure(e)
        }
    }

    suspend fun createSessionRequest(
        myProfile: UserProfile,
        target: DirectoryEntry,
        direction: SessionDirection,
        note: String?
    ): Result<String> {
        val path = "sessions"
        return try {
            val uid = requireUserId()
            require(target.userId != uid) { "You cannot send a camera request to your own User ID." }
            require(target.acceptingRequests) { "${target.displayName} is currently pausing incoming requests." }

            val isViewRequest = direction == SessionDirection.VIEW_REQUEST
            val hostUid = if (isViewRequest) target.userId else uid
            val viewerUid = if (isViewRequest) uid else target.userId
            val hostCode = if (isViewRequest) target.shareCode else myProfile.shareCode
            val hostName = if (isViewRequest) target.displayName else myProfile.displayName
            val viewerCode = if (isViewRequest) myProfile.shareCode else target.shareCode
            val viewerName = if (isViewRequest) myProfile.displayName else target.displayName

            val docRef = db.collection(path).document()
            val cleanNote = note?.trim()?.takeIf { it.isNotBlank() }?.take(160)

            val payload = mutableMapOf<String, Any>(
                "hostUid" to hostUid,
                "viewerUid" to viewerUid,
                "initiatorUid" to uid,
                "participantUids" to listOf(hostUid, viewerUid),
                "hostShareCode" to hostCode,
                "hostName" to hostName.take(60),
                "viewerShareCode" to viewerCode,
                "viewerName" to viewerName.take(60),
                "direction" to direction.wireValue,
                "status" to SessionStatus.PENDING.wireValue,
                "audioEnabled" to false,
                "createdAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp()
            )
            if (cleanNote != null) {
                payload["note"] = cleanNote
            }

            docRef.set(payload).await()
            Result.success(docRef.id)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, path)
            Result.failure(e)
        }
    }

    suspend fun approveSession(
        session: CameraSession,
        audioEnabled: Boolean
    ): Result<Unit> {
        val path = "sessions/${session.id}"
        return try {
            val uid = requireUserId()
            require(session.id.isNotBlank()) { "Session ID missing." }
            val updateMap = if (uid == session.hostUid) {
                mapOf(
                    "status" to SessionStatus.APPROVED.wireValue,
                    "audioEnabled" to audioEnabled,
                    "consentTimestamp" to FieldValue.serverTimestamp(),
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            } else if (uid == session.viewerUid && session.parsedDirection == SessionDirection.SHARE_OFFER) {
                mapOf(
                    "status" to SessionStatus.APPROVED.wireValue,
                    "consentTimestamp" to FieldValue.serverTimestamp(),
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            } else {
                throw SecurityException("Only the camera owner can approve this request.")
            }

            db.collection("sessions").document(session.id).update(updateMap).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    suspend fun rejectSession(sessionId: String): Result<Unit> =
        setTerminalStatus(sessionId, SessionStatus.REJECTED)

    suspend fun endSession(sessionId: String): Result<Unit> =
        setTerminalStatus(sessionId, SessionStatus.ENDED)

    private suspend fun setTerminalStatus(sessionId: String, status: SessionStatus): Result<Unit> {
        val path = "sessions/$sessionId"
        return try {
            requireUserId()
            require(sessionId.isNotBlank()) { "Session ID missing." }
            db.collection("sessions").document(sessionId).update(
                mapOf(
                    "status" to status.wireValue,
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    suspend fun publishOfferSdp(
        sessionId: String,
        sdp: String,
        audioEnabled: Boolean
    ): Result<Unit> {
        val path = "sessions/$sessionId"
        return try {
            requireUserId()
            require(sdp.length <= 24000) { "SDP offer exceeds maximum length." }
            db.collection("sessions").document(sessionId).update(
                mapOf(
                    "offerSdp" to sdp,
                    "status" to SessionStatus.ACTIVE.wireValue,
                    "audioEnabled" to audioEnabled,
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    suspend fun publishAnswerSdp(
        sessionId: String,
        sdp: String
    ): Result<Unit> {
        val path = "sessions/$sessionId"
        return try {
            requireUserId()
            require(sdp.length <= 24000) { "SDP answer exceeds maximum length." }
            db.collection("sessions").document(sessionId).update(
                mapOf(
                    "answerSdp" to sdp,
                    "status" to SessionStatus.ACTIVE.wireValue,
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    suspend fun addIceCandidate(
        session: CameraSession,
        role: String,
        sdpMid: String,
        sdpMLineIndex: Int,
        candidate: String
    ): Result<Unit> {
        val path = "sessions/${session.id}/candidates"
        return try {
            val uid = requireUserId()
            if (candidate.isBlank() || candidate.length > 2048) return Result.success(Unit)
            val payload = mapOf(
                "senderUid" to uid,
                "role" to role,
                "participantUids" to session.participantUids,
                "sdpMid" to sdpMid.take(64),
                "sdpMLineIndex" to sdpMLineIndex.coerceIn(0, 32).toLong(),
                "candidate" to candidate,
                "createdAt" to FieldValue.serverTimestamp()
            )
            db.collection("sessions").document(session.id)
                .collection("candidates").document()
                .set(payload).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, path)
            Result.failure(e)
        }
    }

    suspend fun updatePrivacySettings(
        profile: UserProfile,
        allowIncomingRequests: Boolean,
        requireAudioConsent: Boolean,
        frontCameraDefault: Boolean,
        showSessionIndicatorBanner: Boolean,
        autoEndMinutes: Long
    ): Result<Unit> {
        val path = "users/${profile.userId}"
        return try {
            val uid = requireUserId()
            check(uid == profile.userId) { "Refusing cross-user settings update." }
            val clampedMinutes = autoEndMinutes.coerceIn(0L, 120L)

            val batch = db.batch()
            batch.update(
                db.collection("users").document(uid),
                mapOf(
                    "allowIncomingRequests" to allowIncomingRequests,
                    "requireAudioConsent" to requireAudioConsent,
                    "frontCameraDefault" to frontCameraDefault,
                    "showSessionIndicatorBanner" to showSessionIndicatorBanner,
                    "autoEndMinutes" to clampedMinutes,
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            )
            batch.update(
                db.collection("directory").document(profile.shareCode),
                mapOf(
                    "acceptingRequests" to allowIncomingRequests,
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            )
            batch.commit().await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    suspend fun deleteHistorySession(sessionId: String): Result<Unit> {
        val path = "sessions/$sessionId"
        return try {
            requireUserId()
            db.collection("sessions").document(sessionId).delete().await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, path)
            Result.failure(e)
        }
    }
}
