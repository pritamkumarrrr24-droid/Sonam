package com.example

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.MarkEmailUnread
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.MarkEmailUnread
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.credentials.CredentialManager
import kotlinx.coroutines.launch
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.example.auth.signOut
import com.example.data.SonCamRepository
import com.example.data.UiState
import com.example.ui.SonCamViewModel
import com.example.ui.components.ActiveSharingBanner
import com.example.ui.screens.HomeScreen
import com.example.ui.screens.LiveVideoScreen
import com.example.ui.screens.LoginScreen
import com.example.ui.screens.PrivacySettingsScreen
import com.example.ui.screens.RequestsScreen
import com.example.ui.theme.SonCamTheme
import com.google.firebase.Firebase
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.auth
import com.google.firebase.firestore.FirebaseFirestore

const val ROUTE_HOME = "home"
const val ROUTE_REQUESTS = "requests"
const val ROUTE_PRIVACY = "privacy"
const val ROUTE_LIVE_VIDEO = "live_video/{sessionId}"

private data class NavTab(
    val route: String,
    val label: String,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector,
    val testTag: String
)

private val SONCAM_TABS = listOf(
    NavTab(ROUTE_HOME, "Home", Icons.Filled.Home, Icons.Outlined.Home, "nav_home"),
    NavTab(ROUTE_REQUESTS, "Requests", Icons.Filled.MarkEmailUnread, Icons.Outlined.MarkEmailUnread, "nav_requests"),
    NavTab(ROUTE_PRIVACY, "Privacy", Icons.Filled.Shield, Icons.Outlined.Shield, "nav_privacy")
)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.Transparent.toArgb()),
            navigationBarStyle = SystemBarStyle.dark(Color.Transparent.toArgb())
        )
        setContent {
            SonCamTheme {
                SonCamRoot()
            }
        }
    }
}

@Composable
private fun SonCamRoot() {
    var currentUser by remember { mutableStateOf<FirebaseUser?>(Firebase.auth.currentUser) }

    DisposableEffect(Unit) {
        val listener = FirebaseAuth.AuthStateListener { auth ->
            currentUser = auth.currentUser
        }
        Firebase.auth.addAuthStateListener(listener)
        onDispose { Firebase.auth.removeAuthStateListener(listener) }
    }

    val user = currentUser
    if (user == null) {
        LoginScreen(onAuthSuccess = { currentUser = Firebase.auth.currentUser })
    } else {
        key(user.uid) {
            AuthenticatedSonCamApp(user = user)
        }
    }
}

