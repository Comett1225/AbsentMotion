package app.absentmotion.ui.editor

import app.absentmotion.ui.editor.panels.typeOnDoubleTap
import app.absentmotion.ui.editor.panels.buttonLabel
import androidx.compose.ui.draw.clip
import app.absentmotion.ui.tutorial.tutorialGuard

import app.absentmotion.ui.tutorial.tutorialTarget
import app.absentmotion.platform.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import kotlinx.coroutines.flow.first
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import app.absentmotion.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.absentmotion.editor.EditorPanel
import app.absentmotion.editor.EditorState
import app.absentmotion.engine.FONT_WEIGHT_EFFECT
import app.absentmotion.fonts.FontAxis
import app.absentmotion.fonts.FontChoices
import app.absentmotion.fonts.FontLibrary
import app.absentmotion.fonts.FontName
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import app.absentmotion.model.*
import app.absentmotion.ui.editor.panels.ColorPicker
import app.absentmotion.ui.editor.panels.ColourSwatch
import app.absentmotion.ui.editor.panels.ThinSlider
import app.absentmotion.ui.editor.panels.askNumber
import app.absentmotion.ui.theme.Am
import app.absentmotion.ui.theme.Swap
import app.absentmotion.ui.theme.enterFade
import app.absentmotion.ui.theme.withUiFont
import kotlin.math.roundToInt
import androidx.compose.ui.res.stringResource
import app.absentmotion.R
import app.absentmotion.ui.HoldName

private val TextControl get() = Am.Button
private val TextSizes = listOf(5, 6, 7, 8, 9, 10, 11, 12, 14, 16, 18, 20, 24, 28, 32, 36, 40, 48, 56, 64, 72, 80, 96, 112, 144)

internal class TextEditUi {
    var browser by mutableStateOf(false)
    val focus = FocusRequester()
    var imeShown = false
    var fieldFocused by mutableStateOf(false)
    var restoreIme = true
    var modalRestore = false

    fun reset() {
        imeShown = false
        fieldFocused = false
        restoreIme = true
        modalRestore = false
    }

    fun refocus(keyboard: androidx.compose.ui.platform.SoftwareKeyboardController?) {
        runCatching { focus.requestFocus() }
        keyboard?.show()
    }
}

internal fun imeWanted(shown: Boolean, visible: Boolean, browsing: Boolean, fieldFocused: Boolean): Boolean =
    if (fieldFocused && !browsing) visible else shown

