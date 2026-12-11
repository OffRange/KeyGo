package de.davis.keygo.app.presentation

import android.content.Intent
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.adaptive.ExperimentalMaterial3AdaptiveApi
import androidx.compose.material3.adaptive.currentWindowAdaptiveInfoV2
import androidx.compose.material3.adaptive.layout.calculatePaneScaffoldDirective
import androidx.compose.material3.adaptive.navigation3.rememberListDetailSceneStrategy
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.fragment.app.FragmentActivity
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.scene.DialogSceneStrategy
import de.davis.keygo.app.presentation.component.KeyGoNavigationWrapper
import de.davis.keygo.app.presentation.navigation.AppNavigator
import de.davis.keygo.app.presentation.navigation.DeepLink
import de.davis.keygo.app.presentation.navigation.NavigationLaunch
import de.davis.keygo.app.presentation.navigation.RejectedLinkDialog
import de.davis.keygo.app.presentation.navigation.keyGoEntryProvider
import de.davis.keygo.app.presentation.navigation.launchNavigation
import de.davis.keygo.app.presentation.navigation.rememberAppNavigationState
import de.davis.keygo.app.presentation.navigation.resolveAppShell
import de.davis.keygo.app.presentation.navigation.toDeepLinkRequest
import de.davis.keygo.app.presentation.navigation.toLaunchLinkRequest
import de.davis.keygo.core.presentation.model.RouteDestination
import de.davis.keygo.core.sync.domain.stepup.StepUpPrompter
import de.davis.keygo.core.ui.composition.LocalIsInSinglePaneMode
import de.davis.keygo.core.ui.navigation.KeyGoNavDisplay
import de.davis.keygo.core.ui.theme.KeyGoTheme
import de.davis.keygo.core.util.domain.snackbar.SnackbarManager
import de.davis.keygo.core.util.presentation.snackbar.LocalSnackbarManager
import de.davis.keygo.core.util.presentation.snackbar.SnackbarHandler
import de.davis.keygo.core.sync.presentation.stepup.StepUpDialogHost
import org.koin.androidx.viewmodel.ext.android.viewModel
import org.koin.compose.koinInject

class MainActivity : FragmentActivity() {

    private val viewModel by viewModel<AppViewModel>()

