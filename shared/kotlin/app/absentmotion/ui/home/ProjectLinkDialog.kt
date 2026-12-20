package app.absentmotion.ui.home

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import app.absentmotion.R
import app.absentmotion.export.formatBytes
import app.absentmotion.library.AlightLinkPreview
import app.absentmotion.library.ImportFailed
import app.absentmotion.library.LinkProgressReporter
import app.absentmotion.library.ProjectLinkImportFailure
import app.absentmotion.library.ProjectStore
import app.absentmotion.library.alightHttps
import app.absentmotion.library.alightLinkIn
import app.absentmotion.library.alightLinkPreview
import app.absentmotion.library.alightPage
import app.absentmotion.library.alightPreviewHttp
import app.absentmotion.library.isAlightShare
import app.absentmotion.library.projectFileHttp
import app.absentmotion.library.projectFileLink
import app.absentmotion.library.projectQrBatch
import app.absentmotion.library.withProjectLinkFile
import app.absentmotion.model.Scene
import app.absentmotion.platform.Context
import app.absentmotion.platform.LocalContext
import android.provider.OpenableColumns
import app.absentmotion.platform.MobileDataRefused
import app.absentmotion.platform.Uri
import app.absentmotion.ui.AppDialog
import app.absentmotion.ui.editor.ChromeIcons
import app.absentmotion.ui.editor.PanelIcons
import app.absentmotion.ui.theme.Am
import app.absentmotion.ui.theme.Motion
import app.absentmotion.ui.theme.withUiFont
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import java.net.URI
import kotlin.math.roundToInt

private enum class LinkDialogStep { Input, Running, Done, Failed }

private fun qrPictureName(context: Context, uri: Uri): String =
    runCatching { context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null } }.getOrNull()
        ?: uri.lastPathSegment ?: uri.toString()

internal fun linkSceneDetails(scene: Scene, fileSize: Long = 0L, author: String? = null): String? {
    val size = aspectName(scene.width, scene.height) ?: "${scene.width}x${scene.height}"
    return listOfNotNull(
        author?.takeIf { it.isNotBlank() },
        size,
        duration(scene.totalTime),
        fileSize.takeIf { it > 0L }?.let(::formatBytes),
    ).joinToString("  ·  ").ifEmpty { null }
}