@Composable
internal fun TextFontBrowser(state: EditorState, ui: TextEditUi) {
    val context = LocalContext.current
    val library = remember { state.engine.fonts ?: FontLibrary(context) }
    FontBrowser(library, onSelect = { name ->
        library.remember(name)
        state.editSelected { it.withFont(name).withoutStillFontAxes() }
        ui.browser = false
    }, onClose = { ui.browser = false })
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TextEditor(state: EditorState, ui: TextEditUi = remember { TextEditUi() }, embedded: Boolean = false) {
    val layer = state.selected ?: return
    val context = LocalContext.current
    val library = remember { state.engine.fonts ?: FontLibrary(context) }
    val scope = rememberCoroutineScope()
    val keyboard = LocalSoftwareKeyboardController.current
    var popup by remember { mutableStateOf("") }
    var leaving by remember { mutableStateOf(false) }
    LaunchedEffect(ui.browser) { if (!ui.browser) popup = "" }
    DisposableEffect(ui) {
        ui.reset()
        onDispose { ui.reset() }
    }
    val imeVisible = WindowInsets.isImeVisible
    LaunchedEffect(imeVisible, ui.fieldFocused) {
        ui.imeShown = imeWanted(ui.imeShown, imeVisible, ui.browser, ui.fieldFocused)
    }
    val modal = state.keypad != null || state.fullColor != null
    LaunchedEffect(modal) {
        if (modal) {
            if (!ui.modalRestore) ui.modalRestore = ui.imeShown
            keyboard?.hide()
        } else if (ui.modalRestore) {
            ui.modalRestore = false
            if (!ui.browser && !leaving) ui.refocus(keyboard)
        }
    }
    var closing by remember { mutableStateOf(false) }
    val finish = {
        if (!closing) {
            leaving = true; ui.imeShown = false; state.endGesture(); keyboard?.hide()
            if (embedded) state.panel = EditorPanel.Tools else closing = true
        }
    }
    LaunchedEffect(layer.id) { state.playing = false }
    BackHandler { if (popup.isNotEmpty()) popup = "" else finish() }
    DisposableEffect(layer.id) { onDispose { state.endGesture() } }
    val density = LocalDensity.current
    val navInsets = WindowInsets.navigationBars
    val imeInsets = WindowInsets.ime
    LaunchedEffect(closing) {
        if (!closing) return@LaunchedEffect
        kotlinx.coroutines.withTimeoutOrNull(700) {
            androidx.compose.runtime.snapshotFlow { imeInsets.getBottom(density) > navInsets.getBottom(density) }.first { !it }
        }
        state.panel = EditorPanel.Tools
    }
    val imeNow = if (embedded) 0.dp else with(density) { (imeInsets.getBottom(density) - navInsets.getBottom(density)).coerceAtLeast(0).toDp() }
    val screen = androidx.compose.ui.platform.LocalConfiguration.current
    val wanted = if (isTablet(screen.smallestScreenWidthDp)) maxOf(280, screen.screenHeightDp * 2 / 5).dp else 280.dp
    BoxWithConstraints(if (embedded) Modifier.fillMaxSize().background(Am.Panel) else Modifier.fillMaxSize().background(Am.TopBar).systemBarsPadding().displayCutoutPadding()) {
        val restPreview = maxHeight - 42.dp - 46.dp - lowerPanelHeight(maxHeight, wanted)
        val previewHeight = minOf(restPreview, maxHeight - 42.dp - 60.dp - imeNow).coerceAtLeast(0.dp)
        if (ui.browser && !embedded) {
            Box(Modifier.fillMaxSize().imePadding().enterFade(rise = 12.dp)) { TextFontBrowser(state, ui) }
        } else {
            Column(Modifier.fillMaxSize().padding(bottom = imeNow)) {
                Row(Modifier.fillMaxWidth().height(42.dp).background(Am.Deepest), verticalAlignment = Alignment.CenterVertically) {
                    val alignIcon = when (layer.textAlign) { "center" -> TextIcons.Centre; "right" -> TextIcons.Right; "justify" -> TextIcons.Justify; else -> TextIcons.Left }
                    Box(Modifier.padding(1.5.dp).width(38.dp).fillMaxHeight().clip(RoundedCornerShape(2.dp)).background(TextControl).tutorialGuard().clickable {
                        val alignments = listOf("left", "center", "right", "justify")
                        state.editSelected { it.withTextAlign(alignments[(alignments.indexOf(it.textAlign) + 1) % alignments.size]) }
                    }, contentAlignment = Alignment.Center) {
                        DeskTip(stringResource(R.string.text_alignment)) { Icon(alignIcon, stringResource(R.string.text_alignment), Modifier.size(24.dp), tint = Am.OnDark) }
                        HoldName(stringResource(R.string.text_alignment))
                    }
                    Row(Modifier.padding(1.5.dp).weight(1f).fillMaxHeight().background(TextControl).tutorialGuard().clickable { popup = if (popup == "font") "" else "font" },
                        verticalAlignment = Alignment.CenterVertically) {
                        Text(FontName.parse(layer.font).label, Modifier.weight(1f).padding(start = 6.dp), fontSize = 16.sp, fontFamily = rememberFontFamily(library, layer.font),
                            color = if (popup == "font") Am.Accent else Am.OnDark, maxLines = 1)
                        Icon(if (popup == "font") TextIcons.Up else TextIcons.Down, null, Modifier.padding(horizontal = 6.dp).size(16.dp),
                            tint = if (popup == "font") Am.Accent else Am.OnDark)
                    }
                    Row(Modifier.padding(1.5.dp).width(80.dp).fillMaxHeight().background(TextControl).tutorialGuard().clickable {
                        popup = if (popup == "size") "" else "size"
                    }, verticalAlignment = Alignment.CenterVertically) {
                        Text("${layer.textSize.roundToInt()}pt", Modifier.weight(1f).padding(start = 6.dp), color = if (popup == "size") Am.Accent else Am.OnDark, fontSize = 16.sp)
                        Icon(if (popup == "size") TextIcons.DownOutline else TextIcons.Down, null, Modifier.padding(horizontal = 6.dp).size(16.dp),
                            tint = if (popup == "size") Am.Accent else Am.OnDark)
                    }
                    Box(Modifier.padding(1.5.dp).width(38.dp).fillMaxHeight().background(TextControl).tutorialGuard().buttonLabel(stringResource(R.string.color)).clickable { popup = if (popup == "color") "" else "color" }, contentAlignment = Alignment.Center) {
                        ColourSwatch(layer.fillColor, 24.dp)
                        HoldName(stringResource(R.string.color))
                    }
                    FontIconButton(TextIcons.Tick, stringResource(R.string.done), Modifier.tutorialTarget("text_done"), tint = Am.Accent,
                        onClick = { if (popup.isNotEmpty()) popup = "" else finish() })
                }
                if (!embedded) {
                    Preview(state, Modifier.fillMaxWidth().height(previewHeight))
                    Spacer(Modifier.weight(1f))
                }
                TextContent(state, layer, ui, Modifier.fillMaxWidth().height(if (embedded) 132.dp else 60.dp).tutorialTarget("text_field"))
            }
            if (popup.isNotEmpty() && state.eyedropper == null) Box(Modifier.fillMaxSize().padding(top = 42.dp).tutorialGuard().clickable(interactionSource = null, indication = null) { popup = "" })
            Swap(popup, Modifier.fillMaxSize(), rise = (-8).dp) {
                when (popup) {
                    "size" -> {
                        val index = TextSizes.indexOfFirst { it >= layer.textSize.roundToInt() }.let { if (it < 0) TextSizes.lastIndex else it }
                        Row(Modifier.padding(top = 42.dp).fillMaxWidth().height(40.dp).background(TextControl), verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.padding(start = 6.dp).width(54.dp).height(30.dp).clip(RoundedCornerShape(4.dp)).background(Am.Field).tutorialGuard().typeOnDoubleTap {
                                state.askNumber("", layer.textSize, "", 1f, 1000f) { v -> state.editSelected { it.withTextSize(v) } }
                            }, contentAlignment = Alignment.Center) {
                                Text(app.absentmotion.ui.editor.panels.formatPlain(layer.textSize), color = Am.Accent, fontSize = 14.sp, maxLines = 1, softWrap = false)
                            }
                            ThinSlider(index.toFloat(), { value -> state.editSelected("text-size") { it.withTextSize(TextSizes[value.roundToInt()].toFloat()) } },
                                Modifier.weight(1f).padding(horizontal = 9.dp),
                                valueRange = 0f..TextSizes.lastIndex.toFloat(),
                                onValueChangeFinished = { state.endGesture() })
                        }
                    }
                    "font" -> Column(Modifier.padding(top = 42.dp).fillMaxWidth().background(TextControl).verticalScroll(rememberScrollState())) {
                        FontStrip(library, layer.font, Modifier,
                            onPick = { name -> scope.launch {
                                if (library.resolve(name, download = true) == null && FontName.parse(name).source == "googlefonts") {
                                    app.absentmotion.platform.Toast.makeText(context, context.getString(R.string.font_load_failed_body), app.absentmotion.platform.Toast.LENGTH_LONG).show()
                                } else { library.remember(name); state.edit { it.update(layer.id, state.sampleMs) { l -> l.withFont(name).withoutStillFontAxes() } } }
                            } },
                            onViewAll = { ui.restoreIme = ui.imeShown; keyboard?.hide(); ui.browser = true })
                        FontStyleRows(state, layer, library)
                    }
                    "color" -> ColorPicker(state, layer, Modifier.align(Alignment.TopEnd).padding(top = 42.dp).size(304.dp, 128.dp).background(Am.Panel))
                }
            }
        }
        state.keypad?.let { ValueKeypad(it, onClose = { state.keypad = null }, Modifier.fillMaxSize()) }
    }
}

