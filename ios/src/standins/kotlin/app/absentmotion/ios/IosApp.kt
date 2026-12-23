package app.absentmotion.ios

import app.absentmotion.desk.DeskTyping
import app.absentmotion.ui.tutorial.TutorialHost
import app.absentmotion.globalState
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import app.absentmotion.ui.home.ProjectLinkDialog
import app.absentmotion.ui.home.TemplateEditor
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.focusable
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.window.ComposeUIViewController
import app.absentmotion.R
import app.absentmotion.editor.EditorState
import app.absentmotion.ui.editor.MediaPicks
import app.absentmotion.ui.editor.effects.AddedEffectDialogs
import app.absentmotion.ui.export.ExportScreen
import app.absentmotion.ui.editor.panels.NativeOverlayLayer
import app.absentmotion.ui.home.HomeChrome
import app.absentmotion.ui.home.OpeningOverlay
import app.absentmotion.editor.PreviewCache
import app.absentmotion.engine.EngineThread
import app.absentmotion.i18n.Ltr
import app.absentmotion.library.AppSettings
import app.absentmotion.library.CrashLogs
import app.absentmotion.library.DiskThread
import app.absentmotion.library.ProjectSaver
import app.absentmotion.library.ProjectStore
import app.absentmotion.library.Recovery
import app.absentmotion.library.stoppableImport
import app.absentmotion.model.Scene
import app.absentmotion.ui.editor.EditorScreen
import app.absentmotion.ui.editor.LocalTablet
import app.absentmotion.ui.editor.LocalWide
import app.absentmotion.ui.editor.tabletEditor
import app.absentmotion.ui.home.HomeScreen
import app.absentmotion.ui.home.ToolHost
import app.absentmotion.ui.theme.Am
import app.absentmotion.ui.theme.FollowSystemTheme
import app.absentmotion.ui.theme.PressIndication
import app.absentmotion.ui.theme.ThemeFadeHost
import app.absentmotion.ui.theme.UiFontHost
import java.io.File
import app.absentmotion.ui.AppDialog
import app.absentmotion.ui.home.DialogPill
import app.absentmotion.ui.home.WhatsNewDialog
import app.absentmotion.ui.home.WhatsNewNotes
import app.absentmotion.ui.onboarding.FirstRun
import app.absentmotion.ui.onboarding.ONBOARDING_DONE
import app.absentmotion.ui.onboarding.Onboarding
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.first
import platform.UIKit.UIViewController
import app.absentmotion.ui.home.OpenFailedDialog
import app.absentmotion.ui.home.ClosedDialog

class IosAppState {
    val context = android.content.Desk.context
    val store = ProjectStore(context)
    internal val isPad = platform.UIKit.UIDevice.currentDevice.userInterfaceIdiom == platform.UIKit.UIUserInterfaceIdiomPad
    init { app.absentmotion.ui.theme.Themes.device = if (isPad) "tablet" else "phone" }
    val settings = AppSettings(context)
    private val recovery = Recovery(File(context.filesDir, "recovery"))
    private val engineMade = lazy { EngineThread(background = Am.PreviewBg.toArgb(), context = context) { false } }
    val engine by engineMade

    fun freeMemory() {
        CrashLogs.memoryWarning(15)
        PreviewCache.trim(15)
        app.absentmotion.media.dropThumbnails()
        app.absentmotion.ui.editor.dropVideoThumbnails()
        app.absentmotion.ui.editor.dropShapeIcons()
        if (!app.absentmotion.export.ExportRun.running && engineMade.isInitialized()) engine.trimMemory()
        System.gc()
    }
    var editor by mutableStateOf<EditorState?>(null)
    var opening by globalState { mutableStateOf(false) }
    var openFailed by mutableStateOf<String?>(null)
    var saveFailed by mutableStateOf(false)
    internal var closeAnyway = false
    var recovered by mutableStateOf<app.absentmotion.library.RecoveryOffer?>(null)
    var projectsChanged by globalState { mutableIntStateOf(0) }
    private val closeLock = Mutex()
    private val migration by lazy { app.absentmotion.compat.EffectMigration.read(context) }
    internal val addedEffects = app.absentmotion.ui.editor.effects.AddedEffectImport(context) { engine }
    private val templates = app.absentmotion.library.TemplateStore(context)
    var imported by mutableStateOf<List<app.absentmotion.library.ImportReport>>(emptyList())
    var importFailed by mutableStateOf<String?>(null)
    var projectLinkInput by mutableStateOf<String?>(null)
    var exportingFromList by mutableStateOf<Scene?>(null)
    var editingTemplate by mutableStateOf<String?>(null)
    var whatsNew by mutableStateOf<app.absentmotion.ui.home.WhatsNew?>(null)
    var firstRun by mutableStateOf<FirstRun?>(null)

