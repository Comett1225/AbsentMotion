package app.absentmotion.ui.editor

import android.Manifest
import app.absentmotion.ui.theme.scrimClose
import app.absentmotion.ui.theme.windowFade
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import app.absentmotion.R
import app.absentmotion.audio.AudioTake
import app.absentmotion.audio.declaration
import app.absentmotion.editor.EditorState
import app.absentmotion.editor.addRecording
import app.absentmotion.platform.Log
import app.absentmotion.platform.sheetDialogProperties
import app.absentmotion.platform.startAudioTake
import app.absentmotion.ui.adaptive.deskLayout
import app.absentmotion.ui.editor.panels.buttonLabel
import app.absentmotion.ui.theme.Am
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

private enum class TakePhase { Ready, Starting, Recording, Stopping, Review, Saving }

private class TakeRequest {
    val stop = CompletableDeferred<Unit>()
    val use = Channel<Unit>(Channel.CONFLATED)
}

private val RecordRed = Color(0xFFE53935)

@Composable
internal fun RecordSheet(state: EditorState, onClose: () -> Unit, start: (Context) -> AudioTake = ::startAudioTake) {
    val context = LocalContext.current
    val activity = LocalActivity.current
    val close by rememberUpdatedState(onClose)
    val permission = Manifest.permission.RECORD_AUDIO
    val prefs = remember { context.getSharedPreferences("camera", Context.MODE_PRIVATE) }
    fun granted() = context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
    var allowed by remember { mutableStateOf(granted()) }
    var refused by remember { mutableStateOf(prefs.getBoolean("micRefused", false)) }
    val blocked = !allowed && refused && activity?.shouldShowRequestPermissionRationale(permission) != true
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        allowed = ok
        refused = !ok
        prefs.edit().putBoolean("micRefused", !ok).apply()
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { allowed = granted() }
    LaunchedEffect(Unit) { if (!allowed && !refused) launcher.launch(permission) }
    fun ask() {
        if (blocked) context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)))
        else launcher.launch(permission)
    }

    var request by remember { mutableStateOf<TakeRequest?>(null) }
    var phase by remember { mutableStateOf(TakePhase.Ready) }
    var elapsed by remember { mutableLongStateOf(0L) }
    var live by remember { mutableStateOf<AudioTake?>(null) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(request) {
        val current = request ?: return@LaunchedEffect
        var take: AudioTake? = null
        try {
            withContext(Dispatchers.IO) { take = start(context.applicationContext) }
            val audio = checkNotNull(take)
            live = audio
            phase = TakePhase.Recording
            current.stop.await()
            live = null
            withContext(Dispatchers.IO) { audio.stop() }
            val media = checkNotNull(audio.declaration(context))
            elapsed = media.duration / 1000
            phase = TakePhase.Review
            while (true) {
                current.use.receive()
                state.addingMedia = true
                val added = try { state.addRecording(context, media) } finally { state.addingMedia = false }
                if (added) {
                    close()
                    break
                }
                phase = TakePhase.Review
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("AMAudio", "Audio recording failed", e)
            live = null
            elapsed = 0L
            failed = true
            phase = TakePhase.Ready
        } finally {
            withContext(NonCancellable + Dispatchers.IO) { take?.close() }
        }
    }
    val view = LocalView.current
    DisposableEffect(live != null) {
        view.keepScreenOn = live != null
        onDispose { view.keepScreenOn = false }
    }
    LaunchedEffect(live) {
        if (live == null) return@LaunchedEffect
        val started = System.nanoTime()
        while (true) {
            elapsed = (System.nanoTime() - started) / 1_000_000
            delay(100)
        }
    }

    fun dismiss() { if (phase != TakePhase.Saving) close() }
    val fade = app.absentmotion.ui.theme.rememberWindowFade(::dismiss)
    Dialog(fade::close, sheetDialogProperties()) {
        PhoneScreen(onDismiss = fade::close, sheet = true) {
            Box(Modifier.fillMaxSize().windowFade(fade).scrimClose(fade::close).systemBarsPadding(), if (deskLayout) Alignment.Center else Alignment.BottomCenter) {
                Column(
                    Modifier.fillMaxWidth().clip(SheetShape).background(Am.Panel).clickable(interactionSource = null, indication = null) {}.padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Row(Modifier.fillMaxWidth().height(48.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.audio_record), Modifier.weight(1f), color = Am.OnDark, fontSize = 17.sp, fontWeight = FontWeight.Bold)
                        BarButton(ChromeIcons.Close, stringResource(R.string.action_close), Modifier.size(40.dp), onClick = ::dismiss)
                    }
                    if (!allowed) {
                        Text(stringResource(R.string.audio_record_permission), color = Am.OnDark, fontSize = 15.sp)
                        Action(stringResource(if (blocked) R.string.camera_open_settings else R.string.sounds_permission_allow), Modifier.fillMaxWidth(), primary = true, onClick = ::ask)
                    } else {
                        Text(duration(elapsed), color = Am.OnDark, fontSize = 24.sp)
                        LevelMeter(live != null, Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)).background(Am.Deepest)) { left, right, dt ->
                            val peak = live?.peak ?: 0f
                            left.step(peak, dt)
                            right.step(peak, dt)
                        }
                        Box(Modifier.fillMaxWidth().height(76.dp), Alignment.Center) {
                            if (phase == TakePhase.Review || phase == TakePhase.Saving) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                Action(stringResource(R.string.audio_record_retake), Modifier.weight(1f), enabled = phase == TakePhase.Review) {
                                    request = null
                                    elapsed = 0L
                                    phase = TakePhase.Ready
                                }
                                Action(stringResource(R.string.palette_use), Modifier.weight(1f), primary = true, enabled = phase == TakePhase.Review && !state.addingMedia) {
                                    phase = TakePhase.Saving
                                    request?.use?.trySend(Unit)
                                }
                            } else {
                                val recording = phase == TakePhase.Recording || phase == TakePhase.Stopping
                                Box(
                                    Modifier.size(76.dp).border(4.dp, Am.OnDark, CircleShape).padding(8.dp).clip(CircleShape)
                                        .buttonLabel(stringResource(if (recording) R.string.stop else R.string.camera_start_recording))
                                        .clickable(enabled = phase == TakePhase.Ready || phase == TakePhase.Recording) {
                                            if (recording) {
                                                phase = TakePhase.Stopping
                                                request?.stop?.complete(Unit)
                                            } else {
                                                state.playing = false
                                                failed = false
                                                phase = TakePhase.Starting
                                                request = TakeRequest()
                                            }
                                        },
                                    Alignment.Center,
                                ) {
                                    if (recording) Box(Modifier.size(26.dp).background(RecordRed, RoundedCornerShape(5.dp)))
                                    else Box(Modifier.fillMaxSize().background(RecordRed, CircleShape))
                                }
                            }
                        }
                        Text(if (failed) stringResource(R.string.audio_record_failed) else "", Modifier.height(20.dp), color = Warning, fontSize = 13.sp)
                    }
                }
            }
        }
    }
}