    override fun onCreate(savedInstanceState: Bundle?) {
        val splashScreen = installSplashScreen()

        super.onCreate(savedInstanceState)

        // A recreated Activity already restored the tab the request selected.
        if (savedInstanceState == null) viewModel.onIntentAction(intent.action)
        viewModel.onLaunchLink(intent.toLaunchLinkRequest())

        splashScreen.setKeepOnScreenCondition {
            viewModel.isReturningUser.value == null
        }

        enableEdgeToEdge()
        setContent {
            // Null until the account has been looked up, which the splash screen waits out.
            val hasAccess = viewModel.isReturningUser.collectAsState().value ?: return@setContent
            val isSessionActive by viewModel.isSessionActive.collectAsState()
            val needsAttentionCount by viewModel.needsAttentionCount.collectAsState()
            val requestedTopLevelRoute by viewModel.requestedTopLevelRoute.collectAsState()
            val incomingDeepLink by viewModel.incomingDeepLink.collectAsState()
            val rejectedLink by viewModel.rejectedLink.collectAsState()
            // Only read when the navigation state is first created; after that the saved stacks win.
            val launch = remember { launchNavigation(viewModel.launchLink, hasAccess, isSessionActive) }

            KeyGoTheme {
                val snackbarManager = koinInject<SnackbarManager>()
                CompositionLocalProvider(
                    LocalSnackbarManager provides snackbarManager,
                ) {
                    // Started only to take a link that cannot be read: no gate, just the report.
                    if (rejectedLink?.closesApp != true) App(
                        launch = launch,
                        isSessionActive = isSessionActive,
                        needsAttentionCount = needsAttentionCount,
                        requestedTopLevelRoute = requestedTopLevelRoute,
                        onTopLevelRouteRequestHandled = viewModel::onTopLevelRouteRequestHandled,
                        incomingDeepLink = incomingDeepLink,
                        onDeepLinkHandled = viewModel::onDeepLinkHandled,
                    )

                    rejectedLink?.let { rejected ->
                        RejectedLinkDialog(
                            pending = rejected.pending,
                            rejection = rejected.rejection,
                            onDismiss = {
                                if (rejected.closesApp) finish()
                                else viewModel.onRejectedLinkDismissed()
                            },
                        )
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        viewModel.onIntentAction(intent.action)
        viewModel.onDeepLink(intent.toDeepLinkRequest())
    }
}

@OptIn(ExperimentalMaterial3AdaptiveApi::class)
@Composable
private fun App(
    launch: NavigationLaunch,
    isSessionActive: Boolean,
    needsAttentionCount: Int,
    requestedTopLevelRoute: NavKey?,
    onTopLevelRouteRequestHandled: () -> Unit,
    incomingDeepLink: DeepLink?,
    onDeepLinkHandled: () -> Unit,
) {
    val navigationState = rememberAppNavigationState(
        launch = launch,
        startRoute = RouteDestination.Home,
        topLevelRoutes = TopLevelRoutes,
    )
    val navigator = remember(navigationState) { AppNavigator(navigationState) }

    LockAppWhenSessionEnds(isSessionActive, navigator)
    AbandonStepUpWhenSessionEnds(isSessionActive)

    LaunchedEffect(requestedTopLevelRoute) {
        if (requestedTopLevelRoute == null) return@LaunchedEffect
        navigator.selectBehindOverlay(requestedTopLevelRoute)
        onTopLevelRouteRequestHandled()
    }

    LaunchedEffect(incomingDeepLink) {
        if (incomingDeepLink == null) return@LaunchedEffect
        navigator.openDeepLink(incomingDeepLink, isSessionActive)
        onDeepLinkHandled()
    }

    val windowAdaptiveInfo = currentWindowAdaptiveInfoV2()
    val directive = remember(windowAdaptiveInfo) {
        calculatePaneScaffoldDirective(windowAdaptiveInfo)
    }
    val listPaneVisible = directive.maxHorizontalPartitions > 1

    DropAutoSelectedDetailWhenListLeaves(listPaneVisible, navigator)

    val entries = navigationState.toDecoratedEntries(keyGoEntryProvider(navigator))
    val shell = entries.resolveAppShell(listPaneVisible)

    val listDetailStrategy = rememberListDetailSceneStrategy<NavKey>(directive = directive)
    val sceneStrategies = remember(listDetailStrategy) {
        listOf(DialogSceneStrategy(), listDetailStrategy)
    }

    val snackbarHostState = remember { SnackbarHostState() }
    SnackbarHandler(snackbarHostState)
    // Not over the lock screen.
    if (isSessionActive) StepUpDialogHost()

    CompositionLocalProvider(LocalIsInSinglePaneMode provides !listPaneVisible) {
        KeyGoNavigationWrapper(
            selectedRoute = navigationState.topLevelRoute,
            navigateToTopLevelDestination = { navigator.navigate(it) },
            onButtonClicked = { navigator.navigate(RouteDestination.SelectItemType) },
            onItemSelected = { type -> navigator.showDetail(RouteDestination.CreateItem(type)) },
            showChrome = shell.showNavigation,
            showPrimaryActionButton = shell.showCreateButton,
            needsAttentionCount = needsAttentionCount,
            snackbarHost = {
                SnackbarHost(hostState = snackbarHostState)
            },
        ) {
            KeyGoNavDisplay(
                entries = entries,
                onBack = { navigator.goBack() },
                sceneStrategies = sceneStrategies,
            )
        }
    }
}

/**
 * No ARK means the user has to authenticate again, so the session's own state is the whole rule -
 * a session that just ended and a restored process that never had one are the same thing here.
 * [AppNavigator.lock] is what knows when a gate would be wrong, so onboarding and a link waiting
 * under a gate need no special case. Keyed on what the overlay is showing as well, so it re-decides
 * when that changes under a session that is still ended.
 */
@Composable
private fun LockAppWhenSessionEnds(isSessionActive: Boolean, navigator: AppNavigator) {
    val topOverlayRoute = navigator.state.overlayStack.lastOrNull()
    LaunchedEffect(isSessionActive, topOverlayRoute) {
        if (!isSessionActive) navigator.lock()
    }
}

/** Cancels a pending step-up when its session ends, so it doesn't run after the next unlock. */
@Composable
private fun AbandonStepUpWhenSessionEnds(isSessionActive: Boolean) {
    val stepUpPrompter = koinInject<StepUpPrompter>()
    LaunchedEffect(isSessionActive) {
        if (!isSessionActive) stepUpPrompter.abandon()
    }
}

/**
 * Auto-selection is fine beside the list and wrong once the window narrows enough to hand the
 * detail the whole screen. Only a change is acted on, so a detail restored after process death
 * stays put.
 *
 * The previous width is saved rather than merely remembered: rotating or folding the device is
 * both what this watches for and what recreates the Activity, and a plain `remember` would come
 * back seeded with the width it was supposed to compare against, seeing no change at all.
 */
@Composable
private fun DropAutoSelectedDetailWhenListLeaves(
    listPaneVisible: Boolean,
    navigator: AppNavigator,
) {
    var wasListPaneVisible by rememberSaveable { mutableStateOf(listPaneVisible) }
    LaunchedEffect(listPaneVisible) {
        val listPaneLeft = wasListPaneVisible && !listPaneVisible
        wasListPaneVisible = listPaneVisible
        if (listPaneLeft) navigator.dropAutoSelectedDetail()
    }
}
