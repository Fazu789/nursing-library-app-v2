package com.example.ui.screens

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.BoundedPdfBitmapCache
import com.example.data.PdfPageDocument
import com.example.ui.theme.TealPrimary
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Computes the 1-based page number currently occupying the largest vertical slice
 * of the viewport inside [listState], matching Google Drive PDF Viewer behavior.
 */
internal fun computeDominantVisiblePage(listState: LazyListState, totalPages: Int): Int {
  if (totalPages <= 0) return 1
  val layoutInfo = listState.layoutInfo
  val visibleItems = layoutInfo.visibleItemsInfo
  if (visibleItems.isEmpty()) {
    return (listState.firstVisibleItemIndex + 1).coerceIn(1, totalPages)
  }
  val viewportStart = layoutInfo.viewportStartOffset
  val viewportEnd = layoutInfo.viewportEndOffset
  val dominantItem = visibleItems.maxByOrNull { item ->
    val visibleTop = item.offset.coerceAtLeast(viewportStart)
    val visibleBottom = (item.offset + item.size).coerceAtMost(viewportEnd)
    (visibleBottom - visibleTop).coerceAtLeast(0)
  }
  return ((dominantItem?.index ?: listState.firstVisibleItemIndex) + 1).coerceIn(1, totalPages)
}

/**
 * Computes the fractional vertical scroll offset (0f..0.99f) within the first visible page
 * so exact reading position can be restored across orientations and screen sizes.
 */
internal fun computeCurrentPageScrollFraction(listState: LazyListState): Float {
  val firstIndex = listState.firstVisibleItemIndex
  val firstItem = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == firstIndex }
    ?: return 0f
  if (firstItem.size <= 0) return 0f
  return (listState.firstVisibleItemScrollOffset.toFloat() / firstItem.size.toFloat()).coerceIn(0f, 0.99f)
}

/**
 * Continuous vertical-scrolling PDF viewport inspired by Google Drive PDF Viewer.
 *
 * Features:
 * - Sequential vertical scrolling of all pages in a single virtualized [LazyColumn]
 * - Two-finger pinch-to-zoom anchored around the pinch centroid (no gesture conflict with scrolling)
 * - Smooth animated double-tap zoom toggling between fit-to-width (1.0x) and zoomed-in (2.2x)
 * - Native horizontal & diagonal panning whenever zoomed above 1.0x
 * - Floating page indicator pill (e.g., 5/40) with tap-to-jump "Go to Page" dialog
 * - Memory-safe lazy page rendering backed by [BoundedPdfBitmapCache]
 */
