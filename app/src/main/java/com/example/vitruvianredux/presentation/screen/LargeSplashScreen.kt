package com.example.vitruvianredux.presentation.screen

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.vitruvianredux.R

/** Black splash with the Cable mark settling into place and a quiet wordmark. */
@Composable
fun LargeSplashScreen(visible: Boolean) {
    val config = LocalConfiguration.current
    @Suppress("DEPRECATION")
    val minDp = minOf(config.screenWidthDp, config.screenHeightDp)
    val logoSize = (minDp * 0.45f).dp

    val progress = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        progress.animateTo(1f, tween(durationMillis = 600, easing = FastOutSlowInEasing))
    }

    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(animationSpec = tween(200)),
        exit = fadeOut(animationSpec = tween(300))
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(colorResource(id = R.color.ic_launcher_background)),
            contentAlignment = Alignment.Center
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Image(
                    painter = painterResource(id = R.drawable.ic_launcher_foreground),
                    contentDescription = "Trainer+ logo",
                    modifier = Modifier
                        .size(logoSize)
                        .scale(0.92f + 0.08f * progress.value)
                        .alpha(progress.value)
                )
                Text(
                    text = buildAnnotatedString {
                        withStyle(SpanStyle(color = Color.White, fontWeight = FontWeight.Bold)) { append("Trainer") }
                        withStyle(SpanStyle(color = Color(0xFF00E5FF), fontWeight = FontWeight.Black)) { append("+") }
                    },
                    fontSize = 28.sp,
                    letterSpacing = (-0.5).sp,
                    modifier = Modifier.alpha(progress.value)
                )
                Text(
                    text = "for Vitruvian",
                    color = Color(0xFF8E98A8),
                    fontSize = 13.sp,
                    modifier = Modifier.alpha(progress.value)
                )
            }
        }
    }
}
