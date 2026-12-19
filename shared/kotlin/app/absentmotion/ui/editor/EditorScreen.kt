package app.absentmotion.ui.editor

import kotlinx.coroutines.flow.drop
import app.absentmotion.ui.AppDialog
import kotlinx.coroutines.flow.collectLatest
import app.absentmotion.media.videoUris
import app.absentmotion.ui.adaptive.deskLayout
import app.absentmotion.platform.Log
import app.absentmotion.platform.BackHandler
import app.absentmotion.audio.soundUri
import app.absentmotion.ai.AiKind
import app.absentmotion.ai.aiMarks
import app.absentmotion.ai.matteSeconds
import app.absentmotion.ai.processFromMs
import app.absentmotion.ai.smoothSource
import app.absentmotion.ai.withSlowmo
import app.absentmotion.editor.addSplitParts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.draw.clip
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.key
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import app.absentmotion.editor.EditorPanel
import app.absentmotion.editor.EditorState
import app.absentmotion.editor.PlaybackSpan
import app.absentmotion.editor.MultiSelect
import app.absentmotion.editor.stepBack
import app.absentmotion.editor.ungroupQuestion
import app.absentmotion.editor.ungroupSelected
import app.absentmotion.ui.editor.panels.FullColorPicker
import app.absentmotion.ui.theme.Am
import app.absentmotion.ui.theme.Motion
import androidx.compose.animation.core.tween
import app.absentmotion.ui.theme.Presence
import app.absentmotion.ui.theme.Swap
import app.absentmotion.ui.theme.enterFade
import app.absentmotion.ui.theme.presence
import app.absentmotion.editor.FullColor
import androidx.compose.runtime.remember
import app.absentmotion.model.mediaUris
import androidx.compose.ui.res.stringResource
import app.absentmotion.R
import app.absentmotion.ui.tutorial.tutorialGuard
import app.absentmotion.ui.tutorial.tutorialTarget
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import kotlinx.coroutines.launch
import androidx.compose.ui.platform.LocalContext
import app.absentmotion.ui.home.DialogPill

internal val LocalEditorScope = staticCompositionLocalOf<CoroutineScope> { error("outside the editor") }

@Composable
fun EditorScreen(state: EditorState, onExit: () -> Unit) {
    val scope = rememberCoroutineScope()
    LaunchedEffect(state) {
        androidx.compose.runtime.snapshotFlow { state.project }.collectLatest { project ->
            app.absentmotion.media.VideoProxies.inUse(state, withContext(kotlinx.coroutines.Dispatchers.Default) { project.videoUris() })
        }
    }
    DisposableEffect(state) { onDispose { app.absentmotion.media.VideoProxies.inUse(state, emptySet()); app.absentmotion.editor.MultiSelect.clear(); app.absentmotion.ui.editor.DeskDrop.clear() } }
    CompositionLocalProvider(LocalEditorScope provides scope, LocalDeskEditor provides deskLayout) {
        Box(Modifier.fillMaxSize().pointerInput(Unit) {
            awaitPointerEventScope {
                while (true) {
                    awaitPointerEvent(PointerEventPass.Initial)
                    app.absentmotion.editor.PreviewCache.interaction()
                }
            }
        }) {
            EditorBody(state, onExit)
            if (!state.lookOnly) ToolTicks(state)
            state.enhanceCompare?.let { images ->
                app.absentmotion.ui.editor.panels.NativeOverlayLayer {
                    app.absentmotion.ui.home.ToolSheet(stringResource(R.string.ai_compare), { state.enhanceCompare = null }, bottom = {
                        app.absentmotion.ui.home.BigButton(stringResource(R.string.action_close), Modifier.fillMaxWidth().padding(16.dp)) { state.enhanceCompare = null }
                    }) {
                        app.absentmotion.ui.editor.effects.EnhanceCompare(images, Modifier.padding(vertical = 16.dp))
                    }
                }
            }
            val color = remember { arrayOfNulls<FullColor>(1) }.also { if (state.fullColor != null) it[0] = state.fullColor }[0]
            Presence(state.fullColor != null) { color?.let { app.absentmotion.ui.editor.panels.NativeOverlayLayer { PhoneScreen(onDismiss = { state.endGesture(); state.fullColor = null }, title = stringResource(R.string.color), onConfirm = { state.endGesture(); state.fullColor = null }) { Box(Modifier.fillMaxSize().presence(rise = 16.dp)) { FullColorPicker(state, it) } } } } }
            if (state.cameraOpen) app.absentmotion.ui.editor.panels.NativeOverlayLayer { EditorCamera(state, scope) }
            if (state.captionsOpen) app.absentmotion.ui.editor.panels.NativeOverlayLayer { CaptionsSheet(state) { state.captionsOpen = false } }
            if (state.recordOpen) app.absentmotion.ui.editor.panels.NativeOverlayLayer { RecordSheet(state, { state.recordOpen = false }) }
            if (deskLayout) SourcePickBar(state, Modifier.align(Alignment.BottomCenter).padding(16.dp).widthIn(max = 560.dp).fillMaxWidth().clip(androidx.compose.foundation.shape.RoundedCornerShape(12.dp)))
        }
    }
}

