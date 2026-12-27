package com.example.data

/**
 * Throttles and deduplicates reading-progress Firestore writes for a single book reader session.
 *
 * Rules:
 * - Local UI/SharedPreferences updates always happen immediately.
 * - A periodic Firestore write is eligible only when the page differs from the last synced page,
 *   the user stayed on that candidate page for at least [pageStayDebounceMs] (default 10s), and at
 *   least [minWriteIntervalMs] (default 60s) have elapsed since the previous Firestore write.
 * - Closing or backgrounding flushes an unsaved changed page immediately (bypassing the 10s/60s
 *   reading timers), while never writing the same page twice.
 */
class ReadingProgressSyncController(
  private val pageStayDebounceMs: Long = PAGE_STAY_DEBOUNCE_MS,
  private val minWriteIntervalMs: Long = MIN_WRITE_INTERVAL_MS
) {
  companion object {
    const val PAGE_STAY_DEBOUNCE_MS = 10_000L
    const val MIN_WRITE_INTERVAL_MS = 60_000L
  }

  private var lastSyncedPage: Int? = null
  private var pendingPage: Int? = null
  private var pendingSinceMs: Long? = null
  private var lastWriteMs: Long? = null

  /** Records the initial page shown when opening a book without triggering a Firestore write. */
  fun onInitialPageLoaded(page: Int) {
    lastSyncedPage = page
    pendingPage = null
    pendingSinceMs = null
  }

  /**
   * Observes the currently visible page during scrolling or page jumps.
   * Does not reset [pendingSinceMs] when the user continues scrolling within the same candidate page.
   * Returns true if a new candidate page started awaiting the 10s stay timer.
   */
  fun onPageObserved(page: Int, nowMs: Long): Boolean {
    if (lastSyncedPage == null) {
      lastSyncedPage = page
      return false
    }
    if (page == lastSyncedPage) {
      pendingPage = null
      pendingSinceMs = null
      return false
    }
    if (page != pendingPage) {
      pendingPage = page
      pendingSinceMs = nowMs
      return true
    }
    return false
  }

  /** Returns milliseconds until a scheduled reading write may fire, or null if nothing is pending. */
  fun delayUntilNextEligibleWriteMs(nowMs: Long): Long? {
    val candidate = pendingPage ?: return null
    val since = pendingSinceMs ?: return null
    if (candidate == lastSyncedPage) return null
    val stayRemaining = (pageStayDebounceMs - (nowMs - since).coerceAtLeast(0L)).coerceAtLeast(0L)
    val throttleRemaining = lastWriteMs?.let { last ->
      (minWriteIntervalMs - (nowMs - last).coerceAtLeast(0L)).coerceAtLeast(0L)
    } ?: 0L
    return maxOf(stayRemaining, throttleRemaining)
  }

  /** Commits the pending page if both the 10s stay and 60s throttle conditions are met. */
  fun tryCommitScheduled(nowMs: Long): Int? {
    val remaining = delayUntilNextEligibleWriteMs(nowMs) ?: return null
    if (remaining > 0L) return null
    val pageToWrite = pendingPage ?: return null
    if (pageToWrite == lastSyncedPage) return null
    lastSyncedPage = pageToWrite
    lastWriteMs = nowMs
    pendingPage = null
    pendingSinceMs = null
    return pageToWrite
  }

  /**
   * Flushes any unsaved changed page when the reader closes or moves to the background.
   * Never writes the same page twice.
   */
  fun flushOnExitOrBackground(currentPage: Int? = null, nowMs: Long): Int? {
    if (currentPage != null && lastSyncedPage != null && currentPage != lastSyncedPage) {
      pendingPage = currentPage
    } else if (currentPage != null && currentPage == lastSyncedPage) {
      pendingPage = null
      pendingSinceMs = null
    }
    val pageToWrite = pendingPage ?: return null
    if (pageToWrite == lastSyncedPage) return null
    lastSyncedPage = pageToWrite
    lastWriteMs = nowMs
    pendingPage = null
    pendingSinceMs = null
    return pageToWrite
  }
}