    init { afterUpdate() }

    fun afterUpdate() {
        val existingUser = settings.onboarding >= ONBOARDING_DONE ||
            !settings.whatsNewSeen.isNullOrEmpty() ||
            File(context.filesDir, "projects").list()?.isNotEmpty() == true
        if (existingUser) {
            if (settings.onboarding < ONBOARDING_DONE) settings.onboarding = ONBOARDING_DONE
            if (!settings.lookChosen) settings.lookChosen = true
        }
        firstRun = FirstRun.of(settings, null)
        whatsNew = WhatsNewNotes.pending(context, settings)
    }

    fun openTemplate(id: String) {
        if (!opening && editor == null) editingTemplate = id
    }

    suspend fun projectFromTemplate(scene: Scene) {
        if (opening) return
        opening = true
        val id = try { withContext(Dispatchers.IO) { templates.createProject(scene, store) } }
        catch (e: java.io.IOException) {
            android.widget.Toast.makeText(context, context.getString(app.absentmotion.R.string.home_create_project_failed), android.widget.Toast.LENGTH_LONG).show()
            return
        } finally { opening = false }
        editingTemplate = null
        projectsChanged++
        open(id)
    }

    fun installPicks() {
        app.absentmotion.ui.editor.MediaPicks.install(
            this,
            { IosPick.media(0, true) { app.absentmotion.ui.editor.MediaPicks.addPictures(it) } },
            { IosPick.files(listOf("image/*", "video/*", "audio/*"), true) { app.absentmotion.ui.editor.MediaPicks.addPictures(it) } },
            { IosPick.files(listOf("audio/*"), true) { app.absentmotion.ui.editor.MediaPicks.addSounds(it) } },
        ) { editor?.projectId }
        IosFolders.start()
        IosSideButtons.watch()
        scope?.launch(Dispatchers.IO) { runCatching { IosPick.forgetOld() } }
    }

    suspend fun exportFromList(id: String) {
        if (editor != null || opening) return
        exportingFromList = load(id)
    }

    internal suspend fun importHomeFiles(uris: List<android.net.Uri>, assets: Boolean): List<app.absentmotion.i18n.UiText> {
        val batch = app.absentmotion.library.HomeImportBatch(assets, context)
        importFiles(uris, batch)
        return batch.messages()
    }

    private suspend fun takeEffectFiles(uris: List<android.net.Uri>): List<android.net.Uri> {
        val (effects, rest) = withContext(Dispatchers.IO) { uris.map { it to app.absentmotion.effects.readAddedEffectUri(context, it) }.partition { it.second != null } }
        addedEffects.present(effects.mapNotNull { it.second })
        return rest.map { it.first }
    }