@Composable
private fun EditorBody(state: EditorState, onExit: () -> Unit) {
    val wide = LocalWide.current
    BackHandler { if (state.previewPanelOpen) state.previewPanelOpen = false else if (!state.stepBack() && !app.absentmotion.platform.PlatformFeatures.desktop) onExit() }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle, state) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                state.playing = false
                state.engine.audio?.stop()
                state.endGesture()
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(state.playing) { state.engine.setPlaying(state.playing) }
    if (!deskLayout && !wide && state.panel == EditorPanel.EditText && state.selectedId?.let { state.scene.layer(it) }?.kind == "text") {
        PhoneScreen(plain = true) { TextEditor(state) }
        return
    }
    if (!deskLayout && state.drawing != null && state.drawing !is app.absentmotion.editor.PointMode) {
        PhoneScreen(fillWidth = Dp.Infinity) { DrawingEditor(state) }
        return
    }
    PointSession(state)
    val addLibrary = rememberAddLibrary(state.settings.demoMode)
    Playback(state)
    LaunchedEffect(state) { app.absentmotion.media.ModelDetail.budget.drop(1).collect { state.engine.refreshMedia() } }
    LaunchedEffect(state.selectedId) {
        state.beatMarkersOpen = false
        state.beatLinkOpen = false
    }
    LaunchedEffect(state.panel, state.selectedId) {
        state.easingOpen = false
        state.keypad = null
        if (state.panel == EditorPanel.Tools && state.drawing !is app.absentmotion.editor.PointMode) state.keyTarget = null
    }
    if (state.easingHint) AppDialog(
        onDismissRequest = { state.easingHint = false }, title = { Text(stringResource(if (state.easingBetween) R.string.easing_between_title else R.string.add_keyframes_first)) },
        text = { Text(state.easingElsewhere?.let { stringResource(R.string.easing_keys_elsewhere, stringResource(it)) } ?: stringResource(if (state.easingBetween) R.string.easing_between_text else R.string.easing_needs_at_least_two_keyframes)) },
        confirmButton = { DialogPill(stringResource(R.string.ok)) { state.easingHint = false } },
        containerColor = Am.Field, titleContentColor = Am.OnDark, textContentColor = Am.OnDark,
    )
    if (state.ungroupAsk) AppDialog(
        onDismissRequest = { state.ungroupAsk = false },
        text = { Text(stringResource(state.scene.ungroupQuestion(state.selectedId)), color = Am.OnDark) },
        confirmButton = { DialogPill(stringResource(R.string.layer_tool_ungroup)) { state.ungroupAsk = false; state.ungroupSelected() } },
        dismissButton = { DialogPill(stringResource(R.string.cancel), primary = false, editor = true) { state.ungroupAsk = false } },
        containerColor = Am.Field,
    )
    state.pointsAsk?.let { go ->
        AppDialog(
            onDismissRequest = { state.pointsAsk = null },
            text = { Text(stringResource(R.string.shape_points_lose_animation), color = Am.OnDark) },
            confirmButton = { DialogPill(stringResource(R.string.action_continue)) { state.pointsAsk = null; go() } },
            dismissButton = { DialogPill(stringResource(R.string.cancel), primary = false, editor = true) { state.pointsAsk = null } },
            containerColor = Am.Field,
        )
    }
    MissingMediaCheck(state)
    Box(Modifier.fillMaxSize()) {
        if (deskLayout) {
            if (app.absentmotion.platform.PlatformFeatures.desktop) DeskWorkspace(state, onExit, addLibrary)
            else Column(Modifier.fillMaxSize().background(Am.TopBar).windowInsetsPadding(androidx.compose.foundation.layout.WindowInsets.safeDrawing)) {
                androidx.compose.foundation.layout.Row(Modifier.fillMaxWidth().height(44.dp).padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    DeskTopBar(state, onExit, app.absentmotion.desk.LocalDeskMenu.current)
                }
                Box(Modifier.fillMaxWidth().weight(1f)) { DeskWorkspace(state, onExit, addLibrary) }
            }
        } else {
            if (wide) WideEditorBody(state, onExit, addLibrary) else PhoneEditorBody(state, onExit, addLibrary)
            SlideOver(state.effectBrowserOpen) { PhoneScreen(onDismiss = { state.effectBrowserOpen = false }, fillWidth = if (!deskLayout && app.absentmotion.ui.adaptive.adaptiveWindowIsWide()) 0.dp else if (wide && LocalConfiguration.current.screenWidthDp >= 900) Dp.Infinity else 720.dp) { app.absentmotion.ui.editor.effects.EffectBrowser(state) } }
            SlideOver(state.presetsOpen) { PhoneScreen { PresetScreen(state) } }
            SlideOver(state.toolOpen != 0 || state.userTool != null) { PhoneScreen(fillWidth = 720.dp) { EditorTools(state, LocalEditorScope.current) } }
            UserToolPanel(state)
            SplitHost(state)
            SmoothSlowmoHost(state)
            if (state.quickEffectsOpen) app.absentmotion.ui.editor.panels.NativeOverlayLayer { app.absentmotion.ui.editor.effects.QuickEffectsPalette(state) { state.quickEffectsOpen = false } }
        }
        if (state.beatMarkersOpen) state.selectedLayer?.takeIf { it.soundUri != null }?.let { BeatMarkerSheet(state, it) { state.beatMarkersOpen = false } }
        if (state.beatLinkOpen) state.selectedLayer?.takeIf { it.soundUri != null }?.let { BeatLinkSheet(state, it) { state.beatLinkOpen = false } }
    }
}