@Composable
private fun TextContent(state: EditorState, layer: Layer, ui: TextEditUi, modifier: Modifier) {
    val keyboard = LocalSoftwareKeyboardController.current
    var value by remember(layer.id) { mutableStateOf(TextFieldValue(layer.content, TextRange(layer.content.length))) }
    var sent by remember(layer.id) { mutableStateOf(layer.content) }
    if (layer.content != sent) {
        sent = layer.content
        value = TextFieldValue(layer.content, TextRange(layer.content.length))
    }
    LaunchedEffect(layer.id, ui.browser) {
        if (ui.browser) return@LaunchedEffect
        val restore = ui.restoreIme
        ui.restoreIme = true
        if (restore) ui.refocus(keyboard)
    }
    val hint = stringResource(R.string.enter_your_text_here)
    Box(modifier.background(Am.TimelineBg).padding(4.dp).border(1.dp, Am.Accent.copy(alpha = .5f), RoundedCornerShape(2.dp)), contentAlignment = Alignment.CenterStart) {
        BasicTextField(value, { typed ->
            val next = typed.copy(text = typed.text.withPlainLineBreaks())
            value = next
            if (next.text != sent) {
                sent = next.text
                state.editSelected("text-content") { it.withContent(next.text) }
            }
        },
            Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 2.dp).onFocusChanged { ui.fieldFocused = it.isFocused }.focusRequester(ui.focus)
                .semantics { if (value.text.isEmpty()) contentDescription = hint },
            textStyle = TextStyle(color = Am.OnDark, fontSize = 18.sp, textDirection = androidx.compose.ui.text.style.TextDirection.Content).withUiFont(), cursorBrush = SolidColor(Am.Accent),
            decorationBox = { inner -> if (value.text.isEmpty()) Text(hint, color = Am.OnDarkDim, fontSize = 18.sp); inner() })
    }
}