    internal suspend fun importFiles(
        uris: List<android.net.Uri>, homeBatch: app.absentmotion.library.HomeImportBatch? = null, asProjects: Boolean = false, fromLink: Boolean = false,
    ): List<app.absentmotion.library.ImportReport> {
        val projects = if (homeBatch != null) uris else takeEffectFiles(uris)
        if (projects.isEmpty()) return emptyList()
        val progress = kotlin.coroutines.coroutineContext[app.absentmotion.library.LinkProgressReporter]
        val reports = ArrayList<app.absentmotion.library.ImportReport>()
        var presetsAdded = 0
        var linkFailure: String? = null
        val overlay = !opening && !fromLink && homeBatch == null
        if (overlay) opening = true
        try {
            withContext(Dispatchers.IO) {
                val job = coroutineContext[kotlinx.coroutines.Job]!!
                val importer = app.absentmotion.library.Importer.forApp(context, store, asElement = homeBatch?.assets)
                val presets = app.absentmotion.library.PresetStore(context)
                for (uri in projects) try {
                    val items = importer.import(
                        onProgress = { fraction ->
                            progress?.report(app.absentmotion.library.LinkImportUpdate(fraction = fraction * 0.88f))
                        },
                    ) { context.contentResolver.openInputStream(uri)?.stoppableImport(job) }
                    withContext(Dispatchers.Main) { addedEffects.confirmImported(items, store) }
                    reports += items.map { it.copy(bundledEffects = emptyMap()) }.mapNotNull {
                        if (homeBatch != null) it
                        else if (it.community?.preset == true && presets.adopt(store, it.id, templates::localize) != null) null.also { presetsAdded++ }
                        else if (!it.template) it else if (asProjects) it.copy(template = false) else templates.adopt(store, it.id, engine)?.let { id -> it.copy(id = id) } ?: it.copy(template = false)
                    }
                    if (fromLink) {
                        reports.lastOrNull()?.let { report ->
                            progress?.report(
                                app.absentmotion.library.LinkImportUpdate(
                                    fraction = 0.92f,
                                    title = report.title,
                                    detail = report.community?.creator?.takeIf { it.isNotBlank() },
                                    template = report.template,
                                ),
                            )
                        }
                    }
                    homeBatch?.success(uri)
                } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                catch (e: Exception) {
                    android.util.Log.w("AMImport", "cannot import $uri", e)
                    val reason = (e as? app.absentmotion.library.ImportFailed)?.text?.resolve(context) ?: e.message ?: context.getString(app.absentmotion.R.string.library_err_unsupported_type)
                    if (homeBatch != null) homeBatch.failure(uri, reason) else if (fromLink) linkFailure = linkFailure ?: reason else importFailed = reason
                }
            }
        } finally { if (overlay) opening = false; projectsChanged++ }
        if (presetsAdded > 0) android.widget.Toast.makeText(context, context.getString(app.absentmotion.R.string.community_added_preset), android.widget.Toast.LENGTH_SHORT).show()
        if (reports.isNotEmpty() && !fromLink && homeBatch == null) imported = reports
        var drawn = false
        for (report in reports) if (!report.template) {
            val scene = withContext(Dispatchers.IO) { store.load(report.id)?.also { engine.fonts?.fetchMissing(it) } } ?: continue
            if (fromLink) {
                val sizeBytes = withContext(Dispatchers.IO) { uris.firstOrNull()?.path?.let { File(it).length() } ?: 0L }
                progress?.report(
                    app.absentmotion.library.LinkImportUpdate(
                        fraction = 0.95f,
                        title = scene.title,
                        detail = app.absentmotion.ui.home.linkSceneDetails(scene, sizeBytes, report.community?.creator),
                    ),
                )
            }
            drawn = saveThumbnail(scene, scene.totalTime / 2, report.id) || drawn
            if (fromLink) {
                progress?.report(
                    app.absentmotion.library.LinkImportUpdate(
                        fraction = 0.99f,
                        thumbnail = store.thumbnailFile(report.id).takeIf { it.exists() },
                    ),
                )
            }
        } else if (fromLink) {
            val scene = withContext(Dispatchers.IO) { templates.load(report.id) }
            if (scene != null) {
                val sizeBytes = withContext(Dispatchers.IO) { uris.firstOrNull()?.path?.let { File(it).length() } ?: 0L }
                progress?.report(
                    app.absentmotion.library.LinkImportUpdate(
                        fraction = 0.96f,
                        title = scene.title,
                        detail = app.absentmotion.ui.home.linkSceneDetails(scene, sizeBytes, report.community?.creator),
                        thumbnail = withContext(Dispatchers.IO) { templates.list().firstOrNull { it.id == report.id }?.thumbnail },
                    ),
                )
            }
        }
        if (drawn) projectsChanged++
        linkFailure?.let { throw app.absentmotion.library.ProjectLinkImportFailure(it) }
        return reports
    }