@Composable
private fun AuthenticatedSonCamApp(user: FirebaseUser) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val credentialManager = remember { CredentialManager.create(context) }
    val repository = remember(context) {
        val db = FirebaseFirestore.getInstance(
            context.applicationContext.getString(R.string.firestore_database_id)
        )
        SonCamRepository(db)
    }

    val viewModel: SonCamViewModel = viewModel(
        key = user.uid,
        factory = viewModelFactory {
            initializer {
                SonCamViewModel(repository, user.uid, user)
            }
        }
    )

    val profileState by viewModel.profileState.collectAsStateWithLifecycle()
    val sessionsState by viewModel.sessionsState.collectAsStateWithLifecycle()
    val lookupState by viewModel.lookupState.collectAsStateWithLifecycle()
    val isBusy by viewModel.isBusy.collectAsStateWithLifecycle()
    val bootstrapError by viewModel.bootstrapError.collectAsStateWithLifecycle()
    val actionMessage by viewModel.actionMessage.collectAsStateWithLifecycle()
    val errorMessage by viewModel.errorMessage.collectAsStateWithLifecycle()

    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route ?: ROUTE_HOME
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(actionMessage, errorMessage) {
        val msg = errorMessage ?: actionMessage
        if (msg != null) {
            snackbarHostState.showSnackbar(msg)
            viewModel.clearMessages()
        }
    }

    val profile = (profileState as? UiState.Success)?.data
    val sessions = (sessionsState as? UiState.Success)?.data.orEmpty()
    val pendingIncomingCount = sessions.count { it.isIncomingFor(user.uid) }
    val activeSession = sessions.firstOrNull { it.parsedStatus.isLiveOrReady }
    val isOnLiveScreen = currentRoute.startsWith("live_video/")

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
    ) {
        val useRail = maxWidth >= 600.dp

        Scaffold(
            containerColor = MaterialTheme.colorScheme.background,
            contentWindowInsets = WindowInsets.safeDrawing,
            snackbarHost = { SnackbarHost(snackbarHostState) },
            bottomBar = {
                if (!useRail && !isOnLiveScreen) {
                    NavigationBar(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                        contentColor = MaterialTheme.colorScheme.onSurface
                    ) {
                        SONCAM_TABS.forEach { tab ->
                            val selected = currentRoute == tab.route
                            NavigationBarItem(
                                selected = selected,
                                onClick = {
                                    navController.navigate(tab.route) {
                                        popUpTo(ROUTE_HOME) { saveState = true }
                                        launchSingleTop = true
                                        restoreState = true
                                    }
                                },
                                icon = {
                                    TabIconWithBadge(
                                        icon = if (selected) tab.selectedIcon else tab.unselectedIcon,
                                        label = tab.label,
                                        badgeCount = if (tab.route == ROUTE_REQUESTS) pendingIncomingCount else 0
                                    )
                                },
                                label = { Text(tab.label) },
                                modifier = Modifier.testTag(tab.testTag)
                            )
                        }
                    }
                }
            }
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .then(
                        if (isOnLiveScreen) Modifier else Modifier.padding(innerPadding)
                    )
            ) {
                if (useRail && !isOnLiveScreen) {
                    NavigationRail(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                        modifier = Modifier.fillMaxHeight()
                    ) {
                        SONCAM_TABS.forEach { tab ->
                            val selected = currentRoute == tab.route
                            NavigationRailItem(
                                selected = selected,
                                onClick = {
                                    navController.navigate(tab.route) {
                                        popUpTo(ROUTE_HOME) { saveState = true }
                                        launchSingleTop = true
                                        restoreState = true
                                    }
                                },
                                icon = {
                                    TabIconWithBadge(
                                        icon = if (selected) tab.selectedIcon else tab.unselectedIcon,
                                        label = tab.label,
                                        badgeCount = if (tab.route == ROUTE_REQUESTS) pendingIncomingCount else 0
                                    )
                                },
                                label = { Text(tab.label) },
                                modifier = Modifier.testTag("${tab.testTag}_rail")
                            )
                        }
                    }
                }

                Column(modifier = Modifier.weight(1f).fillMaxHeight()) {
                    if (!isOnLiveScreen && activeSession != null && (profile?.showSessionIndicatorBanner != false)) {
                        Box(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                            ActiveSharingBanner(
                                session = activeSession,
                                currentUserId = user.uid,
                                onOpenLive = {
                                    navController.navigate("live_video/${activeSession.id}")
                                },
                                onEndNow = {
                                    viewModel.endSession(activeSession.id)
                                }
                            )
                        }
                    }

                    NavHost(
                        navController = navController,
                        startDestination = ROUTE_HOME,
                        modifier = Modifier.weight(1f)
                    ) {
                        composable(ROUTE_HOME) {
                            HomeScreen(
                                currentUserId = user.uid,
                                profileState = profileState,
                                sessionsState = sessionsState,
                                lookupState = lookupState,
                                isBusy = isBusy,
                                bootstrapError = bootstrapError,
                                onRetryBootstrap = { viewModel.ensureProfileInitialized() },
                                onCopyIdFeedback = {
                                    scope.launch {
                                        snackbarHostState.showSnackbar("SON CAM User ID copied to clipboard.")
                                    }
                                },
                                onLookupCode = { viewModel.lookupRecipient(it) },
                                onResetLookup = { viewModel.resetLookup() },
                                onSendRequest = { direction, note, onCreated ->
                                    val found = (lookupState as? com.example.ui.LookupState.Found)?.entry
                                    if (found != null) {
                                        viewModel.sendRequest(found, direction, note, onCreated)
                                    }
                                },
                                onOpenRequests = {
                                    navController.navigate(ROUTE_REQUESTS) {
                                        launchSingleTop = true
                                    }
                                },
                                onOpenLiveSession = { id ->
                                    navController.navigate("live_video/$id")
                                },
                                onEndSession = { id -> viewModel.endSession(id) }
                            )
                        }

                        composable(ROUTE_REQUESTS) {
                            RequestsScreen(
                                currentUserId = user.uid,
                                profile = profile,
                                sessionsState = sessionsState,
                                isBusy = isBusy,
                                onApprove = { session, audioEnabled, onApproved ->
                                    viewModel.approveSession(session, audioEnabled, onApproved)
                                },
                                onReject = { id -> viewModel.rejectSession(id) },
                                onEndSession = { id -> viewModel.endSession(id) },
                                onOpenLive = { id -> navController.navigate("live_video/$id") },
                                onDeleteHistory = { id -> viewModel.deleteHistorySession(id) }
                            )
                        }

                        composable(ROUTE_PRIVACY) {
                            PrivacySettingsScreen(
                                profile = profile,
                                isBusy = isBusy,
                                onUpdateSettings = { allow, audio, front, banner, autoEnd ->
                                    viewModel.updatePrivacySettings(allow, audio, front, banner, autoEnd)
                                },
                                onSignOut = {
                                    signOut(credentialManager = credentialManager, scope = scope)
                                }
                            )
                        }

                        composable(
                            route = ROUTE_LIVE_VIDEO,
                            arguments = listOf(navArgument("sessionId") { type = NavType.StringType })
                        ) { entry ->
                            val sessionId = entry.arguments?.getString("sessionId") ?: return@composable
                            LiveVideoScreen(
                                sessionId = sessionId,
                                currentUserId = user.uid,
                                repository = repository,
                                profile = profile,
                                onBack = { navController.popBackStack() },
                                onSessionEnded = {
                                    navController.popBackStack(ROUTE_HOME, inclusive = false)
                                }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TabIconWithBadge(
    icon: ImageVector,
    label: String,
    badgeCount: Int
) {
    if (badgeCount > 0) {
        BadgedBox(
            badge = {
                Badge(
                    containerColor = MaterialTheme.colorScheme.tertiary,
                    contentColor = MaterialTheme.colorScheme.onTertiary
                ) {
                    Text(badgeCount.toString())
                }
            }
        ) {
            Icon(imageVector = icon, contentDescription = label)
        }
    } else {
        Icon(imageVector = icon, contentDescription = label)
    }
}