@Suppress("DEPRECATION")
@Composable
internal fun ProjectLinkDialog(
    onDismiss: () -> Unit,
    initialValue: String = "",
    onOpen: (String, Boolean) -> Unit = { _, _ -> },
    httpFor: (URI) -> TrustedHttp = ::projectFileHttp,
    parseLink: (String) -> URI? = ::projectFileLink,
    onImport: suspend (Uri, Boolean) -> String?,
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    var step by remember { mutableStateOf(LinkDialogStep.Input) }
    var value by remember(initialValue) { mutableStateOf(initialValue) }
    var failure by remember { mutableStateOf<String?>(null) }
    var active by remember { mutableStateOf<TrustedHttp?>(null) }
    var importJob by remember { mutableStateOf<Job?>(null) }
    var scanning by remember { mutableStateOf(false) }
    var qrLinks by remember { mutableStateOf(emptyList<URI>()) }
    var ticked by remember { mutableStateOf(emptySet<URI>()) }
    var failures by remember { mutableStateOf(emptyList<Pair<URI, String>>()) }

    var progress by remember { mutableFloatStateOf(0f) }
    var finishing by remember { mutableStateOf(false) }
    var downloadDone by remember { mutableLongStateOf(0L) }
    var downloadTotal by remember { mutableLongStateOf(-1L) }
    var activeTitle by remember { mutableStateOf("") }
    var activeDetail by remember { mutableStateOf<String?>(null) }
    var activePicture by remember { mutableStateOf<ImageBitmap?>(null) }
    var batchIndex by remember { mutableIntStateOf(0) }
    var batchCount by remember { mutableIntStateOf(1) }
    var importedId by remember { mutableStateOf<String?>(null) }
    var importedIsTemplate by remember { mutableStateOf(false) }
    var importedCount by remember { mutableIntStateOf(0) }
    var lastImportedTitle by remember { mutableStateOf("") }

    val busy = scanning || importJob != null
    val bodyScroll = rememberScrollState()
    val link = remember(value) { parseLink(value) }
    val share = link?.takeIf { isAlightShare(it) && alightPage(alightHttps(it)) }
    var preview by remember(share) { mutableStateOf<AlightLinkPreview?>(null) }
    var picture by remember(share) { mutableStateOf<ImageBitmap?>(null) }
    var lookingUp by remember(share) { mutableStateOf(share != null) }
    val previewHttp = remember(share) { share?.let { alightPreviewHttp() } }
    LaunchedEffect(previewHttp) {
        if (share == null || previewHttp == null) return@LaunchedEffect
        try {
            delay(450)
            val result = runInterruptible(Dispatchers.IO) {
                val card = alightLinkPreview(share, previewHttp)
                card to decodeCommunityThumb(card?.thumbnail)
            }
            preview = result.first
            picture = result.second
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
        } finally {
            lookingUp = false
        }
    }
    DisposableEffect(previewHttp) { onDispose { previewHttp?.abort() } }
    DisposableEffect(Unit) { onDispose { active?.abort() } }

    val qrPreviews = remember(qrLinks) { mutableStateMapOf<URI, Pair<AlightLinkPreview, ImageBitmap?>>() }
    val qrPreviewHttp = remember(qrLinks) { if (qrLinks.any(::isAlightShare)) alightPreviewHttp() else null }
    LaunchedEffect(qrPreviewHttp) {
        if (qrPreviewHttp == null) return@LaunchedEffect
        for (candidate in qrLinks.filter(::isAlightShare)) {
            try {
                val result = runInterruptible(Dispatchers.IO) {
                    val card = alightLinkPreview(candidate, qrPreviewHttp) ?: return@runInterruptible null
                    card to decodeCommunityThumb(card.thumbnail)
                }
                if (result != null) qrPreviews[candidate] = result
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
            }
        }
    }
    DisposableEffect(qrPreviewHttp) { onDispose { qrPreviewHttp?.abort() } }

    val edit: (String) -> Unit = {
        value = it.take(8193)
        failure = null
        qrLinks = emptyList()
        ticked = emptySet()
        failures = emptyList()
    }
    val scan: (List<Uri>) -> Unit = { uris ->
        if (!scanning && importJob == null && uris.isNotEmpty()) {
            scanning = true
            failure = null
            scope.launch {
                val found = try {
                    uris.map { uri ->
                        try {
                            runInterruptible(Dispatchers.IO) { readProjectQrPicture(context, uri) }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            emptyList()
                        }
                    }
                } finally {
                    scanning = false
                }
                val batch = projectQrBatch(found)
                val candidates = batch.links
                when (candidates.size) {
                    0 -> edit(value)
                    1 -> edit(candidates.first().toString())
                    else -> {
                        edit("")
                        qrLinks = candidates
                        ticked = candidates.toSet()
                    }
                }
                failure = when {
                    batch.missed.isEmpty() -> null
                    uris.size == 1 -> context.getString(R.string.project_link_qr_none)
                    else -> context.getString(R.string.project_link_qr_missed, batch.missed.joinToString(", ") { qrPictureName(context, uris[it]) })
                }
            }
        }
    }
    val close: () -> Unit = {
        active?.abort()
        importJob?.cancel()
        onDismiss()
    }
    LaunchedEffect(Unit) {
        ProjectLinkStart.takeText()?.takeIf { it.isNotBlank() }?.let(edit)
        ProjectLinkStart.takePictures().takeIf { it.isNotEmpty() }?.let(scan)
    }
    val chosen = if (qrLinks.isEmpty()) listOfNotNull(link) else qrLinks.filter { it in ticked }
    val startImport = {
        if (chosen.isNotEmpty() && importJob == null && !scanning) {
            val batch = qrLinks.isNotEmpty()
            val list = chosen
            failure = null
            failures = emptyList()
            progress = 0f
            finishing = false
            downloadDone = 0L
            downloadTotal = -1L
            importedId = null
            importedIsTemplate = false
            importedCount = 0
            lastImportedTitle = ""
            batchCount = list.size
            batchIndex = 0
            step = LinkDialogStep.Running
            importJob = scope.launch {
                val failed = mutableListOf<Pair<URI, String>>()
                try {
                    for ((index, candidate) in list.withIndex()) {
                        batchIndex = index
                        val base = index.toFloat() / list.size
                        val span = 1f / list.size
                        var itemProgress = 0f
                        fun bump(local: Float) {
                            itemProgress = maxOf(itemProgress, local.coerceIn(0f, 1f))
                            progress = maxOf(progress, (base + span * itemProgress).coerceIn(0f, 1f))
                        }
                        val card = if (batch) qrPreviews[candidate] else null
                        var latestTitle = if (batch) card?.first?.title ?: projectQrLabel(candidate) else preview?.title ?: projectQrLabel(candidate)
                        var latestTemplate = false
                        activeTitle = latestTitle
                        activeDetail = if (batch) card?.first?.description else preview?.description
                        activePicture = if (batch) card?.second else picture
                        downloadDone = 0L
                        downloadTotal = -1L
                        var http: TrustedHttp? = null
                        val itemOpen = java.util.concurrent.atomic.AtomicBoolean(true)
                        val titleRef = java.util.concurrent.atomic.AtomicReference<String?>(null)
                        val templateRef = java.util.concurrent.atomic.AtomicReference<Boolean?>(null)
                        try {
                            val client = httpFor(candidate)
                            http = client
                            active = client
                            withProjectLinkFile(
                                candidate,
                                context.cacheDir,
                                http,
                                onProgress = { done, total ->
                                    scope.launch {
                                        if (!itemOpen.get()) return@launch
                                        downloadDone = done
                                        downloadTotal = total
                                        if (total > 0L) {
                                            if (activeDetail == null) activeDetail = formatBytes(total)
                                            bump(0.05f + 0.60f * (done.toFloat() / total.toFloat()).coerceIn(0f, 1f))
                                        } else if (done == 0L) {
                                            bump(0.05f)
                                        } else {
                                            bump(0.08f + 0.48f * (1f - 1f / (1f + done.toFloat() / (2f * 1024f * 1024f))))
                                        }
                                    }
                                },
                            ) { file ->
                                bump(0.65f)
                                val resultId = withContext(
                                    LinkProgressReporter { update ->
                                        if (!itemOpen.get()) return@LinkProgressReporter
                                        update.title?.takeIf { it.isNotBlank() }?.let { titleRef.set(it) }
                                        update.template?.let { templateRef.set(it) }
                                        scope.launch {
                                            if (!itemOpen.get()) return@launch
                                            update.fraction?.let { bump(0.65f + 0.34f * it.coerceIn(0f, 1f)) }
                                            update.title?.takeIf { it.isNotBlank() }?.let { activeTitle = it }
                                            update.detail?.takeIf { it.isNotBlank() }?.let { activeDetail = it }
                                            val thumbFile = update.thumbnail
                                            if (thumbFile != null && activePicture == null) {
                                                val decoded = withContext(Dispatchers.IO) { decodeThumbnail(thumbFile) }
                                                if (itemOpen.get() && decoded != null) activePicture = decoded
                                            }
                                        }
                                    },
                                ) {
                                    onImport(Uri.fromFile(file), isAlightShare(candidate))
                                }
                                titleRef.get()?.let { latestTitle = it }
                                templateRef.get()?.let { latestTemplate = it }
                                if (resultId != null) {
                                    importedId = resultId
                                    importedIsTemplate = latestTemplate
                                    importedCount++
                                    lastImportedTitle = latestTitle
                                    activeTitle = latestTitle
                                    if (activePicture == null) {
                                        val thumbFile = withContext(Dispatchers.IO) {
                                            ProjectStore(context).thumbnailFile(resultId).takeIf { it.exists() }
                                        }
                                        if (thumbFile != null) {
                                            val decoded = withContext(Dispatchers.IO) { decodeThumbnail(thumbFile) }
                                            if (decoded != null) activePicture = decoded
                                        }
                                    }
                                }
                                bump(1f)
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            val reason = when (e) {
                                is ImportFailed -> e.text.resolve(context)
                                is ProjectLinkImportFailure -> e.detail
                                is MobileDataRefused -> context.getString(R.string.mobile_data_refused)
                                else -> context.getString(R.string.community_download_failed)
                            }
                            failed += candidate to reason
                        } finally {
                            itemOpen.set(false)
                            http?.abort()
                            active = null
                        }
                    }
                    when {
                        failed.isEmpty() -> {
                            progress = 1f
                            finishing = true
                            delay(180)
                            step = LinkDialogStep.Done
                        }
                        batch -> {
                            failures = failed
                            ticked = failed.mapTo(linkedSetOf()) { it.first }
                            failure = null
                            step = LinkDialogStep.Failed
                        }
                        else -> {
                            failure = failed.single().second
                            step = LinkDialogStep.Failed
                        }
                    }
                } finally {
                    finishing = false
                    importJob = null
                }
            }
        }
    }

    val shape = RoundedCornerShape(16.dp)
    val animatedProgress by animateFloatAsState(
        targetValue = progress.coerceIn(0f, 1f),
        animationSpec = tween(durationMillis = 160, easing = FastOutSlowInEasing),
        label = "linkImportProgress",
    )
    val percent = (animatedProgress * 100f).roundToInt().coerceIn(0, 100)

    AppDialog(
        onDismissRequest = close,
        modifier = projectQrDropTarget(!busy && step == LinkDialogStep.Input, scan),
        properties = DialogProperties(dismissOnClickOutside = step != LinkDialogStep.Running),
        title = {
            when (step) {
                LinkDialogStep.Done -> Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.size(30.dp).background(Am.Accent, CircleShape), Alignment.Center) {
                        Icon(PanelIcons.Check, null, Modifier.size(18.dp), tint = Am.OnAccent)
                    }
                    Text(
                        if (importedCount <= 1) stringResource(R.string.project_link_imported, lastImportedTitle.ifBlank { activeTitle })
                        else pluralStringResource(R.plurals.project_link_imported_many, importedCount, importedCount),
                        color = Am.Navy, fontWeight = FontWeight.SemiBold, fontSize = 19.sp, textAlign = TextAlign.Start,
                        maxLines = 2, overflow = TextOverflow.Ellipsis,
                    )
                }
                LinkDialogStep.Failed -> Text(
                    stringResource(R.string.project_link_qr_failed),
                    color = Am.Navy, fontWeight = FontWeight.SemiBold, fontSize = 20.sp, textAlign = TextAlign.Center,
                )
                else -> Text(
                    stringResource(R.string.project_link_import),
                    color = Am.Navy, fontWeight = FontWeight.SemiBold, fontSize = 20.sp, textAlign = TextAlign.Center,
                )
            }
        },
        text = {
            AnimatedContent(
                step,
                transitionSpec = { fadeIn(Motion.enter()) togetherWith fadeOut(Motion.exit()) },
                label = "linkDialogStep",
            ) { current ->
                when (current) {
                    LinkDialogStep.Input -> Column(
                        Modifier.fillMaxWidth().verticalScroll(bodyScroll),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        OutlinedTextField(
                            value, edit,
                            Modifier.fillMaxWidth().onPreviewKeyEvent { key ->
                                if (busy || key.type != KeyEventType.KeyDown || key.key != Key.V || !(key.isCtrlPressed || key.isMetaPressed)) return@onPreviewKeyEvent false
                                val picture = app.absentmotion.platform.clipboardPicture(context) ?: return@onPreviewKeyEvent false
                                scan(listOf(picture))
                                true
                            },
                            shape = shape,
                            label = { Text(stringResource(R.string.project_link_url), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            trailingIcon = {
                                IconButton(
                                    onClick = {
                                        val picture = app.absentmotion.platform.clipboardPicture(context)
                                        if (picture != null) scan(listOf(picture)) else alightLinkIn(clipboard.getText()?.text.orEmpty())?.let(edit)
                                    },
                                    enabled = !busy,
                                ) {
                                    Icon(
                                        ChromeIcons.Paste,
                                        stringResource(R.string.project_link_paste),
                                        Modifier.size(20.dp),
                                        tint = Am.Navy,
                                    )
                                }
                            },
                            textStyle = TextStyle(fontSize = 15.sp, textDirection = TextDirection.Ltr).withUiFont(),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                            singleLine = true, enabled = !busy,
                            isError = failure != null || value.isNotBlank() && link == null,
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedTextColor = Am.HomeInk, unfocusedTextColor = Am.HomeInk,
                                errorTextColor = Am.HomeInk, disabledTextColor = Am.HomeMid,
                                cursorColor = Am.Navy, errorCursorColor = Am.Navy,
                                focusedLabelColor = Am.Navy, unfocusedLabelColor = Am.HomeMid,
                                errorLabelColor = Am.HomeMid, disabledLabelColor = Am.HomeMid,
                                focusedBorderColor = Am.Navy, unfocusedBorderColor = Am.HomeMid.copy(alpha = 0.65f),
                                focusedContainerColor = Am.HomeBg, unfocusedContainerColor = Am.HomeBg,
                                disabledContainerColor = Am.HomeBg, errorContainerColor = Am.HomeBg,
                            ),
                        )
                        preview?.let { LinkPreviewCard(it, picture) }
                        failure?.let { Text(it, color = Am.HomeInk) }
                        if (scanning || lookingUp) {
                            LinearProgressIndicator(Modifier.fillMaxWidth(), color = Am.Accent, trackColor = Am.HomeLine)
                        }
                        if (failures.isNotEmpty()) {
                            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(stringResource(R.string.project_link_qr_failed), color = Am.Navy, fontWeight = FontWeight.SemiBold)
                                for ((candidate, reason) in failures) {
                                    Text(candidate.toString(), color = Am.HomeInk, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                    Text(reason, color = Am.HomeMid, fontSize = 12.sp)
                                }
                            }
                        }
                        if (qrLinks.isNotEmpty()) {
                            Text(stringResource(R.string.project_link_qr_found, qrLinks.size), color = Am.Navy, fontWeight = FontWeight.SemiBold)
                            for (candidate in qrLinks) {
                                val card = qrPreviews[candidate]
                                ProjectQrRow(card?.first?.title ?: projectQrLabel(candidate), card?.second, candidate in ticked, !busy) { checked ->
                                    ticked = if (checked) ticked + candidate else ticked - candidate
                                }
                            }
                        }
                    }

                    LinkDialogStep.Running -> Column(
                        Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        LinkProjectCard(activeTitle.ifBlank { "…" }, activeDetail, activePicture)
                        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            LinearProgressIndicator(
                                progress = { animatedProgress },
                                modifier = Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(4.dp)),
                                color = Am.Accent,
                                trackColor = Am.HomeLine,
                                strokeCap = StrokeCap.Round,
                                gapSize = 0.dp,
                                drawStopIndicator = {},
                            )
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                val left = when {
                                    batchCount > 1 -> "${batchIndex + 1} / $batchCount"
                                    downloadTotal > 0L && progress < 0.65f -> stringResource(R.string.update_progress, formatBytes(downloadDone), formatBytes(downloadTotal))
                                    else -> ""
                                }
                                Text(left, Modifier.weight(1f), color = Am.HomeMid, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(
                                    "$percent%",
                                    Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                                    color = Am.Navy, fontSize = 14.sp, fontWeight = FontWeight.Medium,
                                )
                            }
                        }
                    }

                    LinkDialogStep.Done -> Column(
                        Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        LinkProjectCard(lastImportedTitle.ifBlank { activeTitle.ifBlank { "…" } }, activeDetail, activePicture)
                    }

                    LinkDialogStep.Failed -> Column(
                        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (failures.isNotEmpty()) {
                            for ((candidate, reason) in failures) {
                                Text(candidate.toString(), color = Am.HomeInk, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                Text(reason, color = Am.HomeMid, fontSize = 13.sp)
                            }
                        } else {
                            failure?.let { Text(it, color = Am.HomeInk) }
                        }
                    }
                }
            }
        },
        dismissButton = when (step) {
            LinkDialogStep.Input -> { { DialogPill(stringResource(R.string.cancel), primary = false, onClick = close) } }
            LinkDialogStep.Running -> null
            LinkDialogStep.Done -> if (importedId != null) { { DialogPill(stringResource(R.string.action_close), primary = false, onClick = onDismiss) } } else null
            LinkDialogStep.Failed -> { { DialogPill(stringResource(R.string.action_close), primary = false, onClick = close) } }
        },
        confirmButton = {
            when (step) {
                LinkDialogStep.Input -> DialogPill(
                    if (qrLinks.isEmpty()) stringResource(R.string.desk_import) else stringResource(R.string.project_link_qr_import_count, chosen.size),
                    enabled = chosen.isNotEmpty() && !busy,
                    onClick = startImport,
                )
                LinkDialogStep.Running -> DialogPill(stringResource(R.string.cancel), primary = false, enabled = !finishing, onClick = close)
                LinkDialogStep.Done -> {
                    val target = importedId
                    if (target != null) {
                        DialogPill(stringResource(R.string.open)) {
                            onDismiss()
                            onOpen(target, importedIsTemplate)
                        }
                    } else {
                        DialogPill(stringResource(R.string.action_close), primary = false, onClick = onDismiss)
                    }
                }
                LinkDialogStep.Failed -> DialogPill(stringResource(R.string.community_try_again)) {
                    failure = null
                    step = LinkDialogStep.Input
                }
            }
        },
        containerColor = Am.Card,
    )
}