    private suspend fun saveThumbnail(scene: Scene, timeMs: Int, id: String): Boolean {
        val longSide = maxOf(scene.width, scene.height, 1)
        return engine.stillPng(scene, timeMs, (256 * scene.width / longSide).coerceAtLeast(1), (256 * scene.height / longSide).coerceAtLeast(1), store.thumbnailFile(id))
    }

    suspend fun openFiles(files: List<File>) {
        val projectKinds = setOf("absproj", "amproj", "xml", "fla", "abmfx", "json", "zip")
        val (projects, media) = files.partition { it.extension.lowercase() in projectKinds }
        if (projects.isNotEmpty()) {
            val single = importFiles(projects.map(android.net.Uri::fromFile)).singleOrNull()?.takeIf { !it.template && it.sections.isEmpty() && it.community == null }
            if (single != null && editor == null) { imported = emptyList(); open(single.id) }
        }
        if (media.isEmpty()) return
        val uris = media.map(android.net.Uri::fromFile)
        if (editor == null) {
            val first = media.first()
            val visual = media.firstNotNullOfOrNull { f -> context.contentResolver.getType(android.net.Uri.fromFile(f))?.takeIf { it.startsWith("video/") || it.startsWith("image/") && it != "image/svg+xml" }?.let { f to it } }
            val fitted = visual?.let { (f, type) -> app.absentmotion.media.mediaDeclaration(context, android.net.Uri.fromFile(f), type) }
                ?.takeIf { it.width > 0 && it.height > 0 && (!it.type.startsWith("video/") || it.duration > 0) }
                ?.let { runCatching { app.absentmotion.ui.home.mediaProject(first.nameWithoutExtension, it) }.getOrNull() }
            val scene = fitted ?: app.absentmotion.ui.home.Form(settings.newProject, emptyList(), app.absentmotion.ui.home.DefaultNames(context), false).apply { name = first.nameWithoutExtension }.scene()
            val id = try { withContext(Dispatchers.IO) { store.create(scene) } } catch (e: java.io.IOException) { return }
            projectsChanged++
            open(id)
        }
        val sounds = uris.filter { context.contentResolver.getType(it)?.startsWith("audio/") == true }
        app.absentmotion.ui.editor.MediaPicks.forgetTarget()
        if (uris.size > sounds.size) app.absentmotion.ui.editor.MediaPicks.addPictures(uris - sounds.toSet())
        if (sounds.isNotEmpty()) app.absentmotion.ui.editor.MediaPicks.addSounds(sounds)
    }

