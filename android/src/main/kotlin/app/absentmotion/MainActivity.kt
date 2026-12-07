package app.absentmotion

import app.absentmotion.ui.editor.editorDrop
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import app.absentmotion.platform.SystemBars
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import app.absentmotion.media.dropThumbnails
import app.absentmotion.ui.editor.LocalWide
import app.absentmotion.ui.editor.dropShapeIcons
import app.absentmotion.ui.editor.dropVideoThumbnails
import app.absentmotion.ui.editor.distrustVideoThumbnails
import app.absentmotion.ui.editor.recheckVideoThumbnails
import app.absentmotion.ui.editor.isTablet
import app.absentmotion.ui.editor.tabletEditor
import app.absentmotion.ui.editor.LocalTablet
import androidx.compose.ui.unit.Density
import androidx.compose.ui.graphics.toArgb
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import app.absentmotion.compat.EffectMigration
import app.absentmotion.compat.oldAlightImport
import app.absentmotion.compat.withReimportTipShown
import app.absentmotion.effects.readAddedEffectUri
import app.absentmotion.editor.EditorState
import app.absentmotion.editor.MultiSelect
import app.absentmotion.engine.EngineThread
import app.absentmotion.library.AppSettings
import app.absentmotion.library.DiskThread
import app.absentmotion.library.ProjectSaver
import app.absentmotion.library.ProjectVersions
import app.absentmotion.library.Recovery
import app.absentmotion.library.RecoveryHandler
import app.absentmotion.library.RecoveryOffer
import app.absentmotion.library.ImportFailed
import app.absentmotion.library.HomeImportBatch
import app.absentmotion.library.ProjectLinkImportFailure
import app.absentmotion.library.stoppableImport
import app.absentmotion.library.ImportReport
import app.absentmotion.library.Importer
import app.absentmotion.library.MediaKeeper
import app.absentmotion.library.MediaRelink
import app.absentmotion.library.ProjectStore
import app.absentmotion.library.TemplateStore
import app.absentmotion.model.Layer
import app.absentmotion.model.XmlNode
import app.absentmotion.model.formatFloats
import app.absentmotion.model.fontNames
import app.absentmotion.fonts.FontName
import kotlinx.coroutines.job
import app.absentmotion.ui.home.EmbedRequest
import app.absentmotion.ui.home.TemplateEditor
import app.absentmotion.model.Scene
import app.absentmotion.model.withCopiedLayerIds
import app.absentmotion.model.ShapeCatalog
import app.absentmotion.ui.editor.effects.AddedEffectDialogs
import app.absentmotion.ui.editor.effects.AddedEffectImport
import app.absentmotion.ui.editor.EditorScreen
import app.absentmotion.ui.export.ExportScreen
import app.absentmotion.ui.home.HomeScreen
import app.absentmotion.ui.home.LowMemoryNotice
import app.absentmotion.i18n.Ltr
import app.absentmotion.i18n.UiText
import app.absentmotion.i18n.inAppLanguage
import app.absentmotion.ui.onboarding.FirstRun
import app.absentmotion.ui.onboarding.Onboarding
import app.absentmotion.ui.home.OpenFailedDialog
import app.absentmotion.ui.home.OpeningOverlay
import app.absentmotion.ui.home.ClosedDialog
import app.absentmotion.ui.home.OutdatedHint
import app.absentmotion.ui.home.outdatedNow
import app.absentmotion.library.CrashEntry
import app.absentmotion.library.CrashLogs
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.absentmotion.ui.home.UnsupportedPhone
import app.absentmotion.ui.home.UpdateAskDialog
import app.absentmotion.ui.home.UpdateDialog
import app.absentmotion.ui.home.UpdateService
import app.absentmotion.ui.home.Updater
import app.absentmotion.ui.home.Updates
import app.absentmotion.ui.home.autoBackupIfDue
import app.absentmotion.ui.home.VersionHistory
import app.absentmotion.ui.theme.PressIndication
import app.absentmotion.ui.theme.enterFade
import app.absentmotion.ui.tutorial.Tutorial
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import app.absentmotion.ui.editor.MediaPicks
import app.absentmotion.ui.theme.Am
import app.absentmotion.ui.theme.enterZoom
import app.absentmotion.ui.home.DialogPill
import app.absentmotion.ui.home.HomeProjectFileTypes

private data class ThumbnailStamp(
    val timeMs: Int,
    val revisionModified: Long,
    val revisionSize: Long,
    val thumbnailModified: Long,
    val thumbnailSize: Long,
)

