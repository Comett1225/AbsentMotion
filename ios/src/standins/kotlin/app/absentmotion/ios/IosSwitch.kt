@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class, androidx.compose.ui.ExperimentalComposeUiApi::class)

package app.absentmotion.ios

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.UIKitInteropInteractionMode
import androidx.compose.ui.viewinterop.UIKitInteropProperties
import androidx.compose.ui.viewinterop.UIKitView
import app.absentmotion.ui.editor.panels.LocalOverlayDepth
import app.absentmotion.ui.editor.panels.NativeOverlay
import app.absentmotion.ui.editor.panels.NativeSwitch
import kotlinx.cinterop.useContents
import platform.UIKit.UISwitch

object IosSwitch {
    private val properties = UIKitInteropProperties(
        interactionMode = UIKitInteropInteractionMode.NonCooperative,
        placedAsOverlay = true,
    )

    private val nativeSize by lazy {
        UISwitch().intrinsicContentSize.useContents {
            maxOf(width.toFloat(), 51f).dp to maxOf(height.toFloat(), 31f).dp
        }
    }

    fun install() {
        NativeSwitch.draw = draw@{ on, enabled, tint, modifier, onChange ->
            val native = IosHost.native ?: return@draw false
            val change by rememberUpdatedState(onChange)
            val argb = tint.toArgb().toLong() and 0xffffffffL
            val depth = LocalOverlayDepth.current
            val uncovered = NativeOverlay.topDepth <= depth
            var visible by remember { mutableStateOf(true) }
            val (w, h) = nativeSize
            val showNative = uncovered && visible
            Box(
                modifier.size(w, h).onGloballyPositioned { coords ->
                    val vis = coords.boundsInWindow()
                    visible = coords.size.width > 0 && coords.size.height > 0 &&
                        vis.width >= coords.size.width - 2f && vis.height >= coords.size.height - 2f
                },
                contentAlignment = Alignment.Center,
            ) {
                if (showNative) {
                    UIKitView(
                        factory = {
                            native.toggle(on, argb) { next -> Main.post { change(next) } }.also {
                                native.setToggle(it, on, enabled, argb)
                            }
                        },
                        modifier = Modifier.matchParentSize(),
                        update = { native.setToggle(it, on, enabled, argb) },
                        properties = properties,
                    )
                } else {
                    val track by animateColorAsState(if (on) tint else Color(0x52787880), spring(stiffness = 500f), label = "iosTrack")
                    val thumbX by animateDpAsState(if (on) w - h + 2.dp else 2.dp, spring(dampingRatio = 0.82f, stiffness = 550f), label = "iosThumb")
                    Box(Modifier.matchParentSize().alpha(if (enabled) 1f else 0.45f).clip(CircleShape).background(track)) {
                        Box(Modifier.offset(thumbX, 2.dp).size(h - 4.dp).shadow(2.dp, CircleShape).background(Color.White, CircleShape))
                    }
                }
            }
            true
        }
    }
}
