package com.example.ui

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.AppPreferences
import com.example.data.AppThemeMode
import com.example.data.BookDownloadManager
import com.example.data.BookDownloadState
import com.example.data.CompetitiveBook
import com.example.data.CompetitiveBookInput
import com.example.data.CompetitiveBookStatus
import com.example.data.CompetitiveExamCategory
import com.example.data.DownloadedBookRecord
import com.example.data.DriveAccessibilityResult
import com.example.data.DriveVideoAccessibilityResult
import com.example.data.FirebaseConfig
import com.example.data.GoogleDriveLinkHelper
import com.example.data.GoogleDriveVideoHelper
import com.example.data.NursingRepository
import com.example.data.PyqCatalog
import com.example.data.ResearchPaperInput
import com.example.data.SubjectCategoryCatalog
import com.example.data.SyllabusInput
import com.example.data.model.*
import com.example.data.notifications.AutoNotificationDispatchEvent
import com.example.data.notifications.AutoNotificationFailure
import com.example.data.notifications.ClearAllNotificationsResult
import com.example.data.notifications.NotificationAudienceType
import com.example.data.notifications.NotificationCampaign
import com.example.data.notifications.NotificationCategory
import com.example.data.notifications.NotificationDeepLink
import com.example.data.notifications.NotificationExternalUrlRequest
import com.example.data.notifications.NotificationLinkOpener
import com.example.data.notifications.NotificationTargetMode
import com.example.data.notifications.UserInboxNotification
import com.example.data.notifications.UserNotificationSettings
import com.example.data.maintenance.MaintenanceConfig
import com.example.data.maintenance.MaintenanceRepository
import com.example.data.maintenance.MaintenanceState
import com.example.data.maintenance.MaintenanceStatusSource
import com.example.data.social.SocialMediaConfig
import com.example.data.social.SocialMediaPlatform
import com.example.data.social.SocialMediaRepository
import com.example.data.update.AppUpdateConfig
import com.example.data.update.AppUpdateManager
import com.example.data.update.AppUpdateRepository
import com.example.data.update.AppUpdateUiState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

enum class MainTab(val title: String) {
  HOME("Home"),
  LIBRARY("Library"),
  RESEARCH("Research"),
  CLINICAL_STUDY("Clinical"),
  PROFILE("Profile")
}

enum class AuthMode {
  LOGIN,
  REGISTER,
  FORGOT_PASSWORD,
  COMPLETE_PROFILE
}

sealed interface ScreenDestination {
  object Main : ScreenDestination
  data class BookDetail(val bookId: String) : ScreenDestination
  data class PdfReader(val bookId: String, val startPage: Int = 1) : ScreenDestination
  data class ResearchPdfReader(val paperId: String, val startPage: Int = 1) : ScreenDestination
  object Syllabus : ScreenDestination
  data class SyllabusProgramme(
    val programme: SyllabusProgrammeType,
    val initialSpecialty: String? = null
  ) : ScreenDestination
  data class SyllabusPdfReader(val syllabusId: String, val startPage: Int = 1) : ScreenDestination
  data class PreviousYearQuestionPapers(val initialUniversityId: String? = null) : ScreenDestination
  data class ClinicalSkillsSpecialty(val specialtyId: String) : ScreenDestination
  data class ClinicalSkillDetail(val skillId: String) : ScreenDestination
  data class ClinicalSkillVideoPlayer(val skillId: String) : ScreenDestination
  object CompetitiveBooks : ScreenDestination
  data class CompetitiveBookDetail(val bookId: String) : ScreenDestination
  data class CategoryBooks(val categoryId: String) : ScreenDestination
  data class ProcedureDetail(val procedureId: String) : ScreenDestination
  data class CarePlanDetail(val carePlanId: String) : ScreenDestination
  data class DrugDetail(val drugId: String) : ScreenDestination
  data class QuizActive(val subject: String) : ScreenDestination
  data class QuizResultView(
    val subject: String,
    val total: Int,
    val correct: Int,
    val answers: Map<String, Int>
  ) : ScreenDestination
  data class SubjectDetail(val categoryId: String) : ScreenDestination
  object GlobalSearch : ScreenDestination
  object AdminDashboard : ScreenDestination
  object TeacherDashboard : ScreenDestination
  object BookRequests : ScreenDestination
  object Notifications : ScreenDestination
  object NotificationSettings : ScreenDestination
  data class ComingSoon(val section: com.example.ui.screens.ComingSoonSection) : ScreenDestination
  data class Auth(val initialMode: AuthMode = AuthMode.LOGIN) : ScreenDestination
}

enum class BookSortOption(val label: String) {
  RECENTLY_ADDED("Recently Added"),
  ALPHABETICAL("Alphabetical (A-Z)"),
  MOST_POPULAR("Most Popular")
}

enum class SearchFilterType(val label: String) {
  ALL("All Resources"),
  BOOKS("Books"),
  RESEARCH("Research Papers"),
  CLINICAL("Clinical & Care Plans"),
  SYLLABUS("Syllabus")
}

data class SearchResultItem(
  val id: String,
  val title: String,
  val subtitle: String,
  val typeLabel: String,
  val category: String,
  val destination: ScreenDestination
)

data class ListScrollPosition(
  val firstVisibleItemIndex: Int = 0,
  val firstVisibleItemScrollOffset: Int = 0
)

data class LibraryNavigationState(
  val browseMode: com.example.ui.screens.LibraryBrowseMode = com.example.ui.screens.LibraryBrowseMode.SUBJECTS,
  val selectedSemester: Int = 1,
  val selectedCategoryId: String = "ALL",
  val searchQuery: String = "",
  val filterBookType: BookType? = null,
  val filterOrigin: BookOrigin? = null,
  val sortOption: BookSortOption = BookSortOption.RECENTLY_ADDED,
  val offlineTypeFilter: OfflineDocumentType? = null,
  val subjectsListScroll: ListScrollPosition = ListScrollPosition(),
  val semesterChipsScroll: ListScrollPosition = ListScrollPosition(),
  val semesterBooksScrollBySemester: Map<Int, ListScrollPosition> = emptyMap(),
  val categoryChipsScroll: ListScrollPosition = ListScrollPosition(),
  val allBooksScrollByCategory: Map<String, ListScrollPosition> = emptyMap(),
  val myDownloadsListScroll: ListScrollPosition = ListScrollPosition()
) {
  fun semesterScrollFor(semester: Int): ListScrollPosition =
    semesterBooksScrollBySemester[semester] ?: ListScrollPosition()

  fun allBooksScrollFor(categoryId: String): ListScrollPosition =
    allBooksScrollByCategory[categoryId] ?: ListScrollPosition()
}

data class SubjectDetailUiState(
  val selectedSection: com.example.ui.screens.SubjectSection = com.example.ui.screens.SubjectSection.RECOMMENDED,
  val scrollBySection: Map<com.example.ui.screens.SubjectSection, ListScrollPosition> = emptyMap()
) {
  fun scrollFor(section: com.example.ui.screens.SubjectSection): ListScrollPosition =
    scrollBySection[section] ?: ListScrollPosition()
}

data class PyqNavigationState(
  val selectedUniversityId: String? = null,
  val selectedSemester: Int? = null,
  val selectedSubjectId: String? = null,
  val searchQuery: String = "",
  val consumedInitialUniversityId: String? = null,
  val universityListScroll: ListScrollPosition = ListScrollPosition(),
  val semesterListScrollByUniversity: Map<String, ListScrollPosition> = emptyMap(),
  val subjectListScrollByKey: Map<String, ListScrollPosition> = emptyMap(),
  val papersListScrollByKey: Map<String, ListScrollPosition> = emptyMap()
) {
  fun semesterScrollFor(universityId: String): ListScrollPosition =
    semesterListScrollByUniversity[universityId] ?: ListScrollPosition()

  fun subjectScrollFor(universityId: String, semester: Int): ListScrollPosition =
    subjectListScrollByKey["$universityId:$semester"] ?: ListScrollPosition()

  fun papersScrollFor(universityId: String, semester: Int, subjectId: String): ListScrollPosition =
    papersListScrollByKey["$universityId:$semester:$subjectId"] ?: ListScrollPosition()
}

data class SyllabusNavigationState(
  val mainListScroll: ListScrollPosition = ListScrollPosition(),
  val selectedSpecialtyByProgramme: Map<SyllabusProgrammeType, String?> = emptyMap(),
  val programmeListScrollByKey: Map<String, ListScrollPosition> = emptyMap(),
  val mscSpecialtyChipsScrollOffset: Int = 0
) {
  fun selectedSpecialtyFor(programme: SyllabusProgrammeType): String? =
    selectedSpecialtyByProgramme[programme]

  fun programmeScrollFor(programme: SyllabusProgrammeType, specialty: String?): ListScrollPosition =
    programmeListScrollByKey["${programme.name}:${specialty.orEmpty()}"] ?: ListScrollPosition()
}

data class ResearchNavigationState(
  val selectedType: ResearchType? = null,
  val selectedYear: Int? = null,
  val onlyBookmarked: Boolean = false,
  val searchQuery: String = "",
  val activeDetailPaperId: String? = null,
  val listScroll: ListScrollPosition = ListScrollPosition(),
  val typeChipsScroll: ListScrollPosition = ListScrollPosition(),
  val yearChipsScroll: ListScrollPosition = ListScrollPosition()
)

data class ClinicalSpecialtyUiState(
  val searchQuery: String = "",
  val selectedSemester: Int? = null,
  val selectedCategory: String? = null,
  val listScroll: ListScrollPosition = ListScrollPosition(),
  val semesterChipsScroll: ListScrollPosition = ListScrollPosition(),
  val categoryChipsScroll: ListScrollPosition = ListScrollPosition()
)

data class ClinicalSkillsNavigationState(
  val homeSearchQuery: String = "",
  val homeListScroll: ListScrollPosition = ListScrollPosition(),
  val specialtyStates: Map<String, ClinicalSpecialtyUiState> = emptyMap(),
  val skillDetailScrollBySkillId: Map<String, ListScrollPosition> = emptyMap()
) {
  fun specialtyStateFor(specialtyId: String): ClinicalSpecialtyUiState =
    specialtyStates[specialtyId] ?: ClinicalSpecialtyUiState()

  fun skillDetailScrollFor(skillId: String): ListScrollPosition =
    skillDetailScrollBySkillId[skillId] ?: ListScrollPosition()
}

data class CompetitiveBooksNavigationState(
  val searchQuery: String = "",
  val selectedCategoryId: String? = null,
  val onlyBookmarked: Boolean = false,
  val listScroll: ListScrollPosition = ListScrollPosition(),
  val categoryChipsScroll: ListScrollPosition = ListScrollPosition(),
  val detailScrollByBookId: Map<String, ListScrollPosition> = emptyMap()
) {
  fun detailScrollFor(bookId: String): ListScrollPosition =
    detailScrollByBookId[bookId] ?: ListScrollPosition()
}

data class ProfileNavigationState(
  val selectedTab: Int = 0,
  val listScroll: ListScrollPosition = ListScrollPosition()
)

data class GlobalSearchUiState(
  val filterChipsScroll: ListScrollPosition = ListScrollPosition(),
  val resultsListScroll: ListScrollPosition = ListScrollPosition()
)

data class HomeNavigationState(
  val feedScroll: ListScrollPosition = ListScrollPosition()
)

data class BookDetailNavigationState(
  val scrollByBookId: Map<String, ListScrollPosition> = emptyMap()
) {
  fun scrollFor(bookId: String): ListScrollPosition =
    scrollByBookId[bookId] ?: ListScrollPosition()
}

sealed interface StartupAuthState {
  object Checking : StartupAuthState
  data class Authenticated(val user: UserAccount) : StartupAuthState
  data class MissingProfile(val uid: String, val email: String) : StartupAuthState
  data class Unauthenticated(
    val errorMessage: String? = null,
    val canRetrySessionRestore: Boolean = false
  ) : StartupAuthState
}