@Composable
internal fun ContinuousPdfViewport(
  storageKey: String,
  pdfDocument: PdfPageDocument,
  totalPages: Int,
  listState: LazyListState,
  activeVisiblePage: Int,
  zoomLevel: Float,
  settledZoomBucket: Float,
  pageBitmapCache: BoundedPdfBitmapCache,
  viewportTag: String,
  pageSurfaceTag: String,
  onZoomChanged: (Float) -> Unit,
  onJumpToPage: (Int) -> Unit,
  modifier: Modifier = Modifier
) {
  val coroutineScope = rememberCoroutineScope()
  val horizontalScrollState = rememberScrollState()
  val currentZoomState = rememberUpdatedState(zoomLevel)
  val density = LocalDensity.current

  var showGoToPageDialog by remember { mutableStateOf(false) }

  // Reset horizontal pan cleanly when zoomed back to fit-to-width or smaller
  LaunchedEffect(zoomLevel <= 1.01f) {
    if (zoomLevel <= 1.01f && horizontalScrollState.value != 0) {
      horizontalScrollState.scrollTo(0)
    }
  }

  val navBottomPadding = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()

  BoxWithConstraints(
    modifier = modifier
      .fillMaxSize()
      .testTag(viewportTag)
  ) {
    val viewportWidth = maxWidth
    val viewportWidthPx = with(density) { viewportWidth.toPx() }
    val horizontalPadding = 12.dp
    val basePageWidth = (viewportWidth - horizontalPadding * 2).coerceAtLeast(220.dp)
    val zoomedPageWidth = basePageWidth * zoomLevel
    val contentWidth = maxOf(viewportWidth, zoomedPageWidth + horizontalPadding * 2)

    Box(
      modifier = Modifier
        .fillMaxSize()
        // Two-finger pinch-to-zoom + centroid-anchored pan; ignores 1-finger gestures so scroll/pan never conflict
        .pointerInput(storageKey, totalPages) {
          awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false)
            var pinchActive = false
            do {
              val event = awaitPointerEvent(PointerEventPass.Initial)
              val pressedCount = event.changes.count { it.pressed }
              if (pressedCount >= 2) {
                val zoomChange = event.calculateZoom()
                val panChange = event.calculatePan()
                if (!pinchActive && (abs(zoomChange - 1f) > 0.01f || panChange != Offset.Zero)) {
                  pinchActive = true
                }
                if (pinchActive) {
                  val oldZoom = currentZoomState.value
                  val newZoom = (oldZoom * zoomChange).coerceIn(0.8f, 3.0f)
                  if (newZoom != oldZoom) {
                    onZoomChanged(newZoom)
                    val centroid = event.calculateCentroid(useCurrent = true)
                    if (centroid != Offset.Unspecified) {
                      val scaleRatio = newZoom / oldZoom
                      val currentX = horizontalScrollState.value.toFloat()
                      val targetX = ((currentX + centroid.x) * scaleRatio - centroid.x - panChange.x)
                        .coerceAtLeast(0f)
                      horizontalScrollState.dispatchRawDelta(targetX - currentX)
                    }
                  } else if (panChange.x != 0f && oldZoom > 1.01f) {
                    horizontalScrollState.dispatchRawDelta(-panChange.x)
                  }
                  if (panChange.y != 0f) {
                    listState.dispatchRawDelta(-panChange.y)
                  }
                  event.changes.forEach { change ->
                    if (change.positionChanged()) change.consume()
                  }
                }
              }
            } while (event.changes.any { it.pressed })
          }
        }
        // Double-tap zoom (1.0x <-> 2.2x) smoothly animated toward the tapped X position
        .pointerInput(storageKey, viewportWidthPx) {
          detectTapGestures(
            onDoubleTap = { tapOffset ->
              val oldZoom = currentZoomState.value
              val targetZoom = if (oldZoom > 1.25f) 1.0f else 2.2f
              coroutineScope.launch {
                val anim = Animatable(oldZoom)
                val startScrollX = horizontalScrollState.value.toFloat()
                val scaleRatio = targetZoom / oldZoom
                val targetScrollX = if (targetZoom <= 1.01f) {
                  0f
                } else {
                  ((startScrollX + tapOffset.x) * scaleRatio - tapOffset.x).coerceAtLeast(0f)
                }
                var lastScrollX = startScrollX
                anim.animateTo(
                  targetValue = targetZoom,
                  animationSpec = tween(durationMillis = 220, easing = FastOutSlowInEasing)
                ) {
                  onZoomChanged(value)
                  val fraction = if (targetZoom == oldZoom) {
                    1f
                  } else {
                    ((value - oldZoom) / (targetZoom - oldZoom)).coerceIn(0f, 1f)
                  }
                  val desiredX = startScrollX + (targetScrollX - startScrollX) * fraction
                  val deltaX = desiredX - lastScrollX
                  if (deltaX != 0f) {
                    horizontalScrollState.dispatchRawDelta(deltaX)
                    lastScrollX = desiredX
                  }
                }
                if (targetZoom <= 1.01f) {
                  horizontalScrollState.scrollTo(0)
                }
              }
            }
          )
        }
        .horizontalScroll(horizontalScrollState, enabled = zoomLevel > 1.01f)
    ) {
      LazyColumn(
        state = listState,
        modifier = Modifier
          .width(contentWidth)
          .fillMaxHeight()
          .testTag("pdf_continuous_scroll_list"),
        contentPadding = PaddingValues(
          start = horizontalPadding,
          end = horizontalPadding,
          top = 12.dp,
          bottom = navBottomPadding + 84.dp
        ),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        horizontalAlignment = Alignment.CenterHorizontally
      ) {
        items(
          count = totalPages,
          key = { pageIndex -> pageIndex }
        ) { pageIndex ->
          PdfContinuousPageItem(
            pdfDocument = pdfDocument,
            pageIndex = pageIndex,
            totalPages = totalPages,
            isActivePage = (pageIndex + 1) == activeVisiblePage,
            pageWidth = zoomedPageWidth,
            settledZoomBucket = settledZoomBucket,
            pageBitmapCache = pageBitmapCache,
            pageSurfaceTag = pageSurfaceTag
          )
        }
      }
    }

    // Floating Google-Drive-style page indicator pill (e.g., 5/40)
    if (totalPages > 0) {
      FloatingPdfPageIndicator(
        currentPage = activeVisiblePage,
        totalPages = totalPages,
        isScrolling = listState.isScrollInProgress,
        onClick = { showGoToPageDialog = true },
        modifier = Modifier
          .align(Alignment.BottomEnd)
          .navigationBarsPadding()
          .padding(end = 16.dp, bottom = 16.dp)
      )
    }
  }

  if (showGoToPageDialog && totalPages > 0) {
    PdfGoToPageDialog(
      currentPage = activeVisiblePage,
      totalPages = totalPages,
      onDismiss = { showGoToPageDialog = false },
      onConfirmPage = { targetPage ->
        showGoToPageDialog = false
        onJumpToPage(targetPage)
      }
    )
  }
}

