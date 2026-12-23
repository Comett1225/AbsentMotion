package app.absentmotion.ios

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import app.absentmotion.R
import app.absentmotion.library.AppSettings
import app.absentmotion.platform.LocalContext
import app.absentmotion.ui.home.DialogPill
import app.absentmotion.ui.home.UpdateAnswer
import app.absentmotion.ui.home.Updates
import app.absentmotion.ui.theme.Am

private const val SITE = "https://absentmotion.com/"

@Composable
internal fun IosUpdateAlert(settings: AppSettings) {
    val context = LocalContext.current
    val links = LocalUriHandler.current
    LaunchedEffect(settings.autoUpdateCheck) { if (settings.autoUpdateCheck) Updates.atStart(context, settings) }
    val answer = Updates.answer ?: return
    val close = { Updates.answer = null }
    Dialog(close) {
        Column(
            Modifier.widthIn(max = 420.dp).fillMaxWidth().background(Am.Card, RoundedCornerShape(16.dp)).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            when (answer) {
                is UpdateAnswer.Available -> {
                    Text(stringResource(R.string.update_available, answer.release.version), color = Am.HomeInk, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                    Text(stringResource(R.string.update_ios_body), color = Am.HomeInk, fontSize = 15.sp)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, androidx.compose.ui.Alignment.End)) {
                        DialogPill(stringResource(R.string.update_later), primary = false) { close() }
                        DialogPill(stringResource(R.string.update_open_website)) { close(); runCatching { links.openUri(SITE) } }
                    }
                }
                else -> {
                    Text(stringResource(if (answer == UpdateAnswer.Latest) R.string.update_latest else R.string.update_failed), color = Am.HomeInk, fontSize = 16.sp)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) { DialogPill(stringResource(R.string.ok)) { close() } }
                }
            }
        }
    }
}
