package org.cloudreve.android

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.google.android.play.core.appupdate.AppUpdateManagerFactory
import com.google.android.play.core.appupdate.AppUpdateOptions
import com.google.android.play.core.install.model.AppUpdateType
import com.google.android.play.core.install.model.UpdateAvailability
import kotlinx.coroutines.launch
import org.cloudreve.android.api.RefreshTokenRequest
import org.cloudreve.android.ui.files.AppTab
import org.cloudreve.android.ui.files.FilesScreen
import org.cloudreve.android.ui.files.FilesViewModel
import org.cloudreve.android.ui.login.LoginScreen
import org.cloudreve.android.ui.login.LoginViewModel
import org.cloudreve.android.ui.settings.SettingsScreen
import org.cloudreve.android.ui.theme.CloudreveTheme
import org.cloudreve.android.util.CrUri
import org.cloudreve.android.work.TransferNotifications
import org.cloudreve.android.work.UploadWorker

class MainActivity : ComponentActivity() {

    private val updateLauncher =
        registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        handleIncomingIntent(intent)
        setContent { App() }
    }

    override fun onResume() {
        super.onResume()
        checkForPlayUpdate()
    }

    private fun checkForPlayUpdate() {
        val manager = AppUpdateManagerFactory.create(this)
        manager.appUpdateInfo.addOnSuccessListener { info ->
            if (info.updateAvailability() != UpdateAvailability.UPDATE_AVAILABLE ||
                !info.isUpdateTypeAllowed(AppUpdateType.IMMEDIATE)
            ) return@addOnSuccessListener
            val version = info.availableVersionCode()
            val prefs = getSharedPreferences("updates", MODE_PRIVATE)
            if (prefs.getInt("prompted_version", -1) == version) return@addOnSuccessListener
            prefs.edit().putInt("prompted_version", version).apply()
            (application as CloudreveApp).playUpdateAvailable.value = info
        }
    }

    fun launchPlayUpdate() {
        val info = (application as CloudreveApp).playUpdateAvailable.value ?: return
        runCatching {
            AppUpdateManagerFactory.create(this).startUpdateFlowForResult(
                info,
                updateLauncher,
                AppUpdateOptions.newBuilder(AppUpdateType.IMMEDIATE).build(),
            )
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIncomingIntent(intent)
    }

    private fun handleIncomingIntent(intent: Intent?) {
        intent?.getStringExtra(TransferNotifications.EXTRA_OPEN_TAB)?.let { tab ->
            (application as CloudreveApp).openTabRequest.value = tab
            intent.removeExtra(TransferNotifications.EXTRA_OPEN_TAB)
        }
        if (intent?.action == Intent.ACTION_VIEW) {
            val data = intent.data
            if (data?.scheme == "cloudreve" && data.host == "mount") {
                val code = data.getQueryParameter("code")
                val state = data.getQueryParameter("state") ?: ""
                if (!code.isNullOrEmpty()) {
                    (application as CloudreveApp).oauthCallback.value =
                        CloudreveApp.OAuthCallback(code, state)
                }
            } else if (data?.scheme == "cloudreve") {
                (application as CloudreveApp).deepLink.value = data.toString()
            }
            return
        }
        val uris = when (intent?.action) {
            Intent.ACTION_SEND -> listOfNotNull(
                @Suppress("DEPRECATION")
                intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM),
            )
            Intent.ACTION_SEND_MULTIPLE ->
                @Suppress("DEPRECATION")
                intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)
            else -> null
        }
        if (!uris.isNullOrEmpty()) {
            UploadWorker.enqueue(this, uris, CrUri.MY_PREFIX)
        }
    }
}

private class AppViewModelFactory(private val app: CloudreveApp) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T = when {
        modelClass.isAssignableFrom(LoginViewModel::class.java) ->
            LoginViewModel(app.sessionManager, app.apiClient, app.accountStore, app.endpointRouter) as T
        modelClass.isAssignableFrom(FilesViewModel::class.java) ->
            FilesViewModel(
                defaultRepo = app.fileRepository,
                favorites = app.favoritesStore,
                viewSettings = app.viewSettings,
                workManager = androidx.work.WorkManager.getInstance(app),
                backupStats = app.backupStats,
                cameraSettings = app.cameraUploadSettings,
                backupLedger = app.backupLedger,
                syncFolderSettings = app.syncFolderSettings,
                sessionManager = app.sessionManager,
                accountStore = app.accountStore,
                endpointRouter = app.endpointRouter,
                clientPool = app.clientPool,
                downloadStore = app.downloadStore,
                onSessionExpired = { app.sessionManager.clearSession() },
            ) as T
        else -> throw IllegalArgumentException("Unknown ViewModel ${modelClass.name}")
    }
}

