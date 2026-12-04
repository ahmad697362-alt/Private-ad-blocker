package app.pwhs.blockads.ui.browser

import android.annotation.SuppressLint
import android.app.DownloadManager
import android.content.Intent
import android.graphics.Rect
import android.net.Uri
import android.util.Rational
import android.view.View
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.pwhs.blockads.R
import app.pwhs.blockads.ui.browser.component.BrowserBentoMenuSheet
import app.pwhs.blockads.ui.browser.component.BrowserBottomOmnibox
import app.pwhs.blockads.ui.browser.component.DownloadProgressBanner
import app.pwhs.blockads.ui.browser.component.ElementPickerBar
import app.pwhs.blockads.ui.browser.component.BrowserShortcuts
import app.pwhs.blockads.ui.browser.component.BrowserWebView
import app.pwhs.blockads.ui.browser.component.SearchSuggestionSheet
import app.pwhs.blockads.ui.browser.download.DownloadTracker
import app.pwhs.blockads.ui.browser.interceptor.BrowserAdBlocker
import app.pwhs.blockads.ui.browser.util.DefaultBrowserHelper
import app.pwhs.blockads.ui.browser.util.RESUME_VIDEO_SCRIPT
import kotlinx.coroutines.flow.collectLatest
import org.koin.androidx.compose.koinViewModel

private const val DESKTOP_USER_AGENT =
    "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/128.0.0.0 Safari/537.36"