@Composable
private fun PdfContinuousPageItem(
  pdfDocument: PdfPageDocument,
  pageIndex: Int,
  totalPages: Int,
  isActivePage: Boolean,
  pageWidth: Dp,
  settledZoomBucket: Float,
  pageBitmapCache: BoundedPdfBitmapCache,
  pageSurfaceTag: String
) {
  val exactCacheKey = remember(pageIndex, settledZoomBucket) {
    BoundedPdfBitmapCache.cacheKey(pageIndex, settledZoomBucket)
  }

  // Prefer instant cache hit; keep prior zoom bucket visible while re-rendering to eliminate flicker
  var renderedBitmap by remember(pdfDocument, pageIndex) {
    val initialBmp = pageBitmapCache.get(exactCacheKey) ?: pageBitmapCache.findAnyZoomForPage(pageIndex)
    mutableStateOf(initialBmp?.asImageBitmap())
  }
  var aspectRatio by remember(pdfDocument, pageIndex) {
    val bmp = pageBitmapCache.findAnyZoomForPage(pageIndex)
    val initialRatio = if (bmp != null && bmp.width > 0 && bmp.height > 0) {
      (bmp.width.toFloat() / bmp.height.toFloat()).coerceIn(0.45f, 2.2f)
    } else {
      0.707f
    }
    mutableStateOf(initialRatio)
  }
  var pageRenderError by remember(pdfDocument, pageIndex) { mutableStateOf<String?>(null) }

  // Release local UI bitmap reference as soon as LazyColumn recycles this page off-screen
  DisposableEffect(pdfDocument, pageIndex) {
    onDispose {
      renderedBitmap = null
    }
  }

  // Render on-demand on IO thread; cancels automatically if user flings past this page
  LaunchedEffect(pdfDocument, pageIndex, settledZoomBucket) {
    pageRenderError = null
    val cachedExact = pageBitmapCache.get(exactCacheKey)
    if (cachedExact != null) {
      if (cachedExact.width > 0 && cachedExact.height > 0) {
        aspectRatio = (cachedExact.width.toFloat() / cachedExact.height.toFloat()).coerceIn(0.45f, 2.2f)
      }
      renderedBitmap = cachedExact.asImageBitmap()
      return@LaunchedEffect
    }

    // Refine aspect ratio early so placeholder height matches actual page geometry
    val resolvedRatio = withContext(Dispatchers.IO) {
      ensureActive()
      runCatching { pdfDocument.getPageAspectRatio(pageIndex) }.getOrDefault(aspectRatio)
    }
    ensureActive()
    aspectRatio = resolvedRatio.coerceIn(0.45f, 2.2f)

    val renderResult = withContext(Dispatchers.IO) {
      ensureActive()
      runCatching { pdfDocument.renderPage(pageIndex, settledZoomBucket) }
    }
    ensureActive()
    renderResult
      .onSuccess { bmp ->
        pageBitmapCache.put(exactCacheKey, bmp)
        if (bmp.width > 0 && bmp.height > 0) {
          aspectRatio = (bmp.width.toFloat() / bmp.height.toFloat()).coerceIn(0.45f, 2.2f)
        }
        renderedBitmap = bmp.asImageBitmap()
      }
      .onFailure { err ->
        if (err is CancellationException) throw err
        pageRenderError = err.localizedMessage ?: "Failed rendering page ${pageIndex + 1}."
      }
  }

  Box(
    modifier = Modifier
      .testTag("${pageSurfaceTag}_${pageIndex + 1}"),
    contentAlignment = Alignment.Center
  ) {
    val activeTagModifier = if (isActivePage) {
      Modifier.testTag(pageSurfaceTag)
    } else {
      Modifier
    }

    Surface(
      shape = RoundedCornerShape(4.dp),
      shadowElevation = 3.dp,
      color = Color.White,
      border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)),
      modifier = Modifier
        .width(pageWidth)
        .aspectRatio(aspectRatio)
        .then(activeTagModifier)
    ) {
      val bmp = renderedBitmap
      when {
        bmp != null -> {
          Image(
            bitmap = bmp,
            contentDescription = "PDF Page ${pageIndex + 1} of $totalPages",
            contentScale = ContentScale.Fit,
            modifier = Modifier.fillMaxSize()
          )
        }
        pageRenderError != null -> {
          Column(
            modifier = Modifier
              .fillMaxSize()
              .padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
          ) {
            Icon(
              imageVector = Icons.Default.ErrorOutline,
              contentDescription = null,
              tint = MaterialTheme.colorScheme.error,
              modifier = Modifier.size(28.dp)
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
              text = pageRenderError ?: "Unable to display page ${pageIndex + 1}.",
              style = MaterialTheme.typography.bodySmall,
              color = Color(0xFF334155),
              textAlign = TextAlign.Center
            )
          }
        }
        else -> {
          Box(
            modifier = Modifier
              .fillMaxSize()
              .background(Color(0xFFFAFAFA)),
            contentAlignment = Alignment.Center
          ) {
            Column(
              horizontalAlignment = Alignment.CenterHorizontally,
              verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
              CircularProgressIndicator(
                modifier = Modifier.size(22.dp),
                strokeWidth = 2.dp,
                color = TealPrimary
              )
              Text(
                text = stringResource(R.string.pdf_reader_rendering_page, pageIndex + 1),
                style = MaterialTheme.typography.labelSmall,
                color = Color(0xFF64748B)
              )
            }
          }
        }
      }
    }
  }
}