    suspend fun load(id: String, manageOpening: Boolean = true): Scene? {
        if (manageOpening) opening = true
        return try {
            withContext(DiskThread.dispatcher) {
                runCatching { store.snapshot(id) }
                store.load(id)
            }?.let { scene ->
                withContext(Dispatchers.IO) {
                    app.absentmotion.model.ShapeCatalog.load(context)
                    migration.migrate(app.absentmotion.library.MediaRelink.relink(context, scene)).scene
                        .also { if (it != scene) runCatching { store.save(id, it) } }
                }
            }
        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (e: Throwable) { android.util.Log.e("AMStore", "cannot open project $id", e); null }
        finally { if (manageOpening) opening = false }.also { if (it == null) openFailed = id }
    }

    suspend fun open(id: String) {
        if (editor != null || opening) return
        opening = true
        try {
            val scene = load(id, manageOpening = false) ?: return
            val saver = ProjectSaver(id, store, recovery, failed = { Main.post { android.widget.Toast.makeText(context, app.absentmotion.R.string.home_save_project_failed, android.widget.Toast.LENGTH_SHORT).show() } })
            editor = EditorState(id, scene, store, engine, settings, saver)
            CrashLogs.opened(scene)
            IosHost.editorChanged(true)
        } finally {
            opening = false
        }
    }

    suspend fun checkRecovery() {
        recovered = withContext(DiskThread.dispatcher) { runCatching { recovery.pending(store) }.getOrNull() }
    }

    fun answerRecovery(offer: app.absentmotion.library.RecoveryOffer, restore: Boolean) {
        recovered = null
        scope?.launch {
            val done = withContext(DiskThread.dispatcher) {
                runCatching { if (restore) recovery.restore(store, offer) else recovery.discard(store, offer) }
                    .onFailure { android.util.Log.e("AMStore", "cannot answer the recovery of ${offer.id}", it) }.isSuccess
            }
            projectsChanged++
            when {
                !done -> android.widget.Toast.makeText(context, context.getString(app.absentmotion.R.string.home_restore_edits_failed), android.widget.Toast.LENGTH_LONG).show()
                restore -> open(offer.id)
                else -> checkRecovery()
            }
        }
    }

    private val openLock = Mutex()
    var scope: kotlinx.coroutines.CoroutineScope? = null

    fun openLater(files: List<File>) { scope?.launch { openLock.withLock { openFiles(files) } } }

    suspend fun close() = closeLock.withLock {
        val state = editor ?: return@withLock
        state.playing = false
        PreviewCache.remove()
        state.commitTyping()
        state.endGesture()
        state.leaveGroups()
        val scene = state.scene
        withContext(Dispatchers.IO) { runCatching { state.saver.flush().get() } }
        if (state.saver.failing && !closeAnyway) {
            saveFailed = true
            return@withLock
        }
        closeAnyway = false
        try {
            state.saver.snapshot(scene)
            engine.audio?.release()
            val longSide = maxOf(scene.width, scene.height, 1)
            engine.stillPng(scene, state.timeMs, (256 * scene.width / longSide).coerceAtLeast(1), (256 * scene.height / longSide).coerceAtLeast(1), store.thumbnailFile(state.projectId))
        } finally {
            withContext(NonCancellable) { runCatching { engine.forgetMedia() } }
            editor = null
            projectsChanged++
            IosHost.editorChanged(false)
        }
    }
}

object IosHost {
    var onEditorChanged: ((Boolean) -> Unit)? = null
    var onAllowLandscapeChanged: (() -> Unit)? = null
    var native: IosNative? = null
    internal var state: IosAppState? = null
    private val waiting = ArrayList<File>()

    fun opened(paths: List<String>) = Main.post {
        val app = state
        val files = paths.map(::File)
        if (app == null) waiting += files else app.openLater(files)
    }

    internal fun takeWaiting(): List<File> = waiting.toList().also { waiting.clear() }

    var onChrome: ((Boolean) -> Unit)? = null

    fun useSystemBar(onPage: (Int) -> Unit) {
        IosSwitch.install()
        IosMenu.install()
        app.absentmotion.ui.editor.MusicLibrary.open = {
            IosPick.music { uris -> if (uris.isNotEmpty()) { app.absentmotion.ui.editor.MediaPicks.forgetTarget(); app.absentmotion.ui.editor.MediaPicks.addSounds(uris) } }
        }
    }

    fun galleryChanged() = Main.post {
        IosGallery.forget()
        android.content.ContentResolver.notifyLibraryChanged()
    }

    fun showPage(page: Int) = Main.post { app.absentmotion.ui.home.HomeChrome.page = page }

    fun startProject() = Main.post { app.absentmotion.ui.home.HomeChrome.newAsked = true }

    fun labels(): List<String> = listOf("home_tab_projects", "home_tab_community", "home_tab_templates", "home_tab_tools", "settings_help", "home_new_project").map { Strings.byName(it) ?: it }

