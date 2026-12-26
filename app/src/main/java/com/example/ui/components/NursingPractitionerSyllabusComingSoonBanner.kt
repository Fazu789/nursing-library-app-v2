package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.outlined.Healing
import androidx.compose.material.icons.outlined.MedicalServices
import androidx.compose.material.icons.outlined.Medication
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.example.R

private const val NP_POSTER_ASPECT_RATIO = 1055f / 1491f

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun NursingPractitionerSyllabusComingSoonBanner(
  onClick: (() -> Unit)? = null,
  modifier: Modifier = Modifier,
  showExploreAction: Boolean = onClick != null,
  showDetailedNotice: Boolean = false,
  bannerTestTag: String = "np_syllabus_coming_soon_banner",
  imageTestTag: String = "${bannerTestTag}_artwork",
  badgeTestTag: String = "${bannerTestTag}_badge"
) {
  val colorScheme = MaterialTheme.colorScheme
  val isDarkTheme = colorScheme.surface.luminance() < 0.5f

  val gradientColors = if (isDarkTheme) {
    listOf(
      colorScheme.surface,
      colorScheme.surfaceVariant,
      colorScheme.tertiaryContainer.copy(alpha = 0.50f)
    )
  } else {
    listOf(
      colorScheme.surface,
      colorScheme.tertiaryContainer.copy(alpha = 0.42f),
      colorScheme.primaryContainer.copy(alpha = 0.34f)
    )
  }

  val borderColor = if (isDarkTheme) {
    colorScheme.tertiary.copy(alpha = 0.44f)
  } else {
    colorScheme.tertiary.copy(alpha = 0.28f)
  }

  val badgeContainerColor = if (isDarkTheme) {
    colorScheme.errorContainer
  } else {
    colorScheme.error
  }

  val badgeContentColor = if (isDarkTheme) {
    colorScheme.onErrorContainer
  } else {
    colorScheme.onError
  }

  BoxWithConstraints(
    modifier = modifier.fillMaxWidth(),
    contentAlignment = Alignment.Center
  ) {
    val isNarrow = maxWidth < 260.dp
    val isCompact = maxWidth < 360.dp
    val isExpanded = maxWidth >= 520.dp
    val posterWidth: Dp = when {
      isExpanded -> 148.dp
      isNarrow -> 116.dp
      isCompact -> 94.dp
      else -> 110.dp
    }
    val horizontalPadding: Dp = if (isExpanded) 20.dp else 14.dp
    val verticalPadding: Dp = if (isExpanded) 18.dp else 14.dp

    val cardModifier = Modifier
      .fillMaxWidth()
      .widthIn(max = 760.dp)
      .clip(RoundedCornerShape(20.dp))
      .let { base -> if (onClick != null) base.clickable(onClick = onClick) else base }
      .testTag(bannerTestTag)

    Card(
      modifier = cardModifier,
      shape = RoundedCornerShape(20.dp),
      colors = CardDefaults.cardColors(containerColor = colorScheme.surface),
      elevation = CardDefaults.cardElevation(defaultElevation = if (isDarkTheme) 2.dp else 3.dp),
      border = BorderStroke(1.dp, borderColor)
    ) {
      Box(
        modifier = Modifier
          .fillMaxWidth()
          .background(Brush.linearGradient(colors = gradientColors))
          .padding(horizontal = horizontalPadding, vertical = verticalPadding)
      ) {
        Column(
          modifier = Modifier.fillMaxWidth(),
          verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
          if (isNarrow) {
            Column(
              modifier = Modifier.fillMaxWidth(),
              horizontalAlignment = Alignment.CenterHorizontally,
              verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
              NpBannerEditorialContent(
                isExpanded = false,
                badgeContainerColor = badgeContainerColor,
                badgeContentColor = badgeContentColor,
                showExploreAction = showExploreAction && onClick != null,
                onClick = onClick,
                bannerTestTag = bannerTestTag,
                badgeTestTag = badgeTestTag,
                modifier = Modifier.fillMaxWidth()
              )
              NpBannerPosterFrame(
                posterWidth = posterWidth,
                isDarkTheme = isDarkTheme,
                imageTestTag = imageTestTag
              )
            }
          } else {
            Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.spacedBy(if (isExpanded) 18.dp else 12.dp),
              verticalAlignment = Alignment.CenterVertically
            ) {
              NpBannerPosterFrame(
                posterWidth = posterWidth,
                isDarkTheme = isDarkTheme,
                imageTestTag = imageTestTag
              )
              NpBannerEditorialContent(
                isExpanded = isExpanded,
                badgeContainerColor = badgeContainerColor,
                badgeContentColor = badgeContentColor,
                showExploreAction = showExploreAction && onClick != null,
                onClick = onClick,
                bannerTestTag = bannerTestTag,
                badgeTestTag = badgeTestTag,
                modifier = Modifier.weight(1f)
              )
            }
          }

          if (showDetailedNotice) {
            Surface(
              color = colorScheme.surface.copy(alpha = if (isDarkTheme) 0.72f else 0.86f),
              shape = RoundedCornerShape(12.dp),
              border = BorderStroke(1.dp, colorScheme.outlineVariant.copy(alpha = 0.6f)),
              modifier = Modifier.fillMaxWidth()
            ) {
              Text(
                text = stringResource(id = R.string.syllabus_np_coming_soon_body),
                style = MaterialTheme.typography.bodySmall,
                color = colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)
              )
            }
          }
        }
      }
    }
  }
}