@Composable
internal fun FloatingPdfPageIndicator(
  currentPage: Int,
  totalPages: Int,
  isScrolling: Boolean,
  onClick: () -> Unit,
  modifier: Modifier = Modifier
) {
  val elevation by animateDpAsState(
    targetValue = if (isScrolling) 8.dp else 4.dp,
    label = "floatingPageIndicatorElevation"
  )
  val indicatorCd = stringResource(R.string.pdf_reader_page_indicator_cd, currentPage, totalPages)

  Surface(
    onClick = onClick,
    shape = RoundedCornerShape(50),
    color = MaterialTheme.colorScheme.inverseSurface.copy(alpha = if (isScrolling) 0.94f else 0.86f),
    contentColor = MaterialTheme.colorScheme.inverseOnSurface,
    shadowElevation = elevation,
    border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.25f)),
    modifier = modifier
      .minimumInteractiveComponentSize()
      .semantics { contentDescription = indicatorCd }
      .testTag("reader_floating_page_indicator")
  ) {
    Row(
      modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
      Icon(
        imageVector = Icons.Default.Description,
        contentDescription = null,
        modifier = Modifier.size(15.dp)
      )
      Text(
        text = "$currentPage/$totalPages",
        style = MaterialTheme.typography.labelLarge,
        fontWeight = FontWeight.Bold,
        maxLines = 1
      )
    }
  }
}

@Composable
private fun PdfGoToPageDialog(
  currentPage: Int,
  totalPages: Int,
  onDismiss: () -> Unit,
  onConfirmPage: (Int) -> Unit
) {
  var pageText by remember(currentPage) { mutableStateOf(currentPage.toString()) }
  var inputError by remember { mutableStateOf<String?>(null) }

  fun submit() {
    val parsed = pageText.trim().toIntOrNull()
    if (parsed == null || parsed !in 1..totalPages) {
      inputError = "Enter a page between 1 and $totalPages."
    } else {
      onConfirmPage(parsed)
    }
  }

  AlertDialog(
    onDismissRequest = onDismiss,
    modifier = Modifier.testTag("reader_go_to_page_dialog"),
    title = {
      Text(
        text = stringResource(R.string.pdf_reader_go_to_page_title),
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.Bold
      )
    },
    text = {
      Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
          value = pageText,
          onValueChange = { raw ->
            pageText = raw.filter { it.isDigit() }.take(6)
            inputError = null
          },
          label = { Text(stringResource(R.string.pdf_reader_go_to_page_hint, totalPages)) },
          singleLine = true,
          isError = inputError != null,
          keyboardOptions = KeyboardOptions(
            keyboardType = KeyboardType.Number,
            imeAction = ImeAction.Go
          ),
          keyboardActions = KeyboardActions(onGo = { submit() }),
          modifier = Modifier
            .fillMaxWidth()
            .testTag("reader_go_to_page_input")
        )
        inputError?.let { err ->
          Text(
            text = err,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.error
          )
        }
      }
    },
    confirmButton = {
      Button(
        onClick = { submit() },
        modifier = Modifier
          .defaultMinSize(minHeight = 48.dp)
          .testTag("reader_go_to_page_confirm_btn")
      ) {
        Text(stringResource(R.string.pdf_reader_go_action), fontWeight = FontWeight.Bold)
      }
    },
    dismissButton = {
      TextButton(
        onClick = onDismiss,
        modifier = Modifier.defaultMinSize(minHeight = 48.dp)
      ) {
        Text(stringResource(R.string.pdf_reader_cancel_action))
      }
    }
  )
}