@Composable
internal fun SplitHost(state: EditorState) {
    val id = state.splitLayer ?: return
    val context = LocalContext.current
    val layer = state.scene.layer(id)
    val fill = layer?.mediaFill?.takeIf { !it.video }
    if (layer == null || fill == null) {
        LaunchedEffect(id) { state.splitLayer = null }
        return
    }
    val rotation = state.scene.media(fill.uri)?.orientation ?: 0
    androidx.compose.runtime.key(id) {
        app.absentmotion.ui.home.SplitLayersScreen(
            app.absentmotion.ui.home.SplitSource(fill.uri, rotation, layer.label, id),
            onAdd = { source, files -> state.addSplitParts(context, source.layerId, source.name, source.rotation, files) },
        ) { state.splitLayer = null }
    }
}

@Composable
internal fun SmoothSlowmoHost(state: EditorState) {
    val id = state.smoothSlowmoLayer ?: return
    val layer = state.scene.layer(id)
    val previous = layer?.aiMarks?.firstOrNull { it.kind == AiKind.Smooth }
    val base = layer?.smoothSource(previous)
    val fill = base?.mediaFill?.takeIf { it.video }
    val media = fill?.uri?.let { previous?.media ?: state.scene.media(it) }
    if (layer == null || base == null || fill == null || media == null) {
        LaunchedEffect(id) { state.smoothSlowmoLayer = null }
        return
    }
    val fromMs = base.processFromMs
    val spanMs = (base.matteSeconds(media) * 1000.0).toInt().coerceAtLeast(100)
    androidx.compose.runtime.key(id) {
        app.absentmotion.ui.home.SmoothSlowmoScreen(
            start = app.absentmotion.ui.home.SlowmoSource(fill.uri, media, fromMs, spanMs, layer.label, id, state.scene.fps),
            engine = state.engine,
            onApply = { output, options ->
                val outMs = ((output.declaration.duration / 1000L).toInt()).coerceAtLeast(1)
                state.edit { scene ->
                    scene.update(id) { current ->
                        current.withSlowmo(output.declaration.uri, fill.uri, options, media, base, outMs)
                    }.withMedia(output.declaration)
                }
                state.panel = EditorPanel.Tools
            },
        ) { state.smoothSlowmoLayer = null }
    }
}