@Composable
fun App() {
    val context = LocalContext.current
    val app = context.applicationContext as CloudreveApp
    val factory = remember { AppViewModelFactory(app) }
    val loggedIn by app.sessionManager.isLoggedIn.collectAsState(initial = null)
    val nav = rememberNavController()
    val scope = rememberCoroutineScope()

    val signOut: () -> Unit = {
        scope.launch {
            val activeId = app.accountStore.activeAccountIdNow()
            runCatching {
                app.apiClient.service()
                    .signOut(RefreshTokenRequest(app.sessionManager.refreshTokenNow()))
            }
            if (activeId != null) {
                app.clientPool.evict(activeId)
                app.accountStore.removeAccount(activeId)
            } else {
                app.sessionManager.clear()
            }
        }
    }

    CloudreveTheme {
        val notifPermission = rememberLauncherForActivityResult(
            ActivityResultContracts.RequestPermission(),
        ) { }
        LaunchedEffect(loggedIn) {
            if (loggedIn == true && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.POST_NOTIFICATIONS,
                ) != PackageManager.PERMISSION_GRANTED
            ) {
                notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        val updateInfo by app.playUpdateAvailable.collectAsState()
        if (updateInfo != null) {
            AlertDialog(
                onDismissRequest = { app.playUpdateAvailable.value = null },
                title = { Text(stringResource(R.string.update_available_title)) },
                text = { Text(stringResource(R.string.update_available_message)) },
                confirmButton = {
                    TextButton(onClick = {
                        app.playUpdateAvailable.value = null
                        (context as? MainActivity)?.launchPlayUpdate()
                    }) { Text(stringResource(R.string.update_now)) }
                },
                dismissButton = {
                    TextButton(onClick = { app.playUpdateAvailable.value = null }) {
                        Text(stringResource(R.string.update_later))
                    }
                },
            )
        }
        when (loggedIn) {
            null -> Unit
            false -> NavHost(navController = nav, startDestination = "login") {
                composable("login") {
                    LoginScreen(
                        viewModel = viewModel(factory = factory),
                        onLoggedIn = { nav.navigate("files") { popUpTo(0) } },
                    )
                }
            }
            true -> {
                val filesVm: FilesViewModel = viewModel(factory = factory)
                NavHost(navController = nav, startDestination = "files") {
                    composable("files") {
                        LaunchedEffect(Unit) {
                            app.deepLink.collect { uri ->
                                if (uri != null) {
                                    filesVm.openDeepLink(uri)
                                    app.deepLink.value = null
                                }
                            }
                        }
                        LaunchedEffect(Unit) {
                            app.openTabRequest.collect { tab ->
                                if (tab != null) {
                                    val target = when (tab) {
                                        "files" -> AppTab.FILES
                                        "shares" -> AppTab.SHARES
                                        "offline" -> AppTab.OFFLINE
                                        "activity" -> AppTab.ACTIVITY
                                        else -> AppTab.FILES
                                    }
                                    filesVm.selectTab(target)
                                    app.openTabRequest.value = null
                                }
                            }
                        }
                        FilesScreen(
                            viewModel = filesVm,
                            onOpenSettings = { nav.navigate("settings") },
                            onAddAccount = { nav.navigate("add_account") },
                        )
                    }
                    composable(
                        "settings",
                        enterTransition = { slideInHorizontally(tween(240)) { it / 3 } + fadeIn(tween(180)) },
                        exitTransition = { fadeOut(tween(140)) },
                        popEnterTransition = { fadeIn(tween(180)) },
                        popExitTransition = { slideOutHorizontally(tween(200)) { it / 3 } + fadeOut(tween(140)) },
                    ) {
                        SettingsScreen(
                            onBack = { nav.popBackStack() },
                            onSignOut = signOut,
                            onAddAccount = { nav.navigate("add_account") },
                            onSwitchAccount = { id ->
                                filesVm.switchAccount(id)
                            },
                            onOpenRemoteFolder = { uri ->
                                nav.popBackStack("files", inclusive = false)
                                filesVm.openFolder(uri)
                            },
                        )
                    }
                    composable(
                        "add_account",
                        enterTransition = { slideInHorizontally(tween(240)) { it / 3 } + fadeIn(tween(180)) },
                        exitTransition = { fadeOut(tween(140)) },
                        popEnterTransition = { fadeIn(tween(180)) },
                        popExitTransition = { slideOutHorizontally(tween(200)) { it / 3 } + fadeOut(tween(140)) },
                    ) {
                        val addVm: LoginViewModel = viewModel(key = "add_account", factory = factory)
                        LaunchedEffect(Unit) { addVm.configureAddAccountMode(true) }
                        LoginScreen(
                            viewModel = addVm,
                            addAccountMode = true,
                            onBack = { nav.popBackStack() },
                            onLoggedIn = {
                                nav.popBackStack("files", inclusive = false)
                                filesVm.selectTab(AppTab.FILES)
                            },
                        )
                    }
                }
            }
        }
    }
}