@Composable
private fun FontStrip(library: FontLibrary, current: String, modifier: Modifier, onPick: (String) -> Unit, onViewAll: () -> Unit) {
    val built = remember { arrayOfNulls<Pair<List<String>, List<String>>>(1) }
    val (recent, favourites) = built[0]?.takeIf { (r, f) -> current.isEmpty() || current in r || current in f } ?: run {
        val favourites = library.favourites.sortedBy { it.lowercase() }
        val dedupe = favourites.take(3)
        val recent = library.recent.filterNot { it in dedupe }
        val count = if (favourites.isEmpty()) recent.size else maxOf(6 - favourites.size, 3)
        val shown = recent.take(count).let { if (current.isEmpty() || current in it + dedupe) it else listOf(current) + recent.take((count - 1).coerceAtLeast(0)) }
        (shown to favourites).also { built[0] = it }
    }
    Column(modifier.fillMaxWidth()) {
        LazyRow(Modifier.fillMaxWidth().height(68.dp).background(TextControl)) {
            itemsIndexed(recent + favourites) { index, name ->
                val header = when { index == 0 && recent.isNotEmpty() -> TextIcons.Recent; index == recent.size -> TextIcons.FilledStar; else -> null }
                val active = name == current
                Row(Modifier.width(if (header != null) 85.dp else 65.dp).fillMaxHeight()
                    .then(if (header != null) Modifier.background(Brush.horizontalGradient(listOf(Am.Chosen.copy(alpha = 0.69f), Am.Chosen.copy(alpha = 0f))), RoundedCornerShape(topStart = 5.dp, bottomStart = 5.dp)) else Modifier)) {
                    if (header != null) Icon(header, null, Modifier.width(20.dp).fillMaxHeight().padding(2.dp), tint = if (header == TextIcons.FilledStar) Am.Favorite else Am.OnDark)
                    Column(Modifier.width(65.dp).fillMaxHeight().padding(3.dp).clip(RoundedCornerShape(5.dp))
                        .border(if (active) 1.dp else 0.dp, if (active) Am.Accent else Color.Transparent, RoundedCornerShape(5.dp))
                        .tutorialGuard().clickable { onPick(name) }.padding(horizontal = 2.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        FontPreview(library, name, "Abc", Modifier.fillMaxWidth().height(35.dp))
                        Text(FontName.parse(name).label, color = if (active) Am.Accent else Am.OnDark, fontSize = deskSp(9f), lineHeight = 10.sp, maxLines = 2,
                            overflow = androidx.compose.ui.text.style.TextOverflow.MiddleEllipsis, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                    }
                }
            }
        }
        Row(Modifier.height(33.dp).background(TextControl).tutorialGuard().clickable(onClick = onViewAll).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(TextIcons.ViewAll, null, Modifier.size(20.dp), tint = Am.OnDark)
            Spacer(Modifier.width(5.dp))
            Text(stringResource(R.string.show_all_fonts), color = Am.OnDark, fontSize = 16.sp)
        }
    }
}

@Composable
private fun FontStyleRows(state: EditorState, layer: Layer, library: FontLibrary) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val downloads by library.revision.collectAsState()
    val choices by produceState<FontChoices?>(null, layer.font, downloads) { value = withContext(Dispatchers.IO) { library.choices(layer.font) } }
    val found = choices ?: return
    val weight = found.axes.firstOrNull { it.tag == "wght" }
    val others = found.axes.filter { it.tag != "wght" }
    var advanced by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth()) {
        if (weight != null) {
            val effect = layer.effects.indexOfLast { it["id"] == FONT_WEIGHT_EFFECT && it["hidden"] != "true" }
            val name = FontName.parse(layer.font)
            AxisRow(state, layer, stringResource(R.string.font_weight), if (effect >= 0) PropRef.effect(effect, "weight") else fontAxisRef("wght"),
                layer.textWeight ?: if (name.source == "imported") weight.default else name.weight.toFloat(), weight.min.coerceAtLeast(1f), weight.max.coerceAtMost(1000f)) { l, v ->
                if (effect >= 0) l.withEffect(effect) { it.withEffectProperty("weight", "float", formatFloats(floatArrayOf(v)), l.t, l.snap) } else l.withFontAxis("wght", v)
            }
        } else if (found.weights.isNotEmpty()) {
            val stops = found.weights.keys.toList()
            val at = found.weights.entries.indexOfFirst { it.value == layer.font }.takeIf { it >= 0 } ?: stops.indexOf(FontName.parse(layer.font).weight).coerceAtLeast(0)
            Row(Modifier.fillMaxWidth().height(40.dp), verticalAlignment = Alignment.CenterVertically) {
                AxisName(stringResource(R.string.font_weight))
                AxisValue("${stops[at]}") {}
                ThinSlider(at.toFloat(), { v ->
                    val pick = found.weights.getValue(stops[v.roundToInt().coerceIn(stops.indices)])
                    if (pick != layer.font) scope.launch {
                        if (library.resolve(pick, download = true) == null && FontName.parse(pick).source == "googlefonts")
                            app.absentmotion.platform.Toast.makeText(context, context.getString(R.string.font_load_failed_body), app.absentmotion.platform.Toast.LENGTH_LONG).show()
                        else state.editSelected("font-weight") { it.withFont(pick) }
                    }
                }, Modifier.weight(1f).padding(horizontal = 9.dp), valueRange = 0f..(stops.size - 1f), onValueChangeFinished = { state.endGesture() })
                Spacer(Modifier.width(36.dp))
            }
        }
        if (others.isNotEmpty()) {
            Row(Modifier.fillMaxWidth().height(34.dp).tutorialGuard().clickable { advanced = !advanced }.padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.shape_param_advanced), Modifier.weight(1f), color = if (advanced) Am.Accent else Am.OnDark, fontSize = 14.sp, maxLines = 1)
                Icon(if (advanced) TextIcons.Up else TextIcons.Down, null, Modifier.padding(horizontal = 6.dp).size(16.dp), tint = if (advanced) Am.Accent else Am.OnDark)
            }
            if (advanced) {
                val axes = layer.fontAxes
                others.forEach { axis ->
                    AxisRow(state, layer, axisLabel(axis), fontAxisRef(axis.tag), axes[axis.tag] ?: axis.default, axis.min, axis.max) { l, v -> l.withFontAxis(axis.tag, v) }
                }
            }
        }
    }
}