@Composable
internal fun UserToolPanel(state: EditorState) {
    val key = state.userPanel ?: return
    val context = LocalContext.current
    val scope = LocalEditorScope.current
    val tools = app.absentmotion.ui.home.rememberUserTools()
    val tool = tools.firstOrNull { it.key == key }
    LaunchedEffect(tools, key) { if (tools.isNotEmpty() && tool == null) state.userPanel = null }
    androidx.compose.runtime.key(key) {
        app.absentmotion.ui.home.UserToolOpener(tool, remember(state) { state.toolProject(context) }, onAdd = { files ->
            scope.launch { state.oneStep { files.forEach { state.addToolResult(context, android.net.Uri.fromFile(it)) } } }
        }, panel = true) { state.userPanel = null }
    }
}

@Composable
internal fun EditorTools(state: EditorState, scope: kotlinx.coroutines.CoroutineScope) {
    val context = LocalContext.current
    var shown by remember { mutableIntStateOf(state.toolOpen) }
    if (state.toolOpen != 0) shown = state.toolOpen
    var compressFrom by remember { mutableStateOf<android.net.Uri?>(null) }
    val close = { state.toolOpen = 0 }
    BackHandler(state.toolOpen != 0) { close() }
    val add: (android.net.Uri) -> Unit = { uri ->
        state.toolOpen = 0
        state.addOpen = false
        scope.launch { state.addToolResult(context, uri) }
    }
    val userKey = state.userTool
    val userTools = app.absentmotion.ui.home.rememberUserTools()
    androidx.compose.runtime.CompositionLocalProvider(app.absentmotion.ui.home.LocalAddToProject provides add) {
        Box(Modifier.fillMaxSize().background(Am.HomeBg)) {
            if (userKey != null) app.absentmotion.ui.home.UserToolOpener(userTools.firstOrNull { it.key == userKey }, remember(state) { state.toolProject(context) }, onAdd = { files ->
                state.userTool = null
                state.addOpen = false
                scope.launch { state.oneStep { files.forEach { state.addToolResult(context, android.net.Uri.fromFile(it)) } } }
            }) { state.userTool = null }
            else when (shown) {
                1 -> app.absentmotion.ui.home.CompressScreen(compressFrom) { close() }
                2 -> app.absentmotion.ui.home.DownloaderScreen(state.store, state.settings, {}, { uri -> compressFrom = uri; state.toolOpen = 1 }) { close() }
                3 -> app.absentmotion.ui.home.TrimScreen { close() }
                4 -> app.absentmotion.ui.home.ExtractAudioScreen { close() }
                5 -> app.absentmotion.ui.home.GifScreen { close() }
                6 -> app.absentmotion.ui.home.EnhanceImageScreen { close() }
                7 -> app.absentmotion.ui.home.SendScreen(state.store, state.projectId) { close() }
                8 -> app.absentmotion.ui.home.ConvertImageScreen { close() }
                9 -> app.absentmotion.ui.home.MergeScreen { close() }
                10 -> app.absentmotion.ui.home.SplitLayersScreen(null, onAdd = { source, files ->
                    state.addSplitParts(context, null, source.name, source.rotation, files)
                    state.addOpen = false
                }) { close() }
                11 -> app.absentmotion.ui.home.SmoothSlowmoScreen(engine = state.engine) { close() }
                12 -> app.absentmotion.ui.home.FrameGrabScreen(state) { close() }
            }
        }
    }
}


