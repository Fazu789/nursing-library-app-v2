package com.example

import com.example.data.CompetitiveBook
import com.example.data.CompetitiveBookInput
import com.example.data.CompetitiveBookStatus
import com.example.data.CompetitiveBooksCatalog
import com.example.data.FirestoreCompetitiveBookWriteBackend
import com.example.data.NursingRepository
import com.example.data.PdfVerificationStatus
import com.example.data.model.UserAccount
import com.example.data.model.UserRole
import com.example.data.notifications.HttpPushNotificationDispatcher
import com.example.data.notifications.NoOpCampaignContinuationScheduler
import com.example.data.notifications.NotificationAudienceType
import com.example.data.notifications.NotificationCampaign
import com.example.data.notifications.NotificationCampaignStatus
import com.example.data.notifications.NotificationCategory
import com.example.data.notifications.NotificationTargetMode
import com.example.data.notifications.PushCampaignDispatchResult
import com.example.data.notifications.PushNotificationDispatcher
import com.example.data.notifications.PushNotificationRepository
import com.example.ui.NursingViewModel
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SystemReliabilityRepairRobolectricTest {

  private fun adminUser(
    id: String = "admin_uid_1",
    email: String = "admin1@nursing.edu"
  ) = UserAccount(
    id = id,
    email = email,
    fullName = "Admin Nursing",
    role = UserRole.ADMIN,
    course = "M.Sc. Nursing",
    institution = "Nursing Library",
    semesterOrYear = 1,
    isActive = true
  )

  private fun studentUser(
    id: String = "student_uid_1",
    email: String = "student1@nursing.edu"
  ) = UserAccount(
    id = id,
    email = email,
    fullName = "Student Nurse",
    role = UserRole.STUDENT,
    course = "B.Sc. Nursing",
    institution = "Nursing College",
    semesterOrYear = 4,
    isActive = true
  )

  private fun sampleCompetitiveBook(
    id: String = "comp_book_1",
    title: String = "NORCET Complete Prep",
    author: String = "Dr. Meera Nair",
    edition: String = "3rd Edition",
    publisher: String = "",
    description: String = "",
    coverImageUrl: String? = null,
    driveUrl: String = "https://drive.google.com/file/d/1RelTestFileId123456/view?usp=sharing",
    driveFileId: String? = "1RelTestFileId123456",
    examCategoryIds: List<String> = listOf(CompetitiveBooksCatalog.CAT_AIIMS_NORCET),
    status: CompetitiveBookStatus = CompetitiveBookStatus.DRAFT,
    isPublishedFlag: Boolean = status == CompetitiveBookStatus.PUBLISHED
  ) = CompetitiveBook(
    id = id,
    title = title,
    author = author,
    edition = edition,
    publisher = publisher,
    description = description,
    coverImageUrl = coverImageUrl,
    driveUrl = driveUrl,
    driveFileId = driveFileId,
    examCategoryIds = examCategoryIds,
    verificationStatus = PdfVerificationStatus.PDF_VERIFIED,
    status = status,
    isPublishedFlag = isPublishedFlag,
    createdAtMillis = 1_700_000_000_000L,
    updatedAtMillis = 1_700_000_000_000L,
    createdBy = "original_admin_uid",
    updatedBy = "original_admin_uid"
  )

  private class FakeCampaignBackend(
    var getBehavior: suspend (String) -> NotificationCampaign? = { null },
    var listBehavior: suspend (Long) -> List<NotificationCampaign> = { emptyList() },
    var setBehavior: suspend (String, Map<String, Any?>) -> Unit = { _, _ -> },
    var updateBehavior: suspend (String, Map<String, Any>) -> Unit = { _, _ -> },
    var refreshTokenResult: Boolean = true
  ) : PushNotificationRepository.FirestoreCampaignBackend {
    val setCalls = mutableListOf<String>()
    val updateCalls = mutableListOf<String>()
    val tokenRefreshes = AtomicInteger(0)

    override suspend fun getServerCampaign(campaignId: String): NotificationCampaign? {
      return getBehavior(campaignId)
    }

    override suspend fun listServerCampaigns(limit: Long): List<NotificationCampaign> {
      return listBehavior(limit)
    }

    override suspend fun setCampaign(campaignId: String, payload: Map<String, Any?>) {
      setCalls += campaignId
      setBehavior(campaignId, payload)
    }

    override suspend fun updateCampaignStatus(campaignId: String, updates: Map<String, Any>) {
      updateCalls += campaignId
      updateBehavior(campaignId, updates)
    }

    override suspend fun refreshAuthToken(): Boolean {
      tokenRefreshes.incrementAndGet()
      return refreshTokenResult
    }
  }

  private class FakeWriteBackend(
    var setBehavior: suspend (String, Map<String, Any>) -> Unit = { _, _ -> },
    var updateBehavior: suspend (String, Map<String, Any>) -> Unit = { _, _ -> },
    var fetchBehavior: suspend (String) -> CompetitiveBook? = { null }
  ) : FirestoreCompetitiveBookWriteBackend {
    val capturedUpdatePayloads = mutableListOf<Pair<String, Map<String, Any>>>()
    val capturedSetPayloads = mutableListOf<Pair<String, Map<String, Any>>>()

    override suspend fun setDocument(bookId: String, payload: Map<String, Any>) {
      capturedSetPayloads += bookId to payload
      setBehavior(bookId, payload)
    }

    override suspend fun updateDocument(bookId: String, payload: Map<String, Any>) {
      capturedUpdatePayloads += bookId to payload
      updateBehavior(bookId, payload)
    }

    override suspend fun fetchServerBook(bookId: String): CompetitiveBook? {
      return fetchBehavior(bookId)
    }

    override suspend fun refreshAuthToken(): Boolean = true
  }

  private fun mockHttpDispatcher(statusCode: Int, jsonBody: String): HttpPushNotificationDispatcher {
    val client = OkHttpClient.Builder()
      .addInterceptor(Interceptor { chain ->
        Response.Builder()
          .request(chain.request())
          .protocol(Protocol.HTTP_1_1)
          .code(statusCode)
          .message("HTTP $statusCode")
          .body(jsonBody.toResponseBody("application/json; charset=utf-8".toMediaType()))
          .build()
      })
      .build()
    return HttpPushNotificationDispatcher(
      endpointUrlProvider = { "https://worker.example.test/dispatch-campaign" },
      client = client
    )
  }

  // 1 & 2. Admin logout followed immediately by login; old logout coroutine cannot sign out new session
  @Test
  fun oldLogoutCoroutineCannotSignOutNewlyLoggedInAdmin() {
    runBlocking {
      val admin = adminUser()
      val repo = NursingRepository(
        useCloudBackend = false,
        initialUsers = listOf(admin)
      )
      var currentAuthUid: String? = admin.id
      val signOutCalls = mutableListOf<String?>()
      val cleanupStarted = CompletableDeferred<Unit>()
      val releaseCleanup = CompletableDeferred<Unit>()

      repo.authUidProviderOverride = { currentAuthUid }
      repo.signOutActionOverride = { expectedUid ->
        signOutCalls += expectedUid
        currentAuthUid = null
      }
      repo.logoutCleanupOverride = {
        cleanupStarted.complete(Unit)
        releaseCleanup.await()
      }

      val firstLogin = repo.login(admin.email, "password123")
      assertTrue(firstLogin.isSuccess)
      assertEquals(admin.id, repo.currentUser.value?.id)

      // Trigger async logout, wait until stale FCM cleanup starts
      repo.logout()
      assertNull(repo.currentUser.value)
      withTimeout(2_000L) { cleanupStarted.await() }

      // Immediately log back in BEFORE the stale logout cleanup finishes
      currentAuthUid = admin.id
      val secondLogin = repo.login(admin.email, "password123")
      assertTrue(secondLogin.isSuccess)
      assertEquals(admin.id, repo.currentUser.value?.id)

      // Release the old logout coroutine and give it time to attempt its finally block
      releaseCleanup.complete(Unit)
      delay(150L)

      assertTrue("Stale logout must NEVER call signOut after a newer login", signOutCalls.isEmpty())
      assertEquals(admin.id, currentAuthUid)
      assertEquals(admin.id, repo.currentUser.value?.id)
    }
  }

  // 3. Firebase Auth UID mismatch / sign-out keeps _currentUser consistent
  @Test
  fun runtimeAuthStateChangeClearsUiSessionOnMismatchOrSignOut() {
    runBlocking {
      val admin = adminUser()
      val student = studentUser()
      val repo = NursingRepository(
        useCloudBackend = false,
        initialUsers = listOf(admin, student)
      )
      repo.login(admin.email, "password123")
      assertEquals(admin.id, repo.currentUser.value?.id)

      // Different UID in FirebaseAuth -> clear UI session immediately
      repo.handleRuntimeAuthUserChange(student.id)
      assertNull(repo.currentUser.value)
      assertNotNull(repo.sessionRevokedReason.value)

      // Re-login and simulate external sign-out (auth UID becomes null)
      repo.login(admin.email, "password123")
      assertEquals(admin.id, repo.currentUser.value?.id)
      repo.handleRuntimeAuthUserChange(null)
      assertNull(repo.currentUser.value)
    }
  }

  // 4, 5 & 6. Competitive Book Publish, Save Draft, and Unpublish satisfy full 17-field Firestore schema
  @Test
  fun competitiveBookPublishDraftAndUnpublishSendFullSchemaPayload() {
    runBlocking {
      val admin = adminUser()
      val legacyDraft = sampleCompetitiveBook(
        id = "comp_legacy_1",
        publisher = "",
        description = "",
        coverImageUrl = null,
        status = CompetitiveBookStatus.DRAFT,
        isPublishedFlag = false
      )
      val serverDocs = mutableMapOf<String, CompetitiveBook>()
      val writeBackend = FakeWriteBackend(
        setBehavior = { id, payload ->
          serverDocs[id] = CompetitiveBook(
            id = id,
            title = payload["title"] as String,
            author = payload["author"] as String,
            edition = payload["edition"] as String,
            driveUrl = payload["driveUrl"] as String,
            examCategoryIds = (payload["examCategoryIds"] as? List<*>)?.filterIsInstance<String>().orEmpty(),
            status = CompetitiveBookStatus.fromString(payload["status"] as? String),
            isPublishedFlag = payload["isPublished"] as? Boolean ?: false
          )
        },
        updateBehavior = { id, payload ->
          serverDocs[id] = CompetitiveBook(
            id = id,
            title = payload["title"] as String,
            author = payload["author"] as String,
            edition = payload["edition"] as String,
            driveUrl = payload["driveUrl"] as String,
            examCategoryIds = (payload["examCategoryIds"] as? List<*>)?.filterIsInstance<String>().orEmpty(),
            status = CompetitiveBookStatus.fromString(payload["status"] as? String),
            isPublishedFlag = payload["isPublished"] as? Boolean ?: false
          )
        },
        fetchBehavior = { id -> serverDocs[id] }
      )
      val repo = NursingRepository(
        useCloudBackend = false,
        initialUsers = listOf(admin),
        initialCompetitiveBooks = listOf(legacyDraft)
      )
      repo.competitiveBookWriteBackendOverride = writeBackend
      repo.login(admin.email, "password123")

      val expectedMutableKeys = setOf(
        "id", "title", "author", "edition", "publisher", "description",
        "coverImageUrl", "driveUrl", "driveFileId", "examCategoryIds",
        "verificationStatus", "status", "isPublished", "updatedBy", "updatedAt"
      )

      // Publish existing legacy draft
      val publishRes = repo.setCompetitiveBookStatusSuspend(legacyDraft.id, CompetitiveBookStatus.PUBLISHED)
      assertTrue(publishRes.isSuccess)
      assertEquals(CompetitiveBookStatus.PUBLISHED, publishRes.getOrThrow().status)
      assertTrue(publishRes.getOrThrow().isPublished)
      val pubPayload = writeBackend.capturedUpdatePayloads.last().second
      assertEquals(expectedMutableKeys, pubPayload.keys)
      assertFalse(pubPayload.containsKey("createdBy"))
      assertFalse(pubPayload.containsKey("createdAt"))
      assertEquals("PUBLISHED", pubPayload["status"])
      assertEquals(true, pubPayload["isPublished"])
      assertEquals(admin.id, pubPayload["updatedBy"])

      // Unpublish (move back to DRAFT)
      val unpubRes = repo.setCompetitiveBookStatusSuspend(legacyDraft.id, CompetitiveBookStatus.DRAFT)
      assertTrue(unpubRes.isSuccess)
      assertEquals(CompetitiveBookStatus.DRAFT, unpubRes.getOrThrow().status)
      assertFalse(unpubRes.getOrThrow().isPublished)
      val unpubPayload = writeBackend.capturedUpdatePayloads.last().second
      assertEquals(expectedMutableKeys, unpubPayload.keys)
      assertEquals("DRAFT", unpubPayload["status"])
      assertEquals(false, unpubPayload["isPublished"])

      // Save new draft via createCompetitiveBookSuspend
      val createDraftRes = repo.createCompetitiveBookSuspend(
        CompetitiveBookInput(
          title = "ESIC Nursing Officer Guide",
          author = "Prof. K. Sharma",
          edition = "1st Edition",
          publisher = "Academic Nursing Press",
          description = "Practice questions for ESIC.",
          coverImageUrl = null,
          driveUrl = "https://drive.google.com/file/d/1EsicDraftFileId1234/view?usp=sharing",
          examCategoryIds = listOf(CompetitiveBooksCatalog.CAT_AIIMS_NORCET),
          verificationStatus = PdfVerificationStatus.UNVERIFIED,
          status = CompetitiveBookStatus.DRAFT
        ),
        requestedId = "comp_draft_new"
      )
      assertTrue(createDraftRes.isSuccess)
      val createPayload = writeBackend.capturedSetPayloads.last().second
      assertEquals(expectedMutableKeys + setOf("createdBy", "createdAt"), createPayload.keys)
      assertEquals("DRAFT", createPayload["status"])
      assertEquals(false, createPayload["isPublished"])
    }
  }

  @Test
  fun competitiveBookPublishRejectsInvalidLegacyRequiredFieldWithActionableError() {
    runBlocking {
      val admin = adminUser()
      val brokenLegacy = sampleCompetitiveBook(
        id = "comp_broken_1",
        edition = "", // required by firestore.rules: size >= 1
        status = CompetitiveBookStatus.DRAFT
      )
      val writeBackend = FakeWriteBackend()
      val repo = NursingRepository(
        useCloudBackend = false,
        initialUsers = listOf(admin),
        initialCompetitiveBooks = listOf(brokenLegacy)
      )
      repo.competitiveBookWriteBackendOverride = writeBackend
      repo.login(admin.email, "password123")

      val res = repo.setCompetitiveBookStatusSuspend(brokenLegacy.id, CompetitiveBookStatus.PUBLISHED)
      assertTrue(res.isFailure)
      assertTrue(res.exceptionOrNull()?.message.orEmpty().contains("edition", ignoreCase = true))
      assertTrue("Firestore update must not be sent for invalid legacy record", writeBackend.capturedUpdatePayloads.isEmpty())
    }
  }

  // 8. Manual notification campaign creation & dispatch
  @Test
  fun manualNotificationCampaignCreationAndDispatchSucceed() {
    runBlocking {
      val admin = adminUser()
      val storedCampaigns = mutableMapOf<String, NotificationCampaign>()
      val backend = FakeCampaignBackend(
        getBehavior = { id -> storedCampaigns[id] },
        setBehavior = { id, payload ->
          storedCampaigns[id] = NotificationCampaign(
            id = id,
            eventKey = (payload["eventKey"] as? String).orEmpty(),
            title = (payload["title"] as? String).orEmpty(),
            body = (payload["body"] as? String).orEmpty(),
            category = NotificationCategory.fromKey(payload["category"] as? String),
            targetMode = NotificationTargetMode.fromKey(payload["targetMode"] as? String),
            audienceType = NotificationAudienceType.fromKey(payload["audienceType"] as? String),
            status = NotificationCampaignStatus.fromKey(payload["status"] as? String),
            createdByUid = (payload["createdByUid"] as? String).orEmpty(),
            createdByName = (payload["createdByName"] as? String).orEmpty()
          )
        }
      )
      var dispatchedCampaignId: String? = null
      val pushRepo = PushNotificationRepository(
        useCloudBackend = false,
        dispatcher = object : PushNotificationDispatcher {
          override suspend fun dispatchCampaign(
            campaignId: String,
            firebaseIdToken: String?,
            isRetry: Boolean
          ): PushCampaignDispatchResult {
            dispatchedCampaignId = campaignId
            return PushCampaignDispatchResult.Processed(
              status = NotificationCampaignStatus.ACCEPTED_BY_FCM,
              targetUserCount = 5,
              inboxWrittenCount = 5,
              fcmAcceptedCount = 5,
              fcmFailedCount = 0,
              invalidTokensCleanedCount = 0,
              hasMore = false,
              completed = true,
              httpStatusCode = 200
            )
          }
        },
        currentUserProvider = { admin },
        authUidProvider = { admin.id },
        continuationScheduler = NoOpCampaignContinuationScheduler,
        idTokenProvider = { "valid-id-token" }
      )
      pushRepo.campaignBackendOverride = backend

      val res = pushRepo.createManualCampaignSuspend(
        title = "NORCET Alert",
        body = "New mock test PDF uploaded.",
        category = NotificationCategory.ANNOUNCEMENT,
        targetMode = NotificationTargetMode.ALL_USERS,
        audienceType = NotificationAudienceType.ALL_STUDENTS_AND_TEACHERS,
        targetSemesters = emptyList()
      )
      assertTrue(res.isSuccess)
      val campaign = res.getOrThrow()
      assertEquals(NotificationCampaignStatus.ACCEPTED_BY_FCM, campaign.status)
      assertEquals(listOf(campaign.id), backend.setCalls)
      assertEquals(campaign.id, dispatchedCampaignId)
    }
  }

  // 9. Distinct HTTP 401, 403, 404, 409, 503 error reporting
  @Test
  fun pushDispatchClientHandlesHttp401_403_404_409_503Distinctly() {
    runBlocking {
      val cases = listOf(
        Triple(401, "401", true),
        Triple(403, "403", false),
        Triple(404, "404", false),
        Triple(409, "409", false),
        Triple(503, "503", true)
      )
      for ((code, expectedCodeText, expectedRetryable) in cases) {
        val dispatcher = mockHttpDispatcher(code, """{"ok":false}""")
        val res = dispatcher.dispatchCampaign("camp_$code", "token-123", isRetry = false)
        assertTrue("Expected Failed for HTTP $code", res is PushCampaignDispatchResult.Failed)
        val failed = res as PushCampaignDispatchResult.Failed
        assertEquals(code, failed.httpStatusCode)
        assertEquals("Retryable mismatch for HTTP $code", expectedRetryable, failed.retryable)
        assertTrue("Message should include HTTP $code: ${failed.errorMessage}", failed.errorMessage.contains(expectedCodeText))
      }
    }
  }

  // 10. Forced ID-token refresh after UNAUTHENTICATED/PERMISSION_DENIED and after HTTP 401
  @Test
  fun campaignWriteAndDispatchRetryWithForcedTokenRefreshAfterAuthFailure() {
    runBlocking {
      val admin = adminUser()
      val attempts = AtomicInteger(0)
      val serverCampaigns = mutableMapOf<String, NotificationCampaign>()
      val backend = FakeCampaignBackend(
        getBehavior = { id -> serverCampaigns[id] },
        setBehavior = { id, payload ->
          if (attempts.incrementAndGet() == 1) {
            throw FirebaseFirestoreException(
              "Token expired",
              FirebaseFirestoreException.Code.UNAUTHENTICATED
            )
          }
          serverCampaigns[id] = NotificationCampaign(
            id = id,
            eventKey = (payload["eventKey"] as? String).orEmpty(),
            title = (payload["title"] as? String).orEmpty(),
            body = (payload["body"] as? String).orEmpty(),
            category = NotificationCategory.fromKey(payload["category"] as? String),
            targetMode = NotificationTargetMode.fromKey(payload["targetMode"] as? String),
            audienceType = NotificationAudienceType.fromKey(payload["audienceType"] as? String),
            status = NotificationCampaignStatus.fromKey(payload["status"] as? String),
            createdByUid = (payload["createdByUid"] as? String).orEmpty(),
            createdByName = (payload["createdByName"] as? String).orEmpty()
          )
        }
      )
      val dispatchTokens = mutableListOf<String?>()
      val pushRepo = PushNotificationRepository(
        useCloudBackend = false,
        dispatcher = object : PushNotificationDispatcher {
          override suspend fun dispatchCampaign(
            campaignId: String,
            firebaseIdToken: String?,
            isRetry: Boolean
          ): PushCampaignDispatchResult {
            dispatchTokens += firebaseIdToken
            return if (dispatchTokens.size == 1) {
              PushCampaignDispatchResult.Failed(
                errorMessage = "Unauthorized",
                retryable = true,
                httpStatusCode = 401
              )
            } else {
              PushCampaignDispatchResult.Processed(
                status = NotificationCampaignStatus.ACCEPTED_BY_FCM,
                targetUserCount = 2,
                inboxWrittenCount = 2,
                fcmAcceptedCount = 2,
                fcmFailedCount = 0,
                invalidTokensCleanedCount = 0,
                hasMore = false,
                completed = true,
                httpStatusCode = 200
              )
            }
          }
        },
        currentUserProvider = { admin },
        authUidProvider = { admin.id },
        continuationScheduler = NoOpCampaignContinuationScheduler,
        idTokenProvider = { forceRefresh -> if (forceRefresh) "fresh-token" else "stale-token" }
      )
      pushRepo.campaignBackendOverride = backend

      val res = pushRepo.createManualCampaignSuspend(
        title = "Exam Update",
        body = "Schedule published.",
        category = NotificationCategory.ANNOUNCEMENT,
        targetMode = NotificationTargetMode.ALL_USERS,
        audienceType = NotificationAudienceType.ALL_STUDENTS_AND_TEACHERS,
        targetSemesters = emptyList()
      )
      assertTrue(res.isSuccess)
      assertEquals(NotificationCampaignStatus.ACCEPTED_BY_FCM, res.getOrThrow().status)
      assertEquals(1, backend.tokenRefreshes.get())
      assertEquals(2, attempts.get())
      assertEquals(listOf("stale-token", "fresh-token"), dispatchTokens)
    }
  }

  // 11. Firestore timeout & token fetch timeout return visible Result.failure instead of hanging or silently cancelling
  @Test
  fun firestoreTimeoutsReturnVisibleFailureResult() {
    runBlocking {
      val admin = adminUser()
      val timeoutBackend = FakeCampaignBackend(
        setBehavior = { _, _ -> delay(2_000L) }
      )
      val pushRepo = PushNotificationRepository(
        useCloudBackend = false,
        dispatcher = mockHttpDispatcher(200, """{"ok":true,"status":"ACCEPTED_BY_FCM"}"""),
        currentUserProvider = { admin },
        authUidProvider = { admin.id },
        continuationScheduler = NoOpCampaignContinuationScheduler,
        idTokenProvider = {
          delay(2_000L)
          "late-token"
        }
      )
      pushRepo.campaignBackendOverride = timeoutBackend
      pushRepo.campaignReadTimeoutMs = 150L
      pushRepo.campaignWriteTimeoutMs = 150L
      pushRepo.dispatchIdTokenTimeoutMs = 100L

      val createRes = pushRepo.createManualCampaignSuspend(
        title = "Timeout Test",
        body = "Should report timeout clearly.",
        category = NotificationCategory.ANNOUNCEMENT,
        targetMode = NotificationTargetMode.ALL_USERS,
        audienceType = NotificationAudienceType.ALL_STUDENTS_AND_TEACHERS,
        targetSemesters = emptyList()
      )
      assertTrue(createRes.isFailure)
      assertTrue(createRes.exceptionOrNull()?.message.orEmpty().contains("Timed out", ignoreCase = true))

      // Retry timeout check
      timeoutBackend.getBehavior = { delay(2_000L); null }
      val retryRes = pushRepo.retryCampaignSuspend("camp_timeout_retry")
      assertTrue(retryRes.isFailure)
      assertTrue(retryRes.exceptionOrNull()?.message.orEmpty().contains("Timed out", ignoreCase = true))

      // Token fetch bounded timeout check (create succeeds, server readback confirms doc, token fetch times out cleanly -> FAILED campaign with message)
      val savedCampaigns = mutableMapOf<String, NotificationCampaign>()
      timeoutBackend.getBehavior = { id -> savedCampaigns[id] }
      timeoutBackend.setBehavior = { id, payload ->
        savedCampaigns[id] = NotificationCampaign(
          id = id,
          eventKey = (payload["eventKey"] as? String).orEmpty(),
          title = (payload["title"] as? String).orEmpty(),
          body = (payload["body"] as? String).orEmpty(),
          category = NotificationCategory.fromKey(payload["category"] as? String),
          targetMode = NotificationTargetMode.fromKey(payload["targetMode"] as? String),
          audienceType = NotificationAudienceType.fromKey(payload["audienceType"] as? String),
          status = NotificationCampaignStatus.fromKey(payload["status"] as? String),
          createdByUid = (payload["createdByUid"] as? String).orEmpty(),
          createdByName = (payload["createdByName"] as? String).orEmpty()
        )
      }
      val tokenTimeoutRes = pushRepo.createManualCampaignSuspend(
        title = "Token Timeout",
        body = "Should not hang waiting on ID token.",
        category = NotificationCategory.ANNOUNCEMENT,
        targetMode = NotificationTargetMode.ALL_USERS,
        audienceType = NotificationAudienceType.ALL_STUDENTS_AND_TEACHERS,
        targetSemesters = emptyList()
      )
      assertTrue(tokenTimeoutRes.isSuccess)
      assertEquals(NotificationCampaignStatus.FAILED, tokenTimeoutRes.getOrThrow().status)
      assertTrue(tokenTimeoutRes.getOrThrow().lastError.orEmpty().contains("token", ignoreCase = true))
    }
  }

  // 11B. Never dispatch a campaign ID to the Worker when post-write Source.SERVER readback returns null
  @Test
  fun createCampaignAbortsDispatchWhenServerReadbackIsMissingToPreventHttp404() {
    runBlocking {
      val admin = adminUser()
      val dispatchCalled = AtomicInteger(0)
      val backend = FakeCampaignBackend(
        getBehavior = { null },
        setBehavior = { _, _ -> Unit }
      )
      val pushRepo = PushNotificationRepository(
        useCloudBackend = false,
        dispatcher = object : PushNotificationDispatcher {
          override suspend fun dispatchCampaign(
            campaignId: String,
            firebaseIdToken: String?,
            isRetry: Boolean
          ): PushCampaignDispatchResult {
            dispatchCalled.incrementAndGet()
            return PushCampaignDispatchResult.Failed("Should never be called", retryable = false, httpStatusCode = 404)
          }
        },
        currentUserProvider = { admin },
        authUidProvider = { admin.id },
        continuationScheduler = NoOpCampaignContinuationScheduler,
        idTokenProvider = { "valid-token" }
      )
      pushRepo.campaignBackendOverride = backend

      val res = pushRepo.createManualCampaignSuspend(
        title = "Missing Server Doc",
        body = "Should abort before dispatching.",
        category = NotificationCategory.ANNOUNCEMENT,
        targetMode = NotificationTargetMode.ALL_USERS,
        audienceType = NotificationAudienceType.ALL_STUDENTS_AND_TEACHERS,
        targetSemesters = emptyList()
      )
      assertTrue(res.isFailure)
      assertEquals(0, dispatchCalled.get())
      assertTrue(res.exceptionOrNull()?.message.orEmpty().contains("Source.SERVER"))
      assertTrue(res.exceptionOrNull()?.message.orEmpty().contains("HTTP 404"))
    }
  }

  // 12. Cancelling caller coroutine (simulating tab switching) does not cancel NursingViewModel writes
  @OptIn(ExperimentalCoroutinesApi::class)
  @Test
  fun tabSwitchingCallerCancellationDoesNotCancelViewModelWrites() {
    val testDispatcher = UnconfinedTestDispatcher()
    Dispatchers.setMain(testDispatcher)
    try {
      runBlocking {
        val admin = adminUser()
        val book = sampleCompetitiveBook(id = "comp_vm_1", status = CompetitiveBookStatus.DRAFT)
        val writeStarted = CompletableDeferred<Unit>()
        val allowWriteToFinish = CompletableDeferred<Unit>()
        val writeCompleted = CompletableDeferred<Unit>()
        val serverDocs = mutableMapOf(book.id to book)
        val writeBackend = FakeWriteBackend(
          updateBehavior = { id, payload ->
            writeStarted.complete(Unit)
            allowWriteToFinish.await()
            serverDocs[id] = book.copy(
              status = CompetitiveBookStatus.fromString(payload["status"] as? String),
              isPublishedFlag = payload["isPublished"] as? Boolean ?: false
            )
            writeCompleted.complete(Unit)
          },
          fetchBehavior = { id -> serverDocs[id] }
        )
        val repo = NursingRepository(
          useCloudBackend = false,
          initialUsers = listOf(admin),
          initialCompetitiveBooks = listOf(book)
        )
        repo.competitiveBookWriteBackendOverride = writeBackend
        repo.login(admin.email, "password123")
        val viewModel = NursingViewModel(repository = repo)

        val callerJob = launch(Dispatchers.Default) {
          viewModel.setCompetitiveBookStatusSuspend(book.id, CompetitiveBookStatus.PUBLISHED)
        }
        // Wait until the Firestore update is actively in flight
        withTimeout(2_000L) { writeStarted.await() }
        // Simulate switching tabs / disposing composable scope mid-flight
        callerJob.cancel()
        callerJob.join()

        // Allow the viewModelScope-hosted write to complete after caller cancellation
        allowWriteToFinish.complete(Unit)
        withTimeout(2_000L) { writeCompleted.await() }
        // Wait briefly for post-write state update on repository
        var attempts = 0
        while (attempts < 40 && repo.competitiveBooks.value.first { it.id == book.id }.status != CompetitiveBookStatus.PUBLISHED) {
          delay(25L)
          attempts++
        }
        assertEquals(1, writeBackend.capturedUpdatePayloads.size)
        assertEquals(
          CompetitiveBookStatus.PUBLISHED,
          repo.competitiveBooks.value.first { it.id == book.id }.status
        )
      }
    } finally {
      Dispatchers.resetMain()
    }
  }
}