@Composable
private fun axisLabel(axis: FontAxis): String = when (axis.tag) {
    "wdth" -> stringResource(R.string.font_axis_width)
    "slnt" -> stringResource(R.string.font_axis_slant)
    "ital" -> stringResource(R.string.font_axis_italic)
    "opsz" -> stringResource(R.string.font_axis_optical_size)
    else -> axis.name ?: axis.tag.trim()
}

@Composable
private fun AxisName(text: String) = Text(text, Modifier.padding(start = 8.dp).width(76.dp), color = Am.OnDark, fontSize = 13.sp, maxLines = 1,
    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)

@Composable
private fun AxisValue(text: String, type: () -> Unit) {
    Box(Modifier.width(54.dp).height(30.dp).clip(RoundedCornerShape(4.dp)).background(Am.Field).tutorialGuard().typeOnDoubleTap(onType = type), contentAlignment = Alignment.Center) {
        Text(text, color = Am.Accent, fontSize = 14.sp, maxLines = 1, softWrap = false)
    }
}

@Composable
private fun AxisRow(state: EditorState, layer: Layer, label: String, ref: PropRef, value: Float, min: Float, max: Float, set: (Layer, Float) -> Layer) {
    val shown = value.coerceIn(min, max)
    val fine = max - min < 20f
    fun step(v: Float) = if (fine) (v * 10).roundToInt() / 10f else v.roundToInt().toFloat()
    Row(Modifier.fillMaxWidth().height(40.dp), verticalAlignment = Alignment.CenterVertically) {
        AxisName(label)
        AxisValue(app.absentmotion.ui.editor.panels.formatPlain(step(shown))) { state.askNumber(label, step(shown), "", min, max) { v -> state.editSelected { set(it, v) } } }
        ThinSlider(shown, { v -> state.editSelected("font-axis-${ref.name}") { set(it, step(v)) } }, Modifier.weight(1f).padding(horizontal = 9.dp),
            valueRange = min..max, onValueChangeFinished = { state.endGesture() })
        val keyed = layer.onKeyframe(ref)
        val description = stringResource(if (keyed) R.string.a11y_remove_keyframe else R.string.a11y_add_keyframe)
        Box(Modifier.size(36.dp).tutorialGuard().clickable {
            state.editSelected { l -> (if (l.element(ref) == null) set(l, step(shown)) else l).withKeyframeToggled(ref, formatFloats(floatArrayOf(step(shown)))) }
        }, contentAlignment = Alignment.Center) {
            Icon(if (keyed) PanelIcons.KeyframeRemove else PanelIcons.Keyframe, description, Modifier.size(20.dp), tint = if (layer.keyframes(ref).isNotEmpty()) Am.Accent else Am.OnDark)
        }
    }
}