@Composable
private fun SlideOver(open: Boolean, content: @Composable () -> Unit) {
    androidx.compose.animation.AnimatedVisibility(
        open,
        enter = androidx.compose.animation.slideInHorizontally(tween(320, easing = Motion.EaseOut)) { it },
        exit = androidx.compose.animation.slideOutHorizontally(tween(260, easing = Motion.EaseIn)) { it },
    ) {
        app.absentmotion.ui.editor.panels.NativeOverlayLayer {
            Box(Modifier.fillMaxSize().pointerInput(Unit) {}) { content() }
        }
    }
}

@Composable
private fun PhoneEditorBody(state: EditorState, onExit: () -> Unit, addLibrary: AddLibrary) {
        androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxSize().background(Am.TopBar).systemBarsPadding().displayCutoutPadding().imePadding()) {
            val available = maxHeight
            val shown = remember { state.bodyShown }
            SideEffect { state.bodyShown = true }
            Column(Modifier.fillMaxSize()) {
                EditorTopBar(state, onExit, Modifier.fillMaxWidth().height(42.dp).enterFade(skip = shown).tutorialGuard(any = true))
                Box(Modifier.fillMaxWidth().weight(1f).tutorialTarget("preview")) {
                    Preview(state, Modifier.fillMaxSize())
                    (state.drawing as? app.absentmotion.editor.PointMode)?.let { PointOverlay(state, it, Modifier.fillMaxSize()) }
                    Presence(state.previewPanelOpen) { PreviewModePanel(state, Modifier.align(Alignment.CenterEnd).presence(slideX = 0.4f).tutorialGuard(any = true)) }
                    AnimateButton(state, Modifier.align(Alignment.BottomEnd))
                    if (state.settings.transitionInPreview) TransitionButton(state, Modifier.align(Alignment.BottomStart).padding(12.dp).tutorialTarget("transition"))
                    HistoryNotes(state, Modifier.align(Alignment.BottomCenter))
                }
                Box(Modifier.fillMaxWidth().height(46.dp).enterFade(skip = shown).tutorialTarget("playbar")) {
                    PlayBar(state, Modifier.fillMaxSize().tutorialGuard(any = true))
                    LevelMeter(state, Modifier.align(Alignment.BottomStart).fillMaxWidth().height(2.1.dp))
                }
                val screen = LocalConfiguration.current
                val wanted = if (isTablet(screen.smallestScreenWidthDp)) maxOf(280, screen.screenHeightDp * 2 / 5).dp else 280.dp
                val lower = lowerPanelHeight(available, wanted)
                val scroll = androidx.compose.foundation.rememberScrollState()
                LaunchedEffect(scroll) { androidx.compose.runtime.snapshotFlow { scroll.maxValue }.collect { scroll.scrollTo(it) } }
                Box(Modifier.fillMaxWidth().height(lower).enterFade(skip = shown).background(Am.TimelineBg).tutorialTarget("timeline").verticalScroll(scroll, enabled = lower < wanted)) {
                    Box(Modifier.fillMaxWidth().height(wanted)) {
                        Timeline(state, Modifier.fillMaxSize())
                        LowerPanels(state, addLibrary)
                    }
                }
            }
        }
}

internal fun lowerPanelHeight(available: Dp, wanted: Dp): Dp = minOf(wanted, maxOf(available - EditorBars - MinPreview, MinLower))

private val EditorBars = 88.dp
private val MinPreview = 120.dp
private val MinLower = 140.dp