@OptIn(ExperimentalMaterial3Api::class)
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun BrowserScreen(
    initialUrl: String = "https://m.youtube.com",
    loadNonce: Int = 0,
    isInPipMode: Boolean = false,
    onEnterPip: () -> Unit = {},
    onVideoPlaybackChanged: (Boolean) -> Unit = {},
    onVideoBoundsChanged: (Rect?, Rational, Boolean) -> Unit = { _, _, _ -> },
    isAutoPipEnabled: Boolean = true,
    onToggleAutoPip: () -> Unit = {},
    onCloseBrowser: () -> Unit,
    onNavigateToElementRules: () -> Unit = {},
    viewModel: BrowserViewModel = koinViewModel(),
    modifier: Modifier = Modifier
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val downloads by DownloadTracker.items.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var isDefaultBrowser by remember { mutableStateOf(DefaultBrowserHelper.isDefault(context)) }
    val defaultBrowserLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { isDefaultBrowser = DefaultBrowserHelper.isDefault(context) }

    var webViewInstance by remember { mutableStateOf<WebView?>(null) }
    var customView by remember { mutableStateOf<View?>(null) }
    var customViewCallback by remember { mutableStateOf<WebChromeClient.CustomViewCallback?>(null) }
    val pullToRefreshState = rememberPullToRefreshState()
    var isRefreshing by remember { mutableStateOf(false) }
    var isVideoPlaying by remember { mutableStateOf(false) }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                isDefaultBrowser = DefaultBrowserHelper.isDefault(context)
                webViewInstance?.onResume()
                webViewInstance?.evaluateJavascript(RESUME_VIDEO_SCRIPT, null)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    LaunchedEffect(webViewInstance) {
        app.pwhs.blockads.ui.browser.media.BrowserMediaBridge.attach(webViewInstance)
    }

    DisposableEffect(Unit) {
        onDispose {
            app.pwhs.blockads.ui.browser.media.BrowserMediaBridge.detach()
            app.pwhs.blockads.ui.browser.media.BrowserMediaCoordinator.stopMedia(context)
        }
    }

    LaunchedEffect(uiState.isLoading) {
        if (!uiState.isLoading) isRefreshing = false
    }

    LaunchedEffect(uiState.showShortcuts) {
        if (uiState.showShortcuts) {
            isVideoPlaying = false
            onVideoPlaybackChanged(false)
            onVideoBoundsChanged(null, Rational(16, 9), false)
            app.pwhs.blockads.ui.browser.media.BrowserMediaCoordinator.stopMedia(context)
        }
    }

    // loadNonce > 0 means another app just asked this browser to open a link.
    LaunchedEffect(initialUrl, loadNonce) {
        if (initialUrl.isNotBlank() && (loadNonce > 0 || initialUrl != uiState.currentUrl)) {
            viewModel.processIntent(BrowserUiIntent.LoadUrl(initialUrl))
        }
    }

    LaunchedEffect(Unit) {
        viewModel.uiEffect.collectLatest { effect ->
            when (effect) {
                is BrowserUiEffect.ShowToast -> {
                    Toast.makeText(context, effect.message, Toast.LENGTH_SHORT).show()
                }
                is BrowserUiEffect.OpenExternal -> {
                    runCatching {
                        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(effect.url))
                        context.startActivity(intent)
                    }.onFailure {
                        Toast.makeText(context, R.string.browser_open_external_error, Toast.LENGTH_SHORT).show()
                    }
                }
                is BrowserUiEffect.NavigateUrl -> {
                    webViewInstance?.loadUrl(effect.url)
                }
                is BrowserUiEffect.InjectUserElementRules -> {
                    BrowserAdBlocker.injectUserElementRules(webViewInstance, effect.selectors)
                }
                is BrowserUiEffect.NavigateToElementRules -> {
                    onNavigateToElementRules()
                }
            }
        }
    }

    LaunchedEffect(uiState.isElementPickerActive) {
        if (uiState.isElementPickerActive) {
            val js = runCatching {
                context.assets.open("element_picker.js").bufferedReader().use { it.readText() }
            }.getOrDefault("")
            if (js.isNotBlank()) {
                webViewInstance?.evaluateJavascript(js, null)
            }
        } else {
            webViewInstance?.evaluateJavascript(
                "if (window.__blockadsPickerCancel__) { window.__blockadsPickerCancel__(); }",
                null
            )
        }
    }

    BackHandler(enabled = !isInPipMode) {
        if (uiState.isElementPickerActive) {
            viewModel.processIntent(BrowserUiIntent.DeactivateElementPicker)
        } else if (customView != null) {
            customViewCallback?.onCustomViewHidden()
            customView = null
            customViewCallback = null
        } else if (uiState.isSearchSheetVisible) {
            viewModel.processIntent(BrowserUiIntent.ToggleSearchSheet(false))
        } else if (uiState.isBentoMenuVisible) {
            viewModel.processIntent(BrowserUiIntent.ToggleBentoMenu(false))
        } else if (uiState.showShortcuts) {
            viewModel.processIntent(BrowserUiIntent.ToggleShortcuts)
        } else if (webViewInstance?.canGoBack() == true) {
            webViewInstance?.goBack()
        } else {
            onCloseBrowser()
        }
    }

    val nestedScrollConnection = remember {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                val delta = available.y
                if (delta < -12f && uiState.isBottomBarVisible) {
                    viewModel.processIntent(BrowserUiIntent.UpdateBottomBarVisibility(false))
                } else if (delta > 12f && !uiState.isBottomBarVisible) {
                    viewModel.processIntent(BrowserUiIntent.UpdateBottomBarVisibility(true))
                }
                return Offset.Zero
            }
        }
    }

    LaunchedEffect(isInPipMode) {
        val js = app.pwhs.blockads.ui.browser.util.BrowserPipHelper.getPipToggleScript(isInPipMode)
        webViewInstance?.evaluateJavascript(js, null)
    }

    val showOmnibox = customView == null && !isInPipMode && !uiState.isElementPickerActive
    val omnibox: @Composable () -> Unit = {
        BrowserBottomOmnibox(
            displayUrl = uiState.displayUrl,
            progress = uiState.progress,
            isLoading = uiState.isLoading,
            blockedCount = uiState.blockedCount,
            adBlockEnabled = uiState.adBlockEnabled,
            canGoBack = webViewInstance?.canGoBack() == true,
            canGoForward = webViewInstance?.canGoForward() == true,
            isDesktopMode = uiState.isDesktopMode,
            isVideoPlaying = isVideoPlaying,
            isVisible = uiState.isBottomBarVisible,
            atTop = uiState.isOmniboxAtTop,
            onSetAtTop = { viewModel.processIntent(BrowserUiIntent.SetOmniboxAtTop(it)) },
            onBack = { webViewInstance?.goBack() },
            onForward = { webViewInstance?.goForward() },
            onReload = { webViewInstance?.reload() },
            onStop = { webViewInstance?.stopLoading() },
            onOpenSearch = { viewModel.processIntent(BrowserUiIntent.ToggleSearchSheet(true)) },
            onOpenMenu = { viewModel.processIntent(BrowserUiIntent.ToggleBentoMenu(true)) },
            onHome = { viewModel.processIntent(BrowserUiIntent.ToggleShortcuts) },
            onEnterPip = {
                webViewInstance?.evaluateJavascript(
                    "if (window.__blockads_set_pip) { window.__blockads_set_pip(true); }",
                    null
                )
                onEnterPip()
            }
        )
    }

    Scaffold(
        containerColor = Color.Black,
        topBar = {
            if (showOmnibox && uiState.isOmniboxAtTop) omnibox()
        },
        bottomBar = {
            if (customView == null && !isInPipMode && uiState.isElementPickerActive) {
                ElementPickerBar(
                    selector = uiState.pickerSelector,
                    matches = uiState.pickerMatches,
                    canWider = uiState.pickerCanWider,
                    canNarrower = uiState.pickerCanNarrower,
                    onWider = {
                        webViewInstance?.evaluateJavascript(
                            "if (window.__blockadsPicker__) { window.__blockadsPicker__.wider(); }", null
                        )
                    },
                    onNarrower = {
                        webViewInstance?.evaluateJavascript(
                            "if (window.__blockadsPicker__) { window.__blockadsPicker__.narrower(); }", null
                        )
                    },
                    onHide = {
                        webViewInstance?.evaluateJavascript(
                            "if (window.__blockadsPicker__) { window.__blockadsPicker__.hide(); }", null
                        )
                    },
                    onCancel = { viewModel.processIntent(BrowserUiIntent.DeactivateElementPicker) }
                )
            } else if (showOmnibox && !uiState.isOmniboxAtTop) {
                omnibox()
            }
        },
        modifier = modifier
            .fillMaxSize()
            .nestedScroll(nestedScrollConnection)
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(if (customView == null && !isInPipMode) padding else PaddingValues())
        ) {
            PullToRefreshBox(
                isRefreshing = isRefreshing,
                onRefresh = {
                    isRefreshing = true
                    webViewInstance?.reload()
                },
                state = pullToRefreshState,
                indicator = {
                    PullToRefreshDefaults.Indicator(
                        state = pullToRefreshState,
                        isRefreshing = isRefreshing,
                        modifier = Modifier.align(Alignment.TopCenter),
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                        color = MaterialTheme.colorScheme.primary
                    )
                },
                modifier = Modifier.fillMaxSize()
            ) {
                BrowserWebView(
                    uiState = uiState,
                    initialUrl = initialUrl,
                    onIntent = viewModel::processIntent,
                    onWebViewReady = { webViewInstance = it },
                    onPullRefresh = {
                        isRefreshing = true
                        webViewInstance?.reload()
                    },
                    onShowCustomView = { view, callback ->
                        customView = view
                        customViewCallback = callback
                        isVideoPlaying = true
                        onVideoPlaybackChanged(true)
                        onVideoBoundsChanged(null, Rational(16, 9), true)
                    },
                    onHideCustomView = {
                        customView = null
                        customViewCallback?.onCustomViewHidden()
                        customViewCallback = null
                        isVideoPlaying = false
                        onVideoPlaybackChanged(false)
                        onVideoBoundsChanged(null, Rational(16, 9), false)
                    },
                    onVideoPlaybackChanged = { playing ->
                        isVideoPlaying = playing
                        onVideoPlaybackChanged(playing)
                    },
                    onVideoBoundsChanged = onVideoBoundsChanged,
                    modifier = Modifier.fillMaxSize()
                )
            }

            // Download progress cards (like the download bar in Chrome)
            if (customView == null && !isInPipMode) {
                DownloadProgressBanner(
                    items = downloads,
                    onCancel = { DownloadTracker.cancel(context, it) },
                    onOpen = { DownloadTracker.open(context, it) },
                    onDismiss = { DownloadTracker.dismiss(it) },
                    modifier = Modifier.align(Alignment.TopCenter)
                )
            }

            // Fullscreen video overlay
            customView?.let { fullView ->
                AndroidView(
                    factory = { fullView },
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Black)
                )
            }

            // Shortcuts Overlay - animate smoothly from center outwards
            AnimatedVisibility(
                visible = uiState.showShortcuts && customView == null && !isInPipMode,
                enter = fadeIn(animationSpec = tween(220)) + scaleIn(
                    initialScale = 0.90f,
                    transformOrigin = TransformOrigin.Center,
                    animationSpec = tween(220, easing = FastOutSlowInEasing)
                ),
                exit = fadeOut(animationSpec = tween(180)) + scaleOut(
                    targetScale = 0.90f,
                    transformOrigin = TransformOrigin.Center,
                    animationSpec = tween(180, easing = FastOutSlowInEasing)
                )
            ) {
                Surface(
                    color = Color.Black,
                    modifier = Modifier.fillMaxSize()
                ) {
                    BrowserShortcuts(
                        onSelectShortcut = { url ->
                            viewModel.processIntent(BrowserUiIntent.LoadUrl(url))
                        },
                        onOpenSearch = { viewModel.processIntent(BrowserUiIntent.ToggleSearchSheet(true)) },
                        onOpenMenu = { viewModel.processIntent(BrowserUiIntent.ToggleBentoMenu(true)) }
                    )
                }
            }
        }
    }

    BrowserBentoMenuSheet(
        isVisible = uiState.isBentoMenuVisible,
        blockedCount = uiState.blockedCount,
        adBlockEnabled = uiState.adBlockEnabled,
        popupBlockEnabled = uiState.popupBlockEnabled,
        isDesktopMode = uiState.isDesktopMode,
        isAutoPipEnabled = isAutoPipEnabled,
        isDefaultBrowser = isDefaultBrowser,
        ruleVersion = uiState.ruleVersion,
        ruleDomainsCount = uiState.ruleDomainsCount,
        isCheckingRuleUpdates = uiState.isCheckingRuleUpdates,
        onDismiss = { viewModel.processIntent(BrowserUiIntent.ToggleBentoMenu(false)) },
        onToggleAdBlock = {
            viewModel.processIntent(BrowserUiIntent.ToggleAdBlock)
            webViewInstance?.reload()
        },
        onTogglePopupBlock = {
            viewModel.processIntent(BrowserUiIntent.TogglePopupBlock)
        },
        onToggleDesktopMode = {
            viewModel.processIntent(BrowserUiIntent.ToggleDesktopMode)
            webViewInstance?.settings?.let { settings ->
                settings.userAgentString = if (!uiState.isDesktopMode) DESKTOP_USER_AGENT else null
                webViewInstance?.reload()
            }
        },
        onToggleAutoPip = onToggleAutoPip,
        onEnterPip = {
            webViewInstance?.evaluateJavascript(
                "if (window.__blockads_set_pip) { window.__blockads_set_pip(true); }",
                null
            )
            onEnterPip()
        },
        onClearData = {
            viewModel.processIntent(BrowserUiIntent.ClearData)
            webViewInstance?.clearCache(true)
        },
        onOpenExternal = {
            viewModel.processIntent(BrowserUiIntent.LoadUrl(uiState.displayUrl))
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(uiState.displayUrl))
            context.startActivity(intent)
        },
        onShare = {
            val sendIntent = Intent(Intent.ACTION_SEND).apply {
                putExtra(Intent.EXTRA_TEXT, uiState.displayUrl)
                type = "text/plain"
            }
            context.startActivity(Intent.createChooser(sendIntent, null))
        },
        onCloseBrowser = onCloseBrowser,
        onCheckRuleUpdates = {
            viewModel.processIntent(BrowserUiIntent.CheckRuleUpdates)
        },
        onActivateElementPicker = {
            viewModel.processIntent(BrowserUiIntent.ActivateElementPicker)
        },
        onNavigateToElementRules = {
            viewModel.processIntent(BrowserUiIntent.NavigateToElementRules)
        },
        onOpenDebugLogger = {
            viewModel.processIntent(BrowserUiIntent.ToggleDebugLogger(true))
        },
        onSetDefaultBrowser = {
            runCatching { defaultBrowserLauncher.launch(DefaultBrowserHelper.requestIntent(context)) }
        },
        onOpenDownloads = {
            runCatching { context.startActivity(Intent(DownloadManager.ACTION_VIEW_DOWNLOADS)) }
        },
        isOmniboxAtTop = uiState.isOmniboxAtTop,
        onToggleOmniboxPosition = {
            viewModel.processIntent(BrowserUiIntent.SetOmniboxAtTop(!uiState.isOmniboxAtTop))
        }
    )

    app.pwhs.blockads.ui.logs.component.HttpDebugLoggerSheet(
        isVisible = uiState.isDebugLoggerVisible,
        onDismiss = { viewModel.processIntent(BrowserUiIntent.ToggleDebugLogger(false)) }
    )

    SearchSuggestionSheet(
        query = uiState.searchQuery,
        suggestions = uiState.suggestions,
        selectedEngine = uiState.selectedSearchEngine,
        isVisible = uiState.isSearchSheetVisible,
        onQueryChange = { viewModel.processIntent(BrowserUiIntent.UpdateSearchQuery(it)) },
        onEngineSelect = { viewModel.processIntent(BrowserUiIntent.SelectSearchEngine(it)) },
        onSubmitSearch = { urlOrQuery ->
            viewModel.processIntent(BrowserUiIntent.SubmitSearch(urlOrQuery))
        },
        onDismiss = { viewModel.processIntent(BrowserUiIntent.ToggleSearchSheet(false)) }
    )

    DisposableEffect(Unit) {
        onDispose {
            customView = null
            customViewCallback = null
            webViewInstance?.destroy()
        }
    }
}
