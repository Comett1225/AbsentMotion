package app.absentmotion.ui.editor

import androidx.compose.foundation.background
import app.absentmotion.ui.adaptive.deskLayout
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.res.stringResource
import app.absentmotion.R
import app.absentmotion.ui.theme.Am
import app.absentmotion.ui.theme.withUiFont
import kotlinx.coroutines.delay
import java.text.Normalizer
import java.util.Locale
import app.absentmotion.ui.HoldName

private val Marks = Regex("\\p{M}+")
private val Spaces = Regex("\\s+")

private val foldedTexts = object : LinkedHashMap<String, String>(256, 0.75f, true) {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>) = size > 4096
}

private val corpusTexts = java.util.concurrent.ConcurrentHashMap<String, String>()

private fun needsNormalization(text: String): Boolean {
    for (char in text) {
        if (char < '\u0080') continue
        val code = char.code
        if (code in 0x00C0..0x024F || code in 0x1E00..0x1EFF || code in 0x1F00..0x1FFF || code in 0x0370..0x052F || code in 0x2100..0x214F) return true
        val type = Character.getType(char)
        if (type == Character.NON_SPACING_MARK.toInt() || type == Character.COMBINING_SPACING_MARK.toInt() || type == Character.ENCLOSING_MARK.toInt()) return true
    }
    return false
}

private fun fold(text: String): String = when {
    text.all { it < '\u0080' } -> text.lowercase(Locale.ROOT)
    !needsNormalization(text) -> text.lowercase(Locale.ROOT)
    else -> Normalizer.normalize(text, Normalizer.Form.NFD).replace(Marks, "").lowercase(Locale.ROOT)
}

private fun folded(text: String): String = synchronized(foldedTexts) {
    foldedTexts.getOrPut(text) { fold(text) }
}

internal fun foldedSearchText(text: String): String {
    if (corpusTexts.size > 8192) corpusTexts.clear()
    return corpusTexts.computeIfAbsent(text) { fold(it) }
}

internal fun matchesFoldedSearch(query: String, foldedText: String): Boolean {
    val words = wordsOf(query)
    return words.isEmpty() || words.all { foldedText.contains(it) }
}

@Volatile private var lastWords: Pair<String, List<String>> = "" to emptyList()

private fun wordsOf(query: String): List<String> {
    val last = lastWords
    if (last.first == query) return last.second
    return folded(query).split(Spaces).filter { it.isNotEmpty() }.also { lastWords = query to it }
}

fun matchesSearch(query: String, text: String): Boolean {
    val words = wordsOf(query)
    if (words.isEmpty()) return true
    val field = folded(text)
    return words.all { field.contains(it) }
}

fun matchesSearch(query: String, vararg texts: String): Boolean {
    val words = wordsOf(query)
    if (words.isEmpty()) return true
    val fields = arrayOfNulls<String>(texts.size)
    for (word in words) {
        var found = false
        for (index in texts.indices) {
            val field = fields[index] ?: folded(texts[index]).also { fields[index] = it }
            if (field.contains(word)) {
                found = true
                break
            }
        }
        if (!found) return false
    }
    return true
}

@Composable
internal fun debounced(text: String, delayMs: Long = 250): String {
    var settled by remember { mutableStateOf(text) }
    var lastText by remember { mutableStateOf(text) }
    val incremental = text.startsWith(lastText) || lastText.startsWith(text)
    val changed = kotlin.math.abs(text.length - lastText.length)
    LaunchedEffect(text) {
        lastText = text
        if (text != settled && text.isNotBlank() && incremental && changed <= 1) delay(delayMs)
        settled = text
    }
    return if (text != settled && (!incremental || changed > 1 || text.isBlank())) text else settled
}

@Composable
internal fun SearchField(
    text: String,
    onChange: (String) -> Unit,
    modifier: Modifier,
    hint: String = stringResource(R.string.search_hint),
    background: Color = Am.Field,
    content: Color = Am.OnDark,
    faint: Color = Am.OnDarkDim,
    autoFocus: Boolean = false,
    onClose: (() -> Unit)? = null,
) {
    val focus = LocalFocusManager.current
    val requester = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(autoFocus) { if (autoFocus) requester.requestFocus() }
    val clearable = text.isNotEmpty() || onClose != null
    Row(modifier.clip(RoundedCornerShape(6.dp)).background(background).padding(start = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(TextIcons.Search, null, Modifier.size(16.dp), tint = faint)
        BasicTextField(
            text, onChange, Modifier.weight(1f).padding(start = 6.dp).focusRequester(requester).semantics { contentDescription = hint },
            textStyle = TextStyle(color = content, fontSize = 14.sp, textDirection = androidx.compose.ui.text.style.TextDirection.Content).withUiFont(), singleLine = true, cursorBrush = SolidColor(content),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search), keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }),
            decorationBox = { inner ->
                Box(contentAlignment = Alignment.CenterStart) {
                    if (text.isEmpty()) Text(hint, color = faint, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    inner()
                }
            },
        )
        Box(Modifier.size(if (!clearable && deskLayout) 8.dp else 48.dp).then(if (!clearable) Modifier else Modifier.clickable(role = androidx.compose.ui.semantics.Role.Button) {
            onChange("")
            if (onClose != null) onClose() else { requester.requestFocus(); keyboard?.show() }
        }), Alignment.Center) {
            if (clearable) {
                Icon(ChromeIcons.CloseThick, stringResource(R.string.search_clear), Modifier.size(16.dp), tint = content)
                HoldName(stringResource(R.string.search_clear))
            }
        }
    }
}

@Composable
internal fun NoMatches(query: String, @androidx.annotation.StringRes message: Int, modifier: Modifier, color: Color = Am.OnDarkDim, size: TextUnit = 13.sp) {
    Box(modifier, Alignment.Center) {
        Text(stringResource(message, query.trim()), Modifier.padding(horizontal = 12.dp), color = color, fontSize = size, maxLines = 3,
            textAlign = TextAlign.Center)
    }
}
