package com.example.ui.components

import androidx.annotation.DrawableRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.outlined.Forum
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.social.SocialMediaConfig
import com.example.data.social.SocialMediaLinkHelper
import com.example.data.social.SocialMediaLinkItem
import com.example.data.social.SocialMediaPlatform

@DrawableRes
internal fun SocialMediaPlatform.iconRes(): Int = when (this) {
  SocialMediaPlatform.INSTAGRAM -> R.drawable.ic_social_instagram
  SocialMediaPlatform.WHATSAPP -> R.drawable.ic_social_whatsapp
}

@Composable
internal fun SocialMediaPlatform.localizedTitle(): String = when (this) {
  SocialMediaPlatform.INSTAGRAM -> stringResource(R.string.social_platform_instagram)
  SocialMediaPlatform.WHATSAPP -> stringResource(R.string.social_platform_whatsapp)
}

@Composable
internal fun SocialMediaPlatform.localizedSubtitle(): String = when (this) {
  SocialMediaPlatform.INSTAGRAM -> stringResource(R.string.social_platform_instagram_subtitle)
  SocialMediaPlatform.WHATSAPP -> stringResource(R.string.social_platform_whatsapp_subtitle)
}

internal fun SocialMediaPlatform.badgeBrush(): Brush = when (this) {
  SocialMediaPlatform.INSTAGRAM -> Brush.linearGradient(
    colors = listOf(Color(0xFFF58529), Color(0xFFDD2A7B), Color(0xFF8134AF))
  )
  SocialMediaPlatform.WHATSAPP -> Brush.linearGradient(
    colors = listOf(Color(0xFF25D366), Color(0xFF128C7E))
  )
}

internal fun SocialMediaPlatform.accentColor(): Color = when (this) {
  SocialMediaPlatform.INSTAGRAM -> Color(0xFFDD2A7B)
  SocialMediaPlatform.WHATSAPP -> Color(0xFF1FA855)
}

/**
 * Recognizable circular/rounded-square platform icon badge that remains crisp and vivid
 * in Light, Dark, and System Default Material 3 themes.
 */
@Composable
fun SocialPlatformIconBadge(
  platform: SocialMediaPlatform,
  size: Dp = 40.dp,
  iconSize: Dp = 22.dp,
  modifier: Modifier = Modifier
) {
  Box(
    modifier = modifier
      .size(size)
      .clip(RoundedCornerShape(12.dp))
      .background(platform.badgeBrush()),
    contentAlignment = Alignment.Center
  ) {
    Icon(
      painter = painterResource(id = platform.iconRes()),
      contentDescription = null,
      tint = Color.White,
      modifier = Modifier.size(iconSize)
    )
  }
}

/**
 * Reusable Material 3 "Connect With Us" section displayed in Student/Teacher Dashboard and Settings.
 *
 * - Automatically hides any platform that is missing, invalid, or disabled.
 * - Automatically hides the entire section if zero active valid platforms exist.
 * - Opens links in installed official apps first, with seamless browser fallback.
 */
@Composable
fun ConnectWithUsSection(
  config: SocialMediaConfig,
  sectionTagPrefix: String,
  modifier: Modifier = Modifier,
  onOpenLink: ((SocialMediaLinkItem) -> Boolean)? = null
) {
  val visibleLinks = remember(config) { config.visibleLinks() }
  if (visibleLinks.isEmpty()) return

  val context = LocalContext.current
  val colorScheme = MaterialTheme.colorScheme
  var launchErrorMessage by remember(config) { mutableStateOf<String?>(null) }

  Card(
    modifier = modifier
      .fillMaxWidth()
      .testTag("${sectionTagPrefix}_connect_with_us"),
    shape = RoundedCornerShape(16.dp),
    colors = CardDefaults.cardColors(containerColor = colorScheme.surface),
    elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
    border = BorderStroke(1.dp, colorScheme.outlineVariant.copy(alpha = 0.65f))
  ) {
    Column(
      modifier = Modifier
        .fillMaxWidth()
        .padding(16.dp),
      verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
      Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
      ) {
        Box(
          modifier = Modifier
            .size(34.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(colorScheme.primaryContainer),
          contentAlignment = Alignment.Center
        ) {
          Icon(
            imageVector = Icons.Outlined.Forum,
            contentDescription = null,
            tint = colorScheme.onPrimaryContainer,
            modifier = Modifier.size(18.dp)
          )
        }
        Column(modifier = Modifier.weight(1f)) {
          Text(
            text = stringResource(R.string.connect_with_us_title),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = colorScheme.onSurface
          )
          Text(
            text = stringResource(R.string.connect_with_us_subtitle),
            style = MaterialTheme.typography.bodySmall,
            color = colorScheme.onSurfaceVariant,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
          )
        }
      }

      Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        visibleLinks.forEach { item ->
          val title = item.platform.localizedTitle()
          val subtitle = item.platform.localizedSubtitle()
          val openCd = stringResource(R.string.social_open_link_cd, title)
          val fallbackError = stringResource(R.string.social_open_link_error, title)

          Surface(
            modifier = Modifier
              .fillMaxWidth()
              .defaultMinSize(minHeight = 56.dp)
              .clip(RoundedCornerShape(12.dp))
              .semantics { contentDescription = openCd }
              .clickable(role = Role.Button) {
                launchErrorMessage = null
                val launched = onOpenLink?.invoke(item)
                  ?: SocialMediaLinkHelper.openSocialLink(context, item.platform, item.url)
                if (!launched) {
                  launchErrorMessage = fallbackError
                }
              }
              .testTag("${sectionTagPrefix}_social_${item.platform.id}"),
            shape = RoundedCornerShape(12.dp),
            color = colorScheme.surfaceVariant.copy(alpha = 0.42f),
            border = BorderStroke(1.dp, item.platform.accentColor().copy(alpha = 0.25f))
          ) {
            Row(
              modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
              SocialPlatformIconBadge(
                platform = item.platform,
                size = 40.dp,
                iconSize = 21.dp
              )

              Column(modifier = Modifier.weight(1f)) {
                Text(
                  text = title,
                  style = MaterialTheme.typography.labelLarge,
                  fontWeight = FontWeight.Bold,
                  color = colorScheme.onSurface,
                  maxLines = 1,
                  overflow = TextOverflow.Ellipsis
                )
                Text(
                  text = subtitle,
                  style = MaterialTheme.typography.bodySmall,
                  color = colorScheme.onSurfaceVariant,
                  maxLines = 1,
                  overflow = TextOverflow.Ellipsis
                )
              }

              Icon(
                imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                contentDescription = null,
                tint = colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp)
              )
            }
          }
        }
      }

      launchErrorMessage?.let { errorMsg ->
        Text(
          text = errorMsg,
          style = MaterialTheme.typography.labelSmall,
          color = colorScheme.error,
          modifier = Modifier.testTag("${sectionTagPrefix}_social_launch_error")
        )
      }
    }
  }
}