    fun editorChanged(open: Boolean) = onEditorChanged?.invoke(open)
    fun allowLandscape(): Boolean = state?.settings?.allowLandscape
        ?: android.content.Desk.context.getSharedPreferences("settings", android.content.Context.MODE_PRIVATE).getBoolean("allowLandscape", false)
    fun exportTitle(): String = Strings.get(app.absentmotion.export.ExportRun.title)
    fun exportProgress(): Float = app.absentmotion.export.ExportRun.progress
    fun exportSucceeded(): Boolean = app.absentmotion.export.ExportRun.outcome == true
    fun cancelExport() = Main.post { app.absentmotion.export.ExportRun.cancel() }
    fun exportNotice(): String? = when (app.absentmotion.export.ExportRun.outcome) {
        null -> null
        true -> Strings.get(app.absentmotion.R.string.export_notify_done)
        false -> Strings.get(if (app.absentmotion.export.ExportRun.title == app.absentmotion.R.string.export_running_ai_smooth) app.absentmotion.R.string.ai_smooth_download_failed else app.absentmotion.R.string.export_notify_failed)
    }
    fun back(): Boolean = IosBack.back()
}

@Composable
fun IosApp(app: IosAppState) {
    val scope = rememberCoroutineScope()
    val allowLandscape = app.settings.allowLandscape
    LaunchedEffect(allowLandscape) {
        IosHost.onAllowLandscapeChanged?.invoke()
    }
    key(Strings.revision) {
        val first = app.firstRun?.let { remember(Strings.revision) { FirstRun.of(app.settings, null) } }
        ThemeFadeHost {
            UiFontHost(app.settings) {
                FollowSystemTheme(app.settings)
                val open = app.editor
                val homePress = remember(Am.PressHome) { PressIndication(Am.PressHome, soft = false) }
                val editorPress = remember(Am.PressEditor) { PressIndication(Am.PressEditor, soft = false) }
                val keys = remember { androidx.compose.ui.focus.FocusRequester() }
                LaunchedEffect(open) { runCatching { keys.requestFocus() } }
                BoxWithConstraints(Modifier.fillMaxSize().background(if (open == null) Am.HomeBg else Am.TopBar)
                    .onPreviewKeyEvent { event -> open?.let { IosKeys.handle(it, event) { scope.launch { app.close() } } } ?: false }
                    .focusRequester(keys).onFocusChanged { if (!it.hasFocus) scope.launch { runCatching { keys.requestFocus() } } }.focusable()) {
                    val config = remember(maxWidth, maxHeight) {
                        android.content.res.Configuration().apply {
                            screenWidthDp = maxWidth.value.toInt(); screenHeightDp = maxHeight.value.toInt()
                            smallestScreenWidthDp = minOf(screenWidthDp, screenHeightDp)
                        }
                    }
                    CompositionLocalProvider(
                        LocalConfiguration provides config,
                        LocalLayoutDirection provides if (Strings.rtl) LayoutDirection.Rtl else LayoutDirection.Ltr,
                        LocalIndication provides if (open == null) homePress else editorPress,
                        LocalWide provides tabletEditor(config.smallestScreenWidthDp, config.screenWidthDp),
                        LocalTablet provides app.isPad,
                    ) {
                        if (open == null && first != null) {
                            Onboarding(app.settings, first, { app.engine }, includeCheck = false) {
                                app.firstRun = null
                                if (app.whatsNew == null) app.whatsNew = WhatsNewNotes.pending(app.context, app.settings)
                            }
                        } else if (open == null) {
                            HomeScreen(
                                app.store, app.settings, onOpen = { id -> scope.launch { app.open(id) } },
                                onExport = { id -> scope.launch { app.exportFromList(id) } },
                                imported = app.imported, onImportShown = { app.imported = emptyList() },
                                onImportFile = { uri -> scope.launch { app.importFiles(listOf(uri)) } }, onHomeImport = app::importHomeFiles,
                                changes = app.projectsChanged, engine = { app.engine },
                                onImportLink = { if (!app.opening) app.projectLinkInput = "" },
                                onTemplate = app::openTemplate, onTemplateProject = { scene -> scope.launch { app.projectFromTemplate(scene) } },
                            )
                            app.editingTemplate?.let { id ->
                                NativeOverlayLayer {
                                    TemplateEditor(id, app.engine, app.settings, onClose = { app.editingTemplate = null }) { scene -> scope.launch { app.projectFromTemplate(scene) } }
                                }
                            }
                            app.exportingFromList?.let { scene -> ExportScreen(scene, 0, app.engine, app.settings, fromProjectList = true) { app.exportingFromList = null } }
                            val offer = app.recovered
                            if (offer != null && !app.opening) ClosedDialog(
                                null, offer.title, null,
                                onRestore = { app.answerRecovery(offer, true) },
                                onDiscard = { app.answerRecovery(offer, false) },
                                onClose = {},
                            )
                            val whatsNewReady = offer == null && !app.opening && app.editingTemplate == null && app.exportingFromList == null &&
                                app.imported.isEmpty() && app.projectLinkInput == null && app.importFailed == null && app.openFailed == null &&
                                app.addedEffects.idle && !HomeChrome.covered
                            if (whatsNewReady) {
                                app.whatsNew?.let { notes ->
                                    WhatsNewDialog(notes) {
                                        app.whatsNew = null
                                        WhatsNewNotes.seen(app.context, app.settings)
                                    }
                                }
                            }
                        } else {
                            Box(Modifier.fillMaxSize()) {
                                key(open) { Ltr { EditorScreen(open, onExit = { scope.launch { app.close() } }) } }
                                if (open.exportOpen) ExportScreen(open.exportScene, open.exportFrame, app.engine, app.settings, fromProjectList = false, group = open.inGroup) { open.exportOpen = false }
                            }
                        }
                        if (app.opening && !app.addedEffects.handlingProject) NativeOverlayLayer { OpeningOverlay { } }
                        AddedEffectDialogs(app.addedEffects, showImport = first == null)
                        app.projectLinkInput?.let { input ->
                            key(input) {
                                ProjectLinkDialog(
                                    onDismiss = { app.projectLinkInput = null },
                                    initialValue = input,
                                    onOpen = { id, template -> if (template) app.openTemplate(id) else scope.launch { app.open(id) } },
                                ) { uri, alightShare ->
                                    app.importFiles(listOf(uri), asProjects = alightShare, fromLink = true).firstOrNull()?.id
                                }
                            }
                        }
                        ToolHost()
                        TutorialHost(
                            open, app.store, app.settings,
                            homeFree = open == null && first == null && !app.opening && app.editingTemplate == null && app.exportingFromList == null &&
                                app.imported.isEmpty() && app.projectLinkInput == null && app.importFailed == null && app.openFailed == null && app.recovered == null && app.whatsNew == null,
                            onOpen = { id -> scope.launch { app.open(id) } }, onCloseEditor = { scope.launch { app.close() } }, onChanged = { app.projectsChanged++ },
                        )
                        if (first == null && app.whatsNew == null) IosUpdateAlert(app.settings)
                        IosToast(Modifier.align(androidx.compose.ui.Alignment.BottomCenter).padding(bottom = if (open == null) 120.dp else 48.dp))
                        app.importFailed?.let { reason ->
                            AppDialog(
                                onDismissRequest = { app.importFailed = null },
                                confirmButton = { DialogPill(androidx.compose.ui.res.stringResource(R.string.ok)) { app.importFailed = null } },
                                text = { androidx.compose.material3.Text(reason, color = Am.HomeInk) },
                            )
                        }
                        app.openFailed?.let { OpenFailedDialog(null, null) { app.openFailed = null } }
                        if (app.saveFailed && open != null) AppDialog(
                            onDismissRequest = { app.saveFailed = false },
                            text = { androidx.compose.material3.Text(androidx.compose.ui.res.stringResource(R.string.home_close_save_failed)) },
                            confirmButton = { DialogPill(androidx.compose.ui.res.stringResource(R.string.home_save_failed_retry)) { app.saveFailed = false; scope.launch { app.close() } } },
                            dismissButton = { DialogPill(androidx.compose.ui.res.stringResource(R.string.home_save_failed_leave), primary = false, editor = true) { app.saveFailed = false; app.closeAnyway = true; scope.launch { app.close() } } },
                            containerColor = Am.Field, textContentColor = Am.OnDark,
                        )
                    }
                }
            }
        }
    }
    LaunchedEffect(Unit) {
        app.scope = scope
        app.installPicks()
        IosHooks.start(app, scope)
        IosHost.takeWaiting().takeIf { it.isNotEmpty() }?.let(app::openLater)
        app.checkRecovery()
    }
    LaunchedEffect(app.firstRun) {
        if (app.firstRun == null) IosSamples.install(app.store, app.context) { app.projectsChanged++ }
    }
    val editing = app.editor
    LaunchedEffect(Unit) {
        androidx.compose.runtime.snapshotFlow {
            app.editor != null || app.opening || app.exportingFromList != null || app.importFailed != null || app.openFailed != null || app.recovered != null || HomeChrome.covered || app.firstRun != null
        }.collect { hidden -> IosHost.onChrome?.invoke(!hidden) }
    }
    LaunchedEffect(editing) {
        val state = editing ?: return@LaunchedEffect
        while (true) {
            androidx.compose.runtime.snapshotFlow { MediaPicks.waiting }.first { it > 0 }
            MediaPicks.deliver(state, app.context)
        }
    }
}

private fun Throwable.causes(): String {
    platform.Foundation.NSLog(("AMError " + generateSequence(this) { it.cause }.take(8).joinToString(" <- ") { it.toString() }).replace("%", "%%"))
    stackTraceToString().lines().filter { "kfun:" in it }.map { it.substringAfter("kfun:").substringBefore(" + ") }.chunked(6).forEach { platform.Foundation.NSLog(("AMTrace " + it.joinToString(" | ")).replace("%", "%%")) }
    return ""
}

@OptIn(kotlin.experimental.ExperimentalNativeApi::class)
fun MainViewController(): UIViewController {
    setUnhandledExceptionHook { error ->
        platform.Foundation.NSLog(("AMCrash " + error.causes()).replace("%", "%%"))
        runCatching {
            val trace = error.stackTraceToString()
            app.absentmotion.library.writeCrash(
                File(android.content.Desk.context.filesDir, "crashlogs"), System.currentTimeMillis(), app.absentmotion.library.crashReason(error, CrashLogs.doing),
                "AbsentMotion\nKind: Kotlin exception\nDoing: ${CrashLogs.doing}", "${app.absentmotion.library.errorLines(trace)}\n\n${trace.take(64 * 1024)}",
            )
        }
        terminateWithUnhandledException(error)
    }
    app.absentmotion.model.Scene.platform = "ios"
    val app = try {
        IosAppState().also { IosHost.state = it }
    } catch (e: Throwable) {
        platform.Foundation.NSLog(("AMStart " + e.causes()).replace("%", "%%"))
        throw e
    }
    platform.Foundation.NSNotificationCenter.defaultCenter.addObserverForName(platform.UIKit.UIApplicationDidReceiveMemoryWarningNotification, null, platform.Foundation.NSOperationQueue.mainQueue) { _ -> app.freeMemory() }
    platform.Foundation.NSNotificationCenter.defaultCenter.addObserverForName(platform.UIKit.UIApplicationDidEnterBackgroundNotification, null, platform.Foundation.NSOperationQueue.mainQueue) { _ ->
        app.editor?.let { it.playing = false; app.engine.audio?.stop() }
    }
    return ComposeUIViewController(configure = { onFocusBehavior = androidx.compose.ui.uikit.OnFocusBehavior.DoNothing }) {
        DeskTyping.Track { IosApp(app) }
    }
}

@Composable
private fun IosToast(modifier: Modifier) {
    val toast = android.widget.Toast.current.value ?: return
    LaunchedEffect(toast) {
        kotlinx.coroutines.delay(if (toast.duration == android.widget.Toast.LENGTH_LONG) 3500 else 2000)
        android.widget.Toast.done(toast)
    }
    app.absentmotion.ui.home.ToastPill(toast.text.toString(), modifier)
}
