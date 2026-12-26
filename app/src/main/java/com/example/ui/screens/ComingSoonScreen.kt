package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R

enum class ComingSoonSection(
  @param:DrawableRes val bannerRes: Int,
  @param:StringRes val titleRes: Int,
  @param:StringRes val contentDescriptionRes: Int,
  val testTagSuffix: String
) {
  RESEARCH_PAPERS(
    bannerRes = R.drawable.coming_soon_research_papers,
    titleRes = R.string.coming_soon_research_papers_title,
    contentDescriptionRes = R.string.coming_soon_research_papers_desc,
    testTagSuffix = "research_papers"
  ),
  CLINICAL_SKILLS(
    bannerRes = R.drawable.coming_soon_clinical_skills,
    titleRes = R.string.coming_soon_clinical_skills_title,
    contentDescriptionRes = R.string.coming_soon_clinical_skills_desc,
    testTagSuffix = "clinical_skills"
  ),
  SYLLABUS(
    bannerRes = R.drawable.coming_soon_syllabus,
    titleRes = R.string.coming_soon_syllabus_title,
    contentDescriptionRes = R.string.coming_soon_syllabus_desc,
    testTagSuffix = "syllabus"
  ),
  PREVIOUS_YEAR_PAPERS(
    bannerRes = R.drawable.coming_soon_previous_year_papers,
    titleRes = R.string.coming_soon_pyq_title,
    contentDescriptionRes = R.string.coming_soon_pyq_desc,
    testTagSuffix = "previous_year_papers"
  ),
  MSC_NURSING_SYLLABUS(
    bannerRes = R.drawable.coming_soon_msc_nursing_syllabus,
    titleRes = R.string.coming_soon_msc_syllabus_title,
    contentDescriptionRes = R.string.coming_soon_msc_syllabus_desc,
    testTagSuffix = "msc_nursing_syllabus"
  ),
  NP_NURSING_SYLLABUS(
    bannerRes = R.drawable.coming_soon_np_nursing_syllabus,
    titleRes = R.string.coming_soon_np_syllabus_title,
    contentDescriptionRes = R.string.coming_soon_np_syllabus_desc,
    testTagSuffix = "np_nursing_syllabus"
  )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ComingSoonScreen(
  section: ComingSoonSection,
  onBackClick: () -> Unit,
  modifier: Modifier = Modifier
) {
  BackHandler(onBack = onBackClick)

  val painter = painterResource(id = section.bannerRes)
  val intrinsicRatio = if (
    painter.intrinsicSize.isSpecified &&
    painter.intrinsicSize.width > 0f &&
    painter.intrinsicSize.height > 0f
  ) {
    painter.intrinsicSize.width / painter.intrinsicSize.height
  } else {
    3f
  }

  Scaffold(
    modifier = modifier
      .fillMaxSize()
      .testTag("coming_soon_screen_${section.testTagSuffix}"),
    containerColor = MaterialTheme.colorScheme.background,
    contentWindowInsets = WindowInsets.safeDrawing,
    topBar = {
      TopAppBar(
        title = {
          Text(
            text = stringResource(id = section.titleRes),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.testTag("coming_soon_title")
          )
        },
        navigationIcon = {
          IconButton(
            onClick = onBackClick,
            modifier = Modifier
              .minimumInteractiveComponentSize()
              .testTag("coming_soon_back_button")
          ) {
            Icon(
              imageVector = Icons.AutoMirrored.Filled.ArrowBack,
              contentDescription = stringResource(id = R.string.cd_navigate_back)
            )
          }
        },
        colors = TopAppBarDefaults.topAppBarColors(
          containerColor = MaterialTheme.colorScheme.background,
          titleContentColor = MaterialTheme.colorScheme.onBackground,
          navigationIconContentColor = MaterialTheme.colorScheme.onBackground
        )
      )
    }
  ) { innerPadding ->
    BoxWithConstraints(
      modifier = Modifier
        .fillMaxSize()
        .background(MaterialTheme.colorScheme.background)
        .padding(innerPadding)
        .padding(horizontal = 16.dp, vertical = 20.dp),
      contentAlignment = Alignment.Center
    ) {
      val maxBannerWidth = maxWidth.coerceAtMost(960.dp)
      val maxBannerHeight = maxHeight
      val fittedWidth = if (maxBannerHeight > 0.dp) {
        minOf(maxBannerWidth, maxBannerHeight * intrinsicRatio)
      } else {
        maxBannerWidth
      }

      Surface(
        modifier = Modifier
          .widthIn(max = fittedWidth)
          .fillMaxWidth()
          .heightIn(max = maxBannerHeight),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 2.dp,
        shadowElevation = 6.dp,
        border = BorderStroke(
          width = 1.dp,
          color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)
        )
      ) {
        Box(
          modifier = Modifier.fillMaxWidth(),
          contentAlignment = Alignment.Center
        ) {
          Image(
            painter = painter,
            contentDescription = stringResource(id = section.contentDescriptionRes),
            contentScale = ContentScale.Fit,
            modifier = Modifier
              .fillMaxWidth()
              .aspectRatio(intrinsicRatio)
              .testTag("coming_soon_banner_${section.testTagSuffix}")
          )
        }
      }
    }
  }
}
