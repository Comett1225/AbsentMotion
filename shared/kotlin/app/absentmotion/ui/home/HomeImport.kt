package app.absentmotion.ui.home

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.absentmotion.R
import app.absentmotion.i18n.UiText
import app.absentmotion.i18n.text
import app.absentmotion.platform.Uri
import app.absentmotion.ui.theme.Am
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal val HomeProjectFileTypes = arrayOf("text/xml", "application/xml", "application/zip", "application/octet-stream")

@Composable
internal fun HomeImportRow(assets: Boolean, onClick: (() -> Unit)?, modifier: Modifier = Modifier, onLink: (() -> Unit)? = null) {
    val link = onLink?.takeIf { !assets }
    Row(modifier.fillMaxWidth().height(androidx.compose.foundation.layout.IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (onClick != null) HomeImportButton(HomeIcons.ImportFile, stringResource(if (assets) R.string.home_import_asset_row else R.string.home_import_project_row), Modifier.weight(1f), onClick)
        if (link != null) HomeImportButton(HomeIcons.Link, stringResource(R.string.home_import_link_row), Modifier.weight(1f), link)
    }
}

@Composable
private fun HomeImportButton(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, modifier: Modifier, onClick: () -> Unit) {
    Row(
        modifier.fillMaxHeight().heightIn(min = 48.dp).clip(RoundedCornerShape(12.dp)).background(Am.Card)
            .clickable(role = Role.Button, onClick = onClick).padding(horizontal = 14.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, Modifier.size(22.dp), tint = Am.Navy)
        Text(label, Modifier.weight(1f), color = Am.Navy, fontSize = 14.sp, lineHeight = 18.sp, fontWeight = FontWeight.Medium, maxLines = 2)
        Icon(HomeIcons.ChevronRight, null, Modifier.size(18.dp), tint = Am.HomeMid)
    }
}

@Composable
internal fun homeFileDropArea(enabled: Boolean, onFiles: suspend (List<Uri>) -> Unit): Modifier {
    var hovering by remember { mutableStateOf(false) }
    val target = homeFileDropTarget(enabled, { hovering = it }, onFiles)
    val accent = Am.HomeAccent
    return target.drawWithContent {
        drawContent()
        if (enabled && hovering) {
            val inset = 3.dp.toPx()
            val bounds = Size((size.width - inset * 2).coerceAtLeast(0f), (size.height - inset * 2).coerceAtLeast(0f))
            val corner = CornerRadius(12.dp.toPx())
            val start = Offset(inset, inset)
            drawRoundRect(accent.copy(alpha = 0.10f), start, bounds, corner)
            drawRoundRect(accent, start, bounds, corner, style = Stroke(2.dp.toPx()))
        }
    }
}

internal class HomeImportPill(val message: UiText)

internal class HomeImportPills {
    private val lock = Mutex()
    private val waiting = ArrayDeque<HomeImportPill>()
    var visible by mutableStateOf<List<HomeImportPill>>(emptyList())
        private set

    suspend fun receive(uris: List<Uri>, assets: Boolean, importFiles: suspend (List<Uri>, Boolean) -> List<UiText>) {
        lock.withLock {
            val messages = importFiles(uris, assets).map(::HomeImportPill)
            visible = (visible + messages.take(Limit)).takeLast(Limit)
            waiting.addAll(messages.drop(Limit))
        }
    }

    fun dismiss(pill: HomeImportPill) {
        if (pill in visible) visible = visible - pill + listOfNotNull(waiting.removeFirstOrNull())
    }

    private companion object {
        const val Limit = 3
    }
}

@Composable
internal fun HomeImportPillHost(pills: HomeImportPills, modifier: Modifier) {
    Column(
        modifier.padding(horizontal = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        for (pill in pills.visible) key(pill) {
            LaunchedEffect(pill) {
                delay(4000)
                pills.dismiss(pill)
            }
            ToastPill(pill.message.text(), Modifier.semantics { liveRegion = LiveRegionMode.Polite }, maxLines = 2)
        }
    }
}

@Composable
internal fun ToastPill(text: String, modifier: Modifier, maxLines: Int = Int.MAX_VALUE) {
    Text(
        text, modifier.widthIn(max = 520.dp).clip(RoundedCornerShape(20.dp)).background(Am.Field)
            .padding(horizontal = 18.dp, vertical = 10.dp),
        color = Am.OnDark, fontSize = 14.sp, maxLines = maxLines, overflow = TextOverflow.Ellipsis,
    )
}