class MainActivity : ComponentActivity() {
    private val visualPicker = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) MediaPicks.addPictures(listOf(uri))
    }
    private val filePicker = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenMultipleDocuments()) { MediaPicks.addPictures(it) }
    private val soundPicker = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenMultipleDocuments()) { MediaPicks.addSounds(it) }
    private val treePicker = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) app.absentmotion.platform.LinkedMediaTrees.picked(applicationContext, uri)
    }
    private val projectPicker = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenMultipleDocuments()) { if (it.isNotEmpty()) importUris(it) }
    internal lateinit var store: ProjectStore
    internal lateinit var settings: AppSettings
    private lateinit var templates: TemplateStore
    private val engineDelegate = lazy {
        EngineThread(background = Am.PreviewBg.toArgb(), context = applicationContext) { settings.openGl }.also { engine ->
            lifecycleScope.launch {
                val fonts = engine.fonts ?: return@launch
                fonts.revision.collect { settings.uiFont?.takeIf { FontName.parse(it).source == "imported" && fonts.localFile(it) == null }?.let { settings.uiFont = null } }
            }
        }
    }
    internal val engine by engineDelegate
    private val engineStarted: Boolean get() = engineDelegate.isInitialized()
    private val addedEffects by lazy { AddedEffectImport(applicationContext) { engine } }
    private var addedEffectsOnHome by mutableStateOf(false)
    internal var editor by mutableStateOf<EditorState?>(null)
    private var crashSaver: RecoveryHandler? = null
        private set
    private var closingEditor = false
    private val thumbnailStamps = java.util.concurrent.ConcurrentHashMap<String, ThumbnailStamp>()
    private var cameFromEditor = false
    private var exportingFromList by mutableStateOf<Scene?>(null)
    private var imported by mutableStateOf<List<ImportReport>>(emptyList())
    private var sharedMedia by mutableStateOf<List<SharedMedia>>(emptyList())
    private var editingTemplate by mutableStateOf<String?>(null)
    private var firstRun by mutableStateOf<FirstRun?>(null)
    private var whatsNew by mutableStateOf<app.absentmotion.ui.home.WhatsNew?>(null)
    private var chooseLinkApp by mutableStateOf<java.net.URI?>(null)
    private var openAlightJob: kotlinx.coroutines.Job? = null
    private var projectLinkInput by mutableStateOf<String?>(null)
    private var opening by mutableStateOf(false)
    private var openingProject by mutableStateOf(false)
    private var openFailed by mutableStateOf<String?>(null)
    private var openJob: kotlinx.coroutines.Job? = null
    private var closeAnyway = false
    private var saveFailed by mutableStateOf(false)
    private var historyFor by mutableStateOf<Triple<String, String, Boolean>?>(null)
    private var projectsChanged by mutableIntStateOf(0)
    private lateinit var recovery: Recovery
    private var recovered by mutableStateOf<RecoveryOffer?>(null)
    private var crashed by mutableStateOf<CrashEntry?>(null)
    private var importFailed by mutableStateOf<String?>(null)
    private var engineProblem by mutableStateOf<String?>(null)
    private var problemShown by mutableStateOf(false)
    private var elementNav: ((String) -> Unit)? = null
    private var effectLanguage = ""
    internal var memoryLow: () -> Boolean = { false }
    private var deskNewTick by mutableIntStateOf(0)
    private var deskSheet by mutableStateOf<DeskSheet?>(null)
    private val deskMenu = object : app.absentmotion.desk.DeskMenuHost {
        override val context: Context get() = this@MainActivity
        override val editor: EditorState? get() = this@MainActivity.editor
        override val canStartProject: Boolean get() = editor == null && editingTemplate == null && exportingFromList == null && deskSheet == null && app.absentmotion.ui.home.DeskModals.open == 0
        override val canImportLink: Boolean get() = canStartProject && !opening && !openingProject && projectLinkInput == null
        override val linkedFolders: List<Pair<String, () -> Unit>> get() = app.absentmotion.platform.LinkedMediaTrees.saved(this@MainActivity).map { raw ->
            val tree = Uri.parse(raw)
            (app.absentmotion.platform.LinkedMediaTrees.folderName(tree) ?: raw) to { app.absentmotion.platform.LinkedMediaTrees.unlinkFor(tree) }
        }
        override fun newProject() { deskNewTick++ }
        override fun openSettings() { deskSheet = DeskSheet.Settings }
        override fun importMedia() = MediaPicks.openFiles()
        override fun importProjects() = projectPicker.launch(HomeProjectFileTypes)
        override fun importLink() { projectLinkInput = "" }
        override fun closeProject() = closeEditor()
        override fun openHelp() { deskSheet = DeskSheet.Help }
        override fun openShortcuts() { deskSheet = DeskSheet.Shortcuts }
        override fun openAbout() { deskSheet = DeskSheet.About }
        override fun openCrashLogs() { deskSheet = DeskSheet.CrashLogs }
    }
    private val deskBurger: @androidx.compose.runtime.Composable () -> Unit = {
        app.absentmotion.desk.DeskBurger(Am.TopBar.luminance() > 0.5f) { app.absentmotion.desk.deskMenus(deskMenu) }
    }
    internal var afterImport: () -> Unit = {}

    override fun attachBaseContext(newBase: Context) = super.attachBaseContext(newBase.inAppLanguage())

    override fun onCreate(savedInstanceState: Bundle?) {
        val started = SystemClock.elapsedRealtime()
        SystemBars.screen(this, !app.absentmotion.platform.systemDark(this))
        super.onCreate(savedInstanceState)
        if (android.os.Build.VERSION.SDK_INT < 28) window.setSoftInputMode(window.attributes.softInputMode or android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN)
        app.absentmotion.i18n.keepLegacyLanguage(this)
        app.absentmotion.i18n.AppText.install(this)
        app.absentmotion.platform.MobileData.install(this)
        app.absentmotion.desk.ShortcutPlatform.prefs = getSharedPreferences("desk", MODE_PRIVATE)
        app.absentmotion.desk.DeskShortcuts.reload()
        app.absentmotion.media.MediaBackend.ffampReaders = app.absentmotion.ffamp.FfampMedia
        android.util.Log.i("AMMedia", "Media reader: ${if (app.absentmotion.media.MediaReader.ffamp(this)) "FFamp" else "Standard"}")
        effectLanguage = app.absentmotion.i18n.currentLanguage(this).tag
        app.absentmotion.platform.Peripherals.refresh(this)
        getSystemService(android.hardware.input.InputManager::class.java)?.registerInputDeviceListener(devices, null)
        followScreenSize(resources.configuration)
        store = ProjectStore(this)
        app.absentmotion.ui.theme.Themes.device = app.absentmotion.ui.theme.Themes.deviceFor(false, resources.configuration.smallestScreenWidthDp)
        settings = AppSettings(this)
        if (BuildConfig.DEBUG) app.absentmotion.platform.DeskDetect.forced = intent.getBooleanExtra("desklayout", false)
        app.absentmotion.platform.DeskDetect.refresh(this)
        templates = TemplateStore(this)
        recovery = Recovery(File(filesDir, "recovery"))
        CrashLogs.install(this)
        app.absentmotion.library.StallWatch.start(this)
        CrashLogs.project = { editor?.project }
        crashSaver = RecoveryHandler.install(recovery) { editor?.let { it.projectId to it.project } }
        val reopen = savedInstanceState?.getString(OPEN_PROJECT)
        lifecycleScope.launch {
            val (offer, crash) = withContext(DiskThread.dispatcher) { runCatching { recovery.pending(store) }.getOrNull() to runCatching { CrashLogs.collect(applicationContext) }.getOrNull() }
            crashed = crash
            recovered = offer
            if (reopen != null && offer?.id != reopen && editor == null && !opening && !openingProject) {
                openingProject = true
                openJob = lifecycleScope.launch {
                    try {
                        val state = openNow(reopen) ?: return@launch
                        state.frame = savedInstanceState.getInt(OPEN_FRAME).coerceIn(0, state.scene.lastFrame)
                        if (savedInstanceState.containsKey(OPEN_LAYER)) state.selectedId = savedInstanceState.getLong(OPEN_LAYER)
                        if (state.selected == null) state.selectedId = null
                    } finally { openingProject = false }
                }
            }
        }
        lifecycleScope.launch {
            kotlinx.coroutines.delay(15_000)
            while (editor != null || opening || editingTemplate != null || exportingFromList != null || firstRun != null || !lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) kotlinx.coroutines.delay(30_000)
            autoBackupIfDue(applicationContext, settings)
            app.absentmotion.library.sweepStorageDaily(applicationContext)
        }
        lifecycleScope.launch(Dispatchers.IO) { ShapeCatalog.load(applicationContext) }
        lifecycleScope.launch(Dispatchers.IO) { app.absentmotion.ai.AiDevice.recover(applicationContext) }
        lifecycleScope.launch(Dispatchers.IO) {
            runCatching { app.absentmotion.export.MediaStoreExport(applicationContext).discardAbandoned() }
            runCatching { app.absentmotion.platform.keepFolderGrants(applicationContext) }
            runCatching { app.absentmotion.library.sweepStaleTemps(filesDir, cacheDir) }
            runCatching { app.absentmotion.ai.AiModel.dropReplaced(applicationContext) }
        }
        val openElement: (String) -> Unit = { id ->
            editor?.let { it.playing = false; it.commitTyping(); it.endGesture(); it.saver.snapshot(it.project) }
            MultiSelect.clear()
            open(id)
        }
        elementNav = openElement
        app.absentmotion.editor.ElementNav.open = openElement
        MediaPicks.install(
            this,
            { visualPicker.launch(androidx.activity.result.PickVisualMediaRequest(androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia.ImageAndVideo)) },
            { filePicker.launch(arrayOf("image/*", "video/*", "audio/*")) },
            { soundPicker.launch(arrayOf("audio/*", "application/ogg", "application/x-flac")) },
        ) { editor?.projectId }
        app.absentmotion.platform.LinkedMediaTrees.install(this, applicationContext) { treePicker.launch(null) }
        app.absentmotion.media.MediaLibrarySource.linkedMedia = app.absentmotion.platform.LinkedMediaTrees::listVisual
        lifecycleScope.launch {
            androidx.compose.runtime.snapshotFlow { editor }.collectLatest { state ->
                if (state == null) return@collectLatest
                while (true) {
                    androidx.compose.runtime.snapshotFlow { MediaPicks.waiting }.first { it > 0 }
                    MediaPicks.deliver(state, applicationContext)
                }
            }
        }
        watchMemory()
        TestHooks.start(this)
        app.absentmotion.ui.home.DeviceSend.importer = { file -> importProjectFiles(listOf(Uri.fromFile(file)), quiet = true) }
        app.absentmotion.ui.home.DeviceSend.opener = ::open
        app.absentmotion.ui.home.DeviceSend.changed = { projectsChanged++ }
        lifecycleScope.launch { androidx.compose.runtime.snapshotFlow { settings.openGl }.drop(1).collect { if (engineStarted) engine.restart() } }
        Updater.calm = ::updateCalm
        Updater.atLaunch(applicationContext, open = intent.action == UpdateService.OpenUpdate)
        firstRun = FirstRun.of(settings, TestHooks.onboarding(intent).takeIf { savedInstanceState == null })
        whatsNew = app.absentmotion.ui.home.WhatsNewNotes.pending(this, settings)
        window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Am.HomeBg.toArgb()))
        importShared()
        receiveAlightLink(intent)
        setContent {
            app.absentmotion.ui.theme.ThemeFadeHost { app.absentmotion.ui.theme.UiFontHost(settings) {
            app.absentmotion.ui.theme.FollowSystemTheme(settings)
            val open = editor
            val light = if ((open == null || open.toolOpen != 0) && editingTemplate == null) Am.homeIsLight else Am.editorIsLight
            val homeBg = Am.HomeBg
            LaunchedEffect(homeBg) { window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(homeBg.toArgb())) }
            LaunchedEffect(light) { SystemBars.screen(this@MainActivity, light) }
            val density = LocalDensity.current.density
            val fontScale = LocalDensity.current.fontScale
            val dense = remember(density, fontScale) { Density(density, fontScale.coerceAtMost(EDITOR_FONT_LIMIT)) }
            val softPress = isTablet(androidx.compose.ui.platform.LocalConfiguration.current.smallestScreenWidthDp)
            val editorPress = remember(Am.PressEditor, softPress) { PressIndication(Am.PressEditor, soft = softPress) }
            val homePress = remember(Am.PressHome, softPress) { PressIndication(Am.PressHome, soft = softPress) }
            val systemHaptics = androidx.compose.ui.platform.LocalHapticFeedback.current
            val haptics = remember(systemHaptics) { app.absentmotion.platform.AppHaptics(applicationContext, systemHaptics) { settings.vibration } }
            CompositionLocalProvider(androidx.compose.ui.platform.LocalHapticFeedback provides haptics, LocalIndication provides if (open == null) homePress else editorPress, LocalDensity provides remember(density, fontScale) { Density(density, fontScale.coerceAtMost(UI_FONT_LIMIT)) }) {
                val first = firstRun
                val outdated = outdatedNow(settings)
                val screen = when {
                    open != null -> "editing a project"
                    first != null -> "first start"
                    editingTemplate != null -> "editing a template"
                    else -> "home"
                }
                LaunchedEffect(screen) { CrashLogs.onScreen(screen) }
                if (open == null && first != null) {
                    Onboarding(settings, first, { engine }) { firstRun = null; app.absentmotion.ui.tutorial.Tutorial.firstRunFinished(settings) }
                } else {
                    Box(Modifier.fillMaxSize()) {
                        if (open == null || cameFromEditor) {
                            LaunchedEffect(settings.autoUpdateCheck) { if (settings.autoUpdateCheck) Updates.atStart(applicationContext, settings) }
                            val returning = remember { cameFromEditor }
                            Box(Modifier.fillMaxSize().then(if (returning) Modifier.enterFade() else Modifier)) {
                                val config = LocalConfiguration.current
                                CompositionLocalProvider(LocalWide provides tabletEditor(config.smallestScreenWidthDp, config.screenWidthDp), LocalTablet provides isTablet(config.smallestScreenWidthDp)) {
                                    if (app.absentmotion.ui.adaptive.deskLayout) Column(Modifier.fillMaxSize().background(Am.HomeBg).windowInsetsPadding(WindowInsets.safeDrawing)) {
                                        DeskMenuRow(Am.HomeBg) { app.absentmotion.desk.DeskBurger(Am.HomeBg.luminance() > 0.5f) { app.absentmotion.desk.deskMenus(deskMenu) } }
                                        Box(Modifier.fillMaxWidth().weight(1f)) {
                                            app.absentmotion.desk.DeskTyping.Track {
                                                app.absentmotion.ui.home.DeskHome(
                                                    store, settings, onOpen = ::open, onExport = ::exportFromList,
                                                    imported = if (projectLinkInput == null) imported else emptyList(), onImportShown = { imported = emptyList() },
                                                    onImportFiles = { importUris(it) }, onHomeImport = ::importHomeFiles,
                                                    onTemplate = ::openTemplate, onTemplateProject = ::projectFromTemplate,
                                                    onHistory = { historyFor = Triple(it.id, it.title, it.damaged) }, onSettings = deskMenu::openSettings, changes = projectsChanged,
                                                    newTick = deskNewTick, onCollect = ::collectMedia, engine = { engine },
                                                    onImportLink = { if (!opening && !openingProject) projectLinkInput = "" },
                                                    dropEnabled = projectLinkInput == null && editingTemplate == null && exportingFromList == null && !opening && deskSheet == null,
                                                )
                                            }
                                        }
                                    } else HomeScreen(
                                        store, settings, onOpen = ::open, onExport = ::exportFromList,
                                        imported = if (projectLinkInput == null) imported else emptyList(), onImportShown = { imported = emptyList() },
                                        onImportFile = { importUris(listOf(it)) }, onHomeImport = ::importHomeFiles,
                                        onTemplate = ::openTemplate, onTemplateProject = ::projectFromTemplate,
                                        onHistory = { historyFor = Triple(it.id, it.title, it.damaged) }, onCollect = ::collectMedia, changes = projectsChanged, engine = { engine },
                                        onImportLink = { if (!opening && !openingProject) projectLinkInput = "" },
                                        dropEnabled = projectLinkInput == null && editingTemplate == null && exportingFromList == null && !opening,
                                    )
                                }
                                editingTemplate?.let { id ->
                                    CompositionLocalProvider(LocalDensity provides dense) { TemplateEditor(id, engine, settings, onClose = { editingTemplate = null }, onContinue = ::projectFromTemplate) }
                                }
                                exportingFromList?.let { ExportScreen(it, 0, engine, settings, fromProjectList = true, outdated) { exportingFromList = null } }
                                app.absentmotion.ui.export.PresetSharing.preset?.let { app.absentmotion.ui.export.PresetShareScreen(it, engine, settings) { app.absentmotion.ui.export.PresetSharing.preset = null } }
                                LowMemoryNotice()
                            }
                        }
                        if (open != null) {
                            Box(Modifier.fillMaxSize().enterZoom().editorDrop(open)) {
                                val embed = EmbedRequest.templateId
                                if (embed != null) CompositionLocalProvider(LocalDensity provides dense) { TemplateEditor(embed, engine, settings, onClose = { endEmbed(open) }) { scene -> embedTemplate(open, scene) } }
                                else {
                                    val screen = LocalConfiguration.current
                                    CompositionLocalProvider(LocalWide provides tabletEditor(screen.smallestScreenWidthDp, screen.screenWidthDp), LocalTablet provides isTablet(screen.smallestScreenWidthDp), app.absentmotion.ui.editor.panels.LocalVibration provides settings.vibration, LocalDensity provides dense) {
                                        key(open) { Ltr { app.absentmotion.desk.DeskTyping.Track { CompositionLocalProvider(app.absentmotion.ui.home.LocalImportLink provides { if (!opening && !openingProject) projectLinkInput = "" }, app.absentmotion.desk.LocalDeskMenu provides deskBurger) { EditorScreen(open, onExit = ::closeEditor) } } } }
                                    }
                                }
                                if (open.exportOpen) ExportScreen(open.project, open.exportFrame, engine, settings, fromProjectList = false, outdated) { open.exportOpen = false }
                            }
                        }
                    }
                }
                if ((opening || openingProject) && !addedEffects.handlingProject) OpeningOverlay { openJob?.cancel() }
                AddedEffectDialogs(addedEffects, showImport = first == null && (!addedEffectsOnHome || open == null))
                chooseLinkApp?.let { link ->
                    AlertDialog(
                        onDismissRequest = { chooseLinkApp = null },
                        title = { Text(stringResource(R.string.project_link_open_with), color = Am.Navy) },
                        text = {
                            androidx.compose.foundation.layout.Column(verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp)) {
                                DialogPill(applicationInfo.loadLabel(packageManager).toString(), Modifier.fillMaxWidth()) { chooseLinkApp = null; projectLinkInput = link.toString() }
                                DialogPill("Alight Motion", Modifier.fillMaxWidth()) { chooseLinkApp = null; openInAlight(link) }
                            }
                        },
                        confirmButton = { DialogPill(stringResource(R.string.cancel), primary = false) { chooseLinkApp = null } },
                        containerColor = Am.Card,
                    )
                }
                projectLinkInput?.let { input ->
                    androidx.compose.runtime.key(input) {
                        app.absentmotion.ui.home.ProjectLinkDialog({ projectLinkInput = null }, input) { uri, alightShare ->
                            importProjectFiles(listOf(uri), asProjects = alightShare, fromLink = true)
                        }
                    }
                }
                app.absentmotion.ui.home.MobileDataDialog()
                app.absentmotion.ui.home.DeviceSendHost()
                app.absentmotion.ui.home.ToolHost()
                LaunchedEffect(editor) { if (editor != null) deskSheet = null }
                deskSheet?.let { sheet -> DeskSheetHost(sheet) { deskSheet = null } }
                engineProblem?.takeIf { problemShown }?.let { UnsupportedPhone(it) { problemShown = false } }
                openFailed?.let { id -> OpenFailedDialog({ openFailed = null; historyFor = Triple(id, "", false) }, outdated) { openFailed = null } }
                importFailed?.let { reason ->
                    AlertDialog(
                        onDismissRequest = { importFailed = null },
                        text = {
                            Column {
                                Text(stringResource(R.string.home_import_failed, reason), color = Am.Navy)
                                OutdatedHint(outdated, Modifier.padding(top = 8.dp))
                            }
                        },
                        confirmButton = { DialogPill(stringResource(R.string.ok)) { importFailed = null } },
                        containerColor = Am.Card,
                    )
                }
                if (saveFailed && open != null) AlertDialog(
                    onDismissRequest = { saveFailed = false },
                    text = { Text(stringResource(R.string.home_close_save_failed)) },
                    confirmButton = { DialogPill(stringResource(R.string.home_save_failed_retry)) { saveFailed = false; closeEditor() } },
                    dismissButton = { DialogPill(stringResource(R.string.home_save_failed_leave), primary = false, editor = true) { saveFailed = false; closeAnyway = true; closeEditor() } },
                    containerColor = Am.Field, textContentColor = Am.OnDark,
                )
                if (open?.historyOpen == true) VersionHistory(store, open.projectId, open.project.title, engine, onRestore = { restoreVersion(open.projectId, it) }, editor = true) { open.historyOpen = false }
                historyFor?.let { (id, title, damaged) ->
                    VersionHistory(store, id, title, engine, onRestore = { restoreVersion(id, it) }, onDelete = if (damaged) { { deleteDamaged(id) } } else null) { historyFor = null }
                }
                val offer = recovered
                val homeFree = open == null && first == null && !opening && editingTemplate == null && exportingFromList == null && app.absentmotion.ui.export.PresetSharing.preset == null && offer == null && crashed == null && !problemShown && imported.isEmpty() && whatsNew == null
                if (Updater.fromNotification && !Updater.hidden && Updater.busy) UpdateDialog()
                else if (problemShown) Unit
                else if (open == null && !opening && (offer != null || crashed != null)) ClosedDialog(
                    crashed, offer?.title, outdated,
                    onRestore = { seenCrash(outdated != null); offer?.let { answerRecovery(it, true) } },
                    onDiscard = { seenCrash(outdated != null); offer?.let { answerRecovery(it, false) } },
                    onClose = { seenCrash(outdated != null) },
                ) else if (open == null && first == null && !opening && editingTemplate == null && exportingFromList == null && app.absentmotion.ui.export.PresetSharing.preset == null) {
                    val notes = whatsNew
                    if (notes != null) app.absentmotion.ui.home.WhatsNewDialog(notes) { whatsNew = null; app.absentmotion.ui.home.WhatsNewNotes.seen(this, settings) }
                    else if (homeFree && !openingProject && openFailed == null && importFailed == null && historyFor == null && sharedMedia.isNotEmpty()) {
                        if (Tutorial.running || Tutorial.offerDismissed || settings.tutorialAsk != Tutorial.ASK) {
                            SharedMediaDialog(sharedMedia, store, projectsChanged, { openShared(null) }, ::openShared) { sharedMedia = emptyList() }
                        }
                    } else if (settings.updatesAsked) { UpdateDialog(); app.absentmotion.ui.home.PackUpdateAlert(settings, if (engineStarted) ({ engine }) else null) } else UpdateAskDialog(settings)
                }
                app.absentmotion.ui.tutorial.TutorialHost(
                    open, store, settings,
                    homeFree = homeFree,
                    onOpen = ::open, onCloseEditor = ::closeEditor, onChanged = { projectsChanged++ },
                )
            }
        } }
        }
        Log.i("AMStart", "onCreate took ${SystemClock.elapsedRealtime() - started} ms")
        androidx.core.view.OneShotPreDrawListener.add(window.decorView) { Log.i("AMStart", "first frame after ${SystemClock.elapsedRealtime() - started} ms") }
    }



    private fun openTemplate(id: String) {
        if (opening || openingProject) return
        openingProject = true
        openJob = lifecycleScope.launch { try { if (engineWorks()) editingTemplate = id } finally { openingProject = false } }
    }

    @androidx.compose.runtime.Composable
    private fun DeskSheetHost(sheet: DeskSheet, onClose: () -> Unit) {
        when (sheet) {
            DeskSheet.Settings -> app.absentmotion.ui.home.SettingsPage(settings, onRestored = { projectsChanged++ }, onClose = onClose)
            DeskSheet.Help -> app.absentmotion.ui.home.HelpScreen(onClose = onClose)
            DeskSheet.Shortcuts -> app.absentmotion.ui.home.HelpScreen("keyboard-shortcuts.html", onClose = onClose)
            DeskSheet.About -> app.absentmotion.ui.home.AboutScreen(settings, onClose)
            DeskSheet.CrashLogs -> app.absentmotion.ui.home.CrashLogsScreen(onClose)
        }
    }

    private fun updateCalm() = updateVisible() && editor == null && !closingEditor && !opening && !openingProject &&
        editingTemplate == null && exportingFromList == null && app.absentmotion.ui.export.PresetSharing.preset == null && firstRun == null && recovered == null && crashed == null && !problemShown && whatsNew == null &&
        settings.updatesAsked && !app.absentmotion.export.ExportRun.running

    private fun updateVisible() = lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)

    private fun receiveAlightLink(intent: Intent) {
        val text = when (intent.action) {
            Intent.ACTION_VIEW -> intent.dataString
            Intent.ACTION_SEND -> runCatching { intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString() }.getOrNull()
            else -> null
        } ?: return
        val link = app.absentmotion.library.externalAlightLink(text) ?: return
        openAlightJob?.cancel()
        val offerChoice = intent.action == Intent.ACTION_VIEW &&
            runCatching { packageManager.getApplicationInfo(AlightPackage, 0).enabled }.getOrDefault(false)
        if (offerChoice) {
            projectLinkInput = null
            chooseLinkApp = link
        } else {
            chooseLinkApp = null
            projectLinkInput = link.toString()
        }
    }

    private fun openInAlight(link: java.net.URI) {
        openAlightJob = lifecycleScope.launch {
            val http = app.absentmotion.library.projectFileHttp(link)
            try {
                val share = kotlinx.coroutines.runInterruptible(Dispatchers.IO) {
                    app.absentmotion.library.resolveAlightPage(link, http)
                }
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(share.toString())).setPackage(AlightPackage))
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: app.absentmotion.platform.MobileDataRefused) {
                importFailed = getString(R.string.mobile_data_refused)
            } catch (_: Exception) {
                importFailed = getString(R.string.project_link_alight)
            } finally {
                http.abort()
            }
        }
    }

    private fun importShared() {
        val uris = ImportHandOff.take().map(Uri::parse)
        if (uris.isEmpty()) return
        val target = editor?.takeUnless { closingEditor }
        lifecycleScope.launch {
            val classified = withContext(Dispatchers.IO) {
                kotlinx.coroutines.coroutineScope {
                    val gate = Semaphore(4)
                    uris.map { uri ->
                        async {
                            gate.withPermit {
                                val effect = readAddedEffectUri(applicationContext, uri)
                                Triple(uri, effect, if (effect == null) readSharedMedia(uri) else null)
                            }
                        }
                    }.awaitAll()
                }
            }
            val effects = classified.mapNotNull { it.second }
            if (effects.isNotEmpty()) {
                if (editor != null) {
                    addedEffectsOnHome = true
                    closeEditor()
                }
                addedEffects.present(effects)
            }
            val projects = classified.filter { it.second == null && it.third == null }.map { it.first }
            if (projects.isNotEmpty()) importUris(projects, classifyEffects = false)
            val media = classified.mapNotNull { it.third }
            if (media.isEmpty()) return@launch
            if (target != null && editor === target && !closingEditor) queueSharedMedia(target.projectId, media)
            else sharedMedia += media
        }
    }

    private fun openShared(id: String?) {
        val media = sharedMedia
        if (media.isEmpty() || editor != null || opening || openingProject) return
        openingProject = true
        openJob = lifecycleScope.launch {
            try {
                val project = id ?: try { createSharedProject(applicationContext, store, settings, media) }
                catch (e: CancellationException) { throw e }
                catch (e: Exception) { Log.w("AMImport", "cannot create a project from shared media", e); null }
                if (project == null) {
                    Toast.makeText(this@MainActivity, getString(R.string.home_create_project_failed), Toast.LENGTH_LONG).show()
                    return@launch
                }
                val state = openNow(project) ?: return@launch
                sharedMedia = sharedMedia.drop(media.size)
                queueSharedMedia(state.projectId, media)
            } finally { openingProject = false }
        }
    }

    private fun importUris(uris: List<Uri>, classifyEffects: Boolean = true) {
        lifecycleScope.launch {
            val projects = if (classifyEffects) {
                val (effects, remaining) = withContext(Dispatchers.IO) {
                    uris.map { uri -> uri to readAddedEffectUri(applicationContext, uri) }.partition { it.second != null }
                }
                addedEffects.present(effects.mapNotNull { it.second })
                remaining.map { it.first }
            } else uris
            if (projects.isNotEmpty()) importProjectFiles(projects)
        }
    }

    private suspend fun importHomeFiles(uris: List<Uri>, assets: Boolean): List<UiText> {
        val batch = HomeImportBatch(assets, this)
        importProjectFiles(uris, homeBatch = batch)
        return batch.messages()
    }

    private suspend fun importProjectFiles(
        uris: List<Uri>, asProjects: Boolean = false, fromLink: Boolean = false, quiet: Boolean = false, homeBatch: HomeImportBatch? = null,
    ): List<ImportReport> =
        kotlinx.coroutines.coroutineScope {
            val reports = ArrayList<ImportReport>()
            var failure: String? = null
            var presetsAdded = 0
            val overlay = !opening && !quiet && homeBatch == null
            if (overlay) { opening = true; openJob = coroutineContext.job }
            try {
                CrashLogs.during("importing") { withContext(Dispatchers.IO) {
                    val job = coroutineContext.job
                    val importer = Importer.forApp(applicationContext, store, asElement = homeBatch?.assets)
                    val presets = app.absentmotion.library.PresetStore(applicationContext)
                    for (uri in uris) try {
                        val items = importer.import { contentResolver.openInputStream(uri)?.stoppableImport(job) }
                        withContext(Dispatchers.Main) { addedEffects.confirmImported(items, store) }
                        reports += items.map { it.copy(bundledEffects = emptyMap()) }.mapNotNull {
                            afterImport()
                            if (homeBatch != null) it
                            else if (it.community?.preset == true && presets.adopt(store, it.id, templates::localize) != null) null.also { presetsAdded++ }
                            else if (!it.template) it else if (asProjects) it.copy(template = false) else templates.adopt(store, it.id, engine)?.let { id -> it.copy(id = id) } ?: it.copy(template = false)
                        }
                        homeBatch?.success(uri)
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: OutOfMemoryError) {
                        Log.w("AMImport", "no memory left to import $uri", e)
                        val reason = getString(R.string.crash_reason_memory)
                        if (homeBatch != null) homeBatch.failure(uri, reason) else failure = failure ?: reason
                    } catch (e: Exception) {
                        Log.w("AMImport", "cannot import $uri", e)
                        val reason = (e as? ImportFailed)?.text?.resolve(this@MainActivity) ?: getString(R.string.backup_open_failed).takeIf { e is SecurityException } ?: e.message ?: getString(R.string.library_err_unsupported_type)
                        if (homeBatch != null) homeBatch.failure(uri, reason) else failure = failure ?: reason
                    }
                } }
            } finally {
                if (overlay) opening = false
                projectsChanged++
            }
            if (!fromLink && !quiet) failure?.let { importFailed = it }
            if (presetsAdded > 0) Toast.makeText(this@MainActivity, getString(R.string.community_added_preset), Toast.LENGTH_SHORT).show()
            if (reports.isNotEmpty() && !quiet && homeBatch == null) imported = if (fromLink) imported + reports else reports
            var drawn = false
            for (report in reports) if (!report.template) {
                val scene = withContext(Dispatchers.IO) { store.load(report.id)?.also { engine.fonts?.fetchMissing(it) } } ?: continue
                drawn = saveThumbnail(scene, scene.totalTime / 2, report.id) || drawn
            }
            if (drawn) projectsChanged++
            if (fromLink || quiet) failure?.let { throw ProjectLinkImportFailure(it) }
            reports
        }

    private fun installFonts(state: EditorState) {
        val library = engine.fonts ?: return
        lifecycleScope.launch(Dispatchers.IO) {
            library.fetchMissing(state.project) {
                kotlinx.coroutines.delay(30_000)
                while (editor === state && Updater.online(this@MainActivity) == false) kotlinx.coroutines.delay(5_000)
                editor === state
            }
        }
    }

    private suspend fun saveThumbnail(scene: Scene, timeMs: Int, id: String, file: java.io.File = store.thumbnailFile(id)): Boolean {
        val longSide = maxOf(scene.width, scene.height, 1)
        val drawn = engine.stillPng(scene, timeMs, (256 * scene.width / longSide).coerceAtLeast(1), (256 * scene.height / longSide).coerceAtLeast(1), file)
        if (drawn && file == store.thumbnailFile(id)) {
            withContext(Dispatchers.IO) { store.revision(id) }?.let { revision ->
                thumbnailStamps[id] = ThumbnailStamp(timeMs, revision.lastModifiedTime().toMillis(), revision.size(), file.lastModified(), file.length())
            }
        }
        return drawn
    }

    private fun projectFromTemplate(scene: Scene) {
        if (opening) return
        opening = true
        openJob = lifecycleScope.launch {
            val project = try { withContext(Dispatchers.IO) { templates.createProject(scene, store) } }
            catch (e: java.io.IOException) {
                Toast.makeText(this@MainActivity, getString(R.string.home_create_project_failed), Toast.LENGTH_LONG).show()
                return@launch
            } finally { opening = false }
            editingTemplate = null
            open(project)
        }
    }

    private fun endEmbed(state: EditorState) {
        EmbedRequest.templateId = null
        engine.setScene(state.scene)
    }

    private fun embedTemplate(state: EditorState, template: Scene) {
        if (opening) return
        opening = true
        openJob = lifecycleScope.launch {
            val local = try { withContext(Dispatchers.IO) { templates.localize(template, store.mediaDir(state.projectId)) } }
            catch (e: java.io.IOException) {
                Toast.makeText(this@MainActivity, getString(R.string.template_add_failed), Toast.LENGTH_LONG).show()
                return@launch
            } finally { opening = false }
            val start = state.scene.frameStart(state.frame)
            val id = Layer.newId()
            val copied = local.withCopiedLayerIds().node
            val inner = copied.copy(children = copied.children.filterNot { it.name == "media" })
            val layer = Layer(XmlNode("embedScene", linkedMapOf("id" to "$id", "label" to local.title.ifBlank { getString(R.string.template) }, "startTime" to "$start", "endTime" to "${start + local.totalTime}"),
                listOf(XmlNode("transform", children = listOf(XmlNode("location", mapOf("value" to formatFloats(floatArrayOf(state.scene.width / 2f, state.scene.height / 2f, 0f)))))), inner)))
            state.edit { it.add(layer, local.media) }
            state.selectedId = id
            endEmbed(state)
        }
    }

    internal val migration by lazy { EffectMigration.read(applicationContext) }

    private suspend fun loadInBackground(id: String): Scene? {
        opening = true
        val started = SystemClock.elapsedRealtime()
        var tip = false
        val scene = try {
            val loaded = CrashLogs.during("opening a project") {
                withContext(DiskThread.dispatcher) {
                    runCatching { store.snapshot(id) }
                    store.load(id)
                }
            }
            loaded?.let { scene ->
                withContext(Dispatchers.IO) {
                    ShapeCatalog.load(applicationContext)
                    migration.migrate(MediaRelink.relink(this@MainActivity, scene)).scene
                        .let { if (it.oldAlightImport()) it.withReimportTipShown().also { tip = true } else it }.also {
                        if (it != scene) try { store.save(id, it) } catch (e: java.io.IOException) { Log.e("AMStore", "cannot save the updated project $id", e) }
                    }
                }
            }.also { Log.i("AMStart", "project $id loaded in ${SystemClock.elapsedRealtime() - started} ms") }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Throwable) {
            Log.e("AMStore", "cannot open project $id", e)
            null
        } finally {
            opening = false
        }
        if (scene == null) openFailed = id
        if (tip) Toast.makeText(this, getString(R.string.alight_reimport_tip), Toast.LENGTH_LONG).show()
        return scene
    }

    private fun exportFromList(id: String) {
        if (opening || openingProject) return
        openingProject = true
        openJob = lifecycleScope.launch { try { if (engineWorks()) exportingFromList = loadInBackground(id) } finally { openingProject = false } }
    }

    private fun open(id: String) {
        if (opening || openingProject || closingEditor) return
        openingProject = true
        openJob = lifecycleScope.launch { try { openNow(id) } finally { openingProject = false } }
    }

    private suspend fun engineWorks(): Boolean {
        val start = withContext(Dispatchers.IO) { engine.startProblem() }
        val problem = (kotlinx.coroutines.withTimeoutOrNull(30_000) { start.await() ?: "" } ?: "engine start timed out").ifEmpty { return true }
        engineProblem = problem
        problemShown = true
        return false
    }

    internal suspend fun openNow(id: String): EditorState? {
        if (!engineWorks()) return null
        val scene = loadInBackground(id) ?: return null
        addedEffects.confirmMissing(scene, id)
        cameFromEditor = true
        val saver = ProjectSaver(id, store, recovery, failed = { runOnUiThread { Toast.makeText(this, getString(R.string.home_save_project_failed), Toast.LENGTH_LONG).show() } })
        return EditorState(id, scene, store, engine, settings, saver).also { editor = it; installFonts(it); CrashLogs.opened(scene) }
    }

    private fun collectMedia(id: String) {
        if (opening) return
        opening = true
        openJob = lifecycleScope.launch {
            val result = try { withContext(Dispatchers.IO) {
                runCatching {
                    store.load(id)?.let { scene ->
                        MediaKeeper(store, { uri -> contentResolver.openInputStream(Uri.parse(uri)) }).collect(id, MediaRelink.relink(this@MainActivity, scene)).also {
                            if (it.copied > 0) {
                                store.snapshot(id)
                                store.save(id, it.scene)
                            }
                        }
                    }
                }.onFailure { Log.e("AMStore", "cannot collect the media of $id", it) }.getOrNull()
            } } finally { opening = false }
            projectsChanged++
            val message = when {
                result == null -> getString(R.string.home_collect_unreadable_project)
                result.copied == 0 && result.unreadable == 0 && !result.noSpace -> getString(R.string.home_collect_already_kept)
                else -> listOfNotNull(
                    result.copied.takeIf { it > 0 }?.let { resources.getQuantityString(R.plurals.home_collect_copied, it, it.toString()) },
                    result.unreadable.takeIf { it > 0 }?.let { resources.getQuantityString(R.plurals.home_collect_could_not_read, it, it.toString()) },
                    getString(R.string.home_collect_storage_full).takeIf { result.noSpace },
                ).joinToString(" ")
            }
            Toast.makeText(this@MainActivity, message, Toast.LENGTH_LONG).show()
        }
    }

    private fun seenCrash(hush: Boolean) {
        crashed?.let { CrashLogs.markShown(applicationContext, it.time) }
        crashed = null
        if (hush) Updates.hush()
    }

    private fun answerRecovery(offer: RecoveryOffer, restore: Boolean) {
        recovered = null
        lifecycleScope.launch {
            val done = withContext(DiskThread.dispatcher) {
                runCatching { if (restore) recovery.restore(store, offer) else recovery.discard(store, offer) }
                    .onFailure { Log.e("AMStore", "cannot answer the recovery of ${offer.id}", it) }.isSuccess
            }
            projectsChanged++
            when {
                !done -> Toast.makeText(this@MainActivity, getString(R.string.home_restore_edits_failed), Toast.LENGTH_LONG).show()
                restore -> open(offer.id)
                else -> recovered = withContext(DiskThread.dispatcher) { runCatching { recovery.pending(store) }.getOrNull() }
            }
        }
    }

    private fun deleteDamaged(id: String) {
        historyFor = null
        lifecycleScope.launch {
            withContext(Dispatchers.IO) { store.delete(id, getExternalFilesDir(null)?.resolve("ai")) }
            projectsChanged++
        }
    }

    private fun restoreVersion(id: String, version: ProjectVersions.Version) {
        val state = editor?.takeIf { it.projectId == id }
        state?.let { it.playing = false; it.commitTyping(); it.endGesture(); it.historyOpen = false }
        opening = true
        historyFor = null
        openJob = lifecycleScope.launch {
            val failure = try {
                if (state != null) withContext(Dispatchers.IO) { runCatching { state.saver.flush().get() } }
                withContext(DiskThread.dispatcher) {
                    runCatching { store.restore(id, version) }.onFailure { Log.e("AMStore", "cannot restore a version of $id", it) }.exceptionOrNull()
                }
            } finally { opening = false }
            projectsChanged++
            when {
                failure != null -> Toast.makeText(this@MainActivity, getString(if (failure is ProjectStore.DamagedVersion) R.string.home_restore_version_damaged else R.string.home_restore_version_failed), Toast.LENGTH_LONG).show()
                state != null && editor === state -> openNow(id)
                else -> Toast.makeText(this@MainActivity, getString(R.string.home_version_restored), Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun closeEditor() {
        val closing = editor ?: return
        if (closingEditor) return
        closingEditor = true
        closing.playing = false
        app.absentmotion.editor.PreviewCache.remove()
        closing.commitTyping()
        closing.endGesture()
        closing.leaveGroups()
        val scene = closing.scene
        lifecycleScope.launch {
            withContext(Dispatchers.IO) { runCatching { closing.saver.flush().get() } }
            if (closing.saver.failing && !closeAnyway) {
                closingEditor = false
                saveFailed = true
                return@launch
            }
            closeAnyway = false
            CrashLogs.closed(scene)
            closing.saver.snapshot(scene)
            engine.audio?.release()
            MultiSelect.clear()
            if (editor === closing) { editor = null; engine.still = null }
            closingEditor = false
            addedEffectsOnHome = false
            val id = closing.projectId
            val thumbnail = store.thumbnailFile(id)
            val saved = withContext(Dispatchers.IO) { store.revision(id) }
            val current = saved?.takeIf { thumbnail.isFile }?.let {
                ThumbnailStamp(closing.timeMs, it.lastModifiedTime().toMillis(), it.size(), thumbnail.lastModified(), thumbnail.length())
            }
            if (current != null && thumbnailStamps[id] == current) return@launch
            val temp = java.io.File(thumbnail.parentFile, thumbnail.name + ".tmp")
            val drawn = saveThumbnail(scene, closing.timeMs, id, temp)
            val stored = withContext(Dispatchers.IO) { (drawn && saved != null && store.revision(id)?.let {
                it.fileKey() == saved.fileKey() && it.lastModifiedTime() == saved.lastModifiedTime() && it.size() == saved.size()
            } == true && temp.renameTo(thumbnail)).also { temp.delete() } }
            if (stored) {
                if (saved != null) thumbnailStamps[id] = ThumbnailStamp(closing.timeMs, saved.lastModifiedTime().toMillis(), saved.size(), thumbnail.lastModified(), thumbnail.length())
                projectsChanged++
            }
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        app.absentmotion.i18n.AppText.install(this)
        val language = app.absentmotion.i18n.currentLanguage(this).tag
        if (engineStarted && effectLanguage.isNotEmpty() && language != effectLanguage) engine.relabelEffects(this)
        effectLanguage = language
        followScreenSize(newConfig)
        app.absentmotion.platform.DeskDetect.refresh(this)
    }

    @android.annotation.SuppressLint("RestrictedApi")
    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
        val state = editor
        if (state != null && (event.action == android.view.KeyEvent.ACTION_DOWN || event.action == android.view.KeyEvent.ACTION_UP) && app.absentmotion.platform.DeskKeys.handle(state, androidx.compose.ui.input.key.KeyEvent(event), ::closeEditor)) return true
        if (firstRun == null && app.absentmotion.platform.DeskKeys.global(androidx.compose.ui.input.key.KeyEvent(event), deskMenu)) return true
        return super.dispatchKeyEvent(event)
    }

    private var landscapeShown = false
    private val devices = object : android.hardware.input.InputManager.InputDeviceListener {
        override fun onInputDeviceAdded(deviceId: Int) = peripheralsChanged()
        override fun onInputDeviceRemoved(deviceId: Int) = peripheralsChanged()
        override fun onInputDeviceChanged(deviceId: Int) = peripheralsChanged()
    }

    private fun peripheralsChanged() {
        app.absentmotion.platform.Peripherals.refresh(this)
        followScreenSize(resources.configuration)
    }

    private fun followScreenSize(config: Configuration) {
        val tablet = isTablet(config.smallestScreenWidthDp)
        val free = app.absentmotion.platform.Peripherals.landscapeFree(isInMultiWindowMode, tablet, app.absentmotion.platform.Peripherals.keyboard, app.absentmotion.platform.Peripherals.mouse)
        val wanted = if (free) ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED else ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        if (requestedOrientation != wanted) requestedOrientation = wanted
        val unlocked = app.absentmotion.platform.Peripherals.keyboard && app.absentmotion.platform.Peripherals.mouse && !isInMultiWindowMode && !tablet
        if (unlocked && !landscapeShown) Toast.makeText(this, getString(R.string.landscape_unlocked), Toast.LENGTH_SHORT).show()
        landscapeShown = unlocked
    }

    @Suppress("OVERRIDE_DEPRECATION", "DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        app.absentmotion.ui.tutorial.Tutorial.pickerClosed(resultCode == RESULT_OK)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.action == UpdateService.OpenUpdate) Updater.atLaunch(applicationContext, open = true)
        if (BuildConfig.DEBUG && intent.hasExtra("desklayout")) {
            app.absentmotion.platform.DeskDetect.forced = intent.getBooleanExtra("desklayout", false)
            app.absentmotion.platform.DeskDetect.refresh(this)
        }
        importShared()
        receiveAlightLink(intent)
        TestHooks.newIntent(this, intent)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        editor?.let { state ->
            outState.putString(OPEN_PROJECT, state.projectId)
            outState.putInt(OPEN_FRAME, state.frame)
            state.selectedId?.let { outState.putLong(OPEN_LAYER, it) }
        }
    }

    override fun onPause() {
        super.onPause()
        distrustVideoThumbnails()
        editor?.saver?.flush()
        app.absentmotion.export.ExportRun.resumeService(this)
    }

    override fun onStop() {
        super.onStop()
        editor?.let { it.playing = false; engine.audio?.stop() }
    }

    override fun onDestroy() {
        super.onDestroy()
        getSystemService(android.hardware.input.InputManager::class.java)?.unregisterInputDeviceListener(devices)
        if (app.absentmotion.editor.ElementNav.open === elementNav) app.absentmotion.editor.ElementNav.open = null
        elementNav = null
        MediaPicks.release(this)
        app.absentmotion.platform.LinkedMediaTrees.release(this)
        crashSaver?.current = { null }
        if (Updater.calm == ::updateCalm) Updater.calm = { false }
        if (engineStarted) app.absentmotion.export.ExportEngine.release(engine)
    }

    private fun watchMemory() {
        if (android.os.Build.VERSION.SDK_INT < 34) return
        val manager = getSystemService(android.app.ActivityManager::class.java) ?: return
        val info = android.app.ActivityManager.MemoryInfo()
        memoryLow = { manager.getMemoryInfo(info); info.lowMemory }
        lifecycleScope.launch {
            var low = false
            var trimmed = -MEMORY_REST_MS
            repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.RESUMED) {
                while (true) {
                    val now = memoryLow()
                    if (now && !low && SystemClock.elapsedRealtime() - trimmed >= MEMORY_REST_MS) {
                        trimmed = SystemClock.elapsedRealtime()
                        Log.i("AMStart", "the phone is low on memory")
                        freeMemory(TRIM_RUNNING_LOW)
                    }
                    low = now
                    kotlinx.coroutines.delay(MEMORY_CHECK_MS)
                }
            }
        }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        freeMemory(level)
    }

    private fun freeMemory(level: Int) {
        CrashLogs.memoryWarning(level)
        app.absentmotion.editor.PreviewCache.trim(level)
        if (level < TRIM_RUNNING_LOW) return
        dropThumbnails()
        dropVideoThumbnails()
        dropShapeIcons()
        if (engineStarted) engine.trimMemory()
        app.absentmotion.ai.BackgroundRemoval.release()
    }

    override fun onResume() {
        super.onResume()
        Updater.resumed(this)
        androidx.core.app.NotificationManagerCompat.from(this).cancel(app.absentmotion.ui.home.UPDATED_NOTIFICATION_ID)
        if (editor != null || editingTemplate != null || exportingFromList != null) engine.refreshMedia()
        lifecycleScope.launch { recheckVideoThumbnails(applicationContext) }
    }

    private enum class DeskSheet { Settings, Help, Shortcuts, About, CrashLogs }

    private companion object {
        const val AlightPackage = "com.alightcreative.motion"
        const val OPEN_PROJECT = "openProject"
        const val OPEN_FRAME = "openFrame"
        const val OPEN_LAYER = "openLayer"
        const val UI_FONT_LIMIT = 2f
        const val EDITOR_FONT_LIMIT = 1.3f
        const val TRIM_RUNNING_LOW = 10
        const val MEMORY_CHECK_MS = 5_000L
        const val MEMORY_REST_MS = 60_000L
    }
}

@androidx.compose.runtime.Composable
private fun DeskMenuRow(color: Color, menu: @androidx.compose.runtime.Composable () -> Unit) {
    Box(Modifier.fillMaxWidth().height(44.dp).background(color)) {
        Row(Modifier.fillMaxSize().padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            menu()
            Text("AbsentMotion", Modifier.padding(start = 8.dp), color = if (color.luminance() > 0.5f) Am.Navy else Am.OnDark, fontSize = 15.sp, fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false)
        }
        if (app.absentmotion.ui.home.DeskModals.open > 0) Box(
            Modifier.matchParentSize().background(Color.Black.copy(alpha = app.absentmotion.ui.home.DeskModals.ScrimAlpha * app.absentmotion.ui.home.DeskModals.fade))
                .pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent().changes.forEach { it.consume() } } },
        )
    }
}