@Composable
internal fun LowerPanels(state: EditorState, addLibrary: AddLibrary, top: Boolean = false, transitionHere: Boolean = true) {
    Swap(
        when {
            state.sourcePick != null -> "pick"
            state.drawing is app.absentmotion.editor.PointMode -> "points" to state.easingOpen
            state.addOpen -> "add"
            MultiSelect.active -> "multi"
            state.selectedId == null -> "button"
            state.panel == EditorPanel.Tools -> if (state.volumeOpen) "volume" to state.easingOpen else "tools"
            else -> state.panel to state.easingOpen
        },
        Modifier.fillMaxSize(),
    ) {
        val rail = LocalRail.current
        val lower = Modifier.align(if (top) Alignment.TopCenter else Alignment.BottomCenter).fillMaxWidth().pointerInput(Unit) {}.tutorialGuard(any = true)
        val tall = (top && (rail || !state.easingOpen) && (state.panel == EditorPanel.Blending || state.panel == EditorPanel.Effects || state.panel == EditorPanel.MoveTransform || (rail && state.panel == EditorPanel.BorderShadow))) ||
            (state.panel == EditorPanel.SpriteController && !state.easingOpen)
        val nativeScale = rail && (state.panel == EditorPanel.Effects || state.panel == EditorPanel.BorderShadow || state.panel == EditorPanel.Blending)
        when {
            state.sourcePick != null -> SourcePickBar(state, lower)
            state.drawing is app.absentmotion.editor.PointMode -> if (state.easingOpen && !rail) {
                app.absentmotion.ui.editor.panels.PhoneFit(lower.height(PanelHeight).tutorialTarget("panel")) {
                    app.absentmotion.ui.editor.panels.EasingPanel(state, Modifier.fillMaxSize())
                }
            } else {
                Box(lower.height(PanelHeight).background(Am.Panel).tutorialTarget("panel")) { (state.drawing as? app.absentmotion.editor.PointMode)?.let { PointPanel(state, it) } }
            }
            state.addOpen -> AddPopup(state, lower.height(AddPopupHeight).tutorialTarget("add_panel"), addLibrary)
            MultiSelect.active -> MultiBar(state, lower.height(48.dp))
            state.selectedId == null -> {
                if (transitionHere && !state.settings.transitionInPreview) TransitionButton(state, Modifier.align(Alignment.BottomEnd).padding(bottom = 58.dp).tutorialTarget("transition"), fromEnd = true)
                AddButton(state, Modifier.align(Alignment.BottomEnd).tutorialTarget("add"))
            }
            state.volumeOpen && state.panel == EditorPanel.Tools -> key(state.selectedId) { app.absentmotion.ui.editor.panels.PhoneFit(lower.height(PanelHeight).tutorialTarget("panel")) { VolumePanel(state, Modifier.fillMaxSize()) } }
            state.panel == EditorPanel.Tools -> LayerTools(state, (if (top) lower else lower.height(PanelHeight)).tutorialTarget("tools"), side = top)
            nativeScale -> LayerPanel(state, lower.fillMaxHeight().tutorialTarget("panel"))
            else -> app.absentmotion.ui.editor.panels.PhoneFit((if (tall) lower.fillMaxHeight() else lower.height(PanelHeight)).tutorialTarget("panel")) { LayerPanel(state, Modifier.fillMaxSize()) }
        }
    }
    Swap(state.keypad, Modifier.fillMaxSize(), rise = 0.dp) {
        state.keypad?.let { ValueKeypad(it, onClose = { state.keypad = null }, Modifier.fillMaxSize()) }
    }
}

