package com.example.ui.screens

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import kotlinx.coroutines.delay

@Composable
fun OpeningSplashScreen(
  onSplashFinished: () -> Unit,
  modifier: Modifier = Modifier
) {
  // Existing logo animation: subtle, elegant scale pulse
  val logoTransition = rememberInfiniteTransition(label = "splash_logo_transition")
  val logoScale by logoTransition.animateFloat(
    initialValue = 0.98f,
    targetValue = 1.02f,
    animationSpec = infiniteRepeatable(
      animation = tween(durationMillis = 1800, easing = FastOutSlowInEasing),
      repeatMode = RepeatMode.Reverse
    ),
    label = "splash_logo_scale"
  )

  // Fade-in animations for the two text elements without disturbing the existing logo animation
  var startTextAnimations by remember { mutableStateOf(false) }

  val welcomeAlpha by animateFloatAsState(
    targetValue = if (startTextAnimations) 1f else 0f,
    animationSpec = tween(durationMillis = 800, delayMillis = 200, easing = LinearOutSlowInEasing),
    label = "welcome_fade_in"
  )

  val titleAlpha by animateFloatAsState(
    targetValue = if (startTextAnimations) 1f else 0f,
    animationSpec = tween(durationMillis = 800, delayMillis = 500, easing = LinearOutSlowInEasing),
    label = "title_fade_in"
  )

  LaunchedEffect(Unit) {
    startTextAnimations = true
    delay(2800)
    onSplashFinished()
  }

  Box(
    modifier = modifier
      .fillMaxSize()
      .background(Color(0xFFFDFAF3)) // Existing cream background
      .clickable { onSplashFinished() } // Allow instant skip on tap
      .testTag("opening_splash_screen"),
    contentAlignment = Alignment.Center
  ) {
    Column(
      modifier = Modifier
        .fillMaxWidth()
        .safeDrawingPadding()
        .verticalScroll(rememberScrollState())
        .padding(horizontal = 24.dp, vertical = 16.dp),
      horizontalAlignment = Alignment.CenterHorizontally,
      verticalArrangement = Arrangement.Center
    ) {
      // 1. WELCOME above the logo in dark navy (#17324D)
      Text(
        text = "WELCOME",
        style = MaterialTheme.typography.titleMedium.copy(
          letterSpacing = 4.sp,
          fontWeight = FontWeight.Bold,
          fontSize = 18.sp
        ),
        color = Color(0xFF17324D).copy(alpha = welcomeAlpha),
        textAlign = TextAlign.Center,
        modifier = Modifier.testTag("splash_welcome_text")
      )

      Spacer(modifier = Modifier.height(28.dp))

      // 2. EXACT uploaded logo: medical cross, heartbeat, open book, colours, proportions 100% unchanged
      Image(
        painter = painterResource(id = R.drawable.nursing_symbol),
        contentDescription = "Nursing Library Logo",
        modifier = Modifier
          .size(220.dp)
          .graphicsLayer {
            scaleX = logoScale
            scaleY = logoScale
          }
          .testTag("splash_logo_image"),
        contentScale = ContentScale.Fit
      )

      Spacer(modifier = Modifier.height(28.dp))

      // 3. Nursing Library below the logo in deep teal (#168F83)
      Text(
        text = "Nursing Library",
        style = MaterialTheme.typography.headlineMedium.copy(
          fontWeight = FontWeight.ExtraBold,
          letterSpacing = 0.5.sp,
          fontSize = 28.sp
        ),
        color = Color(0xFF168F83).copy(alpha = titleAlpha),
        textAlign = TextAlign.Center,
        modifier = Modifier.testTag("splash_title_text")
      )
    }
  }
}