open class NursingViewModel(
  private val repository: NursingRepository = NursingRepository(),
  private val appUpdateRepository: AppUpdateRepository = AppUpdateRepository(),
  private val appUpdateManager: AppUpdateManager = AppUpdateManager(repository = appUpdateRepository),
  private val socialMediaRepository: SocialMediaRepository = SocialMediaRepository(),
  private val maintenanceRepository: MaintenanceRepository = MaintenanceRepository()
) : ViewModel() {

  val books = repository.books
  val isLoadingBooks = repository.isLoadingBooks
  val booksError = repository.booksError
  val categories = repository.categories
  val researchPapers = repository.researchPapers
  val sampleResearchPapers = repository.sampleResearchPapers
  val isLoadingResearchPapers = repository.isLoadingResearchPapers
  val researchPapersError = repository.researchPapersError
  val syllabusEntries = repository.syllabusEntries
  val isLoadingSyllabus = repository.isLoadingSyllabus
  val syllabusError = repository.syllabusError
  val previousYearPapers = repository.previousYearPapers
  val isLoadingPreviousYearPapers = repository.isLoadingPreviousYearPapers
  val previousYearPapersError = repository.previousYearPapersError
  val clinicalSkillVideos = repository.clinicalSkillVideos
  val isLoadingClinicalSkills = repository.isLoadingClinicalSkills
  val clinicalSkillsError = repository.clinicalSkillsError
  val competitiveBooks = repository.competitiveBooks
  val isLoadingCompetitiveBooks = repository.isLoadingCompetitiveBooks
  val competitiveBooksError = repository.competitiveBooksError
  val competitiveExamCategories = repository.competitiveExamCategories
  val isLoadingCompetitiveExamCategories = repository.isLoadingCompetitiveExamCategories
  val competitiveExamCategoriesError = repository.competitiveExamCategoriesError
  val studyMaterials = repository.studyMaterials
  val procedures = repository.procedures
  val carePlans = repository.carePlans
  val drugs = repository.drugs
  val mcqs = repository.mcqs
  val pendingResources = repository.pendingResources
  val studentProfile = repository.studentProfile
  val currentUser = repository.currentUser
  val allUsers = repository.userAccounts
  val notifications = repository.notifications
  val adminNotificationLogs = repository.adminNotificationLogs
  val isLoadingAdminUsers = repository.isLoadingAdminUsers
  val adminUsersError = repository.adminUsersError
  val isLoadingPendingQueue = repository.isLoadingPendingQueue
  val pendingQueueError = repository.pendingQueueError
  val userFeedback = repository.userFeedback
  val isLoadingUserFeedback = repository.isLoadingUserFeedback
  val userFeedbackError = repository.userFeedbackError

  // Push Notification System State
  val pushNotifications: StateFlow<List<UserInboxNotification>> = repository.pushNotifications.userNotifications
  val isLoadingPushNotifications: StateFlow<Boolean> = repository.pushNotifications.isLoadingNotifications
  val pushNotificationsError: StateFlow<String?> = repository.pushNotifications.notificationsError
  val deletingPushNotificationIds: StateFlow<Set<String>> = repository.pushNotifications.deletingNotificationIds
  val isClearingAllPushNotifications: StateFlow<Boolean> = repository.pushNotifications.isClearingAllNotifications
  val unreadPushNotificationCount: StateFlow<Int> = pushNotifications.map { list ->
    list.count { !it.isHidden && !it.isRead }
  }.stateIn(viewModelScope, SharingStarted.Eagerly, 0)

  val notificationSettings: StateFlow<UserNotificationSettings> = repository.pushNotifications.notificationSettings
  val isLoadingNotificationSettings: StateFlow<Boolean> = repository.pushNotifications.isLoadingSettings
  val notificationSettingsError: StateFlow<String?> = repository.pushNotifications.settingsError

  val notificationCampaigns: StateFlow<List<NotificationCampaign>> = repository.pushNotifications.campaigns
  val isLoadingNotificationCampaigns: StateFlow<Boolean> = repository.pushNotifications.isLoadingCampaigns
  val notificationCampaignsError: StateFlow<String?> = repository.pushNotifications.campaignsError
  val lastAutoNotificationEvent: StateFlow<AutoNotificationDispatchEvent?> =
    repository.pushNotifications.lastAutoNotificationEvent
  val autoNotificationFailures: StateFlow<List<AutoNotificationFailure>> =
    repository.pushNotifications.autoNotificationFailures
  val isRecoveringStrandedCampaigns: StateFlow<Boolean> =
    repository.pushNotifications.isRecoveringStrandedCampaigns

  fun clearLastAutoNotificationEvent() {
    repository.pushNotifications.clearLastAutoNotificationEvent()
  }

  fun dismissAutoNotificationFailure(campaignId: String) {
    repository.pushNotifications.dismissAutoNotificationFailure(campaignId)
  }

  private val _pendingNotificationDeepLink = MutableStateFlow<NotificationDeepLink?>(null)
  val pendingNotificationDeepLink: StateFlow<NotificationDeepLink?> = _pendingNotificationDeepLink.asStateFlow()

  private val _activeAnnouncementDialog = MutableStateFlow<NotificationDeepLink?>(null)
  val activeAnnouncementDialog: StateFlow<NotificationDeepLink?> = _activeAnnouncementDialog.asStateFlow()

  private val _deepLinkUnavailableMessage = MutableStateFlow<String?>(null)
  val deepLinkUnavailableMessage: StateFlow<String?> = _deepLinkUnavailableMessage.asStateFlow()

  private val notificationLinkEventCounter = java.util.concurrent.atomic.AtomicLong(1L)
  private val _pendingExternalNotificationUrl = MutableStateFlow<NotificationExternalUrlRequest?>(null)
  val pendingExternalNotificationUrl: StateFlow<NotificationExternalUrlRequest?> =
    _pendingExternalNotificationUrl.asStateFlow()

  private val _notificationLinkErrorMessage = MutableStateFlow<String?>(null)
  val notificationLinkErrorMessage: StateFlow<String?> = _notificationLinkErrorMessage.asStateFlow()

  // Navigation State (MUST be initialized before init{} triggers startup session restoration)
  private val _currentTab = MutableStateFlow(MainTab.HOME)
  val currentTab: StateFlow<MainTab> = _currentTab.asStateFlow()

  private val _navigationStack = MutableStateFlow<List<ScreenDestination>>(emptyList())
  val navigationStack: StateFlow<List<ScreenDestination>> = _navigationStack.asStateFlow()

  val currentDestination: StateFlow<ScreenDestination> = _navigationStack.map { stack ->
    stack.lastOrNull() ?: ScreenDestination.Main
  }.stateIn(viewModelScope, SharingStarted.Eagerly, ScreenDestination.Main)

  // Startup Authentication & Session State
  private val _startupAuthState = MutableStateFlow<StartupAuthState>(StartupAuthState.Checking)
  val startupAuthState: StateFlow<StartupAuthState> = _startupAuthState.asStateFlow()

  // Notifications Dialog & UI State (MUST be declared BEFORE init{} so eager flows never see null properties)
  private val _showNotificationSheet = MutableStateFlow(false)
  val showNotificationSheet: StateFlow<Boolean> = _showNotificationSheet.asStateFlow()

  // Global Search
  private val _searchQuery = MutableStateFlow("")
  val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

  private val _searchFilter = MutableStateFlow(SearchFilterType.ALL)
  val searchFilter: StateFlow<SearchFilterType> = _searchFilter.asStateFlow()

  // Clinical Resources segment toggle
  private val _clinicalStudySegment = MutableStateFlow(0)
  val clinicalStudySegment: StateFlow<Int> = _clinicalStudySegment.asStateFlow()

  // Library & Subject Detail persistent navigation/scroll state (survives BookDetail/PdfReader back stack)
  private val _libraryNavigationState = MutableStateFlow(LibraryNavigationState())
  val libraryNavigationState: StateFlow<LibraryNavigationState> = _libraryNavigationState.asStateFlow()

  private val _subjectDetailStates = MutableStateFlow<Map<String, SubjectDetailUiState>>(emptyMap())
  val subjectDetailStates: StateFlow<Map<String, SubjectDetailUiState>> = _subjectDetailStates.asStateFlow()

  // Previous Year Papers, Syllabus, Research, Clinical Skills, Profile/Bookmarks & Search persistent navigation/scroll state
  private val _pyqNavigationState = MutableStateFlow(PyqNavigationState())
  val pyqNavigationState: StateFlow<PyqNavigationState> = _pyqNavigationState.asStateFlow()

  private val _syllabusNavigationState = MutableStateFlow(SyllabusNavigationState())
  val syllabusNavigationState: StateFlow<SyllabusNavigationState> = _syllabusNavigationState.asStateFlow()

  private val _researchNavigationState = MutableStateFlow(ResearchNavigationState())
  val researchNavigationState: StateFlow<ResearchNavigationState> = _researchNavigationState.asStateFlow()

  private val _clinicalSkillsNavigationState = MutableStateFlow(ClinicalSkillsNavigationState())
  val clinicalSkillsNavigationState: StateFlow<ClinicalSkillsNavigationState> = _clinicalSkillsNavigationState.asStateFlow()

  private val _competitiveBooksNavigationState = MutableStateFlow(CompetitiveBooksNavigationState())
  val competitiveBooksNavigationState: StateFlow<CompetitiveBooksNavigationState> = _competitiveBooksNavigationState.asStateFlow()

  private val _profileNavigationState = MutableStateFlow(ProfileNavigationState())
  val profileNavigationState: StateFlow<ProfileNavigationState> = _profileNavigationState.asStateFlow()

  private val _globalSearchUiState = MutableStateFlow(GlobalSearchUiState())
  val globalSearchUiState: StateFlow<GlobalSearchUiState> = _globalSearchUiState.asStateFlow()

  private val _homeNavigationState = MutableStateFlow(HomeNavigationState())
  val homeNavigationState: StateFlow<HomeNavigationState> = _homeNavigationState.asStateFlow()

  private val _bookDetailNavigationState = MutableStateFlow(BookDetailNavigationState())
  val bookDetailNavigationState: StateFlow<BookDetailNavigationState> = _bookDetailNavigationState.asStateFlow()

  // PDF Reader State
  private val _readerPage = MutableStateFlow(1)
  val readerPage: StateFlow<Int> = _readerPage.asStateFlow()

  private val _readerZoom = MutableStateFlow(1.0f)
  val readerZoom: StateFlow<Float> = _readerZoom.asStateFlow()

  private val _readerTheme = MutableStateFlow(0) // 0: White, 1: Sepia, 2: Dark
  val readerTheme: StateFlow<Int> = _readerTheme.asStateFlow()

  private val _readerSearchQuery = MutableStateFlow("")
  val readerSearchQuery: StateFlow<String> = _readerSearchQuery.asStateFlow()

  private val _isFullScreenReader = MutableStateFlow(false)
  val isFullScreenReader: StateFlow<Boolean> = _isFullScreenReader.asStateFlow()

  // Active Quiz State
  private val _quizQuestions = MutableStateFlow<List<McqQuestion>>(emptyList())
  val quizQuestions: StateFlow<List<McqQuestion>> = _quizQuestions.asStateFlow()

  private val _quizCurrentIndex = MutableStateFlow(0)
  val quizCurrentIndex: StateFlow<Int> = _quizCurrentIndex.asStateFlow()

  private val _userSelectedAnswers = MutableStateFlow<Map<String, Int>>(emptyMap())
  val userSelectedAnswers: StateFlow<Map<String, Int>> = _userSelectedAnswers.asStateFlow()

  private val _showInstantExplanation = MutableStateFlow(true)
  val showInstantExplanation: StateFlow<Boolean> = _showInstantExplanation.asStateFlow()

  private var startupSessionJob: Job? = null
  private var socialMediaListenerRemover: (() -> Unit)? = null
  private var maintenanceListenerRemover: (() -> Unit)? = null
  @Volatile
  private var maintenanceListenerErrored: Boolean = false
  @Volatile
  private var lastActiveUserStatusCheckMs: Long = 0L
  private val activeUserStatusCheckCooldownMs: Long = 15_000L

  private val _socialMediaConfig = MutableStateFlow(SocialMediaConfig())
  val socialMediaConfig: StateFlow<SocialMediaConfig> = _socialMediaConfig.asStateFlow()

  private val _isLoadingSocialMediaConfig = MutableStateFlow(false)
  val isLoadingSocialMediaConfig: StateFlow<Boolean> = _isLoadingSocialMediaConfig.asStateFlow()

  private val _socialMediaConfigError = MutableStateFlow<String?>(null)
  val socialMediaConfigError: StateFlow<String?> = _socialMediaConfigError.asStateFlow()

  private val _maintenanceState = MutableStateFlow(maintenanceRepository.loadInitialState())
  val maintenanceState: StateFlow<MaintenanceState> = _maintenanceState.asStateFlow()

  private fun computeMaintenanceBlocking(state: MaintenanceState, user: UserAccount?): Boolean {
    return state.isEffectiveMaintenanceOn && !(user?.role == UserRole.ADMIN && user.isActive)
  }

  val isMaintenanceBlockingCurrentUser: StateFlow<Boolean> = combine(
    _maintenanceState,
    currentUser
  ) { state, user ->
    computeMaintenanceBlocking(state, user)
  }.stateIn(
    scope = viewModelScope,
    started = SharingStarted.Eagerly,
    initialValue = computeMaintenanceBlocking(_maintenanceState.value, currentUser.value)
  )

  init {
    observeSessionRevocation()
    startObservingSocialMediaConfig()
    startObservingMaintenanceConfig()
    observeMaintenanceEnforcement()
    if (_maintenanceState.value.isEffectiveMaintenanceOn && !_maintenanceState.value.hasConfirmedServerState) {
      // Cold launch with cached Maintenance ON: proactively verify against server so disabling
      // Maintenance Mode while the app was closed restores access immediately without reinstalling.
      viewModelScope.launch {
        refreshMaintenanceStatus()
      }
    }
    checkSessionOnStartup()
  }

  private fun observeMaintenanceEnforcement() {
    viewModelScope.launch {
      isMaintenanceBlockingCurrentUser.collect { isBlocking ->
        repository.setMaintenanceRestricted(isBlocking)
          if (isBlocking) {
            // Immediately close open resource screens (PDF readers, video player, search, etc.)
            // without deleting any local downloaded files or user profile data.
            _navigationStack.value = emptyList()
            _showNotificationSheet.value = false
            _activeAnnouncementDialog.value = null
            _deepLinkUnavailableMessage.value = null
          }
        }
    }
  }

  private fun observeSessionRevocation() {
    viewModelScope.launch {
      repository.sessionRevokedReason.collect { reason ->
        if (!reason.isNullOrBlank()) {
          startupSessionJob?.cancel()
          lastActiveUserStatusCheckMs = 0L
          _startupAuthState.value = StartupAuthState.Unauthenticated(
            errorMessage = reason,
            canRetrySessionRestore = false
          )
          _navigationStack.value = emptyList()
          _currentTab.value = MainTab.HOME
          resetLibraryNavigationState()
          repository.clearSessionRevokedReason()
        }
      }
    }
  }

  protected fun applyAuthenticatedNavigation(user: UserAccount) {
    _startupAuthState.value = StartupAuthState.Authenticated(user)
    _navigationStack.update { stack ->
      val cleaned = stack.filterNot {
        it is ScreenDestination.Auth ||
          it is ScreenDestination.AdminDashboard ||
          it is ScreenDestination.TeacherDashboard
      }
      if (user.role == UserRole.ADMIN && user.isActive) {
        cleaned + ScreenDestination.AdminDashboard
      } else {
        cleaned
      }
    }
  }

  fun checkSessionOnStartup() {
    startupSessionJob?.cancel()
    startupSessionJob = viewModelScope.launch {
      _startupAuthState.value = StartupAuthState.Checking
      try {
        FirebaseConfig.ensureInitialized()
        if (socialMediaListenerRemover == null) {
          startObservingSocialMediaConfig()
        }
        if (maintenanceListenerRemover == null) {
          startObservingMaintenanceConfig()
        }
        when (val res = repository.checkStartupSession()) {
          is NursingRepository.StartupSessionResult.Authenticated -> {
            applyAuthenticatedNavigation(res.account)
          }
          is NursingRepository.StartupSessionResult.MissingProfile -> {
            _startupAuthState.value = StartupAuthState.MissingProfile(res.uid, res.email)
          }
          is NursingRepository.StartupSessionResult.Unauthenticated -> {
            _startupAuthState.value = StartupAuthState.Unauthenticated(null)
          }
          is NursingRepository.StartupSessionResult.Error -> {
            _startupAuthState.value = StartupAuthState.Unauthenticated(
              errorMessage = res.message,
              canRetrySessionRestore = res.isRecoverableNetworkError
            )
          }
        }
      } catch (ce: CancellationException) {
        throw ce
      } catch (e: Exception) {
        Log.w("NursingViewModel", "Startup session check interrupted by transient error: ${e.message}")
        _startupAuthState.value = StartupAuthState.Unauthenticated(
          errorMessage = "Unable to verify your saved session right now. Check your connection and tap Retry.",
          canRetrySessionRestore = true
        )
      }
    }
  }

  fun setUnauthenticated(errorMessage: String? = null) {
    startupSessionJob?.cancel()
    _startupAuthState.value = StartupAuthState.Unauthenticated(errorMessage)
    _navigationStack.value = emptyList()
    _currentTab.value = MainTab.HOME
    resetLibraryNavigationState()
  }

  private fun isAuthenticatedActiveUser(): Boolean {
    val user = currentUser.value
    return user != null && user.isActive
  }

  // App Theme State (System Default / Light / Dark mode)
  val themeMode: StateFlow<AppThemeMode> = AppPreferences.themeMode

  // Offline Book Downloads & Progress State
  val bookDownloadStates: StateFlow<Map<String, BookDownloadState>> = BookDownloadManager.downloadStates
  val downloadedBooks: StateFlow<List<DownloadedBookRecord>> = BookDownloadManager.downloadedBooks
  val totalOfflineStorageBytes: StateFlow<Long> = BookDownloadManager.totalOfflineStorageBytes

  fun setThemeMode(mode: AppThemeMode) {
    AppPreferences.setThemeMode(mode)
  }

  fun startBookDownload(context: android.content.Context, book: Book) {
    if (isMaintenanceBlockingCurrentUser.value) return
    BookDownloadManager.startDownload(context, book)
  }

  fun cancelBookDownload(bookId: String) {
    BookDownloadManager.cancelDownload(bookId)
  }

  fun deleteBookDownload(context: android.content.Context, bookId: String) {
    if (isMaintenanceBlockingCurrentUser.value) return
    BookDownloadManager.deleteDownload(context, bookId)
  }

  fun startResearchPaperDownload(context: android.content.Context, paper: ResearchPaper) {
    if (isMaintenanceBlockingCurrentUser.value) return
    BookDownloadManager.startResearchPaperDownload(context, paper)
  }

  fun cancelResearchPaperDownload(paperId: String) {
    BookDownloadManager.cancelDownload(OfflineDocumentType.RESEARCH_PAPER, paperId)
  }

  fun deleteResearchPaperDownload(context: android.content.Context, paperId: String) {
    if (isMaintenanceBlockingCurrentUser.value) return
    BookDownloadManager.deleteDownload(context, OfflineDocumentType.RESEARCH_PAPER, paperId)
  }

  fun startSyllabusDownload(context: android.content.Context, entry: SyllabusEntry) {
    if (isMaintenanceBlockingCurrentUser.value) return
    BookDownloadManager.startSyllabusDownload(context, entry)
  }

  fun cancelSyllabusDownload(syllabusId: String) {
    BookDownloadManager.cancelDownload(OfflineDocumentType.SYLLABUS, syllabusId)
  }

  fun deleteSyllabusDownload(context: android.content.Context, syllabusId: String) {
    BookDownloadManager.deleteDownload(context, OfflineDocumentType.SYLLABUS, syllabusId)
  }

  fun startCompetitiveBookDownload(context: android.content.Context, book: CompetitiveBook) {
    if (isMaintenanceBlockingCurrentUser.value) return
    BookDownloadManager.startCompetitiveBookDownload(
      context = context,
      book = book,
      categories = competitiveExamCategories.value
    )
  }

  fun cancelCompetitiveBookDownload(bookId: String) {
    BookDownloadManager.cancelDownload(OfflineDocumentType.COMPETITIVE_BOOK, bookId)
  }

  fun deleteCompetitiveBookDownload(context: android.content.Context, bookId: String) {
    BookDownloadManager.deleteDownload(context, OfflineDocumentType.COMPETITIVE_BOOK, bookId)
  }

  fun reconcileOfflineDownloads(context: android.content.Context) {
    BookDownloadManager.reconcileOfflineStorage(context)
  }

  fun getLastReadPage(bookId: String): Int {
    return BookDownloadManager.getLastReadPage(bookId)
  }

  fun getLastReadPage(documentType: OfflineDocumentType, documentId: String): Int {
    return BookDownloadManager.getLastReadPage(documentType, documentId)
  }

  fun getSavedTotalPages(bookId: String): Int {
    return BookDownloadManager.getSavedTotalPages(bookId)
  }

  fun getSavedTotalPages(documentType: OfflineDocumentType, documentId: String): Int {
    return BookDownloadManager.getSavedTotalPages(documentType, documentId)
  }

  suspend fun verifyGoogleDriveLink(rawUrl: String): DriveAccessibilityResult {
    return GoogleDriveLinkHelper.verifyGoogleDrivePdfAccessibility(rawUrl)
  }

  suspend fun verifyGoogleDriveVideoLink(rawUrl: String): DriveVideoAccessibilityResult {
    return GoogleDriveVideoHelper.verifyGoogleDriveVideoAccessibility(rawUrl)
  }

  // Navigation Methods (Protected: require an active authenticated user & non-maintenance state for non-admins)
  fun selectTab(tab: MainTab) {
    if (isMaintenanceBlockingCurrentUser.value) {
      _navigationStack.value = emptyList()
      return
    }
    if (!isAuthenticatedActiveUser()) {
      _navigationStack.value = emptyList()
      _currentTab.value = MainTab.HOME
      if (_startupAuthState.value is StartupAuthState.Authenticated) {
        _startupAuthState.value = StartupAuthState.Unauthenticated(null)
      }
      return
    }
    if (_currentTab.value == tab && _navigationStack.value.isEmpty()) return
    _currentTab.value = tab
    _navigationStack.value = emptyList() // clear stack back to main tab root
  }

  private fun isSameDestinationRoot(top: ScreenDestination?, incoming: ScreenDestination): Boolean {
    if (top == null) return false
    if (top == incoming) return true
    return when {
      top is ScreenDestination.PdfReader && incoming is ScreenDestination.PdfReader ->
        top.bookId == incoming.bookId
      top is ScreenDestination.ResearchPdfReader && incoming is ScreenDestination.ResearchPdfReader ->
        top.paperId == incoming.paperId
      top is ScreenDestination.SyllabusPdfReader && incoming is ScreenDestination.SyllabusPdfReader ->
        top.syllabusId == incoming.syllabusId
      (top is ScreenDestination.SubjectDetail || top is ScreenDestination.CategoryBooks) &&
        (incoming is ScreenDestination.SubjectDetail || incoming is ScreenDestination.CategoryBooks) -> {
        val topId = when (top) {
          is ScreenDestination.SubjectDetail -> top.categoryId.trim()
          is ScreenDestination.CategoryBooks -> top.categoryId.trim()
          else -> ""
        }
        val incomingId = when (incoming) {
          is ScreenDestination.SubjectDetail -> incoming.categoryId.trim()
          is ScreenDestination.CategoryBooks -> incoming.categoryId.trim()
          else -> ""
        }
        topId.equals(incomingId, ignoreCase = true)
      }
      else -> false
    }
  }

  fun navigateTo(destination: ScreenDestination) {
    if (isMaintenanceBlockingCurrentUser.value) {
      _navigationStack.value = emptyList()
      return
    }
    if (destination !is ScreenDestination.Auth && !isAuthenticatedActiveUser()) {
      _navigationStack.value = emptyList()
      if (_startupAuthState.value is StartupAuthState.Authenticated) {
        _startupAuthState.value = StartupAuthState.Unauthenticated(null)
      }
      return
    }
    // Never push ScreenDestination.Main onto _navigationStack (prevents trapping prior destinations)
    if (destination is ScreenDestination.Main) {
      _navigationStack.value = emptyList()
      return
    }

    val currentTop = _navigationStack.value.lastOrNull()

    // Prevent stacking duplicate PYQ destinations; update active university in-place if needed
    if (destination is ScreenDestination.PreviousYearQuestionPapers) {
      val initialUni = destination.initialUniversityId?.trim()?.takeIf { it.isNotEmpty() }
      if (initialUni != null && !_pyqNavigationState.value.selectedUniversityId.equals(initialUni, ignoreCase = true)) {
        _pyqNavigationState.update { current ->
          current.copy(
            selectedUniversityId = initialUni,
            selectedSemester = null,
            selectedSubjectId = null,
            searchQuery = "",
            consumedInitialUniversityId = initialUni
          )
        }
      } else if (initialUni != null) {
        _pyqNavigationState.update { it.copy(consumedInitialUniversityId = initialUni) }
      } else if (currentTop !is ScreenDestination.PreviousYearQuestionPapers) {
        _pyqNavigationState.update { it.copy(consumedInitialUniversityId = null) }
      }
      if (currentTop is ScreenDestination.PreviousYearQuestionPapers) {
        if (currentTop != destination) {
          _navigationStack.update { stack ->
            if (stack.isEmpty()) listOf(destination) else stack.dropLast(1) + destination
          }
        }
        return
      }
    }

    // Preselect M.Sc. specialty when entering SyllabusProgramme with an explicit specialty (e.g. from Global Search)
    if (destination is ScreenDestination.SyllabusProgramme) {
      if (destination.programme == SyllabusProgrammeType.MSC) {
        val initialSpec = destination.initialSpecialty?.trim()?.takeIf { it.isNotEmpty() }
        if (initialSpec != null) {
          setSyllabusSelectedSpecialty(SyllabusProgrammeType.MSC, initialSpec)
        }
      }
      if (currentTop is ScreenDestination.SyllabusProgramme && currentTop.programme == destination.programme) {
        if (currentTop != destination) {
          _navigationStack.update { stack ->
            if (stack.isEmpty()) listOf(destination) else stack.dropLast(1) + destination
          }
        }
        return
      }
    }

    // Prevent duplicate top-of-stack destinations from double-taps or repeated intents
    if (isSameDestinationRoot(currentTop, destination)) {
      when (destination) {
        is ScreenDestination.PdfReader -> if (destination.startPage > 1) _readerPage.value = destination.startPage
        is ScreenDestination.ResearchPdfReader -> if (destination.startPage > 1) _readerPage.value = destination.startPage
        is ScreenDestination.SyllabusPdfReader -> if (destination.startPage > 1) _readerPage.value = destination.startPage
        else -> Unit
      }
      return
    }

    if (destination is ScreenDestination.PdfReader) {
      val restoredPage = if (destination.startPage > 1) {
        destination.startPage
      } else {
        BookDownloadManager.getLastReadPage(destination.bookId)
      }
      _readerPage.value = restoredPage.coerceAtLeast(1)
      _readerZoom.value = 1.0f
      _readerSearchQuery.value = ""
      _isFullScreenReader.value = false
    } else if (destination is ScreenDestination.ResearchPdfReader) {
      Log.i("ResearchPdfNav", "ViewModel navigating to in-app ResearchPdfReader paperId=${destination.paperId} startPage=${destination.startPage}")
      val restoredPage = if (destination.startPage > 1) {
        destination.startPage
      } else {
        BookDownloadManager.getLastReadPage(OfflineDocumentType.RESEARCH_PAPER, destination.paperId)
      }
      _readerPage.value = restoredPage.coerceAtLeast(1)
      _readerZoom.value = 1.0f
      _readerSearchQuery.value = ""
      _isFullScreenReader.value = false
    } else if (destination is ScreenDestination.SyllabusPdfReader) {
      Log.i("SyllabusPdfNav", "ViewModel navigating to in-app SyllabusPdfReader syllabusId=${destination.syllabusId} startPage=${destination.startPage}")
      val restoredPage = if (destination.startPage > 1) {
        destination.startPage
      } else {
        BookDownloadManager.getLastReadPage(OfflineDocumentType.SYLLABUS, destination.syllabusId)
      }
      _readerPage.value = restoredPage.coerceAtLeast(1)
      _readerZoom.value = 1.0f
      _readerSearchQuery.value = ""
      _isFullScreenReader.value = false
    }
    _navigationStack.update { stack ->
      if (isSameDestinationRoot(stack.lastOrNull(), destination)) stack else stack + destination
    }
  }

  fun navigateBack(): Boolean {
    var popped: ScreenDestination? = null
    _navigationStack.update { stack ->
      if (stack.isEmpty()) {
        popped = null
        stack
      } else {
        popped = stack.last()
        stack.dropLast(1)
      }
    }
    val removed = popped ?: return false
    when (removed) {
      is ScreenDestination.PdfReader,
      is ScreenDestination.ResearchPdfReader,
      is ScreenDestination.SyllabusPdfReader -> {
        _isFullScreenReader.value = false
      }
      is ScreenDestination.PreviousYearQuestionPapers -> {
        _pyqNavigationState.update { it.copy(consumedInitialUniversityId = null) }
      }
      else -> Unit
    }
    return true
  }

  fun toggleNotificationSheet(show: Boolean) {
    _showNotificationSheet.value = show
    if (show) {
      repository.markAllNotificationsRead()
    }
  }

  fun setSearchQuery(query: String) {
    if (_searchQuery.value != query) {
      _searchQuery.value = query
      _globalSearchUiState.update { it.copy(resultsListScroll = ListScrollPosition()) }
    }
  }

  fun setSearchFilter(filter: SearchFilterType) {
    if (_searchFilter.value != filter) {
      _searchFilter.value = filter
      _globalSearchUiState.update { it.copy(resultsListScroll = ListScrollPosition()) }
    }
  }

  fun setClinicalStudySegment(index: Int) {
    _clinicalStudySegment.value = index
  }

  // Library & Subject Detail persistent browse/filter/scroll state
  private fun resetLibraryNavigationState() {
    _libraryNavigationState.value = LibraryNavigationState()
    _subjectDetailStates.value = emptyMap()
    _pyqNavigationState.value = PyqNavigationState()
    _syllabusNavigationState.value = SyllabusNavigationState()
    _researchNavigationState.value = ResearchNavigationState()
    _clinicalSkillsNavigationState.value = ClinicalSkillsNavigationState()
    _competitiveBooksNavigationState.value = CompetitiveBooksNavigationState()
    _profileNavigationState.value = ProfileNavigationState()
    _globalSearchUiState.value = GlobalSearchUiState()
    _homeNavigationState.value = HomeNavigationState()
    _bookDetailNavigationState.value = BookDetailNavigationState()
  }

  fun applyLibraryInitialSelectionIfProvided(
    initialBrowseMode: com.example.ui.screens.LibraryBrowseMode?,
    initialCategoryId: String?
  ) {
    if (initialBrowseMode == null && initialCategoryId == null) return
    _libraryNavigationState.update { current ->
      val resolvedMode = initialBrowseMode
        ?: if (initialCategoryId != null) {
          com.example.ui.screens.LibraryBrowseMode.ALL_BOOKS
        } else {
          current.browseMode
        }
      current.copy(
        browseMode = resolvedMode,
        selectedCategoryId = initialCategoryId ?: current.selectedCategoryId
      )
    }
  }

  fun setLibraryBrowseMode(mode: com.example.ui.screens.LibraryBrowseMode) {
    _libraryNavigationState.update { it.copy(browseMode = mode) }
  }

  fun setLibrarySelectedSemester(semester: Int) {
    val clamped = semester.coerceIn(1, 8)
    _libraryNavigationState.update { it.copy(selectedSemester = clamped) }
  }

  fun setLibrarySelectedCategory(categoryId: String) {
    val normalized = categoryId.trim().ifBlank { "ALL" }
    _libraryNavigationState.update { it.copy(selectedCategoryId = normalized) }
  }

  fun setLibrarySearchQuery(query: String) {
    _libraryNavigationState.update { it.copy(searchQuery = query) }
  }

  fun setLibraryFilterBookType(type: BookType?) {
    _libraryNavigationState.update { it.copy(filterBookType = type) }
  }

  fun setLibraryFilterOrigin(origin: BookOrigin?) {
    _libraryNavigationState.update { it.copy(filterOrigin = origin) }
  }

  fun setLibrarySortOption(option: BookSortOption) {
    _libraryNavigationState.update { it.copy(sortOption = option) }
  }

  fun resetLibraryFilters() {
    _libraryNavigationState.update {
      it.copy(
        filterBookType = null,
        filterOrigin = null,
        sortOption = BookSortOption.RECENTLY_ADDED
      )
    }
  }

  fun setLibraryOfflineTypeFilter(type: OfflineDocumentType?) {
    _libraryNavigationState.update { it.copy(offlineTypeFilter = type) }
  }

  fun saveLibrarySubjectsScroll(index: Int, offset: Int) {
    val next = ListScrollPosition(index.coerceAtLeast(0), offset.coerceAtLeast(0))
    if (_libraryNavigationState.value.subjectsListScroll == next) return
    _libraryNavigationState.update { it.copy(subjectsListScroll = next) }
  }

  fun saveLibrarySemesterChipsScroll(index: Int, offset: Int) {
    val next = ListScrollPosition(index.coerceAtLeast(0), offset.coerceAtLeast(0))
    if (_libraryNavigationState.value.semesterChipsScroll == next) return
    _libraryNavigationState.update { it.copy(semesterChipsScroll = next) }
  }

  fun saveLibrarySemesterBooksScroll(semester: Int, index: Int, offset: Int) {
    val clamped = semester.coerceIn(1, 8)
    val next = ListScrollPosition(index.coerceAtLeast(0), offset.coerceAtLeast(0))
    if (_libraryNavigationState.value.semesterScrollFor(clamped) == next) return
    _libraryNavigationState.update { current ->
      current.copy(
        semesterBooksScrollBySemester = current.semesterBooksScrollBySemester + (clamped to next)
      )
    }
  }

  fun saveLibraryCategoryChipsScroll(index: Int, offset: Int) {
    val next = ListScrollPosition(index.coerceAtLeast(0), offset.coerceAtLeast(0))
    if (_libraryNavigationState.value.categoryChipsScroll == next) return
    _libraryNavigationState.update { it.copy(categoryChipsScroll = next) }
  }

  fun saveLibraryAllBooksScroll(categoryId: String, index: Int, offset: Int) {
    val key = categoryId.trim().ifBlank { "ALL" }
    val next = ListScrollPosition(index.coerceAtLeast(0), offset.coerceAtLeast(0))
    if (_libraryNavigationState.value.allBooksScrollFor(key) == next) return
    _libraryNavigationState.update { current ->
      current.copy(
        allBooksScrollByCategory = current.allBooksScrollByCategory + (key to next)
      )
    }
  }

  fun saveLibraryMyDownloadsScroll(index: Int, offset: Int) {
    val next = ListScrollPosition(index.coerceAtLeast(0), offset.coerceAtLeast(0))
    if (_libraryNavigationState.value.myDownloadsListScroll == next) return
    _libraryNavigationState.update { it.copy(myDownloadsListScroll = next) }
  }

  fun setSubjectDetailSection(categoryId: String, section: com.example.ui.screens.SubjectSection) {
    val key = categoryId.trim()
    if (key.isEmpty()) return
    _subjectDetailStates.update { map ->
      val existing = map[key] ?: SubjectDetailUiState()
      if (existing.selectedSection == section) map else map + (key to existing.copy(selectedSection = section))
    }
  }

  fun saveSubjectDetailScroll(
    categoryId: String,
    section: com.example.ui.screens.SubjectSection,
    index: Int,
    offset: Int
  ) {
    val key = categoryId.trim()
    if (key.isEmpty()) return
    val next = ListScrollPosition(index.coerceAtLeast(0), offset.coerceAtLeast(0))
    val current = _subjectDetailStates.value[key]?.scrollFor(section) ?: ListScrollPosition()
    if (current == next) return
    _subjectDetailStates.update { map ->
      val existing = map[key] ?: SubjectDetailUiState()
      map + (key to existing.copy(scrollBySection = existing.scrollBySection + (section to next)))
    }
  }

  // Previous Year Question Papers persistent navigation/scroll state
  fun applyPyqInitialUniversityIfUnset(initialUniversityId: String?) {
    val cleanId = initialUniversityId?.trim()?.takeIf { it.isNotEmpty() } ?: return
    val current = _pyqNavigationState.value
    if (current.selectedUniversityId != null) return
    if (current.consumedInitialUniversityId.equals(cleanId, ignoreCase = true)) return
    _pyqNavigationState.update { state ->
      state.copy(
        selectedUniversityId = cleanId,
        selectedSemester = null,
        selectedSubjectId = null,
        searchQuery = "",
        consumedInitialUniversityId = cleanId
      )
    }
  }

  fun selectPyqUniversity(universityId: String?) {
    val cleanId = universityId?.trim()?.takeIf { it.isNotEmpty() }
    _pyqNavigationState.update { current ->
      current.copy(
        selectedUniversityId = cleanId,
        selectedSemester = null,
        selectedSubjectId = null,
        searchQuery = ""
      )
    }
  }

  fun selectPyqSemester(semester: Int?) {
    _pyqNavigationState.update { current ->
      current.copy(
        selectedSemester = semester,
        selectedSubjectId = null,
        searchQuery = ""
      )
    }
  }

  fun selectPyqSubject(subjectId: String?) {
    val cleanId = subjectId?.trim()?.takeIf { it.isNotEmpty() }
    _pyqNavigationState.update { current ->
      current.copy(
        selectedSubjectId = cleanId,
        searchQuery = ""
      )
    }
  }

  fun setPyqSearchQuery(query: String) {
    if (_pyqNavigationState.value.searchQuery == query) return
    _pyqNavigationState.update { it.copy(searchQuery = query) }
  }

  fun stepBackPyq(): Boolean {
    val current = _pyqNavigationState.value
    val resolvedUniversity = PyqCatalog.findUniversityById(current.selectedUniversityId)
    if (resolvedUniversity == null) {
      if (current.selectedUniversityId != null || current.selectedSemester != null || current.selectedSubjectId != null) {
        _pyqNavigationState.update {
          it.copy(
            selectedUniversityId = null,
            selectedSemester = null,
            selectedSubjectId = null,
            searchQuery = ""
          )
        }
      }
      return false
    }
    return when {
      current.selectedSubjectId != null -> {
        _pyqNavigationState.update { it.copy(selectedSubjectId = null, searchQuery = "") }
        true
      }
      current.selectedSemester != null -> {
        _pyqNavigationState.update { it.copy(selectedSemester = null, selectedSubjectId = null, searchQuery = "") }
        true
      }
      else -> {
        _pyqNavigationState.update {
          it.copy(
            selectedUniversityId = null,
            selectedSemester = null,
            selectedSubjectId = null,
            searchQuery = ""
          )
        }
        true
      }
    }
  }

  fun savePyqUniversityScroll(index: Int, offset: Int) {
    val next = ListScrollPosition(index.coerceAtLeast(0), offset.coerceAtLeast(0))
    if (_pyqNavigationState.value.universityListScroll == next) return
    _pyqNavigationState.update { it.copy(universityListScroll = next) }
  }

  fun savePyqSemesterScroll(universityId: String, index: Int, offset: Int) {
    val key = universityId.trim()
    if (key.isEmpty()) return
    val next = ListScrollPosition(index.coerceAtLeast(0), offset.coerceAtLeast(0))
    if (_pyqNavigationState.value.semesterScrollFor(key) == next) return
    _pyqNavigationState.update { current ->
      current.copy(semesterListScrollByUniversity = current.semesterListScrollByUniversity + (key to next))
    }
  }

  fun savePyqSubjectScroll(universityId: String, semester: Int, index: Int, offset: Int) {
    val key = "${universityId.trim()}:$semester"
    val next = ListScrollPosition(index.coerceAtLeast(0), offset.coerceAtLeast(0))
    if (_pyqNavigationState.value.subjectScrollFor(universityId.trim(), semester) == next) return
    _pyqNavigationState.update { current ->
      current.copy(subjectListScrollByKey = current.subjectListScrollByKey + (key to next))
    }
  }

  fun savePyqPapersScroll(universityId: String, semester: Int, subjectId: String, index: Int, offset: Int) {
    val key = "${universityId.trim()}:$semester:${subjectId.trim()}"
    val next = ListScrollPosition(index.coerceAtLeast(0), offset.coerceAtLeast(0))
    if (_pyqNavigationState.value.papersScrollFor(universityId.trim(), semester, subjectId.trim()) == next) return
    _pyqNavigationState.update { current ->
      current.copy(papersListScrollByKey = current.papersListScrollByKey + (key to next))
    }
  }

  // Syllabus persistent navigation/scroll state
  fun saveSyllabusMainScroll(index: Int, offset: Int) {
    val next = ListScrollPosition(index.coerceAtLeast(0), offset.coerceAtLeast(0))
    if (_syllabusNavigationState.value.mainListScroll == next) return
    _syllabusNavigationState.update { it.copy(mainListScroll = next) }
  }

  fun setSyllabusSelectedSpecialty(programme: SyllabusProgrammeType, specialty: String?) {
    val normalized = specialty?.trim()?.takeIf { it.isNotEmpty() }
    if (_syllabusNavigationState.value.selectedSpecialtyFor(programme) == normalized) return
    _syllabusNavigationState.update { current ->
      current.copy(selectedSpecialtyByProgramme = current.selectedSpecialtyByProgramme + (programme to normalized))
    }
  }

  fun saveSyllabusProgrammeScroll(programme: SyllabusProgrammeType, specialty: String?, index: Int, offset: Int) {
    val normalized = specialty?.trim().orEmpty()
    val key = "${programme.name}:$normalized"
    val next = ListScrollPosition(index.coerceAtLeast(0), offset.coerceAtLeast(0))
    if (_syllabusNavigationState.value.programmeScrollFor(programme, specialty) == next) return
    _syllabusNavigationState.update { current ->
      current.copy(programmeListScrollByKey = current.programmeListScrollByKey + (key to next))
    }
  }

  fun saveSyllabusMscSpecialtyChipsScroll(scrollOffset: Int) {
    val clamped = scrollOffset.coerceAtLeast(0)
    if (_syllabusNavigationState.value.mscSpecialtyChipsScrollOffset == clamped) return
    _syllabusNavigationState.update { it.copy(mscSpecialtyChipsScrollOffset = clamped) }
  }

  // Research Papers persistent filter/scroll state
  fun setResearchSelectedType(type: ResearchType?) {
    if (_researchNavigationState.value.selectedType == type) return
    _researchNavigationState.update { it.copy(selectedType = type) }
  }

  fun setResearchSelectedYear(year: Int?) {
    if (_researchNavigationState.value.selectedYear == year) return
    _researchNavigationState.update { it.copy(selectedYear = year) }
  }

  fun setResearchOnlyBookmarked(onlyBookmarked: Boolean) {
    if (_researchNavigationState.value.onlyBookmarked == onlyBookmarked) return
    _researchNavigationState.update { it.copy(onlyBookmarked = onlyBookmarked) }
  }

  fun clearResearchTypeAndBookmarkFilter() {
    _researchNavigationState.update { it.copy(selectedType = null, onlyBookmarked = false) }
  }

  fun setActiveResearchDetailPaperId(paperId: String?) {
    val cleanId = paperId?.trim()?.takeIf { it.isNotEmpty() }
    if (_researchNavigationState.value.activeDetailPaperId == cleanId) return
    _researchNavigationState.update { it.copy(activeDetailPaperId = cleanId) }
  }

  fun setResearchSearchQuery(query: String) {
    if (_researchNavigationState.value.searchQuery == query) return
    _researchNavigationState.update { it.copy(searchQuery = query) }
  }

  fun saveResearchListScroll(index: Int, offset: Int) {
    val next = ListScrollPosition(index.coerceAtLeast(0), offset.coerceAtLeast(0))
    if (_researchNavigationState.value.listScroll == next) return
    _researchNavigationState.update { it.copy(listScroll = next) }
  }

  fun saveResearchTypeChipsScroll(index: Int, offset: Int) {
    val next = ListScrollPosition(index.coerceAtLeast(0), offset.coerceAtLeast(0))
    if (_researchNavigationState.value.typeChipsScroll == next) return
    _researchNavigationState.update { it.copy(typeChipsScroll = next) }
  }

  fun saveResearchYearChipsScroll(index: Int, offset: Int) {
    val next = ListScrollPosition(index.coerceAtLeast(0), offset.coerceAtLeast(0))
    if (_researchNavigationState.value.yearChipsScroll == next) return
    _researchNavigationState.update { it.copy(yearChipsScroll = next) }
  }

  // Clinical Skills persistent filter/scroll state
  fun setClinicalSkillsHomeSearchQuery(query: String) {
    if (_clinicalSkillsNavigationState.value.homeSearchQuery == query) return
    _clinicalSkillsNavigationState.update { it.copy(homeSearchQuery = query) }
  }

  fun saveClinicalSkillsHomeScroll(index: Int, offset: Int) {
    val next = ListScrollPosition(index.coerceAtLeast(0), offset.coerceAtLeast(0))
    if (_clinicalSkillsNavigationState.value.homeListScroll == next) return
    _clinicalSkillsNavigationState.update { it.copy(homeListScroll = next) }
  }

  fun setClinicalSpecialtySearchQuery(specialtyId: String, query: String) {
    val key = specialtyId.trim()
    if (key.isEmpty()) return
    _clinicalSkillsNavigationState.update { current ->
      val existing = current.specialtyStateFor(key)
      if (existing.searchQuery == query) current
      else current.copy(specialtyStates = current.specialtyStates + (key to existing.copy(searchQuery = query)))
    }
  }

  fun setClinicalSpecialtySemester(specialtyId: String, semester: Int?) {
    val key = specialtyId.trim()
    if (key.isEmpty()) return
    _clinicalSkillsNavigationState.update { current ->
      val existing = current.specialtyStateFor(key)
      if (existing.selectedSemester == semester) current
      else current.copy(specialtyStates = current.specialtyStates + (key to existing.copy(selectedSemester = semester)))
    }
  }

  fun setClinicalSpecialtyCategory(specialtyId: String, category: String?) {
    val key = specialtyId.trim()
    if (key.isEmpty()) return
    val normalized = category?.trim()?.takeIf { it.isNotEmpty() }
    _clinicalSkillsNavigationState.update { current ->
      val existing = current.specialtyStateFor(key)
      if (existing.selectedCategory == normalized) current
      else current.copy(specialtyStates = current.specialtyStates + (key to existing.copy(selectedCategory = normalized)))
    }
  }

  fun resetClinicalSpecialtyFilters(specialtyId: String) {
    val key = specialtyId.trim()
    if (key.isEmpty()) return
    _clinicalSkillsNavigationState.update { current ->
      val existing = current.specialtyStateFor(key)
      current.copy(
        specialtyStates = current.specialtyStates + (
          key to existing.copy(
            searchQuery = "",
            selectedSemester = null,
            selectedCategory = null
          )
        )
      )
    }
  }

  fun saveClinicalSpecialtyListScroll(specialtyId: String, index: Int, offset: Int) {
    val key = specialtyId.trim()
    if (key.isEmpty()) return
    val next = ListScrollPosition(index.coerceAtLeast(0), offset.coerceAtLeast(0))
    val currentState = _clinicalSkillsNavigationState.value.specialtyStateFor(key)
    if (currentState.listScroll == next) return
    _clinicalSkillsNavigationState.update { current ->
      val existing = current.specialtyStateFor(key)
      current.copy(specialtyStates = current.specialtyStates + (key to existing.copy(listScroll = next)))
    }
  }

  fun saveClinicalSpecialtySemesterChipsScroll(specialtyId: String, index: Int, offset: Int) {
    val key = specialtyId.trim()
    if (key.isEmpty()) return
    val next = ListScrollPosition(index.coerceAtLeast(0), offset.coerceAtLeast(0))
    val currentState = _clinicalSkillsNavigationState.value.specialtyStateFor(key)
    if (currentState.semesterChipsScroll == next) return
    _clinicalSkillsNavigationState.update { current ->
      val existing = current.specialtyStateFor(key)
      current.copy(specialtyStates = current.specialtyStates + (key to existing.copy(semesterChipsScroll = next)))
    }
  }

  fun saveClinicalSpecialtyCategoryChipsScroll(specialtyId: String, index: Int, offset: Int) {
    val key = specialtyId.trim()
    if (key.isEmpty()) return
    val next = ListScrollPosition(index.coerceAtLeast(0), offset.coerceAtLeast(0))
    val currentState = _clinicalSkillsNavigationState.value.specialtyStateFor(key)
    if (currentState.categoryChipsScroll == next) return
    _clinicalSkillsNavigationState.update { current ->
      val existing = current.specialtyStateFor(key)
      current.copy(specialtyStates = current.specialtyStates + (key to existing.copy(categoryChipsScroll = next)))
    }
  }

  fun saveClinicalSkillDetailScroll(skillId: String, index: Int, offset: Int) {
    val key = skillId.trim()
    if (key.isEmpty()) return
    val next = ListScrollPosition(index.coerceAtLeast(0), offset.coerceAtLeast(0))
    if (_clinicalSkillsNavigationState.value.skillDetailScrollFor(key) == next) return
    _clinicalSkillsNavigationState.update { current ->
      current.copy(skillDetailScrollBySkillId = current.skillDetailScrollBySkillId + (key to next))
    }
  }

  // Profile & Bookmarks persistent tab/scroll state
  fun setProfileSelectedTab(tab: Int) {
    val clamped = tab.coerceIn(0, 2)
    if (_profileNavigationState.value.selectedTab == clamped) return
    _profileNavigationState.update { it.copy(selectedTab = clamped) }
  }

  fun saveProfileListScroll(index: Int, offset: Int) {
    val next = ListScrollPosition(index.coerceAtLeast(0), offset.coerceAtLeast(0))
    if (_profileNavigationState.value.listScroll == next) return
    _profileNavigationState.update { it.copy(listScroll = next) }
  }

  // Global Search Results persistent scroll state
  fun saveGlobalSearchFilterChipsScroll(index: Int, offset: Int) {
    val next = ListScrollPosition(index.coerceAtLeast(0), offset.coerceAtLeast(0))
    if (_globalSearchUiState.value.filterChipsScroll == next) return
    _globalSearchUiState.update { it.copy(filterChipsScroll = next) }
  }

  fun saveGlobalSearchResultsScroll(index: Int, offset: Int) {
    val next = ListScrollPosition(index.coerceAtLeast(0), offset.coerceAtLeast(0))
    if (_globalSearchUiState.value.resultsListScroll == next) return
    _globalSearchUiState.update { it.copy(resultsListScroll = next) }
  }

  // Home feed & BookDetail persistent scroll state
  fun saveHomeFeedScroll(index: Int, offset: Int) {
    val next = ListScrollPosition(index.coerceAtLeast(0), offset.coerceAtLeast(0))
    if (_homeNavigationState.value.feedScroll == next) return
    _homeNavigationState.update { it.copy(feedScroll = next) }
  }

  fun saveBookDetailScroll(bookId: String, index: Int, offset: Int) {
    val key = bookId.trim()
    if (key.isEmpty()) return
    val next = ListScrollPosition(index.coerceAtLeast(0), offset.coerceAtLeast(0))
    if (_bookDetailNavigationState.value.scrollFor(key) == next) return
    _bookDetailNavigationState.update { current ->
      current.copy(scrollByBookId = current.scrollByBookId + (key to next))
    }
  }

  // Reader Controls
  fun setReaderPage(page: Int, total: Int, bookId: String) {
    val clamped = page.coerceIn(1, total.coerceAtLeast(1))
    _readerPage.value = clamped
    BookDownloadManager.saveLastReadPage(bookId, clamped, total)
    repository.updateReadingProgress(bookId, clamped, total, syncToCloud = false)
  }

  fun persistReaderProgressToCloud(bookId: String, page: Int, total: Int) {
    val clamped = page.coerceIn(1, total.coerceAtLeast(1))
    _readerPage.value = clamped
    repository.updateReadingProgress(bookId, clamped, total, syncToCloud = true)
  }

  fun setResearchReaderPage(page: Int, total: Int, paperId: String? = null) {
    val clamped = page.coerceIn(1, total.coerceAtLeast(1))
    _readerPage.value = clamped
    if (!paperId.isNullOrBlank()) {
      BookDownloadManager.saveLastReadPage(OfflineDocumentType.RESEARCH_PAPER, paperId, clamped, total)
    }
  }

  fun setSyllabusReaderPage(page: Int, total: Int, syllabusId: String? = null) {
    val clamped = page.coerceIn(1, total.coerceAtLeast(1))
    _readerPage.value = clamped
    if (!syllabusId.isNullOrBlank()) {
      BookDownloadManager.saveLastReadPage(OfflineDocumentType.SYLLABUS, syllabusId, clamped, total)
    }
  }

  fun adjustReaderZoom(delta: Float) {
    _readerZoom.update { current ->
      val rounded = ((current + delta) * 100f).roundToInt() / 100f
      rounded.coerceIn(0.8f, 3.0f)
    }
  }

  fun setReaderZoomAbsolute(zoom: Float) {
    val rounded = (zoom * 100f).roundToInt() / 100f
    _readerZoom.value = rounded.coerceIn(0.8f, 3.0f)
  }

  fun resetReaderZoom() {
    _readerZoom.value = 1.0f
  }

  fun setReaderTheme(themeIndex: Int) {
    _readerTheme.value = themeIndex
  }

  fun setReaderSearchQuery(query: String) {
    _readerSearchQuery.value = query
  }

  fun toggleFullScreenReader() {
    _isFullScreenReader.update { !it }
  }

  // Quiz methods
  fun startQuiz(subject: String) {
    if (!isAuthenticatedActiveUser()) return
    val filtered = if (subject.equals("All Subjects", ignoreCase = true) || subject.isBlank()) {
      repository.mcqs.value
    } else {
      repository.mcqs.value.filter { it.subject.contains(subject, ignoreCase = true) }
        .ifEmpty { repository.mcqs.value }
    }
    _quizQuestions.value = filtered
    _quizCurrentIndex.value = 0
    _userSelectedAnswers.value = emptyMap()
    navigateTo(ScreenDestination.QuizActive(subject))
  }

  fun selectAnswer(questionId: String, optionIndex: Int) {
    _userSelectedAnswers.update { it + (questionId to optionIndex) }
  }

  fun nextQuestion() {
    if (_quizCurrentIndex.value < _quizQuestions.value.size - 1) {
      _quizCurrentIndex.update { it + 1 }
    }
  }

  fun previousQuestion() {
    if (_quizCurrentIndex.value > 0) {
      _quizCurrentIndex.update { it - 1 }
    }
  }

  fun finishQuiz(subject: String) {
    val questions = _quizQuestions.value
    val answers = _userSelectedAnswers.value
    var correctCount = 0
    questions.forEach { q ->
      if (answers[q.id] == q.correctOptionIndex) {
        correctCount++
      }
    }
    repository.recordQuizResult(subject, questions.size, correctCount)
    // Replace top destination with results
    _navigationStack.update { stack ->
      stack.dropLast(1) + ScreenDestination.QuizResultView(
        subject = subject,
        total = questions.size,
        correct = correctCount,
        answers = answers
      )
    }
  }

  // Bookmarks
  fun toggleBookBookmark(bookId: String) {
    repository.toggleBookBookmark(bookId)
  }

  fun togglePaperBookmark(paperId: String) {
    repository.togglePaperBookmark(paperId)
  }

  fun toggleMaterialBookmark(materialId: String) {
    repository.toggleMaterialBookmark(materialId)
  }

  // Admin Actions
  suspend fun addBookSuspend(book: Book): Result<Book> {
    return repository.addBookSuspend(book)
  }

  fun addBook(book: Book): Result<Book> {
    return repository.addBook(book)
  }

  suspend fun updateBookSuspend(book: Book): Result<Book> {
    return repository.updateBookSuspend(book)
  }

  fun updateBook(book: Book): Result<Book> {
    return repository.updateBook(book)
  }

  suspend fun deleteBookSuspend(
    bookId: String,
    context: android.content.Context? = null
  ): Result<Unit> {
    return viewModelScope.async {
      val result = repository.deleteBookSuspend(bookId)
      if (result.isSuccess && context != null) {
        runCatching { BookDownloadManager.deleteDownload(context.applicationContext, bookId.trim()) }
      }
      result
    }.await()
  }

  fun deleteBook(bookId: String): Result<Unit> {
    return repository.deleteBook(bookId)
  }

  fun refreshBooks() {
    viewModelScope.launch {
      repository.refreshBooksSuspend()
    }
  }

  fun approvePendingResource(
    resourceId: String,
    categoryId: String? = null,
    semesters: List<Int>? = null,
    notes: String = "Approved & published to library catalog",
    editedTitle: String? = null,
    editedAuthor: String? = null
  ) {
    repository.approvePendingResource(resourceId, categoryId, semesters, notes, editedTitle, editedAuthor)
  }

  suspend fun approvePendingResourceSuspend(
    resourceId: String,
    categoryId: String? = null,
    semesters: List<Int>? = null,
    notes: String = "Approved & published to library catalog",
    editedTitle: String? = null,
    editedAuthor: String? = null
  ): Result<Book> {
    return repository.approvePendingResourceSuspend(resourceId, categoryId, semesters, notes, editedTitle, editedAuthor)
  }

  fun rejectPendingResource(resourceId: String, reason: String) {
    repository.rejectPendingResource(resourceId, reason)
  }

  suspend fun rejectPendingResourceSuspend(resourceId: String, reason: String): Result<Unit> {
    return repository.rejectPendingResourceSuspend(resourceId, reason)
  }

  // Auth & Role Management
  fun login(email: String, pass: String, remember: Boolean = true): Result<UserAccount> {
    startupSessionJob?.cancel()
    val result = repository.login(email, pass, remember)
    if (result.isSuccess) {
      applyAuthenticatedNavigation(result.getOrThrow())
    }
    return result
  }

  open suspend fun loginSuspend(
    email: String,
    pass: String,
    remember: Boolean = true,
    onBeforeNavigate: (suspend (UserAccount) -> Unit)? = null
  ): Result<UserAccount> {
    startupSessionJob?.cancel()
    val res = repository.loginSuspend(email, pass, remember)
    if (res.isSuccess) {
      val account = res.getOrThrow()
      onBeforeNavigate?.invoke(account)
      applyAuthenticatedNavigation(account)
    } else {
      val ex = res.exceptionOrNull()
      if (ex is com.example.data.ProfileNotFoundException) {
        _startupAuthState.value = StartupAuthState.MissingProfile(ex.uid, ex.email)
      }
    }
    return res
  }

  fun registerUser(
    fullName: String,
    email: String,
    pass: String,
    confirmPass: String,
    course: String,
    institution: String,
    semesterOrYear: Int,
    role: UserRole = UserRole.STUDENT
  ): Result<UserAccount> {
    startupSessionJob?.cancel()
    val result = repository.registerUser(
      fullName, email, pass, confirmPass, course, institution, semesterOrYear, role
    )
    if (result.isSuccess) {
      val user = result.getOrThrow()
      _startupAuthState.value = StartupAuthState.Authenticated(user)
      if (_navigationStack.value.lastOrNull() is ScreenDestination.Auth) {
        _navigationStack.update { it.dropLast(1) }
      }
    }
    return result
  }

  open suspend fun registerUserSuspend(
    fullName: String,
    email: String,
    pass: String,
    confirmPass: String,
    course: String,
    institution: String,
    semesterOrYear: Int,
    role: UserRole = UserRole.STUDENT,
    remember: Boolean = true,
    onBeforeNavigate: (suspend (UserAccount) -> Unit)? = null
  ): Result<UserAccount> {
    startupSessionJob?.cancel()
    val res = repository.registerUserSuspend(
      fullName, email, pass, confirmPass, course, institution, semesterOrYear, role, remember
    )
    if (res.isSuccess) {
      val user = res.getOrThrow()
      onBeforeNavigate?.invoke(user)
      applyAuthenticatedNavigation(user)
    }
    return res
  }

  suspend fun completeMissingProfile(
    fullName: String,
    course: String,
    institution: String,
    semesterOrYear: Int,
    role: UserRole = UserRole.STUDENT,
    remember: Boolean = true,
    onBeforeNavigate: (suspend (UserAccount) -> Unit)? = null
  ): Result<UserAccount> {
    startupSessionJob?.cancel()
    val result = repository.completeMissingProfile(
      fullName, course, institution, semesterOrYear, role, remember
    )
    if (result.isSuccess) {
      val user = result.getOrThrow()
      onBeforeNavigate?.invoke(user)
      applyAuthenticatedNavigation(user)
    }
    return result
  }

  suspend fun requestPasswordResetSuspend(email: String): Result<String> {
    return repository.requestPasswordResetSuspend(email)
  }

  fun requestPasswordReset(email: String): Result<String> {
    return repository.requestPasswordReset(email)
  }

  fun logout() {
    startupSessionJob?.cancel()
    lastActiveUserStatusCheckMs = 0L
    repository.logout()
    _startupAuthState.value = StartupAuthState.Unauthenticated(null)
    _navigationStack.value = emptyList()
    _currentTab.value = MainTab.HOME
    resetLibraryNavigationState()
  }

  fun switchAccount(userId: String) {
    repository.switchAccount(userId)
    repository.currentUser.value?.let { user ->
      _startupAuthState.value = StartupAuthState.Authenticated(user)
    }
  }

  suspend fun refreshAdminData(): Result<Unit> {
    return repository.refreshAdminData()
  }

  suspend fun refreshResearchPapers(): Result<Unit> {
    return repository.refreshResearchPapersSuspend()
  }

  suspend fun saveResearchPaperSuspend(input: ResearchPaperInput): Result<ResearchPaper> {
    return repository.saveResearchPaperSuspend(input)
  }

  suspend fun setResearchPaperStatusSuspend(
    paperId: String,
    newStatus: ResearchPaperStatus
  ): Result<ResearchPaper> {
    return repository.setResearchPaperStatusSuspend(paperId, newStatus)
  }

  suspend fun deleteResearchPaperSuspend(
    paperId: String,
    context: android.content.Context? = null
  ): Result<Unit> {
    return viewModelScope.async {
      val result = repository.deleteResearchPaperSuspend(paperId)
      if (result.isSuccess && context != null) {
        runCatching {
          BookDownloadManager.deleteDownload(
            context.applicationContext,
            OfflineDocumentType.RESEARCH_PAPER,
            paperId.trim()
          )
        }
      }
      result
    }.await()
  }

  suspend fun refreshSyllabus(): Result<Unit> {
    return repository.refreshSyllabusSuspend()
  }

  suspend fun saveSyllabusEntrySuspend(input: SyllabusInput): Result<SyllabusEntry> {
    return repository.saveSyllabusEntrySuspend(input)
  }

  suspend fun setSyllabusStatusSuspend(
    syllabusId: String,
    newStatus: SyllabusStatus
  ): Result<SyllabusEntry> {
    return repository.setSyllabusStatusSuspend(syllabusId, newStatus)
  }

  suspend fun deleteSyllabusEntrySuspend(
    syllabusId: String,
    context: android.content.Context? = null
  ): Result<Unit> {
    return viewModelScope.async {
      val result = repository.deleteSyllabusEntrySuspend(syllabusId)
      if (result.isSuccess && context != null) {
        runCatching {
          BookDownloadManager.deleteDownload(
            context.applicationContext,
            OfflineDocumentType.SYLLABUS,
            syllabusId.trim()
          )
        }
      }
      result
    }.await()
  }

  suspend fun refreshPreviousYearPapers(): Result<Unit> {
    return repository.refreshPreviousYearPapersSuspend()
  }

  suspend fun savePreviousYearPaperSuspend(input: PreviousYearPaperInput): Result<PreviousYearPaper> {
    return repository.savePreviousYearPaperSuspend(input)
  }

  suspend fun setPreviousYearPaperStatusSuspend(
    paperId: String,
    newStatus: PreviousYearPaperStatus
  ): Result<PreviousYearPaper> {
    return repository.setPreviousYearPaperStatusSuspend(paperId, newStatus)
  }

  suspend fun deletePreviousYearPaperSuspend(
    paperId: String,
    context: android.content.Context? = null
  ): Result<Unit> {
    return viewModelScope.async {
      val result = repository.deletePreviousYearPaperSuspend(paperId)
      if (result.isSuccess && context != null) {
        runCatching { BookDownloadManager.deleteDownload(context.applicationContext, paperId.trim()) }
      }
      result
    }.await()
  }

  suspend fun refreshClinicalSkills(): Result<Unit> {
    return repository.refreshClinicalSkillsSuspend()
  }

  suspend fun saveClinicalSkillVideoSuspend(input: ClinicalSkillVideoInput): Result<ClinicalSkillVideo> {
    return repository.saveClinicalSkillVideoSuspend(input)
  }

  suspend fun setClinicalSkillStatusSuspend(
    skillId: String,
    newStatus: ClinicalSkillStatus
  ): Result<ClinicalSkillVideo> {
    return repository.setClinicalSkillStatusSuspend(skillId, newStatus)
  }

  suspend fun deleteClinicalSkillVideoSuspend(skillId: String): Result<Unit> {
    return viewModelScope.async {
      repository.deleteClinicalSkillVideoSuspend(skillId)
    }.await()
  }

  // Competitive Books persistent filter/scroll state
  fun setCompetitiveBooksSearchQuery(query: String) {
    if (_competitiveBooksNavigationState.value.searchQuery == query) return
    _competitiveBooksNavigationState.update { it.copy(searchQuery = query) }
  }

  fun setCompetitiveBooksSelectedCategory(categoryId: String?) {
    val normalized = categoryId?.trim()?.takeIf { it.isNotEmpty() }
    if (_competitiveBooksNavigationState.value.selectedCategoryId == normalized) return
    _competitiveBooksNavigationState.update { it.copy(selectedCategoryId = normalized) }
  }

  fun setCompetitiveBooksOnlyBookmarked(onlyBookmarked: Boolean) {
    if (_competitiveBooksNavigationState.value.onlyBookmarked == onlyBookmarked) return
    _competitiveBooksNavigationState.update { it.copy(onlyBookmarked = onlyBookmarked) }
  }

  fun resetCompetitiveBooksFilters() {
    _competitiveBooksNavigationState.update {
      it.copy(searchQuery = "", selectedCategoryId = null, onlyBookmarked = false)
    }
  }

  fun saveCompetitiveBooksListScroll(index: Int, offset: Int) {
    val next = ListScrollPosition(index.coerceAtLeast(0), offset.coerceAtLeast(0))
    if (_competitiveBooksNavigationState.value.listScroll == next) return
    _competitiveBooksNavigationState.update { it.copy(listScroll = next) }
  }

  fun saveCompetitiveBooksCategoryChipsScroll(index: Int, offset: Int) {
    val next = ListScrollPosition(index.coerceAtLeast(0), offset.coerceAtLeast(0))
    if (_competitiveBooksNavigationState.value.categoryChipsScroll == next) return
    _competitiveBooksNavigationState.update { it.copy(categoryChipsScroll = next) }
  }

  fun saveCompetitiveBookDetailScroll(bookId: String, index: Int, offset: Int) {
    val key = bookId.trim()
    if (key.isEmpty()) return
    val next = ListScrollPosition(index.coerceAtLeast(0), offset.coerceAtLeast(0))
    _competitiveBooksNavigationState.update { current ->
      if (current.detailScrollFor(key) == next) current
      else current.copy(detailScrollByBookId = current.detailScrollByBookId + (key to next))
    }
  }

  val isCloudBackendEnabled: Boolean
    get() = repository.isCloudBackendEnabled

  suspend fun refreshCompetitiveBooks(): Result<Unit> {
    return repository.refreshCompetitiveBooksSuspend()
  }

  suspend fun refreshCompetitiveExamCategories(): Result<Unit> {
    return repository.refreshCompetitiveExamCategoriesSuspend()
  }

  suspend fun createCompetitiveBookSuspend(
    input: CompetitiveBookInput,
    requestedId: String? = null
  ): Result<CompetitiveBook> {
    return viewModelScope.async {
      repository.createCompetitiveBookSuspend(input, requestedId)
    }.await()
  }

  suspend fun updateCompetitiveBookSuspend(
    bookId: String,
    input: CompetitiveBookInput
  ): Result<CompetitiveBook> {
    return viewModelScope.async {
      repository.updateCompetitiveBookSuspend(bookId, input)
    }.await()
  }

  suspend fun setCompetitiveBookStatusSuspend(
    bookId: String,
    newStatus: CompetitiveBookStatus
  ): Result<CompetitiveBook> {
    return viewModelScope.async {
      repository.setCompetitiveBookStatusSuspend(bookId, newStatus)
    }.await()
  }

  suspend fun deleteCompetitiveBookSuspend(
    bookId: String,
    context: android.content.Context? = null
  ): Result<Unit> {
    return viewModelScope.async {
      val result = repository.deleteCompetitiveBookSuspend(bookId)
      if (result.isSuccess && context != null) {
        runCatching {
          BookDownloadManager.deleteDownload(
            context.applicationContext,
            OfflineDocumentType.COMPETITIVE_BOOK,
            bookId.trim()
          )
        }
      }
      result
    }.await()
  }

  suspend fun saveCompetitiveExamCategorySuspend(
    name: String,
    shortLabel: String = "",
    description: String = "",
    sortOrder: Int = 50,
    isActive: Boolean = true,
    existingId: String? = null
  ): Result<CompetitiveExamCategory> {
    return repository.saveCompetitiveExamCategorySuspend(
      name = name,
      shortLabel = shortLabel,
      description = description,
      sortOrder = sortOrder,
      isActive = isActive,
      existingId = existingId
    )
  }

  suspend fun deleteCompetitiveExamCategorySuspend(categoryId: String): Result<Unit> {
    return viewModelScope.async {
      repository.deleteCompetitiveExamCategorySuspend(categoryId)
    }.await()
  }

  suspend fun updateUserRoleSuspend(userId: String, newRole: UserRole): Result<UserAccount> {
    return repository.updateUserRoleSuspend(userId, newRole)
  }

  val isUserAdminBackendConfigured: Boolean
    get() = repository.isUserAdminBackendConfigured

  suspend fun toggleUserActiveStatusSuspend(userId: String): Result<UserAccount> {
    return repository.toggleUserActiveStatusSuspend(userId)
  }

  suspend fun setUserAccountEnabledSuspend(userId: String, enabled: Boolean): Result<UserAccount> {
    return repository.setUserAccountEnabledSuspend(userId, enabled)
  }

  suspend fun deleteUserAccountPermanentlySuspend(
    userId: String
  ): Result<com.example.data.admin.UserDeletionOutcome> {
    return repository.deleteUserAccountPermanentlySuspend(userId)
  }

  fun updateUserRole(userId: String, newRole: UserRole): Boolean {
    return repository.updateUserRole(userId, newRole)
  }

  fun toggleUserActiveStatus(userId: String): Boolean {
    return repository.toggleUserActiveStatus(userId)
  }

  suspend fun updateUserProfile(
    fullName: String,
    institution: String,
    course: String,
    semesterOrYear: Int
  ): Result<UserAccount> {
    return repository.updateUserProfile(
      fullName = fullName,
      institution = institution,
      course = course,
      semesterOrYear = semesterOrYear
    )
  }

  suspend fun refreshUserFeedback(): Result<Unit> {
    return repository.refreshUserFeedbackSuspend()
  }

  suspend fun submitUserFeedbackSuspend(
    type: FeedbackType,
    title: String,
    author: String? = null,
    subject: String? = null,
    semester: Int? = null,
    category: String? = null,
    description: String = ""
  ): Result<UserFeedback> {
    return repository.submitUserFeedbackSuspend(
      type = type,
      title = title,
      author = author,
      subject = subject,
      semester = semester,
      category = category,
      description = description
    )
  }

  suspend fun updateUserFeedbackStatusSuspend(
    feedbackId: String,
    newStatus: FeedbackStatus,
    adminRemarks: String?
  ): Result<UserFeedback> {
    return repository.updateUserFeedbackStatusSuspend(
      feedbackId = feedbackId,
      newStatus = newStatus,
      adminRemarks = adminRemarks
    )
  }

  // Search Results Derivation (reacts live when books are approved/synced from Firestore)
  val searchResults: StateFlow<List<SearchResultItem>> = combine(
    _searchQuery,
    _searchFilter,
    books
  ) { query, filter, bList ->
    if (query.isBlank()) return@combine emptyList()
    val q = query.trim().lowercase()

    val rList = researchPapers.value.filter {
      it.status == ResearchPaperStatus.PUBLISHED && !it.isSampleReference
    }
    val pList = procedures.value
    val sylList = syllabusEntries.value.filter { it.isPublished }

    val results = mutableListOf<SearchResultItem>()

    if (filter == SearchFilterType.ALL || filter == SearchFilterType.BOOKS) {
      SubjectCategoryCatalog.filterPublishedBooks(bList)
        .filter { SubjectCategoryCatalog.bookMatchesSearchQuery(it, query) }
        .forEach {
          results.add(
            SearchResultItem(
              id = it.id,
              title = it.title,
              subtitle = "${it.author} • ${it.edition}",
              typeLabel = "Textbook",
              category = SubjectCategoryCatalog.displayCategoryName(it.categoryId, it.categoryName),
              destination = ScreenDestination.BookDetail(it.id)
            )
          )
        }
    }

    if (filter == SearchFilterType.ALL || filter == SearchFilterType.RESEARCH) {
      rList.filter {
        it.title.lowercase().contains(q) ||
        it.authors.lowercase().contains(q) ||
        it.subject.lowercase().contains(q) ||
        it.journal.lowercase().contains(q) ||
        it.doi.lowercase().contains(q) ||
        it.keywords.any { kw -> kw.lowercase().contains(q) } ||
        it.abstractText.lowercase().contains(q)
      }.forEach {
        results.add(
          SearchResultItem(
            id = it.id,
            title = it.title,
            subtitle = "${it.authors} (${it.publicationYear}) • ${it.journal}",
            typeLabel = it.researchType.label,
            category = it.subject,
            destination = ScreenDestination.ResearchPdfReader(it.id)
          )
        )
      }
    }

    if (filter == SearchFilterType.ALL || filter == SearchFilterType.CLINICAL) {
      pList.filter {
        it.title.lowercase().contains(q) ||
        it.overview.lowercase().contains(q) ||
        it.category.lowercase().contains(q)
      }.forEach {
        results.add(
          SearchResultItem(
            id = it.id,
            title = it.title,
            subtitle = "Clinical Procedure • ${it.category}",
            typeLabel = "Procedure",
            category = it.category,
            destination = ScreenDestination.ProcedureDetail(it.id)
          )
        )
      }
    }

    if (filter == SearchFilterType.ALL || filter == SearchFilterType.SYLLABUS) {
      sylList.filter {
        it.title.lowercase().contains(q) ||
        it.programme.label.lowercase().contains(q) ||
        it.specialty.lowercase().contains(q) ||
        it.periodLabel.lowercase().contains(q) ||
        it.description.lowercase().contains(q)
      }.forEach { entry ->
        val subtitleParts = listOfNotNull(
          entry.programme.label,
          entry.periodLabel.takeIf { it.isNotBlank() },
          entry.specialty.takeIf { it.isNotBlank() }
        )
        results.add(
          SearchResultItem(
            id = entry.id,
            title = entry.title,
            subtitle = subtitleParts.joinToString(" • "),
            typeLabel = "Syllabus",
            category = entry.programme.shortLabel,
            destination = ScreenDestination.SyllabusProgramme(
              programme = entry.programme,
              initialSpecialty = if (entry.programme == SyllabusProgrammeType.MSC) {
                entry.specialty.trim().takeIf { it.isNotEmpty() }
              } else {
                null
              }
            )
          )
        )
      }
    }

    results
  }.stateIn(viewModelScope, SharingStarted.Lazily, emptyList())

  // -------------------------------------------------------------------------
  // In-App APK Update System (GitHub Releases + Firestore /app_config/android_update)
  // -------------------------------------------------------------------------
  val appUpdateUiState: StateFlow<AppUpdateUiState> = appUpdateManager.uiState

  private val _publishedUpdateConfig = MutableStateFlow<AppUpdateConfig?>(null)
  val publishedUpdateConfig: StateFlow<AppUpdateConfig?> = _publishedUpdateConfig.asStateFlow()

  private val _isLoadingUpdateConfig = MutableStateFlow(false)
  val isLoadingUpdateConfig: StateFlow<Boolean> = _isLoadingUpdateConfig.asStateFlow()

  private val _updateConfigError = MutableStateFlow<String?>(null)
  val updateConfigError: StateFlow<String?> = _updateConfigError.asStateFlow()

  fun checkForAppUpdate(context: android.content.Context, forceCheck: Boolean = false) {
    viewModelScope.launch {
      appUpdateManager.checkForUpdate(context.applicationContext, forceCheck = forceCheck)
    }
  }

  fun startAppUpdateDownload(context: android.content.Context) {
    appUpdateManager.startDownloadAndVerify(context.applicationContext)
  }

  fun cancelAppUpdateDownload(context: android.content.Context) {
    appUpdateManager.cancelDownload(context.applicationContext)
  }

  fun dismissOptionalAppUpdate() {
    appUpdateManager.dismissOptionalUpdate()
  }

  fun launchVerifiedApkInstall(context: android.content.Context) {
    appUpdateManager.launchInstall(context.applicationContext)
  }

  fun onResumeAfterInstallPermission(context: android.content.Context) {
    appUpdateManager.onResumeAfterPermissionSettings(context.applicationContext)
  }

  suspend fun refreshPublishedUpdateConfig(): Result<AppUpdateConfig?> {
    _isLoadingUpdateConfig.value = true
    _updateConfigError.value = null
    val result = appUpdateRepository.fetchUpdateConfig()
    _isLoadingUpdateConfig.value = false
    return result
      .onSuccess { cfg ->
        _publishedUpdateConfig.value = cfg
      }
      .onFailure { err ->
        _updateConfigError.value = err.message ?: "Unable to fetch /app_config/android_update."
      }
  }

  suspend fun publishAppUpdateConfig(config: AppUpdateConfig): Result<AppUpdateConfig> {
    val result = appUpdateRepository.publishUpdateConfig(currentUser.value, config)
    return result.onSuccess { persisted ->
      _publishedUpdateConfig.value = persisted
      _updateConfigError.value = null
    }
  }

  // -------------------------------------------------------------------------
  // Social Media Links ("Connect With Us" — Firestore /app_config/social_media)
  // -------------------------------------------------------------------------

  private fun startObservingSocialMediaConfig() {
    socialMediaListenerRemover?.invoke()
    socialMediaListenerRemover = socialMediaRepository.observeConfig(
      onUpdate = { cfg ->
        _socialMediaConfig.value = cfg
        _socialMediaConfigError.value = null
      },
      onError = { err ->
        _socialMediaConfigError.value = err.message ?: "Unable to sync social media links."
      }
    )
    if (socialMediaListenerRemover == null) {
      viewModelScope.launch {
        refreshSocialMediaConfig()
      }
    }
  }

  suspend fun refreshSocialMediaConfig(): Result<SocialMediaConfig> {
    _isLoadingSocialMediaConfig.value = true
    _socialMediaConfigError.value = null
    val result = socialMediaRepository.fetchConfig()
    _isLoadingSocialMediaConfig.value = false
    return result
      .onSuccess { cfg ->
        _socialMediaConfig.value = cfg
      }
      .onFailure { err ->
        _socialMediaConfigError.value = err.message ?: "Unable to load social media links."
      }
  }

  suspend fun saveSocialMediaPlatform(
    platform: SocialMediaPlatform,
    url: String,
    enabled: Boolean
  ): Result<SocialMediaConfig> {
    val updated = _socialMediaConfig.value.withPlatformUpdated(
      platform = platform,
      url = url,
      enabled = enabled
    )
    val result = socialMediaRepository.saveConfig(currentUser.value, updated)
    return result.onSuccess { persisted ->
      _socialMediaConfig.value = persisted
      _socialMediaConfigError.value = null
    }
  }

  suspend fun removeSocialMediaPlatform(platform: SocialMediaPlatform): Result<SocialMediaConfig> {
    val updated = _socialMediaConfig.value.withPlatformRemoved(platform)
    val result = socialMediaRepository.saveConfig(currentUser.value, updated)
    return result.onSuccess { persisted ->
      _socialMediaConfig.value = persisted
      _socialMediaConfigError.value = null
    }
  }

  // -------------------------------------------------------------------------
  // Maintenance Mode Control (Firestore /app_config/maintenance)
  // -------------------------------------------------------------------------

  private fun startObservingMaintenanceConfig() {
    try {
      maintenanceListenerRemover?.invoke()
    } catch (e: Exception) {
      Log.w("NursingViewModel", "Ignoring error clearing previous maintenance listener: ${e.message}")
    }
    maintenanceListenerRemover = null
    maintenanceListenerErrored = false

    maintenanceListenerRemover = try {
      maintenanceRepository.observeConfig { result ->
        if (result is com.example.data.maintenance.MaintenanceFetchResult.NetworkError) {
          val cause = result.cause
          if (cause is com.google.firebase.firestore.FirebaseFirestoreException &&
            (cause.code == com.google.firebase.firestore.FirebaseFirestoreException.Code.PERMISSION_DENIED ||
              cause.code == com.google.firebase.firestore.FirebaseFirestoreException.Code.FAILED_PRECONDITION)
          ) {
            maintenanceListenerErrored = true
          }
        } else {
          maintenanceListenerErrored = false
        }
        _maintenanceState.update { current ->
          maintenanceRepository.applyFetchResult(current, result)
        }
      }
    } catch (e: Exception) {
      Log.w("NursingViewModel", "Failed attaching maintenance listener: ${e.message}")
      maintenanceListenerErrored = true
      null
    }
    if (maintenanceListenerRemover == null) {
      viewModelScope.launch {
        refreshMaintenanceStatus()
      }
    }
  }

  /**
   * Called on Activity ON_RESUME to recover seamlessly if the maintenance snapshot listener
   * previously terminated or the app returned from background while locked.
   */
  fun ensureMaintenanceSyncOnResume() {
    if (maintenanceListenerRemover == null || maintenanceListenerErrored) {
      startObservingMaintenanceConfig()
    }
    if ((isMaintenanceBlockingCurrentUser.value || _maintenanceState.value.isNetworkError) &&
      !_maintenanceState.value.isChecking
    ) {
      viewModelScope.launch {
        refreshMaintenanceStatus()
      }
    }
  }

  /**
   * Re-verifies the active user's account status against Firebase Auth and Firestore on resume,
   * throttled to avoid redundant server reads on rapid focus transitions.
   */
  fun ensureActiveUserStatusOnResume(force: Boolean = false) {
    if (!isAuthenticatedActiveUser()) return
    val nowMs = System.currentTimeMillis()
    if (!force && lastActiveUserStatusCheckMs > 0L &&
      (nowMs - lastActiveUserStatusCheckMs) < activeUserStatusCheckCooldownMs
    ) {
      return
    }
    lastActiveUserStatusCheckMs = nowMs
    viewModelScope.launch {
      repository.verifyActiveUserStatusOnResume()
    }
  }

  suspend fun refreshMaintenanceStatus(): MaintenanceState {
    if (_maintenanceState.value.isChecking) {
      return _maintenanceState.value
    }
    _maintenanceState.update { it.copy(isChecking = true) }
    val fetchResult = try {
      maintenanceRepository.fetchFromServer()
    } catch (ce: CancellationException) {
      _maintenanceState.update { it.copy(isChecking = false) }
      throw ce
    } catch (e: Exception) {
      com.example.data.maintenance.MaintenanceFetchResult.NetworkError(
        message = e.message ?: "Unable to verify maintenance status right now.",
        cause = e
      )
    }
    val updated = maintenanceRepository.applyFetchResult(_maintenanceState.value, fetchResult)
    _maintenanceState.value = updated
    if (maintenanceListenerRemover == null || maintenanceListenerErrored) {
      startObservingMaintenanceConfig()
    }
    return updated
  }

  suspend fun saveMaintenanceConfig(config: MaintenanceConfig): Result<MaintenanceConfig> {
    val result = maintenanceRepository.saveConfig(currentUser.value, config)
    return result.onSuccess { persisted ->
      _maintenanceState.value = MaintenanceState(
        config = persisted,
        statusSource = MaintenanceStatusSource.SERVER_CONFIRMED,
        isChecking = false,
        lastErrorMessage = null,
        lastCheckedAtMillis = System.currentTimeMillis(),
        hasConfirmedServerState = true
      )
    }
  }

  suspend fun loginAsAdminDuringMaintenance(
    email: String,
    password: String
  ): Result<UserAccount> {
    val result = loginSuspend(email = email, pass = password, remember = true)
    return result.fold(
      onSuccess = { account ->
        if (account.role == UserRole.ADMIN && account.isActive) {
          Result.success(account)
        } else {
          logout()
          Result.failure(
            SecurityException("Access denied: Only verified active Administrators can sign in while Maintenance Mode is active.")
          )
        }
      },
      onFailure = { err ->
        Result.failure(err)
      }
    )
  }

  override fun onCleared() {
    try { socialMediaListenerRemover?.invoke() } catch (_: Exception) {}
    socialMediaListenerRemover = null
    try { maintenanceListenerRemover?.invoke() } catch (_: Exception) {}
    maintenanceListenerRemover = null
    super.onCleared()
  }

  // -------------------------------------------------------------------------
  // Push Notification System Actions & Deep-Link Routing
  // -------------------------------------------------------------------------

  fun queueNotificationDeepLink(deepLink: NotificationDeepLink) {
    if (isMaintenanceBlockingCurrentUser.value) {
      // Defer deep-link navigation until maintenance finishes (never bypasses maintenance lock)
      _pendingNotificationDeepLink.value = deepLink
      return
    }
    if (isAuthenticatedActiveUser()) {
      openNotificationDeepLink(deepLink)
    } else {
      // Defer navigation until authentication completes (never bypasses auth gate)
      _pendingNotificationDeepLink.value = deepLink
    }
  }

  fun consumePendingNotificationDeepLinkIfAuthenticated() {
    if (isMaintenanceBlockingCurrentUser.value) return
    if (!isAuthenticatedActiveUser()) return
    val pending = _pendingNotificationDeepLink.value ?: return
    _pendingNotificationDeepLink.value = null
    openNotificationDeepLink(pending)
  }

  fun dismissAnnouncementDialog() {
    _activeAnnouncementDialog.value = null
  }

  fun dismissDeepLinkUnavailableMessage() {
    _deepLinkUnavailableMessage.value = null
  }

  /**
   * Atomically consumes a pending validated external URL request so only one UI collector
   * (MainActivity or NotificationHistoryScreen) launches the external Intent.
   */
  fun takePendingExternalNotificationUrl(eventId: Long): NotificationExternalUrlRequest? {
    while (true) {
      val current = _pendingExternalNotificationUrl.value ?: return null
      if (current.eventId != eventId) return null
      if (_pendingExternalNotificationUrl.compareAndSet(current, null)) {
        return current
      }
    }
  }

  fun reportNotificationLinkError(message: String) {
    _notificationLinkErrorMessage.value = message
  }

  fun dismissNotificationLinkError() {
    _notificationLinkErrorMessage.value = null
  }

  fun resolveValidatedActionUrl(deepLink: NotificationDeepLink): String? {
    val raw = resolveEffectiveActionUrl(deepLink) ?: return null
    return NotificationLinkOpener.validateForOpen(raw).getOrNull()
  }

  /**
   * Opens the notification detail dialog for an announcement/notification, populating
   * its effective actionUrl from inbox/campaign lookup when absent in the intent payload.
   */
  fun openNotificationDetailDialog(deepLink: NotificationDeepLink) {
    val effectiveUrl = resolveEffectiveActionUrl(deepLink)
    _activeAnnouncementDialog.value = if (effectiveUrl != null && deepLink.actionUrl.isNullOrBlank()) {
      deepLink.copy(actionUrl = effectiveUrl)
    } else {
      deepLink
    }
  }

  /**
   * Safely validates and triggers opening of the HTTPS link shown inside the
   * notification detail dialog while suppressing duplicate rapid taps.
   */
  fun openAnnouncementActionUrl(deepLink: NotificationDeepLink) {
    val rawActionUrl = resolveEffectiveActionUrl(deepLink) ?: return
    val validated = NotificationLinkOpener.validateForOpen(rawActionUrl)
    val safeUrl = validated.getOrNull()
    if (safeUrl != null) {
      val tapKey = deepLink.notificationId ?: deepLink.campaignId
      if (NotificationLinkOpener.shouldAllowOpen(safeUrl, tapKey)) {
        _pendingExternalNotificationUrl.value = NotificationExternalUrlRequest(
          eventId = notificationLinkEventCounter.getAndIncrement(),
          url = safeUrl,
          notificationKey = tapKey
        )
      }
    } else {
      _notificationLinkErrorMessage.value =
        validated.exceptionOrNull()?.message ?: NotificationLinkOpener.MSG_INVALID_URL
    }
  }

  private fun resolveEffectiveActionUrl(deepLink: NotificationDeepLink): String? {
    deepLink.actionUrl?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }

    val targetNotificationId = deepLink.notificationId?.trim()?.takeIf { it.isNotEmpty() }
    val targetCampaignId = deepLink.campaignId?.trim()?.takeIf { it.isNotEmpty() }
    if (targetNotificationId != null || targetCampaignId != null) {
      val fromInbox = repository.pushNotifications.userNotifications.value.firstOrNull { item ->
        (targetNotificationId != null && item.id == targetNotificationId) ||
          (targetCampaignId != null && item.campaignId == targetCampaignId)
      }?.actionUrl?.trim()?.takeIf { it.isNotEmpty() }
      if (fromInbox != null) return fromInbox

      val fromCampaign = repository.pushNotifications.campaigns.value.firstOrNull { campaign ->
        (targetCampaignId != null && campaign.id == targetCampaignId) ||
          (targetNotificationId != null && campaign.id == targetNotificationId)
      }?.actionUrl?.trim()?.takeIf { it.isNotEmpty() }
      if (fromCampaign != null) return fromCampaign
    }
    return null
  }

  private fun openMatchedSyllabus(matched: SyllabusEntry) {
    if (matched.hasValidPdf) {
      navigateTo(ScreenDestination.SyllabusPdfReader(matched.id))
    } else {
      navigateTo(
        ScreenDestination.SyllabusProgramme(
          programme = matched.programme,
          initialSpecialty = matched.specialty.trim().takeIf {
            matched.programme == SyllabusProgrammeType.MSC && it.isNotEmpty()
          }
        )
      )
    }
  }

  private fun openMatchedResearchPaper(matched: ResearchPaper) {
    if (matched.hasValidPdf) {
      navigateTo(ScreenDestination.ResearchPdfReader(matched.id))
    } else {
      selectTab(MainTab.RESEARCH)
      _researchNavigationState.update { it.copy(activeDetailPaperId = matched.id) }
    }
  }

  private fun openMatchedPyqPaper(matched: PreviousYearPaper) {
    _pyqNavigationState.update { current ->
      current.copy(
        selectedUniversityId = matched.universityId,
        selectedSemester = matched.semester,
        selectedSubjectId = matched.subjectId,
        searchQuery = "",
        consumedInitialUniversityId = matched.universityId
      )
    }
    navigateTo(ScreenDestination.PreviousYearQuestionPapers(matched.universityId))
    if (matched.hasValidPdf) {
      navigateTo(ScreenDestination.PdfReader(matched.id))
    }
  }

  fun openNotificationDeepLink(deepLink: NotificationDeepLink) {
    if (isMaintenanceBlockingCurrentUser.value) return
    if (!isAuthenticatedActiveUser()) {
      _pendingNotificationDeepLink.value = deepLink
      return
    }
    if (!deepLink.targetUid.isNullOrBlank() && currentUser.value?.id != deepLink.targetUid) {
      Log.w("NursingViewModel", "Ignored notification deep link targeted for a different user.")
      return
    }
    deepLink.notificationId?.let { notifId ->
      viewModelScope.launch {
        repository.pushNotifications.markNotificationReadSuspend(notifId)
      }
    }

    val rawActionUrl = resolveEffectiveActionUrl(deepLink)
    if (rawActionUrl != null) {
      val validated = NotificationLinkOpener.validateForOpen(rawActionUrl)
      val safeUrl = validated.getOrNull()
      if (safeUrl != null) {
        val tapKey = deepLink.notificationId ?: deepLink.campaignId
        if (NotificationLinkOpener.shouldAllowOpen(safeUrl, tapKey)) {
          _pendingExternalNotificationUrl.value = NotificationExternalUrlRequest(
            eventId = notificationLinkEventCounter.getAndIncrement(),
            url = safeUrl,
            notificationKey = tapKey
          )
        }
      } else {
        _notificationLinkErrorMessage.value =
          validated.exceptionOrNull()?.message ?: NotificationLinkOpener.MSG_INVALID_URL
      }
      return
    }

    when (deepLink.category) {
      NotificationCategory.NEW_BOOK -> {
        val bookId = deepLink.contentId
        val isCompetitiveCampaign =
          com.example.data.notifications.NotificationEventIds.isCompetitiveBookCampaign(deepLink.campaignId) ||
            com.example.data.notifications.NotificationEventIds.isCompetitiveBookCampaign(deepLink.notificationId) ||
            bookId?.startsWith("comp_book_") == true ||
            (bookId != null && competitiveBooks.value.any { it.id == bookId && it.isPublished })

        if (isCompetitiveCampaign) {
          val matchedCompetitive = bookId?.let { id ->
            competitiveBooks.value.firstOrNull { it.id == id && it.isPublished }
          }
          if (matchedCompetitive != null) {
            navigateTo(ScreenDestination.CompetitiveBookDetail(matchedCompetitive.id))
          } else if (bookId != null && repository.isCloudBackendEnabled) {
            viewModelScope.launch {
              repository.refreshCompetitiveBooksSuspend()
              val refreshed = competitiveBooks.value.firstOrNull { it.id == bookId && it.isPublished }
              if (refreshed != null) {
                navigateTo(ScreenDestination.CompetitiveBookDetail(refreshed.id))
              } else {
                navigateTo(ScreenDestination.CompetitiveBooks)
                _deepLinkUnavailableMessage.value =
                  "This competitive book is no longer available or is still syncing. Browse Competitive Books below."
              }
            }
          } else {
            navigateTo(ScreenDestination.CompetitiveBooks)
            _deepLinkUnavailableMessage.value = if (bookId != null) {
              "This competitive book is no longer available or is still syncing. Browse Competitive Books below."
            } else {
              null
            }
          }
        } else {
          val matchedBook = bookId?.let { id -> books.value.firstOrNull { it.id == id && it.isActive } }
          if (matchedBook != null) {
            navigateTo(ScreenDestination.BookDetail(matchedBook.id))
          } else if (bookId != null && repository.isCloudBackendEnabled) {
            viewModelScope.launch {
              repository.refreshBooksSuspend()
              val refreshed = books.value.firstOrNull { it.id == bookId && it.isActive }
              if (refreshed != null) {
                navigateTo(ScreenDestination.BookDetail(refreshed.id))
              } else {
                selectTab(MainTab.LIBRARY)
                _deepLinkUnavailableMessage.value =
                  "This book is no longer available or is still syncing. Browse the Nursing Library catalog below."
              }
            }
          } else {
            selectTab(MainTab.LIBRARY)
            _deepLinkUnavailableMessage.value = if (bookId != null) {
              "This book is no longer available or is still syncing. Browse the Nursing Library catalog below."
            } else {
              null
            }
          }
        }
      }

      NotificationCategory.NEW_SYLLABUS -> {
        val syllabusId = deepLink.contentId
        val matched = syllabusId?.let { id ->
          syllabusEntries.value.firstOrNull { it.id == id && it.isPublished }
        }
        if (matched != null) {
          openMatchedSyllabus(matched)
        } else if (syllabusId != null && repository.isCloudBackendEnabled) {
          viewModelScope.launch {
            repository.refreshSyllabusSuspend()
            val refreshed = syllabusEntries.value.firstOrNull { it.id == syllabusId && it.isPublished }
            if (refreshed != null) {
              openMatchedSyllabus(refreshed)
            } else {
              navigateTo(ScreenDestination.Syllabus)
              _deepLinkUnavailableMessage.value =
                "This syllabus document was removed or updated. Showing the Syllabus directory."
            }
          }
        } else {
          navigateTo(ScreenDestination.Syllabus)
          if (syllabusId != null) {
            _deepLinkUnavailableMessage.value =
              "This syllabus document was removed or updated. Showing the Syllabus directory."
          }
        }
      }

      NotificationCategory.NEW_RESEARCH_PAPER -> {
        val paperId = deepLink.contentId
        val matched = paperId?.let { id ->
          researchPapers.value.firstOrNull { it.id == id && it.isPublished }
        }
        if (matched != null) {
          openMatchedResearchPaper(matched)
        } else if (paperId != null && repository.isCloudBackendEnabled) {
          viewModelScope.launch {
            repository.refreshResearchPapersSuspend()
            val refreshed = researchPapers.value.firstOrNull { it.id == paperId && it.isPublished }
            if (refreshed != null) {
              openMatchedResearchPaper(refreshed)
            } else {
              selectTab(MainTab.RESEARCH)
              _deepLinkUnavailableMessage.value =
                "This research paper is no longer available. Browse published papers in Research."
            }
          }
        } else {
          selectTab(MainTab.RESEARCH)
          if (paperId != null) {
            _deepLinkUnavailableMessage.value =
              "This research paper is no longer available. Browse published papers in Research."
          }
        }
      }

      NotificationCategory.NEW_PYQ_PAPER -> {
        val paperId = deepLink.contentId
        val matched = paperId?.let { id ->
          previousYearPapers.value.firstOrNull { it.id == id && it.isPublished }
        }
        if (matched != null) {
          openMatchedPyqPaper(matched)
        } else if (paperId != null && repository.isCloudBackendEnabled) {
          viewModelScope.launch {
            repository.refreshPreviousYearPapersSuspend()
            val refreshed = previousYearPapers.value.firstOrNull { it.id == paperId && it.isPublished }
            if (refreshed != null) {
              openMatchedPyqPaper(refreshed)
            } else {
              navigateTo(ScreenDestination.PreviousYearQuestionPapers(deepLink.universityId))
              _deepLinkUnavailableMessage.value =
                "This previous year question paper is no longer available. Showing Previous Year Papers."
            }
          }
        } else {
          navigateTo(ScreenDestination.PreviousYearQuestionPapers(deepLink.universityId))
          if (paperId != null) {
            _deepLinkUnavailableMessage.value =
              "This previous year question paper is no longer available. Showing Previous Year Papers."
          }
        }
      }

      NotificationCategory.ANNOUNCEMENT -> {
        _activeAnnouncementDialog.value = deepLink
      }
    }
  }

  fun markPushNotificationRead(notificationId: String) {
    viewModelScope.launch {
      repository.pushNotifications.markNotificationReadSuspend(notificationId)
    }
  }

  fun markAllPushNotificationsRead() {
    viewModelScope.launch {
      repository.pushNotifications.markAllNotificationsReadSuspend()
    }
  }

  suspend fun markAllPushNotificationsReadSuspend(): Result<Int> {
    return repository.pushNotifications.markAllNotificationsReadSuspend()
  }

  suspend fun deletePushNotificationSuspend(notificationId: String): Result<Unit> {
    return repository.pushNotifications.hideNotificationSuspend(notificationId)
  }

  suspend fun clearAllPushNotificationsSuspend(): Result<ClearAllNotificationsResult> {
    return repository.pushNotifications.clearAllNotificationsSuspend()
  }

  fun refreshPushNotifications() {
    repository.pushNotifications.refreshUserNotifications()
  }

  fun refreshNotificationCampaigns(forceTokenRefresh: Boolean = false) {
    viewModelScope.launch {
      repository.pushNotifications.refreshCampaignsSuspend(forceTokenRefresh = forceTokenRefresh)
    }
  }

  suspend fun saveNotificationSettingsSuspend(settings: UserNotificationSettings): Result<UserNotificationSettings> {
    return repository.pushNotifications.saveNotificationSettingsSuspend(settings)
  }

  suspend fun createManualNotificationCampaignSuspend(
    title: String,
    body: String,
    category: NotificationCategory = NotificationCategory.ANNOUNCEMENT,
    targetMode: NotificationTargetMode,
    audienceType: NotificationAudienceType,
    targetSemesters: List<Int>,
    actionUrl: String? = null
  ): Result<NotificationCampaign> {
    return viewModelScope.async {
      repository.pushNotifications.createManualCampaignSuspend(
        title = title,
        body = body,
        category = category,
        targetMode = targetMode,
        audienceType = audienceType,
        targetSemesters = targetSemesters,
        actionUrl = actionUrl
      )
    }.await()
  }

  suspend fun retryNotificationCampaignSuspend(campaignId: String): Result<NotificationCampaign> {
    return repository.pushNotifications.retryCampaignSuspend(campaignId)
  }

  suspend fun deleteNotificationCampaignSuspend(
    campaignId: String,
    onProgress: ((deletedInboxCount: Int) -> Unit)? = null
  ): Result<com.example.data.notifications.PushCampaignDeleteResult.Deleted> {
    return repository.pushNotifications.deleteCampaignSuspend(campaignId, onProgress = onProgress)
  }

  suspend fun retryAutoNotificationIssueSuspend(campaignId: String): Result<NotificationCampaign?> {
    return repository.pushNotifications.retryAutoNotificationIssueSuspend(campaignId)
  }

  suspend fun recoverStrandedQueuedCampaignsSuspend(
    includeFailedAutomatic: Boolean = true
  ): Result<List<NotificationCampaign>> {
    return repository.pushNotifications.recoverStrandedQueuedCampaignsSuspend(
      includeFailedAutomatic = includeFailedAutomatic
    )
  }
}