@Composable
private fun NpBannerPosterFrame(
  posterWidth: Dp,
  isDarkTheme: Boolean,
  imageTestTag: String
) {
  val colorScheme = MaterialTheme.colorScheme
  Surface(
    modifier = Modifier
      .width(posterWidth)
      .aspectRatio(NP_POSTER_ASPECT_RATIO),
    shape = RoundedCornerShape(14.dp),
    color = colorScheme.surfaceVariant,
    shadowElevation = if (isDarkTheme) 2.dp else 4.dp,
    border = BorderStroke(
      width = 1.dp,
      color = colorScheme.outline.copy(alpha = if (isDarkTheme) 0.5f else 0.35f)
    )
  ) {
    Box {
      Image(
        painter = painterResource(id = R.drawable.coming_soon_np_nursing_syllabus),
        contentDescription = stringResource(id = R.string.coming_soon_np_syllabus_desc),
        contentScale = ContentScale.Crop,
        modifier = Modifier
          .fillMaxWidth()
          .aspectRatio(NP_POSTER_ASPECT_RATIO)
          .testTag(imageTestTag)
      )
      if (isDarkTheme) {
        Box(
          modifier = Modifier
            .matchParentSize()
            .background(Color.Black.copy(alpha = 0.14f))
        )
      }
    }
  }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun NpBannerEditorialContent(
  isExpanded: Boolean,
  badgeContainerColor: Color,
  badgeContentColor: Color,
  showExploreAction: Boolean,
  onClick: (() -> Unit)?,
  bannerTestTag: String,
  badgeTestTag: String,
  modifier: Modifier = Modifier
) {
  val colorScheme = MaterialTheme.colorScheme

  Column(
    modifier = modifier,
    verticalArrangement = Arrangement.spacedBy(8.dp)
  ) {
    // High-Contrast "Coming Soon" Badge
    Surface(
      color = badgeContainerColor,
      shape = RoundedCornerShape(50),
      modifier = Modifier.testTag(badgeTestTag)
    ) {
      Row(
        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp)
      ) {
        Icon(
          imageVector = Icons.Default.NotificationsActive,
          contentDescription = null,
          tint = badgeContentColor,
          modifier = Modifier.size(14.dp)
        )
        Text(
          text = stringResource(id = R.string.syllabus_coming_soon_badge),
          style = MaterialTheme.typography.labelSmall,
          fontWeight = FontWeight.ExtraBold,
          color = badgeContentColor,
          maxLines = 1
        )
      }
    }

    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
      Text(
        text = stringResource(id = R.string.coming_soon_np_syllabus_title),
        style = if (isExpanded) {
          MaterialTheme.typography.headlineSmall
        } else {
          MaterialTheme.typography.titleMedium
        },
        fontWeight = FontWeight.Bold,
        color = colorScheme.onSurface,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.testTag("${bannerTestTag}_title")
      )

      Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp)
      ) {
        Icon(
          imageVector = Icons.Outlined.MedicalServices,
          contentDescription = null,
          tint = colorScheme.tertiary,
          modifier = Modifier.size(15.dp)
        )
        Text(
          text = stringResource(id = R.string.np_syllabus_banner_program),
          style = MaterialTheme.typography.labelMedium,
          fontWeight = FontWeight.SemiBold,
          color = colorScheme.tertiary,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis
        )
      }
    }

    Text(
      text = stringResource(id = R.string.np_syllabus_banner_subtitle),
      style = MaterialTheme.typography.bodySmall,
      color = colorScheme.onSurfaceVariant,
      maxLines = if (isExpanded) 3 else 2,
      overflow = TextOverflow.Ellipsis
    )

    FlowRow(
      horizontalArrangement = Arrangement.spacedBy(6.dp),
      verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
      NpBannerFeatureChip(
        icon = Icons.Outlined.Healing,
        label = stringResource(id = R.string.np_syllabus_banner_chip_clinical)
      )
      NpBannerFeatureChip(
        icon = Icons.Outlined.Medication,
        label = stringResource(id = R.string.np_syllabus_banner_chip_pharmacology)
      )
      NpBannerFeatureChip(
        icon = Icons.Default.CheckCircle,
        label = stringResource(id = R.string.np_syllabus_banner_chip_assessment)
      )
    }

    if (showExploreAction && onClick != null) {
      Spacer(modifier = Modifier.height(2.dp))
      Surface(
        color = colorScheme.primary,
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier
          .defaultMinSize(minHeight = 48.dp)
          .clip(RoundedCornerShape(10.dp))
          .clickable(onClick = onClick)
          .testTag("${bannerTestTag}_cta")
      ) {
        Row(
          modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
          Text(
            text = stringResource(id = R.string.np_syllabus_banner_cta),
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Bold,
            color = colorScheme.onPrimary,
            maxLines = 1
          )
          Icon(
            imageVector = Icons.AutoMirrored.Filled.ArrowForward,
            contentDescription = null,
            tint = colorScheme.onPrimary,
            modifier = Modifier.size(16.dp)
          )
        }
      }
    }
  }
}

@Composable
private fun NpBannerFeatureChip(
  icon: ImageVector,
  label: String
) {
  Surface(
    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.88f),
    shape = RoundedCornerShape(8.dp),
    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.35f))
  ) {
    Row(
      modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
      Icon(
        imageVector = icon,
        contentDescription = null,
        tint = MaterialTheme.colorScheme.tertiary,
        modifier = Modifier.size(13.dp)
      )
      Text(
        text = label,
        style = MaterialTheme.typography.labelSmall,
        fontWeight = FontWeight.Medium,
        color = MaterialTheme.colorScheme.onSurface,
        maxLines = 1
      )
    }
  }
}
