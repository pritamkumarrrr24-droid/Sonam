package com.example.ui

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.CameraSession
import com.example.data.DirectoryEntry
import com.example.data.SessionDirection
import com.example.data.SonCamRepository
import com.example.data.UiState
import com.example.data.UserProfile
import com.example.data.friendlyErrorMessage
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

sealed interface LookupState {
    data object Idle : LookupState
    data object Searching : LookupState
    data class Found(val entry: DirectoryEntry) : LookupState
    data class NotFound(val code: String) : LookupState
    data class Error(val message: String) : LookupState
}

class SonCamViewModel(
    private val repository: SonCamRepository,
    val currentUserId: String,
    private val firebaseUser: FirebaseUser?
) : ViewModel() {

    private val _bootstrapError = MutableStateFlow<String?>(null)
    val bootstrapError: StateFlow<String?> = _bootstrapError.asStateFlow()

    private val _actionMessage = MutableStateFlow<String?>(null)
    val actionMessage: StateFlow<String?> = _actionMessage.asStateFlow()

    private val _errorMessage = MutableStateFlow<String?>(null)
    val errorMessage: StateFlow<String?> = _errorMessage.asStateFlow()

    private val _lookupState = MutableStateFlow<LookupState>(LookupState.Idle)
    val lookupState: StateFlow<LookupState> = _lookupState.asStateFlow()

    private val _isBusy = MutableStateFlow(false)
    val isBusy: StateFlow<Boolean> = _isBusy.asStateFlow()

    val profileState: StateFlow<UiState<UserProfile?>> = repository.observeUserProfile(currentUserId)
        .map<UserProfile?, UiState<UserProfile?>> { UiState.Success(it) }
        .catch { error ->
            val fsError = generateSequence(error) { it.cause }
                .filterIsInstance<FirebaseFirestoreException>()
                .firstOrNull()
            if (fsError == null && error is CancellationException) throw error
            val root = fsError ?: error
            Log.w(TAG, "Profile observer error", root)
            emit(UiState.Error(friendlyErrorMessage(root, "Could not load your profile.")))
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS),
            initialValue = UiState.Loading
        )

    val sessionsState: StateFlow<UiState<List<CameraSession>>> = repository.observeSessions(currentUserId)
        .map<List<CameraSession>, UiState<List<CameraSession>>> { UiState.Success(it) }
        .catch { error ->
            val fsError = generateSequence(error) { it.cause }
                .filterIsInstance<FirebaseFirestoreException>()
                .firstOrNull()
            if (fsError == null && error is CancellationException) throw error
            val root = fsError ?: error
            Log.w(TAG, "Sessions observer error", root)
            emit(UiState.Error(friendlyErrorMessage(root, "Could not load camera sessions.")))
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS),
            initialValue = UiState.Loading
        )

    val currentProfile: UserProfile?
        get() = (profileState.value as? UiState.Success)?.data

    init {
        ensureProfileInitialized()
    }

    fun ensureProfileInitialized() {
        val user = firebaseUser ?: return
        viewModelScope.launch {
            _bootstrapError.value = null
            repository.ensureUserProfile(user)
                .onFailure { error ->
                    _bootstrapError.value = friendlyErrorMessage(
                        error,
                        "Unable to initialize your SON CAM User ID."
                    )
                }
        }
    }

    fun clearMessages() {
        _actionMessage.value = null
        _errorMessage.value = null
    }

    fun resetLookup() {
        _lookupState.value = LookupState.Idle
    }

    fun lookupRecipient(rawCode: String) {
        viewModelScope.launch {
            _lookupState.value = LookupState.Searching
            repository.lookupShareCode(rawCode)
                .onSuccess { entry ->
                    _lookupState.value = when {
                        entry == null -> LookupState.NotFound(rawCode.trim().uppercase())
                        entry.userId == currentUserId ->
                            LookupState.Error("That is your own User ID. Enter another user's ID.")
                        !entry.acceptingRequests ->
                            LookupState.Error("${entry.displayName} is currently pausing incoming requests.")
                        else -> LookupState.Found(entry)
                    }
                }
                .onFailure { error ->
                    _lookupState.value = LookupState.Error(
                        friendlyErrorMessage(error, "Could not look up that User ID.")
                    )
                }
        }
    }

    fun sendRequest(
        target: DirectoryEntry,
        direction: SessionDirection,
        note: String,
        onCreated: (String) -> Unit
    ) {
        val profile = currentProfile ?: run {
            _errorMessage.value = "Your profile is still loading. Please try again in a moment."
            return
        }
        viewModelScope.launch {
            _isBusy.value = true
            repository.createSessionRequest(profile, target, direction, note)
                .onSuccess { sessionId ->
                    _lookupState.value = LookupState.Idle
                    _actionMessage.value = if (direction == SessionDirection.VIEW_REQUEST) {
                        "View request sent to ${target.displayName}. Waiting for their consent."
                    } else {
                        "Camera share invite sent to ${target.displayName}."
                    }
                    onCreated(sessionId)
                }
                .onFailure { error ->
                    _errorMessage.value = friendlyErrorMessage(error, "Could not send request.")
                }
            _isBusy.value = false
        }
    }

    fun approveSession(
        session: CameraSession,
        audioEnabled: Boolean,
        onApproved: (String) -> Unit
    ) {
        viewModelScope.launch {
            _isBusy.value = true
            repository.approveSession(session, audioEnabled)
                .onSuccess {
                    _actionMessage.value = "Consent granted. Open Live Video to control your camera."
                    onApproved(session.id)
                }
                .onFailure { error ->
                    _errorMessage.value = friendlyErrorMessage(error, "Could not approve request.")
                }
            _isBusy.value = false
        }
    }

    fun rejectSession(sessionId: String) {
        viewModelScope.launch {
            _isBusy.value = true
            repository.rejectSession(sessionId)
                .onSuccess {
                    _actionMessage.value = "Request rejected. No camera access was granted."
                }
                .onFailure { error ->
                    _errorMessage.value = friendlyErrorMessage(error, "Could not reject request.")
                }
            _isBusy.value = false
        }
    }

    fun endSession(sessionId: String, onEnded: () -> Unit = {}) {
        viewModelScope.launch {
            _isBusy.value = true
            repository.endSession(sessionId)
                .onSuccess {
                    _actionMessage.value = "Camera sharing ended and access revoked."
                    onEnded()
                }
                .onFailure { error ->
                    _errorMessage.value = friendlyErrorMessage(error, "Could not end session.")
                }
            _isBusy.value = false
        }
    }

    fun deleteHistorySession(sessionId: String) {
        viewModelScope.launch {
            repository.deleteHistorySession(sessionId)
                .onSuccess { _actionMessage.value = "Session removed from history." }
                .onFailure { error ->
                    _errorMessage.value = friendlyErrorMessage(error, "Could not delete session.")
                }
        }
    }

    fun updatePrivacySettings(
        allowIncomingRequests: Boolean,
        requireAudioConsent: Boolean,
        frontCameraDefault: Boolean,
        showSessionIndicatorBanner: Boolean,
        autoEndMinutes: Long
    ) {
        val profile = currentProfile ?: return
        viewModelScope.launch {
            _isBusy.value = true
            repository.updatePrivacySettings(
                profile = profile,
                allowIncomingRequests = allowIncomingRequests,
                requireAudioConsent = requireAudioConsent,
                frontCameraDefault = frontCameraDefault,
                showSessionIndicatorBanner = showSessionIndicatorBanner,
                autoEndMinutes = autoEndMinutes
            ).onSuccess {
                _actionMessage.value = "Privacy settings saved."
            }.onFailure { error ->
                _errorMessage.value = friendlyErrorMessage(error, "Could not update settings.")
            }
            _isBusy.value = false
        }
    }

    private companion object {
        const val TAG = "SonCamVM"
        const val STOP_TIMEOUT_MS = 5000L
    }
}