private fun projectQrLabel(link: URI): String =
    if (isAlightShare(link)) link.host.orEmpty()
    else link.path.orEmpty().substringAfterLast('/').ifBlank { link.host.orEmpty() }

@Composable
private fun ProjectQrRow(title: String, picture: ImageBitmap?, checked: Boolean, enabled: Boolean, onChecked: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 44.dp).clip(RoundedCornerShape(10.dp)).background(Am.HomeBg)
            .toggleable(checked, enabled = enabled, role = Role.Checkbox, onValueChange = onChecked)
            .padding(horizontal = 8.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(
            checked, null, enabled = enabled,
            colors = CheckboxDefaults.colors(checkedColor = Am.Navy, uncheckedColor = Am.HomeMid, checkmarkColor = Am.OnNavy),
        )
        if (picture != null) {
            Image(picture, null, Modifier.size(42.dp).clip(RoundedCornerShape(6.dp)), contentScale = ContentScale.Fit)
        }
        Text(title, Modifier.weight(1f), color = Am.HomeInk, fontSize = 14.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun LinkPreviewCard(preview: AlightLinkPreview, picture: ImageBitmap?) {
    LinkProjectCard(preview.title, preview.description, picture)
}

@Composable
private fun LinkProjectCard(title: String, detail: String?, picture: ImageBitmap?) {
    val shape = RoundedCornerShape(16.dp)
    Row(
        Modifier.fillMaxWidth().background(Am.HomeBg, shape).padding(10.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val thumb = Modifier.size(76.dp).clip(RoundedCornerShape(10.dp))
        if (picture != null) Image(picture, null, thumb, contentScale = ContentScale.Fit)
        else Box(thumb.background(Am.HomePanel), contentAlignment = Alignment.Center) {
            Icon(HomeIcons.Link, null, Modifier.size(24.dp), tint = Am.HomeMid)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, color = Am.HomeInk, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
            detail?.let { Text(it, color = Am.HomeMid, fontSize = 12.sp, lineHeight = 16.sp, maxLines = 3, overflow = TextOverflow.Ellipsis) }
        }
    }
}