@Composable
private fun Playback(state: EditorState) {
    val view = androidx.compose.ui.platform.LocalView.current
    androidx.compose.runtime.DisposableEffect(state.playing) {
        view.keepScreenOn = state.playing
        onDispose { view.keepScreenOn = false }
    }
    LaunchedEffect(state.countInRemaining) {
        if (state.countInRemaining > 0) { kotlinx.coroutines.delay(1000); state.countInStep() }
    }
    LaunchedEffect(state.outsidePlacement) { state.syncPlacement() }
    LaunchedEffect(state.playing, state.groupAudioOnly) {
        if (!state.playing) return@LaunchedEffect
        val group = state.groupPreview
        val local = state.timelineScene
        val spans = group?.playbackSpans(local.lastFrame) ?: listOf(PlaybackSpan(false, 0..local.lastFrame))
        fun currentSpan() = if (group == null) 0 else spans.indexOfFirst { it.contains(state.timelineFrame, group.placementFrames) }.coerceAtLeast(0)
        var index = currentSpan()
        fun timeline() = if (spans[index].project) group!!.project else local
        fun start(frame: Int) = timeline().frameStart(frame).coerceAtLeast(if (spans[index].project) group!!.window.first else 0)
        fun seek(frame: Int) {
            if (spans[index].project) state.setGroupTime(start(frame).coerceIn(group!!.window))
            else if (group == null) state.frame = frame else state.stepTo(frame)
            if (group != null) state.syncPlacement()
        }
        fun cursor(): Int {
            val frame = if (spans[index].project) group!!.project.frameAt(state.projectTime) else state.timelineFrame
            return frame.coerceIn(spans[index].frames)
        }
        if (state.atEnd || index == spans.lastIndex && cursor() >= spans[index].frames.last) {
            index = 0
            seek(spans.first().frames.first)
        }
        state.syncPlacement()
        val audio = state.engine.audio
        audio?.quality = state.settings.audioResampling
        try {
            var startFrame = cursor()
            var startMs = start(startFrame)
            var speed = state.settings.playbackSpeed
            var audible = audio?.play(startMs.toDouble(), speed / 4.0) == true
            var startNanos = withFrameNanos { it }
            var shown = state.playheadFrame
            var position = startFrame
            while (state.playing) {
                val now = withFrameNanos { it }
                if (audible && audio?.interrupted == true) { state.playing = false; break }
                if (state.settings.playbackSpeed != speed) {
                    speed = state.settings.playbackSpeed
                    if (audible) audio?.changeSpeed(speed / 4.0) else { startFrame = position; startNanos = now }
                }
                if (state.playheadFrame != shown) {
                    index = currentSpan()
                    state.syncPlacement()
                    startFrame = cursor()
                    startMs = start(startFrame)
                    startNanos = now
                    audible = audio?.play(startMs.toDouble(), speed / 4.0) == true
                }
                val fps = timeline().fps
                val frame = if (audible) {
                    val ms = audio?.positionMs() ?: startMs.toDouble()
                    startFrame + ((ms - startMs).coerceAtLeast(0.0) * fps / 1000.0 + 0.25).toInt()
                } else {
                    startFrame + previewFrameOffset(now - startNanos, fps, speed)
                }
                val last = spans[index].frames.last
                if (frame > last) {
                    if (index < spans.lastIndex || state.settings.loopingPlay && local.lastFrame > 0) {
                        index = (index + 1) % spans.size
                        startFrame = spans[index].frames.first
                        position = startFrame
                        seek(position)
                        startMs = start(position)
                        startNanos = now
                        audible = audio?.play(startMs.toDouble(), speed / 4.0) == true
                    } else {
                        position = last
                        if (group == null) state.parkAtEnd() else seek(last)
                        state.playing = false
                    }
                } else {
                    position = maxOf(frame, startFrame)
                    seek(position)
                }
                shown = state.playheadFrame
                audio?.frameShown(position, start(position))
            }
        } finally {
            audio?.stop()
            withContext(NonCancellable) { state.engine.timing().takeUnless { "\"samples\":0," in it || it == "{}" }?.let { Log.i("AMPlay", it) } }
        }
    }
}

internal fun previewFrameOffset(elapsedNanos: Long, fps: Int, speed: Int): Int =
    ((elapsedNanos.toDouble() * fps * speed / 4.0 + 250_000_000.0) / 1_000_000_000.0).toInt()

