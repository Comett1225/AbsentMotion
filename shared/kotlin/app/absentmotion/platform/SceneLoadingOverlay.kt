package app.absentmotion.platform

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.absentmotion.R
import app.absentmotion.ui.theme.Am
import kotlinx.coroutines.delay

@Composable
internal fun SceneLoadingOverlay(waiting: Boolean, key: Any? = null) {
    var showIndicator by remember(key) { mutableStateOf(false) }
    LaunchedEffect(waiting, key) {
        if (waiting) {
            delay(120)
            showIndicator = true
        } else {
            showIndicator = false
        }
    }
    AnimatedVisibility(
        visible = waiting,
        enter = EnterTransition.None,
        exit = fadeOut(tween(180)),
    ) {
        Box(
            Modifier.fillMaxSize().background(Am.PreviewBg),
            contentAlignment = Alignment.Center,
        ) {
            AnimatedVisibility(
                visible = showIndicator,
                enter = fadeIn(tween(160)),
                exit = fadeOut(tween(120)),
            ) {
                Box(
                    Modifier
                        .background(Am.Panel.copy(alpha = 0.9f), RoundedCornerShape(14.dp))
                        .padding(horizontal = 18.dp, vertical = 14.dp),
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(28.dp),
                            color = Am.Accent,
                            strokeWidth = 2.5.dp,
                        )
                        Text(
                            text = stringResource(R.string.about_loading),
                            color = Am.OnDark.copy(alpha = 0.85f),
                            fontSize = 13.sp,
                        )
                    }
                }
            }
        }
    }
}
