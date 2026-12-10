package uk.gov.justice.digital.hmpps.esupervisionapi.v2.offender

import jakarta.persistence.EntityManager
import jakarta.validation.Validation
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.eq
import org.mockito.kotlin.inOrder
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.springframework.context.ApplicationEventPublisher
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.transaction.support.SimpleTransactionStatus
import org.springframework.transaction.support.TransactionCallback
import org.springframework.transaction.support.TransactionTemplate
import org.springframework.validation.BeanPropertyBindingResult
import org.springframework.web.server.ResponseStatusException
import uk.gov.justice.digital.hmpps.esupervisionapi.config.AppConfig
import uk.gov.justice.digital.hmpps.esupervisionapi.photos.OffenderPhotoClient
import uk.gov.justice.digital.hmpps.esupervisionapi.photos.OffenderPhotoUpload
import uk.gov.justice.digital.hmpps.esupervisionapi.utils.GeneratingStubDataProvider
import uk.gov.justice.digital.hmpps.esupervisionapi.utils.today
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.AssignCustomQuestionsRequest
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.CheckinContactDetailsService
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.CheckinLinkStatus
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.CheckinStatus
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.CodedDescription
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.ContactDetails
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.ContactDetailsUpdateRequest
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.ContactDetailsUpdateResponse
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.Event
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.INdiliusApiClient
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.Name
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.Offender
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.OffenderCheckin
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.OffenderCheckinRepository
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.OffenderPersistenceService
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.OffenderReactivatedEvent
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.OffenderRepository
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.PartialOffenderReactivatedEvent
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.PractitionerDetails
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.PractitionerReconciliationService
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.SetupInfo
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.audit.EventAuditService
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.audit.OffenderAuditEventType
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.checkin.CheckinCreationService
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.checkin.UpcomingCheckinService
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.domain.CheckinInterval
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.domain.CheckinMode
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.domain.ContactPreference
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.domain.OffenderStatus
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.eligibility.EligibilityCheckOutcome
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.eligibility.EligibilityChecker
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.eligibility.EligibilityDataUnavailableException
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.eligibility.EligibilityEvaluationEngine
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.eligibility.EligibilityEvaluationEngine.Companion.DEFAULT_RULE_SET
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.eligibility.EligibilityResult
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.eligibility.EligibilityRuleOutcome
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.eligibility.OffenderEligibilityRule
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.eligibility.PilotPractitionerLookup
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.infrastructure.dto.UploadHashRequest
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.notifications.NotificationOrchestratorService
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.question.QuestionService
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.setup.OffenderSetupService
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.supervisionpackages.SupervisionPackageService
import java.net.URI
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Optional
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionException

class OffenderResourceTest {

  private val clock = Clock.fixed(Instant.parse("2025-12-10T10:00:00Z"), ZoneId.of("UTC"))
  private val appConfig: AppConfig = mock()
  private val offenderRepository: OffenderRepository = mock()
  private val offenderPhotoClient: OffenderPhotoClient = mock()
  private val checkinCreationService: CheckinCreationService = mock()
  private val upcomingCheckinService: UpcomingCheckinService = mock()
  private val eventAuditService: EventAuditService = mock()
  private val ndiliusApiClient: INdiliusApiClient = mock()
  private val notificationService: NotificationOrchestratorService = mock()
  private val checkinRepository: OffenderCheckinRepository = mock()
  private val offenderSetupService: OffenderSetupService = mock()
  private val offenderDeactivationService: OffenderDeactivationService = mock()
  private val appEventPublisher: ApplicationEventPublisher = mock()
  private val offenderPersistenceService: OffenderPersistenceService = mock()
  private val offenderService: OffenderService = mock()
  private val eligibilityChecker: EligibilityChecker = mock()
  private val pilotPractitionerLookup: PilotPractitionerLookup = mock()
  private val eligibilityEvaluationEngine: EligibilityEvaluationEngine = mock()
  private val supervisionPackageService: SupervisionPackageService = mock()
  private val questionService: QuestionService = mock()
  private val transactionTemplate: TransactionTemplate = mock()
  private val entityManager: EntityManager = mock()
  private val practitionerReconciliationService: PractitionerReconciliationService = mock()

  private lateinit var resource: OffenderResource

  private val anEvent = Event(number = 1L, mainOffence = CodedDescription("X", "An offence"), sentence = null)

  @BeforeEach
  fun setUp() {
    whenever(offenderPhotoClient.presignRead(any())).thenReturn(URI("https://s3.amazonaws.com/bucket/photo.jpg?presigned=true").toURL())
    whenever(appConfig.esup2305DeliusEventSelection).thenReturn(true)
    whenever(transactionTemplate.execute<Any>(any())).thenAnswer {
      val callback = it.getArgument<TransactionCallback<Any>>(0)
      callback.doInTransaction(SimpleTransactionStatus())
    }
    resource = OffenderResource(
      offenderRepository,
      offenderPhotoClient,
      clock,
      checkinCreationService,
      eventAuditService,
      ndiliusApiClient,
      notificationService,
      checkinRepository,
      offenderSetupService,
      offenderDeactivationService,
      appEventPublisher,
      offenderPersistenceService,
      offenderService,
      eligibilityEvaluationEngine,
      eligibilityChecker,
      pilotPractitionerLookup,
      supervisionPackageService,
      questionService,
      transactionTemplate,
      entityManager,
      upcomingCheckinService,
      appConfig,
      practitionerReconciliationService,
      CheckinContactDetailsService(ndiliusApiClient, practitionerReconciliationService),
    )
  }

  // ========================================
  // Deactivate Tests
  // ========================================

  @Test
  fun `scheduleAdHocCheckin - rejects blank requester identifier`() {
    val request = ScheduleAdHocCheckinRequest("  ", clock.today())

    Validation.buildDefaultValidatorFactory().use { factory ->
      val violations = factory.validator.validate(request)

      assertTrue(violations.any { it.propertyPath.toString() == "requestedBy" })
    }
  }

  @Test
  fun `deactivateOffender - happy path - delegates to deactivation service and returns INACTIVE`() {
    val uuid = UUID.randomUUID()
    val offender = createOffender(uuid, OffenderStatus.VERIFIED)
    val request = DeactivateOffenderRequest(
      requestedBy = "PRACT001",
      reason = "No longer on supervision",
    )
    val contactDetails = uk.gov.justice.digital.hmpps.esupervisionapi.v2.ContactDetails(
      crn = offender.crn,
      mobile = "07700900123",
      name = uk.gov.justice.digital.hmpps.esupervisionapi.v2.Name("John", "Doe"),
      dateOfBirth = LocalDate.of(1980, 1, 1),
    )
    whenever(offenderRepository.findByUuid(uuid)).thenReturn(Optional.of(offender))
    whenever(ndiliusApiClient.getContactDetails(offender.crn)).thenReturn(contactDetails)
    whenever(
      offenderDeactivationService.deactivateOffender(
        any(),
        any(),
        anyOrNull(),
        anyOrNull(),
        any(),
        anyOrNull(),
        anyOrNull(),
        anyOrNull<String>(),
      ),
    ).thenAnswer {
      val o = it.getArgument<Offender>(0)
      o.status = OffenderStatus.INACTIVE
      true
    }

    val result = resource.deactivateOffender(uuid, request)

    assertEquals(HttpStatus.OK, result.statusCode)
    assertEquals(OffenderStatus.INACTIVE, result.body?.status)
    assertEquals(uuid, result.body?.uuid)
    verify(offenderDeactivationService).deactivateOffender(
      eq(offender),
      eq("No longer on supervision"),
      anyOrNull(),
      eq(contactDetails),
      eq(false),
      eq(OffenderAuditEventType.OFFENDER_DEACTIVATED),
      eq(offender.currentEvent),
      eq(OffenderAuditEventType.OFFENDER_DEACTIVATED.deliusOutcomeCode),
    )
  }

  @Test
  fun `deactivateOffender - passes sensitive flag through to deactivation service`() {
    val uuid = UUID.randomUUID()
    val offender = createOffender(uuid, OffenderStatus.VERIFIED)
    val request = DeactivateOffenderRequest(
      requestedBy = "PRACT001",
      reason = "Safety concerns disclosed",
      sensitive = true,
    )
    val contactDetails = uk.gov.justice.digital.hmpps.esupervisionapi.v2.ContactDetails(
      crn = offender.crn,
      mobile = "07700900123",
      name = uk.gov.justice.digital.hmpps.esupervisionapi.v2.Name("John", "Doe"),
      dateOfBirth = LocalDate.of(1980, 1, 1),
    )

    whenever(offenderRepository.findByUuid(uuid)).thenReturn(Optional.of(offender))
    whenever(ndiliusApiClient.getContactDetails(offender.crn)).thenReturn(contactDetails)
    whenever(
      offenderDeactivationService.deactivateOffender(
        any(),
        any(),
        anyOrNull(),
        anyOrNull(),
        any(),
        anyOrNull(),
        anyOrNull(),
        anyOrNull<String>(),
      ),
    )
      .thenReturn(true)

    resource.deactivateOffender(uuid, request)

    verify(offenderDeactivationService).deactivateOffender(
      eq(offender),
      eq("Safety concerns disclosed"),
      anyOrNull(),
      eq(contactDetails),
      eq(true),
      eq(OffenderAuditEventType.OFFENDER_DEACTIVATED),
      eq(offender.currentEvent),
      eq(OffenderAuditEventType.OFFENDER_DEACTIVATED.deliusOutcomeCode),
    )
  }

  @Test
  fun `deactivateOffender - offender not found - throws 404`() {
    val uuid = UUID.randomUUID()
    val request = DeactivateOffenderRequest(
      requestedBy = "PRACT001",
      reason = "Test",
    )

    whenever(offenderRepository.findByUuid(uuid)).thenReturn(Optional.empty())

    val exception = assertThrows(ResponseStatusException::class.java) {
      resource.deactivateOffender(uuid, request)
    }

    assertEquals(HttpStatus.NOT_FOUND, exception.statusCode)
  }

  @Test
  fun `deactivateOffender - offender already INACTIVE - throws 400`() {
    val uuid = UUID.randomUUID()
    val offender = createOffender(uuid, OffenderStatus.INACTIVE)
    val request = DeactivateOffenderRequest(
      requestedBy = "PRACT001",
      reason = "Test",
    )

    whenever(offenderRepository.findByUuid(uuid)).thenReturn(Optional.of(offender))

    val exception = assertThrows(ResponseStatusException::class.java) {
      resource.deactivateOffender(uuid, request)
    }

    assertEquals(HttpStatus.BAD_REQUEST, exception.statusCode)
  }

  @Test
  fun `deactivateOffender - offender in INITIAL status - throws 400`() {
    val uuid = UUID.randomUUID()
    val offender = createOffender(uuid, OffenderStatus.INITIAL)
    val request = DeactivateOffenderRequest(
      requestedBy = "PRACT001",
      reason = "Test",
    )

    whenever(offenderRepository.findByUuid(uuid)).thenReturn(Optional.of(offender))

    val exception = assertThrows(ResponseStatusException::class.java) {
      resource.deactivateOffender(uuid, request)
    }

    assertEquals(HttpStatus.BAD_REQUEST, exception.statusCode)
  }

  @Test
  fun `deactivateOffender - happy path - returns photo URL for INACTIVE offender`() {
    val uuid = UUID.randomUUID()
    val offender = createOffender(uuid, OffenderStatus.VERIFIED)
    val request = DeactivateOffenderRequest(
      requestedBy = "PRACT001",
      reason = "No longer on supervision",
    )
    val contactDetails = uk.gov.justice.digital.hmpps.esupervisionapi.v2.ContactDetails(
      crn = offender.crn,
      mobile = "07700900123",
      name = uk.gov.justice.digital.hmpps.esupervisionapi.v2.Name("John", "Doe"),
      dateOfBirth = LocalDate.of(1980, 1, 1),
    )

    whenever(offenderRepository.findByUuid(uuid)).thenReturn(Optional.of(offender))
    whenever(ndiliusApiClient.getContactDetails(offender.crn)).thenReturn(contactDetails)
    whenever(
      offenderDeactivationService.deactivateOffender(
        any(),
        any(),
        anyOrNull(),
        anyOrNull(),
        any(),
        anyOrNull(),
        anyOrNull(),
        anyOrNull<String>(),
      ),
    ).thenAnswer {
      val o = it.getArgument<Offender>(0)
      o.status = OffenderStatus.INACTIVE
      true
    }
    val result = resource.deactivateOffender(uuid, request)

    assertEquals(HttpStatus.OK, result.statusCode)
    assertEquals(OffenderStatus.INACTIVE, result.body?.status)
    assertEquals(uuid, result.body?.uuid)
    assertEquals("https://s3.amazonaws.com/bucket/photo.jpg?presigned=true", result.body?.photoUrl)
  }

  // ========================================
  // Reactivate Tests
  // ========================================

  @Test
  fun `reactivateOffender - happy path - changes INACTIVE to VERIFIED, creates check in for today and sends notification`() {
    val uuid = UUID.randomUUID()
    val today = LocalDate.now(clock)
    val offender = createOffender(uuid, OffenderStatus.INACTIVE).apply {
      firstCheckin = today
      contactPreference = ContactPreference.PHONE
    }
    val request = ReactivateOffenderRequest(
      requestedBy = "PRACT001",
      reason = "Back on supervision",
    )
    val checkin = mock<uk.gov.justice.digital.hmpps.esupervisionapi.v2.OffenderCheckin>()

    val contactDetails = uk.gov.justice.digital.hmpps.esupervisionapi.v2.ContactDetails(
      crn = offender.crn,
      name = uk.gov.justice.digital.hmpps.esupervisionapi.v2.Name("John", "Doe"),
      mobile = "07700900123",
      events = listOf(anEvent),
      dateOfBirth = LocalDate.of(1980, 1, 1),
    )

    whenever(offenderRepository.findByUuid(uuid)).thenReturn(Optional.of(offender))
    val setupId = UUID.randomUUID()
    val setupInfo = mockSetupInfo(101L, setupId)
    whenever(checkinCreationService.createCheckin(any(), any(), any())).thenReturn(checkin)
    whenever(ndiliusApiClient.getContactDetails(offender.crn)).thenReturn(contactDetails)
    whenever(offenderPersistenceService.offenderReactivation(any(), any())).thenAnswer {
      offender.status = OffenderStatus.VERIFIED
      OffenderReactivatedEvent(
        offenderId = offender.id,
        offender = offender.dto(contactDetails),
        currentEvent = anEvent.number,
        setup = setupInfo,
        reason = request.reason,
      )
    }
    whenever(eligibilityChecker.check(any(), any(), any()))
      .thenReturn(EligibilityResult(EligibilityCheckOutcome.ELIGIBLE, null, null))

    val result = resource.reactivateOffender(uuid, request)

    assertEquals(HttpStatus.OK, result.statusCode)
    assertEquals(OffenderStatus.VERIFIED, result.body?.status)
    // NDelius names no practitioner here, so no pilot practitioner: no fall back to the one recorded at setup
    verify(pilotPractitionerLookup).hasHadPilotCase(null)
  }

  @Test
  fun `reactivateOffender - persists the requested event when multiple events are active`() {
    val uuid = UUID.randomUUID()
    val offender = createOffender(uuid, OffenderStatus.INACTIVE).apply {
      currentEvent = anEvent.number
      firstCheckin = LocalDate.now(clock).plusDays(3)
    }
    val request = ReactivateOffenderRequest(
      requestedBy = "PRACT001",
      reason = "Back on supervision",
      currentEvent = 2L,
    )
    val contactDetails = ContactDetails(
      crn = offender.crn,
      name = Name("John", "Doe"),
      mobile = "07700900123",
      events = listOf(anEvent, anEvent.copy(number = 2L)),
      dateOfBirth = LocalDate.of(1980, 1, 1),
      practitioner = PractitionerDetails(name = Name("Jane", "Smith"), username = "ALLOCATED.PP"),
    )
    whenever(offenderRepository.findByUuid(uuid)).thenReturn(Optional.of(offender))
    whenever(ndiliusApiClient.getContactDetails(offender.crn)).thenReturn(contactDetails)
    whenever(eligibilityChecker.check(any(), any(), any()))
      .thenReturn(EligibilityResult(EligibilityCheckOutcome.ELIGIBLE, null, null))
    whenever(offenderPersistenceService.offenderReactivation(any(), any())).thenAnswer { invocation ->
      val partialEvent = invocation.getArgument<PartialOffenderReactivatedEvent>(1)
      assertEquals(2L, partialEvent.currentEvent)
      offender.status = OffenderStatus.VERIFIED
      offender.currentEvent = partialEvent.currentEvent
      OffenderReactivatedEvent(
        offenderId = offender.id,
        offender = offender.dto(contactDetails),
        currentEvent = partialEvent.currentEvent,
        setup = mockSetupInfo(103L, UUID.randomUUID()),
        reason = request.reason,
      )
    }

    val result = resource.reactivateOffender(uuid, request)

    assertEquals(HttpStatus.OK, result.statusCode)
    assertEquals(2L, offender.currentEvent)
    assertEquals(2L, result.body?.currentEvent)
    // the allocated practitioner, as at setup and in the nightly sync - not the requester
    verify(pilotPractitionerLookup).hasHadPilotCase("ALLOCATED.PP")
  }

  @Test
  fun `reactivateOffender - requires an event choice when saved event is no longer active and multiple events remain`() {
    val uuid = UUID.randomUUID()
    val offender = createOffender(uuid, OffenderStatus.INACTIVE).apply { currentEvent = 1L }
    val request = ReactivateOffenderRequest(requestedBy = "PRACT001", reason = "Back on supervision")
    val contactDetails = ContactDetails(
      crn = offender.crn,
      name = Name("John", "Doe"),
      mobile = "07700900123",
      events = listOf(anEvent.copy(number = 2L), anEvent.copy(number = 3L)),
      dateOfBirth = LocalDate.of(1980, 1, 1),
    )
    whenever(offenderRepository.findByUuid(uuid)).thenReturn(Optional.of(offender))
    whenever(ndiliusApiClient.getContactDetails(offender.crn)).thenReturn(contactDetails)
    whenever(eligibilityChecker.check(any(), any(), any()))
      .thenReturn(EligibilityResult(EligibilityCheckOutcome.ELIGIBLE, null, null))

    val exception = assertThrows(ResponseStatusException::class.java) {
      resource.reactivateOffender(uuid, request)
    }

    assertEquals(HttpStatus.BAD_REQUEST, exception.statusCode)
    verify(offenderPersistenceService, times(0)).offenderReactivation(any(), any())
  }

  @Test
  fun `reactivateOffender - selects the sole active event when the saved event is stale`() {
    val uuid = UUID.randomUUID()
    val offender = createOffender(uuid, OffenderStatus.INACTIVE).apply {
      currentEvent = 1L
      firstCheckin = LocalDate.now(clock).plusDays(1)
    }
    val request = ReactivateOffenderRequest(requestedBy = "PRACT001", reason = "Back on supervision")
    val contactDetails = ContactDetails(
      crn = offender.crn,
      name = Name("John", "Doe"),
      mobile = "07700900123",
      events = listOf(anEvent.copy(number = 2L)),
      dateOfBirth = LocalDate.of(1980, 1, 1),
    )
    whenever(offenderRepository.findByUuid(uuid)).thenReturn(Optional.of(offender))
    whenever(ndiliusApiClient.getContactDetails(offender.crn)).thenReturn(contactDetails)
    whenever(eligibilityChecker.check(any(), any(), any()))
      .thenReturn(EligibilityResult(EligibilityCheckOutcome.ELIGIBLE, null, null))
    whenever(offenderPersistenceService.offenderReactivation(any(), any())).thenAnswer { invocation ->
      val partialEvent = invocation.getArgument<PartialOffenderReactivatedEvent>(1)
      assertEquals(2L, partialEvent.currentEvent)
      offender.status = OffenderStatus.VERIFIED
      offender.currentEvent = partialEvent.currentEvent
      OffenderReactivatedEvent(
        offenderId = offender.id,
        offender = offender.dto(contactDetails),
        currentEvent = partialEvent.currentEvent,
        setup = mockSetupInfo(104L, UUID.randomUUID()),
        reason = request.reason,
      )
    }

    val result = resource.reactivateOffender(uuid, request)

    assertEquals(HttpStatus.OK, result.statusCode)
    assertEquals(2L, result.body?.currentEvent)
    assertEquals(2L, offender.currentEvent)
  }

  @Test
  fun `reactivateOffender - with schedule update - applies new schedule but does not create check in`() {
    val uuid = UUID.randomUUID()
    val offender = createOffender(uuid, OffenderStatus.INACTIVE).apply {
      contactPreference = ContactPreference.PHONE
    }
    val futureDate = LocalDate.now(clock).plusDays(7)
    val request = ReactivateOffenderRequest(
      requestedBy = "PRACT001",
      reason = "Restart with new schedule",
      checkinSchedule = CheckinScheduleUpdateRequest(
        requestedBy = "PRACT001",
        firstCheckin = futureDate,
        checkinInterval = CheckinInterval.TWO_WEEKS,
      ),
    )

    val contactDetails = uk.gov.justice.digital.hmpps.esupervisionapi.v2.ContactDetails(
      crn = offender.crn,
      mobile = "07700900123",
      name = uk.gov.justice.digital.hmpps.esupervisionapi.v2.Name("John", "Doe"),
      events = listOf(anEvent),
      dateOfBirth = LocalDate.of(1980, 1, 1),
    )

    whenever(offenderRepository.findByUuid(uuid)).thenReturn(Optional.of(offender))
    whenever(ndiliusApiClient.getContactDetails(offender.crn)).thenReturn(contactDetails)
    val setupId = UUID.randomUUID()
    val setupInfo = mockSetupInfo(102L, setupId)
    whenever(offenderPersistenceService.offenderReactivation(any(), any())).thenAnswer {
      offender.status = OffenderStatus.VERIFIED
      OffenderReactivatedEvent(
        offenderId = offender.id,
        offender = offender.dto(contactDetails),
        currentEvent = anEvent.number,
        setup = setupInfo,
        reason = request.reason,
      )
    }
    whenever(eligibilityChecker.check(any(), any(), any()))
      .thenReturn(EligibilityResult(EligibilityCheckOutcome.ELIGIBLE, null, null))

    val result = resource.reactivateOffender(uuid, request)

    assertEquals(HttpStatus.OK, result.statusCode)
    assertEquals(futureDate, result.body?.firstCheckin)
    verify(offenderPersistenceService).offenderReactivation(any(), any())
  }

  @Test
  fun `reactivateOffender - offender not found - throws 404`() {
    val uuid = UUID.randomUUID()
    val request = ReactivateOffenderRequest(
      requestedBy = "PRACT001",
      reason = "Test",
    )

    whenever(offenderRepository.findByUuid(uuid)).thenReturn(Optional.empty())

    val exception = assertThrows(ResponseStatusException::class.java) {
      resource.reactivateOffender(uuid, request)
    }

    assertEquals(HttpStatus.NOT_FOUND, exception.statusCode)
  }

  @Test
  fun `reactivateOffender - offender already VERIFIED - throws 400`() {
    val uuid = UUID.randomUUID()
    val offender = createOffender(uuid, OffenderStatus.VERIFIED)
    val request = ReactivateOffenderRequest(
      requestedBy = "PRACT001",
      reason = "Test",
    )

    whenever(offenderRepository.findByUuid(uuid)).thenReturn(Optional.of(offender))

    val exception = assertThrows(ResponseStatusException::class.java) {
      resource.reactivateOffender(uuid, request)
    }

    assertEquals(HttpStatus.BAD_REQUEST, exception.statusCode)
  }

  @Test
  fun `reactivateOffender - offender in INITIAL status - throws 400`() {
    val uuid = UUID.randomUUID()
    val offender = createOffender(uuid, OffenderStatus.INITIAL)
    val request = ReactivateOffenderRequest(
      requestedBy = "PRACT001",
      reason = "Test",
    )

    whenever(offenderRepository.findByUuid(uuid)).thenReturn(Optional.of(offender))

    val exception = assertThrows(ResponseStatusException::class.java) {
      resource.reactivateOffender(uuid, request)
    }

    assertEquals(HttpStatus.BAD_REQUEST, exception.statusCode)
  }

  @Test
  fun `reactivateOffender - happy path - returns photo URL for VERIFIED offender`() {
    val uuid = UUID.randomUUID()
    val offender = createOffender(uuid, OffenderStatus.INACTIVE).apply {
      contactPreference = ContactPreference.PHONE
    }
    val request = ReactivateOffenderRequest(requestedBy = "PRACT001", reason = "Restarting supervision")

    val contactDetails = uk.gov.justice.digital.hmpps.esupervisionapi.v2.ContactDetails(
      crn = offender.crn,
      name = uk.gov.justice.digital.hmpps.esupervisionapi.v2.Name("John", "Doe"),
      mobile = "07700900123",
      events = listOf(anEvent),
      dateOfBirth = LocalDate.of(1980, 1, 1),
    )

    val setupId = UUID.randomUUID()
    val setupInfo = mockSetupInfo(103L, setupId)
    whenever(offenderPersistenceService.offenderReactivation(any(), any())).thenAnswer {
      offender.status = OffenderStatus.VERIFIED
      OffenderReactivatedEvent(
        offenderId = offender.id,
        offender = offender.dto(contactDetails),
        currentEvent = anEvent.number,
        setup = setupInfo,
        reason = request.reason,
      )
    }
    whenever(offenderRepository.findByUuid(uuid)).thenReturn(Optional.of(offender))
    whenever(ndiliusApiClient.getContactDetails(offender.crn)).thenReturn(contactDetails)
    whenever(eligibilityChecker.check(any(), any(), any()))
      .thenReturn(EligibilityResult(EligibilityCheckOutcome.ELIGIBLE, null, null))

    val result = resource.reactivateOffender(uuid, request)

    assertEquals(HttpStatus.OK, result.statusCode)
    assertEquals("https://s3.amazonaws.com/bucket/photo.jpg?presigned=true", result.body?.photoUrl)
    verify(offenderPersistenceService).offenderReactivation(any(), any())
  }

  @Test
  fun `reactivateOffender - missing mobile number for PHONE preference - throws 400`() {
    val uuid = UUID.randomUUID()
    val offender = createOffender(uuid, OffenderStatus.INACTIVE).apply {
      contactPreference = ContactPreference.PHONE
    }
    val request = ReactivateOffenderRequest(requestedBy = "PRACT001", reason = "Restarting")
    val contactDetails = uk.gov.justice.digital.hmpps.esupervisionapi.v2.ContactDetails(
      offender.crn,
      uk.gov.justice.digital.hmpps.esupervisionapi.v2.Name("John", "Doe"),
      mobile = null,
      events = listOf(anEvent),
      dateOfBirth = LocalDate.of(1980, 1, 1),
    )

    whenever(offenderRepository.findByUuid(uuid)).thenReturn(Optional.of(offender))
    whenever(ndiliusApiClient.getContactDetails(offender.crn)).thenReturn(contactDetails)
    whenever(eligibilityChecker.check(any(), any(), any()))
      .thenReturn(EligibilityResult(EligibilityCheckOutcome.ELIGIBLE, null, null))

    val exception = assertThrows(ResponseStatusException::class.java) {
      resource.reactivateOffender(uuid, request)
    }

    assertEquals(HttpStatus.BAD_REQUEST, exception.statusCode)
    assertTrue(exception.reason?.contains("does not have a mobile number in NDelius") == true)
  }

  @Test
  fun `reactivateOffender - missing email for EMAIL preference update - throws 400`() {
    val uuid = UUID.randomUUID()
    val offender = createOffender(uuid, OffenderStatus.INACTIVE).apply {
    }
    val request = ReactivateOffenderRequest(
      requestedBy = "PRACT001",
      reason = "Restarting",
      contactPreference = ContactPreferenceUpdateRequest("PRACT001", ContactPreference.EMAIL),
    )

    val contactDetails = uk.gov.justice.digital.hmpps.esupervisionapi.v2.ContactDetails(
      offender.crn,
      uk.gov.justice.digital.hmpps.esupervisionapi.v2.Name("Jane", "Smith"),
      email = "",
      events = listOf(anEvent),
      dateOfBirth = LocalDate.of(1980, 1, 1),
    )

    whenever(offenderRepository.findByUuid(uuid)).thenReturn(Optional.of(offender))
    whenever(ndiliusApiClient.getContactDetails(offender.crn)).thenReturn(contactDetails)
    whenever(eligibilityChecker.check(any(), any(), any()))
      .thenReturn(EligibilityResult(EligibilityCheckOutcome.ELIGIBLE, null, null))

    val exception = assertThrows(ResponseStatusException::class.java) {
      resource.reactivateOffender(uuid, request)
    }

    assertEquals(HttpStatus.BAD_REQUEST, exception.statusCode)
    assertTrue(exception.reason?.contains("does not have an email address in NDelius") == true)
  }

  @Test
  fun `reactivateOffender - already completed today - first check in set to TODAY - creates a NEW fresh check in`() {
    val uuid = UUID.randomUUID()
    val today = LocalDate.now(clock)
    val offender = createOffender(uuid, OffenderStatus.INACTIVE).apply {
      firstCheckin = today
      contactPreference = ContactPreference.PHONE
    }
    val request = ReactivateOffenderRequest(requestedBy = "PRACT001", reason = "Re-engagement")

    val myContactDetails = uk.gov.justice.digital.hmpps.esupervisionapi.v2.ContactDetails(
      offender.crn,
      uk.gov.justice.digital.hmpps.esupervisionapi.v2.Name("Jane", "Smith"),
      mobile = "07700900123",
      events = listOf(anEvent),
      dateOfBirth = LocalDate.of(1980, 1, 1),
    )

    val completedCheckin = mock<uk.gov.justice.digital.hmpps.esupervisionapi.v2.OffenderCheckin>()
    whenever(completedCheckin.status).thenReturn(CheckinStatus.SUBMITTED)
    whenever(offenderRepository.findByUuid(uuid)).thenReturn(Optional.of(offender))
    whenever(ndiliusApiClient.getContactDetails(offender.crn)).thenReturn(myContactDetails)
    whenever(checkinRepository.findAllByOffenderIdAndDueDate(offender.id, today)).thenReturn(listOf(completedCheckin))
    val setupId = UUID.randomUUID()
    val setupInfo = mockSetupInfo(104L, setupId)
    whenever(offenderPersistenceService.offenderReactivation(any(), any())).thenAnswer {
      offender.status = OffenderStatus.VERIFIED
      OffenderReactivatedEvent(
        offenderId = offender.id,
        offender = offender.dto(myContactDetails),
        currentEvent = anEvent.number,
        setup = setupInfo,
        reason = request.reason,
      )
    }
    whenever(eligibilityChecker.check(any(), any(), any()))
      .thenReturn(EligibilityResult(EligibilityCheckOutcome.ELIGIBLE, null, null))

    resource.reactivateOffender(uuid, request)

    verify(checkinCreationService).createCheckin(eq(uuid), eq(today), eq("PRACT001"))
  }

  @Test
  fun `reactivateOffender - cancelled check in exists - first check in set to TODAY - creates a NEW fresh check in`() {
    val uuid = UUID.randomUUID()
    val today = LocalDate.now(clock)
    val offender = createOffender(uuid, OffenderStatus.INACTIVE).apply {
      firstCheckin = today
      contactPreference = ContactPreference.PHONE
    }
    val request = ReactivateOffenderRequest(requestedBy = "PRACT001", reason = "Reactivating")

    val myContactDetails = uk.gov.justice.digital.hmpps.esupervisionapi.v2.ContactDetails(
      offender.crn,
      uk.gov.justice.digital.hmpps.esupervisionapi.v2.Name("Jane", "Smith"),
      mobile = "07700900123",
      events = listOf(anEvent),
      dateOfBirth = LocalDate.of(1980, 1, 1),
    )

    val cancelledCheckin = mock<uk.gov.justice.digital.hmpps.esupervisionapi.v2.OffenderCheckin>()
    whenever(cancelledCheckin.status).thenReturn(CheckinStatus.CANCELLED)

    val setupId = UUID.randomUUID()
    val setupInfo = mockSetupInfo(105L, setupId)
    whenever(offenderRepository.findByUuid(uuid)).thenReturn(Optional.of(offender))
    whenever(ndiliusApiClient.getContactDetails(offender.crn)).thenReturn(myContactDetails)
    whenever(checkinRepository.findAllByOffenderIdAndDueDate(offender.id, today)).thenReturn(listOf(cancelledCheckin))
    whenever(offenderPersistenceService.offenderReactivation(any(), any())).thenAnswer {
      offender.status = OffenderStatus.VERIFIED
      OffenderReactivatedEvent(
        offenderId = offender.id,
        offender = offender.dto(myContactDetails),
        currentEvent = anEvent.number,
        setup = setupInfo,
        reason = request.reason,
      )
    }
    whenever(eligibilityChecker.check(any(), any(), any()))
      .thenReturn(EligibilityResult(EligibilityCheckOutcome.ELIGIBLE, null, null))

    resource.reactivateOffender(uuid, request)

    verify(checkinCreationService).createCheckin(eq(uuid), eq(today), eq("PRACT001"))
  }

  // Stopping check-ins cancels the day's check-in but keeps the row, and restarting creates another,
  // so one day can hold several rows. Only a check-in still in CREATED counts as already existing.
  @Test
  fun `reactivateOffender - several check ins today, one still CREATED - does NOT create another`() {
    val uuid = UUID.randomUUID()
    val today = LocalDate.now(clock)
    val offender = createOffender(uuid, OffenderStatus.INACTIVE).apply {
      firstCheckin = today
      contactPreference = ContactPreference.PHONE
    }
    val request = ReactivateOffenderRequest(requestedBy = "PRACT001", reason = "Reactivating")

    val myContactDetails = uk.gov.justice.digital.hmpps.esupervisionapi.v2.ContactDetails(
      offender.crn,
      uk.gov.justice.digital.hmpps.esupervisionapi.v2.Name("Jane", "Smith"),
      mobile = "07700900123",
      events = listOf(anEvent),
      dateOfBirth = LocalDate.of(1980, 1, 1),
    )

    val cancelledCheckin = mock<uk.gov.justice.digital.hmpps.esupervisionapi.v2.OffenderCheckin>()
    whenever(cancelledCheckin.status).thenReturn(CheckinStatus.CANCELLED)
    val pendingCheckin = mock<uk.gov.justice.digital.hmpps.esupervisionapi.v2.OffenderCheckin>()
    whenever(pendingCheckin.status).thenReturn(CheckinStatus.CREATED)

    val setupId = UUID.randomUUID()
    val setupInfo = mockSetupInfo(106L, setupId)
    whenever(offenderRepository.findByUuid(uuid)).thenReturn(Optional.of(offender))
    whenever(ndiliusApiClient.getContactDetails(offender.crn)).thenReturn(myContactDetails)
    whenever(checkinRepository.findAllByOffenderIdAndDueDate(offender.id, today))
      .thenReturn(listOf(cancelledCheckin, pendingCheckin))
    whenever(offenderPersistenceService.offenderReactivation(any(), any())).thenAnswer {
      offender.status = OffenderStatus.VERIFIED
      OffenderReactivatedEvent(
        offenderId = offender.id,
        offender = offender.dto(myContactDetails),
        currentEvent = anEvent.number,
        setup = setupInfo,
        reason = request.reason,
      )
    }
    whenever(eligibilityChecker.check(any(), any(), any()))
      .thenReturn(EligibilityResult(EligibilityCheckOutcome.ELIGIBLE, null, null))

    resource.reactivateOffender(uuid, request)

    verify(checkinCreationService, never()).createCheckin(any(), any(), any())
  }

  @Test
  fun `reactivateOffender - first check in set to future date - does NOT create check in today`() {
    val uuid = UUID.randomUUID()
    val tomorrow = LocalDate.now(clock).plusDays(1)
    val offender = createOffender(uuid, OffenderStatus.INACTIVE).apply {
      firstCheckin = tomorrow
      contactPreference = ContactPreference.PHONE
    }
    val request = ReactivateOffenderRequest(requestedBy = "PRACT001", reason = "Reactivating with future start")

    val myContactDetails = uk.gov.justice.digital.hmpps.esupervisionapi.v2.ContactDetails(
      offender.crn,
      uk.gov.justice.digital.hmpps.esupervisionapi.v2.Name("Jane", "Smith"),
      mobile = "07700900123",
      events = listOf(anEvent),
      dateOfBirth = LocalDate.of(1980, 1, 1),
    )

    whenever(offenderRepository.findByUuid(uuid)).thenReturn(Optional.of(offender))
    whenever(ndiliusApiClient.getContactDetails(offender.crn)).thenReturn(myContactDetails)
    val setupId = UUID.randomUUID()
    val setupInfo = mockSetupInfo(106L, setupId)
    whenever(offenderPersistenceService.offenderReactivation(any(), any())).thenAnswer {
      offender.status = OffenderStatus.VERIFIED
      OffenderReactivatedEvent(
        offenderId = offender.id,
        offender = offender.dto(myContactDetails),
        currentEvent = anEvent.number,
        setup = setupInfo,
        reason = request.reason,
      )
    }
    whenever(eligibilityChecker.check(any(), any(), any()))
      .thenReturn(EligibilityResult(EligibilityCheckOutcome.ELIGIBLE, null, null))

    val result = resource.reactivateOffender(uuid, request)

    assertEquals(HttpStatus.OK, result.statusCode)
    assertEquals(OffenderStatus.VERIFIED, result.body?.status)
    verify(checkinCreationService, times(0)).createCheckin(any(), any(), any())
  }

  @Test
  fun `reactivateOffender - blocked when contact suspended (in reset) in NDelius`() {
    val uuid = UUID.randomUUID()
    val offender = createOffender(uuid, OffenderStatus.INACTIVE).apply {
      contactPreference = ContactPreference.PHONE
    }
    val request = ReactivateOffenderRequest(requestedBy = "PRACT001", reason = "Reactivating")
    val contactDetails = uk.gov.justice.digital.hmpps.esupervisionapi.v2.ContactDetails(
      offender.crn,
      uk.gov.justice.digital.hmpps.esupervisionapi.v2.Name("John", "Doe"),
      mobile = "07700900123",
      events = listOf(anEvent),
      contactSuspended = true,
      dateOfBirth = LocalDate.of(1980, 1, 1),
    )

    whenever(offenderRepository.findByUuid(uuid)).thenReturn(Optional.of(offender))
    whenever(ndiliusApiClient.getContactDetails(offender.crn)).thenReturn(contactDetails)
    whenever(eligibilityChecker.check(any(), any(), any()))
      .thenReturn(EligibilityResult(EligibilityCheckOutcome.INELIGIBLE, "Contact suspended", "SUSPENDED_CODE"))

    val exception = assertThrows(ResponseStatusException::class.java) {
      resource.reactivateOffender(uuid, request)
    }

    assertEquals(HttpStatus.UNPROCESSABLE_CONTENT, exception.statusCode)
    verify(checkinCreationService, times(0)).createCheckin(any(), any(), any())
    verify(offenderPersistenceService, times(0)).offenderReactivation(any(), any())
  }

  @Test
  fun `reactivateOffender - blocked when there are no active events in NDelius`() {
    val uuid = UUID.randomUUID()
    val offender = createOffender(uuid, OffenderStatus.INACTIVE).apply {
      contactPreference = ContactPreference.PHONE
    }
    val request = ReactivateOffenderRequest(requestedBy = "PRACT001", reason = "Reactivating")
    val contactDetails = uk.gov.justice.digital.hmpps.esupervisionapi.v2.ContactDetails(
      offender.crn,
      uk.gov.justice.digital.hmpps.esupervisionapi.v2.Name("John", "Doe"),
      mobile = "07700900123",
      events = emptyList(),
      dateOfBirth = LocalDate.of(1980, 1, 1),
    )

    whenever(offenderRepository.findByUuid(uuid)).thenReturn(Optional.of(offender))
    whenever(ndiliusApiClient.getContactDetails(offender.crn)).thenReturn(contactDetails)
    whenever(eligibilityChecker.check(any(), any(), any()))
      .thenReturn(EligibilityResult(EligibilityCheckOutcome.INELIGIBLE, "No active events", "NO_EVENTS"))

    val exception = assertThrows(ResponseStatusException::class.java) {
      resource.reactivateOffender(uuid, request)
    }

    assertEquals(HttpStatus.UNPROCESSABLE_CONTENT, exception.statusCode)
    verify(offenderPersistenceService, times(0)).offenderReactivation(any(), any())
  }

  // ========================================
  // Upload Location Tests
  // ========================================

  @Test
  fun `getPhotoUploadLocation - happy path - returns presigned URL for VERIFIED offender`() {
    val uuid = UUID.randomUUID()
    val offender = createOffender(uuid, OffenderStatus.VERIFIED)
    val presignedUrl = URI("https://s3.amazonaws.com/bucket/photo.jpg?presigned=true").toURL()

    whenever(offenderRepository.findByUuid(uuid)).thenReturn(Optional.of(offender))
    whenever(offenderPhotoClient.presignUpload(uuid, "image/jpeg", Duration.ofMinutes(5), "hash123"))
      .thenReturn(OffenderPhotoUpload(presignedUrl, mapOf("x-amz-checksum-sha256" to "hash123")))

    val result = resource.getPhotoUploadLocation(uuid, "image/jpeg", UploadHashRequest(sha256 = " hash123 "))

    assertEquals(HttpStatus.OK, result.statusCode)
    assertNotNull(result.body?.locationInfo)
    assertEquals(presignedUrl.toString(), result.body?.locationInfo?.url.toString())
    assertEquals("image/jpeg", result.body?.locationInfo?.contentType)
    assertEquals(mapOf("x-amz-checksum-sha256" to "hash123"), result.body?.locationInfo?.requiredHeaders)
  }

  @Test
  fun `getPhotoUploadLocation - missing content hash - returns 400`() {
    val uuid = UUID.randomUUID()
    val offender = createOffender(uuid, OffenderStatus.VERIFIED)

    whenever(offenderRepository.findByUuid(uuid)).thenReturn(Optional.of(offender))

    val exception = assertThrows(ResponseStatusException::class.java) {
      resource.getPhotoUploadLocation(uuid, "image/jpeg", null)
    }

    assertEquals(HttpStatus.BAD_REQUEST, exception.statusCode)
  }

  @Test
  fun `getPhotoUploadLocation - offender not found - returns 404`() {
    val uuid = UUID.randomUUID()

    whenever(offenderRepository.findByUuid(uuid)).thenReturn(Optional.empty())

    val result = resource.getPhotoUploadLocation(uuid, "image/jpeg", null)

    assertEquals(HttpStatus.NOT_FOUND, result.statusCode)
  }

  @Test
  fun `getPhotoUploadLocation - offender INACTIVE - returns 400 with error message`() {
    val uuid = UUID.randomUUID()
    val offender = createOffender(uuid, OffenderStatus.INACTIVE)

    whenever(offenderRepository.findByUuid(uuid)).thenReturn(Optional.of(offender))

    val result = resource.getPhotoUploadLocation(uuid, "image/jpeg", null)

    assertEquals(HttpStatus.BAD_REQUEST, result.statusCode)
    assertNull(result.body?.locationInfo)
    assertNotNull(result.body?.errorMessage)
  }

  @Test
  fun `getPhotoUploadLocation - offender INITIAL - returns 400 with error message`() {
    val uuid = UUID.randomUUID()
    val offender = createOffender(uuid, OffenderStatus.INITIAL)

    whenever(offenderRepository.findByUuid(uuid)).thenReturn(Optional.of(offender))

    val result = resource.getPhotoUploadLocation(uuid, "image/jpeg", null)

    assertEquals(HttpStatus.BAD_REQUEST, result.statusCode)
    assertNull(result.body?.locationInfo)
    assertNotNull(result.body?.errorMessage)
  }

  @Test
  fun `getPhotoUploadLocation - unsupported content type - returns 400 with error message`() {
    val uuid = UUID.randomUUID()

    val result = resource.getPhotoUploadLocation(uuid, "application/pdf", null)

    assertEquals(HttpStatus.BAD_REQUEST, result.statusCode)
    assertNull(result.body?.locationInfo)
    assertNotNull(result.body?.errorMessage)
  }

  @Test
  fun `getPhotoUploadLocation - supports image-png content type`() {
    val uuid = UUID.randomUUID()
    val offender = createOffender(uuid, OffenderStatus.VERIFIED)
    val presignedUrl = URI("https://s3.amazonaws.com/bucket/photo.png?presigned=true").toURL()

    whenever(offenderRepository.findByUuid(uuid)).thenReturn(Optional.of(offender))
    whenever(offenderPhotoClient.presignUpload(uuid, "image/png", Duration.ofMinutes(5), "hash123"))
      .thenReturn(OffenderPhotoUpload(presignedUrl, mapOf("x-amz-checksum-sha256" to "hash123")))

    val result = resource.getPhotoUploadLocation(uuid, "image/png", UploadHashRequest(sha256 = "hash123"))

    assertEquals(HttpStatus.OK, result.statusCode)
    assertNotNull(result.body?.locationInfo)
  }

  @Test
  fun `updateDetails - successful update`() {
    val uuid = UUID.randomUUID()
    val offender = createOffender(uuid, OffenderStatus.VERIFIED)
    offender.firstCheckin = LocalDate.now(clock).minusDays(3)

    stubUpdateInfo(offender)
    whenever(offenderRepository.findByIdForUpdate(offender.id)).thenReturn(Optional.of(offender))
    whenever(offenderRepository.save(offender)).thenReturn(offender)

    val scheduleUpdate = CheckinScheduleUpdateRequest("XYZ0111", clock.today(), CheckinInterval.FOUR_WEEKS)
    val result = resource.updateDetails(uuid, OffenderDetailsUpdateRequest(scheduleUpdate))

    verify(checkinCreationService, times(1)).createCheckin(any(), any(), any())
    assertEquals(HttpStatus.OK, result.statusCode)
    assertEquals(scheduleUpdate.firstCheckin, result.body?.firstCheckin)
    assertEquals(scheduleUpdate.checkinInterval, result.body?.checkinInterval)
    verify(offenderRepository, never()).findByUuid(any())
  }

  @Test
  fun `updateDetails - frequency change notification covers a simultaneous date change`() {
    val offender = createOffender(UUID.randomUUID(), OffenderStatus.VERIFIED)
    val contactDetails = makeContactDetails(offender.crn)
    val originalDate = clock.today().plusDays(7)
    val updatedDate = originalDate.plusDays(7)
    offender.firstCheckin = originalDate
    stubUpdateInfo(offender)
    whenever(offenderRepository.findByIdForUpdate(offender.id)).thenReturn(Optional.of(offender))
    whenever(offenderRepository.save(offender)).thenReturn(offender)
    whenever(ndiliusApiClient.getContactDetailsStrict(offender.crn)).thenReturn(contactDetails)

    resource.updateDetails(
      offender.uuid,
      OffenderDetailsUpdateRequest(
        CheckinScheduleUpdateRequest("XYZ0111", updatedDate, CheckinInterval.TWO_WEEKS),
      ),
    )

    verify(notificationService).sendCheckinScheduleChangedNotification(offender.id, offender.dto(), true, contactDetails, updatedDate)
    verify(ndiliusApiClient, times(1)).getContactDetailsStrict(offender.crn)
  }

  @Test
  fun `updateDetails - notification uses saved schedule when offender is refreshed afterwards`() {
    val offender = createOffender(UUID.randomUUID(), OffenderStatus.VERIFIED).apply {
      firstCheckin = clock.today().plusDays(7)
    }
    val updatedDate = clock.today().plusDays(14)
    val contactDetails = makeContactDetails(offender.crn)
    val savedSnapshot = offender.dto().copy(firstCheckin = updatedDate, checkinInterval = CheckinInterval.TWO_WEEKS)
    stubUpdateInfo(offender)
    whenever(offenderRepository.findByIdForUpdate(offender.id)).thenReturn(Optional.of(offender))
    whenever(offenderRepository.save(offender)).thenReturn(offender)
    whenever(ndiliusApiClient.getContactDetailsStrict(offender.crn)).thenReturn(contactDetails)
    doAnswer {
      offender.mode = CheckinMode.AD_HOC
      offender.checkinInterval = null
      offender.firstCheckin = null
      offender.contactPreference = ContactPreference.EMAIL
    }.whenever(upcomingCheckinService).scheduleNext(offender.id)

    resource.updateDetails(
      offender.uuid,
      OffenderDetailsUpdateRequest(CheckinScheduleUpdateRequest("XYZ0111", updatedDate, CheckinInterval.TWO_WEEKS)),
    )

    verify(notificationService).sendCheckinScheduleChangedNotification(offender.id, savedSnapshot, true, contactDetails, updatedDate)
  }

  @Test
  fun `updateDetails - skips date-only notification when today's check-in is created`() {
    val offender = createOffender(UUID.randomUUID(), OffenderStatus.VERIFIED)
    offender.firstCheckin = clock.today().plusDays(7)
    stubUpdateInfo(offender)
    whenever(offenderRepository.findByIdForUpdate(offender.id)).thenReturn(Optional.of(offender))
    whenever(offenderRepository.save(offender)).thenReturn(offender)
    whenever(checkinCreationService.createCheckin(offender.uuid, clock.today(), "XYZ0111")).thenReturn(mock())

    val result = resource.updateDetails(
      offender.uuid,
      OffenderDetailsUpdateRequest(CheckinScheduleUpdateRequest("XYZ0111", clock.today(), CheckinInterval.WEEKLY)),
    )

    assertEquals(HttpStatus.OK, result.statusCode)
    verify(checkinCreationService).createCheckin(offender.uuid, clock.today(), "XYZ0111")
    verify(notificationService, never()).sendCheckinScheduleChangedNotification(any(), any(), any(), any(), anyOrNull())
    verify(ndiliusApiClient, never()).getContactDetailsStrict(any())
  }

  @Test
  fun `updateDetails - sends frequency change when today's check-in is created`() {
    val offender = createOffender(UUID.randomUUID(), OffenderStatus.VERIFIED)
    val contactDetails = makeContactDetails(offender.crn)
    offender.firstCheckin = clock.today().plusDays(7)
    stubUpdateInfo(offender)
    whenever(offenderRepository.findByIdForUpdate(offender.id)).thenReturn(Optional.of(offender))
    whenever(offenderRepository.save(offender)).thenReturn(offender)
    whenever(checkinCreationService.createCheckin(offender.uuid, clock.today(), "XYZ0111")).thenReturn(mock())
    whenever(ndiliusApiClient.getContactDetailsStrict(offender.crn)).thenReturn(contactDetails)

    resource.updateDetails(
      offender.uuid,
      OffenderDetailsUpdateRequest(CheckinScheduleUpdateRequest("XYZ0111", clock.today(), CheckinInterval.TWO_WEEKS)),
    )

    verify(notificationService).sendCheckinScheduleChangedNotification(offender.id, offender.dto(), true, contactDetails, clock.today())
    verify(notificationService, never()).sendAdHocCheckinScheduledNotification(any(), any(), any(), any())
  }

  @Test
  fun `updateDetails - sends schedule change notification when no check-in was created`() {
    val offender = createOffender(UUID.randomUUID(), OffenderStatus.VERIFIED)
    val contactDetails = makeContactDetails(offender.crn)
    offender.firstCheckin = clock.today().plusDays(7)
    stubUpdateInfo(offender)
    whenever(offenderRepository.findByIdForUpdate(offender.id)).thenReturn(Optional.of(offender))
    whenever(offenderRepository.save(offender)).thenReturn(offender)
    whenever(ndiliusApiClient.getContactDetailsStrict(offender.crn)).thenReturn(contactDetails)
    whenever(checkinCreationService.createCheckin(offender.uuid, clock.today(), "XYZ0111")).thenReturn(null)

    val result = resource.updateDetails(
      offender.uuid,
      OffenderDetailsUpdateRequest(CheckinScheduleUpdateRequest("XYZ0111", clock.today(), CheckinInterval.TWO_WEEKS)),
    )

    assertEquals(HttpStatus.OK, result.statusCode)
    verify(checkinCreationService).createCheckin(offender.uuid, clock.today(), "XYZ0111")
    verify(notificationService).sendCheckinScheduleChangedNotification(offender.id, offender.dto(), true, contactDetails, clock.today())
  }

  @ParameterizedTest
  @CsvSource("WEEKLY, 1", "TWO_WEEKS, 2", "FOUR_WEEKS, 4", "EIGHT_WEEKS, 8")
  fun `updateDetails - uses next available date when today's check-in is already submitted`(interval: CheckinInterval, weeks: Long) {
    val offender = createOffender(UUID.randomUUID(), OffenderStatus.VERIFIED)
    val contactDetails = makeContactDetails(offender.crn)
    offender.firstCheckin = clock.today().plusDays(7)
    val submitted = OffenderCheckin(
      uuid = UUID.randomUUID(),
      offender = offender,
      status = CheckinStatus.SUBMITTED,
      dueDate = clock.today(),
      createdAt = clock.instant(),
      createdBy = "SYSTEM",
    )
    val nextSubmitted = OffenderCheckin(
      uuid = UUID.randomUUID(),
      offender = offender,
      status = CheckinStatus.REVIEWED,
      dueDate = clock.today().plusWeeks(weeks),
      createdAt = clock.instant(),
      createdBy = "SYSTEM",
    )
    stubUpdateInfo(offender)
    whenever(offenderRepository.findByIdForUpdate(offender.id)).thenReturn(Optional.of(offender))
    whenever(offenderRepository.save(offender)).thenReturn(offender)
    whenever(checkinRepository.findAllByOffenderAndDueDate(offender, clock.today())).thenReturn(listOf(submitted))
    whenever(checkinRepository.findAllByOffenderAndDueDateGreaterThanEqual(offender, clock.today())).thenReturn(listOf(submitted, nextSubmitted))
    whenever(ndiliusApiClient.getContactDetailsStrict(offender.crn)).thenReturn(contactDetails)

    resource.updateDetails(
      offender.uuid,
      OffenderDetailsUpdateRequest(CheckinScheduleUpdateRequest("XYZ0111", clock.today(), interval)),
    )

    verify(checkinCreationService, never()).createCheckin(any(), any(), any())
    val frequencyChanged = interval != CheckinInterval.WEEKLY
    verify(notificationService).sendCheckinScheduleChangedNotification(offender.id, offender.dto(), frequencyChanged, contactDetails, clock.today().plusWeeks(weeks * 2))
  }

  @Test
  fun `updateDetails - a failed invite holds today for recurring notification dates`() {
    val offender = createOffender(UUID.randomUUID(), OffenderStatus.VERIFIED)
    val contactDetails = makeContactDetails(offender.crn)
    offender.firstCheckin = clock.today().plusDays(7)
    val failed = OffenderCheckin(
      uuid = UUID.randomUUID(),
      offender = offender,
      status = CheckinStatus.CANCELLED,
      dueDate = clock.today(),
      createdAt = clock.instant(),
      createdBy = "SYSTEM",
    ).apply { linkStatus = CheckinLinkStatus.FAILED }
    stubUpdateInfo(offender)
    whenever(offenderRepository.findByIdForUpdate(offender.id)).thenReturn(Optional.of(offender))
    whenever(offenderRepository.save(offender)).thenReturn(offender)
    whenever(checkinRepository.findAllByOffenderAndDueDate(offender, clock.today())).thenReturn(listOf(failed))
    whenever(checkinRepository.findAllByOffenderAndDueDateGreaterThanEqual(offender, clock.today())).thenReturn(listOf(failed))
    whenever(ndiliusApiClient.getContactDetailsStrict(offender.crn)).thenReturn(contactDetails)
    whenever(checkinCreationService.createCheckin(offender.uuid, clock.today(), "XYZ0111")).thenReturn(null)

    resource.updateDetails(
      offender.uuid,
      OffenderDetailsUpdateRequest(CheckinScheduleUpdateRequest("XYZ0111", clock.today(), CheckinInterval.TWO_WEEKS)),
    )

    verify(notificationService).sendCheckinScheduleChangedNotification(offender.id, offender.dto(), true, contactDetails, clock.today().plusWeeks(2))
  }

  @Test
  fun `updateDetails - a newly created check-in takes precedence over a failed invite today`() {
    val offender = createOffender(UUID.randomUUID(), OffenderStatus.VERIFIED)
    val contactDetails = makeContactDetails(offender.crn)
    offender.firstCheckin = clock.today().plusDays(7)
    val failed = OffenderCheckin(
      uuid = UUID.randomUUID(),
      offender = offender,
      status = CheckinStatus.CANCELLED,
      dueDate = clock.today(),
      createdAt = clock.instant(),
      createdBy = "SYSTEM",
    ).apply { linkStatus = CheckinLinkStatus.FAILED }
    stubUpdateInfo(offender)
    whenever(offenderRepository.findByIdForUpdate(offender.id)).thenReturn(Optional.of(offender))
    whenever(offenderRepository.save(offender)).thenReturn(offender)
    whenever(checkinRepository.findAllByOffenderAndDueDate(offender, clock.today())).thenReturn(listOf(failed))
    whenever(checkinRepository.findAllByOffenderAndDueDateGreaterThanEqual(offender, clock.today())).thenReturn(listOf(failed))
    whenever(checkinCreationService.createCheckin(offender.uuid, clock.today(), "XYZ0111")).thenReturn(mock())
    whenever(ndiliusApiClient.getContactDetailsStrict(offender.crn)).thenReturn(contactDetails)

    resource.updateDetails(
      offender.uuid,
      OffenderDetailsUpdateRequest(CheckinScheduleUpdateRequest("XYZ0111", clock.today(), CheckinInterval.TWO_WEEKS)),
    )

    verify(notificationService).sendCheckinScheduleChangedNotification(offender.id, offender.dto(), true, contactDetails, clock.today())
  }

  @Test
  fun `updateDetails - an open check-in takes precedence over a failed invite today`() {
    val offender = createOffender(UUID.randomUUID(), OffenderStatus.VERIFIED)
    val contactDetails = makeContactDetails(offender.crn)
    offender.firstCheckin = clock.today().plusDays(7)
    val failed = OffenderCheckin(
      uuid = UUID.randomUUID(),
      offender = offender,
      status = CheckinStatus.CANCELLED,
      dueDate = clock.today(),
      createdAt = clock.instant(),
      createdBy = "SYSTEM",
    ).apply { linkStatus = CheckinLinkStatus.FAILED }
    val open = OffenderCheckin(
      uuid = UUID.randomUUID(),
      offender = offender,
      status = CheckinStatus.CREATED,
      dueDate = clock.today(),
      createdAt = clock.instant(),
      createdBy = "SYSTEM",
    )
    stubUpdateInfo(offender)
    whenever(offenderRepository.findByIdForUpdate(offender.id)).thenReturn(Optional.of(offender))
    whenever(offenderRepository.save(offender)).thenReturn(offender)
    whenever(checkinRepository.findAllByOffenderAndDueDate(offender, clock.today())).thenReturn(listOf(failed, open))
    whenever(ndiliusApiClient.getContactDetailsStrict(offender.crn)).thenReturn(contactDetails)

    resource.updateDetails(
      offender.uuid,
      OffenderDetailsUpdateRequest(CheckinScheduleUpdateRequest("XYZ0111", clock.today(), CheckinInterval.TWO_WEEKS)),
    )

    verify(checkinCreationService, never()).createCheckin(any(), any(), any())
    verify(notificationService).sendCheckinScheduleChangedNotification(offender.id, offender.dto(), true, contactDetails, clock.today())
  }

  @Test
  fun `updateDetails - keeps today's date when today's check-in is open`() {
    val offender = createOffender(UUID.randomUUID(), OffenderStatus.VERIFIED)
    val contactDetails = makeContactDetails(offender.crn)
    offender.firstCheckin = clock.today().plusDays(7)
    val openCheckin = OffenderCheckin(
      uuid = UUID.randomUUID(),
      offender = offender,
      status = CheckinStatus.CREATED,
      dueDate = clock.today(),
      createdAt = clock.instant(),
      createdBy = "SYSTEM",
    )
    stubUpdateInfo(offender)
    whenever(offenderRepository.findByIdForUpdate(offender.id)).thenReturn(Optional.of(offender))
    whenever(offenderRepository.save(offender)).thenReturn(offender)
    whenever(checkinRepository.findAllByOffenderAndDueDate(offender, clock.today())).thenReturn(listOf(openCheckin))
    whenever(ndiliusApiClient.getContactDetailsStrict(offender.crn)).thenReturn(contactDetails)

    resource.updateDetails(
      offender.uuid,
      OffenderDetailsUpdateRequest(CheckinScheduleUpdateRequest("XYZ0111", clock.today(), CheckinInterval.TWO_WEEKS)),
    )

    verify(checkinCreationService, never()).createCheckin(any(), any(), any())
    verify(notificationService).sendCheckinScheduleChangedNotification(offender.id, offender.dto(), true, contactDetails, clock.today())
  }

  @Test
  fun `updateDetails - sends date change notification when only the next date changes`() {
    val offender = createOffender(UUID.randomUUID(), OffenderStatus.VERIFIED)
    val contactDetails = makeContactDetails(offender.crn)
    val nextDate = clock.today().plusDays(14)
    offender.firstCheckin = clock.today().plusDays(7)
    stubUpdateInfo(offender)
    whenever(offenderRepository.findByIdForUpdate(offender.id)).thenReturn(Optional.of(offender))
    whenever(offenderRepository.save(offender)).thenReturn(offender)
    whenever(ndiliusApiClient.getContactDetailsStrict(offender.crn)).thenReturn(contactDetails)

    resource.updateDetails(
      offender.uuid,
      OffenderDetailsUpdateRequest(
        CheckinScheduleUpdateRequest("XYZ0111", nextDate, CheckinInterval.WEEKLY),
      ),
    )

    verify(notificationService).sendCheckinScheduleChangedNotification(offender.id, offender.dto(), false, contactDetails, nextDate)
  }

  @Test
  fun `updateDetails - does not notify for an unchanged schedule`() {
    val offender = createOffender(UUID.randomUUID(), OffenderStatus.VERIFIED)
    stubUpdateInfo(offender)
    whenever(offenderRepository.findByIdForUpdate(offender.id)).thenReturn(Optional.of(offender))
    whenever(offenderRepository.save(offender)).thenReturn(offender)

    resource.updateDetails(
      offender.uuid,
      OffenderDetailsUpdateRequest(
        CheckinScheduleUpdateRequest("XYZ0111", offender.firstCheckin, CheckinInterval.WEEKLY),
      ),
    )

    verify(notificationService, never()).sendCheckinScheduleChangedNotification(any(), any(), any(), any(), anyOrNull())
    verify(ndiliusApiClient, never()).getContactDetailsStrict(any())
  }

  @Test
  fun `updateDetails - allows switching to ad hoc without a check-in date`() {
    val offender = createOffender(UUID.randomUUID(), OffenderStatus.VERIFIED)
    val contactDetails = makeContactDetails(offender.crn)
    stubUpdateInfo(offender)
    whenever(offenderRepository.findByIdForUpdate(offender.id)).thenReturn(Optional.of(offender))
    whenever(offenderRepository.save(offender)).thenReturn(offender)
    whenever(ndiliusApiClient.getContactDetailsStrict(offender.crn)).thenReturn(contactDetails)

    val result = resource.updateDetails(
      offender.uuid,
      OffenderDetailsUpdateRequest(
        CheckinScheduleUpdateRequest("XYZ0111", null, null, CheckinMode.AD_HOC),
      ),
    )

    assertEquals(HttpStatus.OK, result.statusCode)
    assertEquals(CheckinMode.AD_HOC, result.body?.mode)
    assertNull(result.body?.firstCheckin)
    verify(notificationService).sendCheckinScheduleChangedNotification(offender.id, offender.dto(), true, contactDetails, null)
    verify(notificationService, never()).sendAdHocCheckinScheduledNotification(any(), any(), any(), any())
  }

  @Test
  fun `updateDetails - switching to ad hoc with a booked date sends both notifications`() {
    val offender = createOffender(UUID.randomUUID(), OffenderStatus.VERIFIED)
    val contactDetails = makeContactDetails(offender.crn)
    val bookedDate = clock.today().plusDays(7)
    offender.firstCheckin = bookedDate
    stubUpdateInfo(offender)
    whenever(offenderRepository.findByIdForUpdate(offender.id)).thenReturn(Optional.of(offender))
    whenever(offenderRepository.save(offender)).thenReturn(offender)
    whenever(ndiliusApiClient.getContactDetailsStrict(offender.crn)).thenReturn(contactDetails)

    val result = resource.updateDetails(
      offender.uuid,
      OffenderDetailsUpdateRequest(CheckinScheduleUpdateRequest("XYZ0111", bookedDate, null, CheckinMode.AD_HOC)),
    )

    assertEquals(HttpStatus.OK, result.statusCode)
    verify(notificationService).sendCheckinScheduleChangedNotification(offender.id, offender.dto(), true, contactDetails, bookedDate)
    verify(notificationService).sendAdHocCheckinScheduledNotification(offender.id, offender.dto(), contactDetails, bookedDate)
    verify(ndiliusApiClient, times(1)).getContactDetailsStrict(offender.crn)
  }

  @Test
  fun `updateDetails - ad hoc frequency and booking notifications use the saved preference`() {
    val offender = createOffender(UUID.randomUUID(), OffenderStatus.VERIFIED)
    val contactDetails = makeContactDetails(offender.crn)
    val bookedDate = clock.today().plusDays(7)
    val savedSnapshot = offender.dto().copy(firstCheckin = bookedDate, mode = CheckinMode.AD_HOC, checkinInterval = null)
    stubUpdateInfo(offender)
    whenever(offenderRepository.findByIdForUpdate(offender.id)).thenReturn(Optional.of(offender))
    whenever(offenderRepository.save(offender)).thenReturn(offender)
    whenever(ndiliusApiClient.getContactDetailsStrict(offender.crn)).thenReturn(contactDetails)
    doAnswer {
      offender.contactPreference = ContactPreference.EMAIL
    }.whenever(upcomingCheckinService).scheduleNext(offender.id)

    resource.updateDetails(
      offender.uuid,
      OffenderDetailsUpdateRequest(CheckinScheduleUpdateRequest("XYZ0111", bookedDate, null, CheckinMode.AD_HOC)),
    )

    verify(notificationService).sendCheckinScheduleChangedNotification(offender.id, savedSnapshot, true, contactDetails, bookedDate)
    verify(notificationService).sendAdHocCheckinScheduledNotification(offender.id, savedSnapshot, contactDetails, bookedDate)
  }

  @Test
  fun `updateDetails - sends the date change notification for a booked ad hoc check-in`() {
    val offender = createOffender(UUID.randomUUID(), OffenderStatus.VERIFIED, CheckinMode.AD_HOC).apply {
      firstCheckin = clock.today().plusDays(7)
      checkinInterval = null
    }
    val contactDetails = makeContactDetails(offender.crn)
    val newDate = clock.today().plusDays(14)
    stubUpdateInfo(offender)
    whenever(offenderRepository.findByIdForUpdate(offender.id)).thenReturn(Optional.of(offender))
    whenever(offenderRepository.save(offender)).thenReturn(offender)
    whenever(ndiliusApiClient.getContactDetailsStrict(offender.crn)).thenReturn(contactDetails)

    val result = resource.updateDetails(
      offender.uuid,
      OffenderDetailsUpdateRequest(CheckinScheduleUpdateRequest("XYZ0111", newDate, null, CheckinMode.AD_HOC)),
    )

    assertEquals(HttpStatus.OK, result.statusCode)
    verify(notificationService).sendCheckinScheduleChangedNotification(offender.id, offender.dto(), false, contactDetails, newDate)
    verify(notificationService, never()).sendAdHocCheckinScheduledNotification(any(), any(), any(), any())
  }

  @Test
  fun `updateDetails - sends a booking notification for a new ad hoc date`() {
    val offender = createOffender(UUID.randomUUID(), OffenderStatus.VERIFIED, CheckinMode.AD_HOC).apply {
      firstCheckin = null
      checkinInterval = null
    }
    val contactDetails = makeContactDetails(offender.crn)
    val newDate = clock.today().plusDays(14)
    stubUpdateInfo(offender)
    whenever(offenderRepository.findByIdForUpdate(offender.id)).thenReturn(Optional.of(offender))
    whenever(offenderRepository.save(offender)).thenReturn(offender)
    whenever(ndiliusApiClient.getContactDetailsStrict(offender.crn)).thenReturn(contactDetails)

    resource.updateDetails(
      offender.uuid,
      OffenderDetailsUpdateRequest(CheckinScheduleUpdateRequest("XYZ0111", newDate, null, CheckinMode.AD_HOC)),
    )

    verify(notificationService).sendAdHocCheckinScheduledNotification(offender.id, offender.dto(), contactDetails, newDate)
    verify(notificationService, never()).sendCheckinScheduleChangedNotification(any(), any(), any(), any(), anyOrNull())
  }

  @Test
  fun `updateDetails - rebooking a cancelled ad hoc check-in for today creates the check-in`() {
    val offender = createOffender(UUID.randomUUID(), OffenderStatus.VERIFIED, CheckinMode.AD_HOC).apply {
      firstCheckin = clock.today()
      checkinInterval = null
      scheduleUpdatedAt = clock.instant().minusSeconds(60)
    }
    val cancelled = OffenderCheckin(
      uuid = UUID.randomUUID(),
      offender = offender,
      status = CheckinStatus.CANCELLED,
      dueDate = clock.today(),
      createdAt = clock.instant().minusSeconds(120),
      createdBy = "SYSTEM",
      cancelledAt = clock.instant().minusSeconds(30),
      cancelledBy = "PRACT001",
    )
    stubUpdateInfo(offender)
    whenever(offenderRepository.findByIdForUpdate(offender.id)).thenReturn(Optional.of(offender))
    whenever(offenderRepository.save(offender)).thenReturn(offender)
    whenever(checkinRepository.findAllByOffenderAndDueDate(offender, clock.today())).thenReturn(listOf(cancelled))
    whenever(checkinCreationService.createCheckin(offender.uuid, clock.today(), "XYZ0111")).thenReturn(mock())

    resource.updateDetails(
      offender.uuid,
      OffenderDetailsUpdateRequest(CheckinScheduleUpdateRequest("XYZ0111", clock.today(), null, CheckinMode.AD_HOC)),
    )

    verify(checkinCreationService).createCheckin(offender.uuid, clock.today(), "XYZ0111")
    verify(notificationService, never()).sendAdHocCheckinScheduledNotification(any(), any(), any(), any())
    verify(notificationService, never()).sendCheckinScheduleChangedNotification(any(), any(), any(), any(), anyOrNull())
  }

  @Test
  fun `updateDetails - clearing ad hoc date does not send a date notification`() {
    val offender = createOffender(UUID.randomUUID(), OffenderStatus.VERIFIED, CheckinMode.AD_HOC).apply {
      firstCheckin = clock.today().plusDays(7)
      checkinInterval = null
    }
    stubUpdateInfo(offender)
    whenever(offenderRepository.findByIdForUpdate(offender.id)).thenReturn(Optional.of(offender))
    whenever(offenderRepository.save(offender)).thenReturn(offender)

    val result = resource.updateDetails(
      offender.uuid,
      OffenderDetailsUpdateRequest(CheckinScheduleUpdateRequest("XYZ0111", null, null, CheckinMode.AD_HOC)),
    )

    assertEquals(HttpStatus.OK, result.statusCode)
    assertNull(result.body?.firstCheckin)
    verify(upcomingCheckinService).scheduleNext(offender.id)
    verify(ndiliusApiClient, never()).getContactDetailsStrict(any())
    verify(notificationService, never()).sendAdHocCheckinScheduledNotification(any(), any(), any(), any())
    verify(notificationService, never()).sendCheckinScheduleChangedNotification(any(), any(), any(), any(), anyOrNull())
  }

  @Test
  fun `updateDetails - sends notification if scheduling unexpectedly throws`() {
    val offender = createOffender(UUID.randomUUID(), OffenderStatus.VERIFIED)
    val contactDetails = makeContactDetails(offender.crn)
    val newDate = clock.today().plusDays(14)
    offender.firstCheckin = clock.today().plusDays(7)
    stubUpdateInfo(offender)
    whenever(offenderRepository.findByIdForUpdate(offender.id)).thenReturn(Optional.of(offender))
    whenever(offenderRepository.save(offender)).thenReturn(offender)
    whenever(ndiliusApiClient.getContactDetailsStrict(offender.crn)).thenReturn(contactDetails)
    doThrow(IllegalStateException("Scheduling failed")).whenever(upcomingCheckinService).scheduleNext(offender.id)

    val result = resource.updateDetails(
      offender.uuid,
      OffenderDetailsUpdateRequest(CheckinScheduleUpdateRequest("XYZ0111", newDate, CheckinInterval.TWO_WEEKS)),
    )

    assertEquals(HttpStatus.OK, result.statusCode)
    verify(notificationService).sendCheckinScheduleChangedNotification(offender.id, offender.dto(), true, contactDetails, newDate)
  }

  @Test
  fun `updateDetails - switching to ad hoc for today sends frequency change when a check-in is created`() {
    val offender = createOffender(UUID.randomUUID(), OffenderStatus.VERIFIED)
    val contactDetails = makeContactDetails(offender.crn)
    offender.firstCheckin = clock.today().plusDays(7)
    stubUpdateInfo(offender)
    whenever(offenderRepository.findByIdForUpdate(offender.id)).thenReturn(Optional.of(offender))
    whenever(offenderRepository.save(offender)).thenReturn(offender)
    whenever(checkinCreationService.createCheckin(offender.uuid, clock.today(), "XYZ0111")).thenReturn(mock())
    whenever(ndiliusApiClient.getContactDetailsStrict(offender.crn)).thenReturn(contactDetails)

    resource.updateDetails(
      offender.uuid,
      OffenderDetailsUpdateRequest(CheckinScheduleUpdateRequest("XYZ0111", clock.today(), null, CheckinMode.AD_HOC)),
    )

    verify(notificationService).sendCheckinScheduleChangedNotification(offender.id, offender.dto(), true, contactDetails, clock.today())
    verify(notificationService, never()).sendAdHocCheckinScheduledNotification(any(), any(), any(), any())
  }

  @Test
  fun `updateDetails - does not say a completed ad hoc check-in is booked today`() {
    val offender = createOffender(UUID.randomUUID(), OffenderStatus.VERIFIED)
    offender.firstCheckin = clock.today().plusDays(7)
    val contactDetails = makeContactDetails(offender.crn)
    val submitted = OffenderCheckin(
      uuid = UUID.randomUUID(),
      offender = offender,
      status = CheckinStatus.SUBMITTED,
      dueDate = clock.today(),
      createdAt = clock.instant(),
      createdBy = "SYSTEM",
    )
    stubUpdateInfo(offender)
    whenever(offenderRepository.findByIdForUpdate(offender.id)).thenReturn(Optional.of(offender))
    whenever(offenderRepository.save(offender)).thenReturn(offender)
    whenever(checkinRepository.findAllByOffenderAndDueDate(offender, clock.today())).thenReturn(listOf(submitted))
    whenever(ndiliusApiClient.getContactDetailsStrict(offender.crn)).thenReturn(contactDetails)

    resource.updateDetails(
      offender.uuid,
      OffenderDetailsUpdateRequest(CheckinScheduleUpdateRequest("XYZ0111", clock.today(), null, CheckinMode.AD_HOC)),
    )

    verify(notificationService).sendCheckinScheduleChangedNotification(offender.id, offender.dto(), true, contactDetails, clock.today())
    verify(notificationService, never()).sendAdHocCheckinScheduledNotification(any(), any(), any(), any())
  }

  @Test
  fun `updateDetails - does not say an ad hoc check-in is booked on a failed invite date`() {
    val offender = createOffender(UUID.randomUUID(), OffenderStatus.VERIFIED)
    offender.firstCheckin = clock.today().plusDays(7)
    val contactDetails = makeContactDetails(offender.crn)
    val failed = OffenderCheckin(
      uuid = UUID.randomUUID(),
      offender = offender,
      status = CheckinStatus.CANCELLED,
      dueDate = clock.today(),
      createdAt = clock.instant(),
      createdBy = "SYSTEM",
    ).apply { linkStatus = CheckinLinkStatus.FAILED }
    stubUpdateInfo(offender)
    whenever(offenderRepository.findByIdForUpdate(offender.id)).thenReturn(Optional.of(offender))
    whenever(offenderRepository.save(offender)).thenReturn(offender)
    whenever(checkinRepository.findAllByOffenderAndDueDate(offender, clock.today())).thenReturn(listOf(failed))
    whenever(checkinCreationService.createCheckin(offender.uuid, clock.today(), "XYZ0111")).thenReturn(null)
    whenever(ndiliusApiClient.getContactDetailsStrict(offender.crn)).thenReturn(contactDetails)

    resource.updateDetails(
      offender.uuid,
      OffenderDetailsUpdateRequest(CheckinScheduleUpdateRequest("XYZ0111", clock.today(), null, CheckinMode.AD_HOC)),
    )

    verify(notificationService).sendCheckinScheduleChangedNotification(offender.id, offender.dto(), true, contactDetails, clock.today())
    verify(notificationService, never()).sendAdHocCheckinScheduledNotification(any(), any(), any(), any())
  }

  @Test
  fun `updateDetails - reuses event validation contact details for a schedule notification`() {
    val offender = createOffender(UUID.randomUUID(), OffenderStatus.VERIFIED)
    val contactDetails = makeContactDetails(offender.crn).copy(events = listOf(anEvent))
    stubUpdateInfo(offender)
    whenever(offenderRepository.findByIdForUpdate(offender.id)).thenReturn(Optional.of(offender))
    whenever(offenderRepository.save(offender)).thenReturn(offender)
    whenever(ndiliusApiClient.getContactDetailsStrict(offender.crn)).thenReturn(contactDetails)

    val result = resource.updateDetails(
      offender.uuid,
      OffenderDetailsUpdateRequest(
        checkinSchedule = CheckinScheduleUpdateRequest("XYZ0111", clock.today().plusDays(14), CheckinInterval.TWO_WEEKS),
        currentEvent = anEvent.number,
      ),
    )

    assertEquals(HttpStatus.OK, result.statusCode)
    verify(ndiliusApiClient, times(1)).getContactDetailsStrict(offender.crn)
    verify(practitionerReconciliationService).reconcile(offender, contactDetails)
    verify(notificationService).sendCheckinScheduleChangedNotification(offender.id, offender.dto(), true, contactDetails, clock.today().plusDays(14))
  }

  @Test
  fun `updateDetails - saves schedule when notification contact details are missing`() {
    val offender = createOffender(UUID.randomUUID(), OffenderStatus.VERIFIED)
    stubUpdateInfo(offender)
    whenever(offenderRepository.findByIdForUpdate(offender.id)).thenReturn(Optional.of(offender))
    whenever(offenderRepository.save(offender)).thenReturn(offender)
    whenever(ndiliusApiClient.getContactDetailsStrict(offender.crn)).thenReturn(null)

    val result = resource.updateDetails(
      offender.uuid,
      OffenderDetailsUpdateRequest(CheckinScheduleUpdateRequest("XYZ0111", clock.today().plusDays(14), CheckinInterval.TWO_WEEKS)),
    )

    assertEquals(HttpStatus.OK, result.statusCode)
    verify(offenderRepository).save(offender)
    verify(notificationService, never()).sendCheckinScheduleChangedNotification(any(), any(), any(), any(), anyOrNull())
  }

  @Test
  fun `updateDetails - saves schedule when notification contact lookup fails`() {
    val offender = createOffender(UUID.randomUUID(), OffenderStatus.VERIFIED)
    stubUpdateInfo(offender)
    whenever(offenderRepository.findByIdForUpdate(offender.id)).thenReturn(Optional.of(offender))
    whenever(offenderRepository.save(offender)).thenReturn(offender)
    whenever(ndiliusApiClient.getContactDetailsStrict(offender.crn)).thenThrow(IllegalStateException("NDelius unavailable"))

    val result = resource.updateDetails(
      offender.uuid,
      OffenderDetailsUpdateRequest(CheckinScheduleUpdateRequest("XYZ0111", clock.today().plusDays(14), CheckinInterval.TWO_WEEKS)),
    )

    assertEquals(HttpStatus.OK, result.statusCode)
    verify(offenderRepository).save(offender)
    verify(notificationService, never()).sendCheckinScheduleChangedNotification(any(), any(), any(), any(), anyOrNull())
  }

  @Test
  fun `updateDetails - saves a selected event after validating it against NDelius`() {
    val uuid = UUID.randomUUID()
    val offender = createOffender(uuid, OffenderStatus.VERIFIED)
    val contactDetails = ContactDetails(
      crn = offender.crn,
      name = Name("John", "Doe"),
      dateOfBirth = LocalDate.of(1980, 1, 1),
      events = listOf(anEvent, anEvent.copy(number = 2L)),
    )
    stubUpdateInfo(offender)
    whenever(offenderRepository.findByIdForUpdate(offender.id)).thenReturn(Optional.of(offender))
    whenever(offenderRepository.save(offender)).thenReturn(offender)
    whenever(ndiliusApiClient.getContactDetailsStrict(offender.crn)).thenReturn(contactDetails)

    val result = resource.updateDetails(uuid, OffenderDetailsUpdateRequest(currentEvent = 2L))

    assertEquals(HttpStatus.OK, result.statusCode)
    assertEquals(2L, result.body?.currentEvent)
    assertEquals(2L, offender.currentEvent)
    verify(offenderRepository).save(offender)
    inOrder(offenderRepository, ndiliusApiClient, entityManager) {
      verify(offenderRepository).findUpdateInfoByUuid(uuid)
      verify(ndiliusApiClient).getContactDetailsStrict(offender.crn)
      verify(offenderRepository).findByIdForUpdate(offender.id)
      verify(entityManager).refresh(offender)
    }
    verify(offenderRepository, never()).findByUuid(any())
  }

  @Test
  fun `updateDetails - does not save stale offender after deactivation during Delius lookup`() {
    val uuid = UUID.randomUUID()
    val loadedOffender = createOffender(uuid, OffenderStatus.VERIFIED).apply { currentEvent = 1L }
    val deactivatedOffender = createOffender(uuid, OffenderStatus.INACTIVE).apply { currentEvent = 1L }
    val contactDetails = ContactDetails(
      crn = loadedOffender.crn,
      name = Name("John", "Doe"),
      dateOfBirth = LocalDate.of(1980, 1, 1),
      events = listOf(anEvent, anEvent.copy(number = 2L)),
    )
    stubUpdateInfo(loadedOffender)
    whenever(offenderRepository.findByIdForUpdate(loadedOffender.id)).thenReturn(Optional.of(deactivatedOffender))
    whenever(ndiliusApiClient.getContactDetailsStrict(loadedOffender.crn)).thenReturn(contactDetails)

    val exception = assertThrows(ResponseStatusException::class.java) {
      resource.updateDetails(uuid, OffenderDetailsUpdateRequest(currentEvent = 2L))
    }

    assertEquals(HttpStatus.BAD_REQUEST, exception.statusCode)
    verify(offenderRepository, never()).save(any())
    verify(checkinCreationService, never()).createCheckin(any(), any(), any())
    verify(offenderRepository, never()).findByUuid(any())
  }

  @Test
  fun `updateDetails - rejects event selection when feature is disabled`() {
    val uuid = UUID.randomUUID()
    val offender = createOffender(uuid, OffenderStatus.VERIFIED)
    whenever(appConfig.esup2305DeliusEventSelection).thenReturn(false)
    stubUpdateInfo(offender)

    val exception = assertThrows(ResponseStatusException::class.java) {
      resource.updateDetails(uuid, OffenderDetailsUpdateRequest(currentEvent = 2L))
    }

    assertEquals(HttpStatus.BAD_REQUEST, exception.statusCode)
    verify(ndiliusApiClient, never()).getContactDetailsStrict(any())
    verify(offenderRepository, never()).save(any())
    verify(offenderRepository, never()).findByIdForUpdate(any())
  }

  @Test
  fun `updateDetails - missing offender is rejected before loading an entity`() {
    val exception = assertThrows(ResponseStatusException::class.java) {
      resource.updateDetails(UUID.randomUUID(), OffenderDetailsUpdateRequest(currentEvent = 2L))
    }

    assertEquals(HttpStatus.NOT_FOUND, exception.statusCode)
    verify(offenderRepository, never()).findByUuid(any())
    verify(offenderRepository, never()).findByIdForUpdate(any())
    verify(ndiliusApiClient, never()).getContactDetailsStrict(any())
  }

  @Test
  fun `updateDetails - inactive offender is rejected before loading an entity`() {
    val offender = createOffender(UUID.randomUUID(), OffenderStatus.INACTIVE)
    stubUpdateInfo(offender)

    val exception = assertThrows(ResponseStatusException::class.java) {
      resource.updateDetails(offender.uuid, OffenderDetailsUpdateRequest(currentEvent = 2L))
    }

    assertEquals(HttpStatus.BAD_REQUEST, exception.statusCode)
    verify(offenderRepository, never()).findByUuid(any())
    verify(offenderRepository, never()).findByIdForUpdate(any())
    verify(ndiliusApiClient, never()).getContactDetailsStrict(any())
  }

  @Test
  fun `scheduleAdHocCheckin - creates today's checkin with questions using canonical CRN`() {
    val uuid = UUID.randomUUID()
    val offender = createOffender(uuid, OffenderStatus.VERIFIED, CheckinMode.AD_HOC).apply {
      firstCheckin = clock.today().minusDays(1)
    }
    val questions = mock<AssignCustomQuestionsRequest>()
    val checkin = mock<OffenderCheckin>()
    val contactDetails = GeneratingStubDataProvider().provideCase(offender.crn)
    whenever(offenderRepository.findByUuid(uuid)).thenReturn(Optional.of(offender))
    whenever(offenderRepository.findByCrn(offender.crn)).thenReturn(Optional.of(offender))
    whenever(offenderRepository.findByIdForUpdate(offender.id)).thenReturn(Optional.of(offender))
    whenever(offenderRepository.save(offender)).thenReturn(offender)
    whenever(offenderRepository.maybeUpdate(any(), any(), any(), any())).thenReturn(1)
    whenever(checkinRepository.findAllByOffenderAndDueDate(offender, clock.today()))
      .thenReturn(emptyList())
      .thenReturn(emptyList())
    whenever(ndiliusApiClient.getContactDetailsStrict(offender.crn)).thenReturn(contactDetails)
    whenever(checkinCreationService.createCheckinForOffender(offender, clock.today(), "XYZ0111", contactDetails)).thenReturn(checkin)

    val response = resource.scheduleAdHocCheckin(
      " ${offender.crn.lowercase()} ",
      ScheduleAdHocCheckinRequest("XYZ0111", clock.today(), questions),
    )

    assertEquals(HttpStatus.OK, response.statusCode)
    verify(checkinCreationService).createCheckinForOffender(offender, clock.today(), "XYZ0111", contactDetails)
    verify(questionService).assignCustomQuestions(offender.crn, questions)
    verify(notificationService).sendAdHocCheckinScheduledNotification(offender.id, offender.dto(), contactDetails, clock.today())
  }

  @Test
  fun `scheduleAdHocCheckin - assigns future questions using canonical CRN and sends booking notification`() {
    val uuid = UUID.randomUUID()
    val offender = createOffender(uuid, OffenderStatus.VERIFIED, CheckinMode.AD_HOC).apply {
      firstCheckin = null
    }
    val contactDetails = GeneratingStubDataProvider().provideCase(offender.crn)
    val scheduledDate = clock.today().plusDays(3)
    val questions = mock<AssignCustomQuestionsRequest>()
    whenever(offenderRepository.findByUuid(uuid)).thenReturn(Optional.of(offender))
    whenever(offenderRepository.findByCrn(offender.crn)).thenReturn(Optional.of(offender))
    whenever(offenderRepository.findByIdForUpdate(offender.id)).thenReturn(Optional.of(offender))
    whenever(offenderRepository.save(offender)).thenReturn(offender)
    whenever(offenderRepository.maybeUpdate(any(), any(), any(), any())).thenReturn(1)
    whenever(ndiliusApiClient.getContactDetailsStrict(offender.crn)).thenReturn(contactDetails)

    val response = resource.scheduleAdHocCheckin(
      " ${offender.crn.lowercase()} ",
      ScheduleAdHocCheckinRequest("XYZ0111", scheduledDate, questions),
    )

    assertEquals(HttpStatus.OK, response.statusCode)
    verify(questionService).assignCustomQuestions(offender.crn, questions)
    verify(notificationService).sendAdHocCheckinScheduledNotification(offender.id, offender.dto(), contactDetails, scheduledDate)
  }

  @Test
  fun `scheduleAdHocCheckin - sends date change notification for a booked check-in`() {
    val offender = createOffender(UUID.randomUUID(), OffenderStatus.VERIFIED, CheckinMode.AD_HOC).apply {
      firstCheckin = clock.today().plusDays(3)
    }
    val contactDetails = GeneratingStubDataProvider().provideCase(offender.crn)
    val newDate = clock.today().plusDays(7)
    whenever(offenderRepository.findByCrn(offender.crn)).thenReturn(Optional.of(offender))
    whenever(offenderRepository.findByIdForUpdate(offender.id)).thenReturn(Optional.of(offender))
    whenever(offenderRepository.maybeUpdate(any(), any(), any(), any())).thenReturn(1)
    whenever(ndiliusApiClient.getContactDetailsStrict(offender.crn)).thenReturn(contactDetails)

    resource.scheduleAdHocCheckin(offender.crn, ScheduleAdHocCheckinRequest("XYZ0111", newDate))

    verify(notificationService).sendCheckinScheduleChangedNotification(offender.id, offender.dto(), false, contactDetails, newDate)
    verify(notificationService, never()).sendAdHocCheckinScheduledNotification(any(), any(), any(), any())
  }

  @Test
  fun `scheduleAdHocCheckin - notification uses saved preference when offender is refreshed afterwards`() {
    val offender = createOffender(UUID.randomUUID(), OffenderStatus.VERIFIED, CheckinMode.AD_HOC).apply {
      firstCheckin = clock.today().plusDays(3)
    }
    val contactDetails = GeneratingStubDataProvider().provideCase(offender.crn)
    val newDate = clock.today().plusDays(7)
    val savedSnapshot = offender.dto().copy(firstCheckin = newDate)
    whenever(offenderRepository.findByCrn(offender.crn)).thenReturn(Optional.of(offender))
    whenever(offenderRepository.findByIdForUpdate(offender.id)).thenReturn(Optional.of(offender))
    whenever(offenderRepository.maybeUpdate(any(), any(), any(), any())).thenAnswer {
      offender.firstCheckin = newDate
      1
    }
    whenever(ndiliusApiClient.getContactDetailsStrict(offender.crn)).thenReturn(contactDetails)
    doAnswer {
      offender.contactPreference = ContactPreference.EMAIL
    }.whenever(upcomingCheckinService).scheduleNext(eq(offender.id), anyOrNull())

    resource.scheduleAdHocCheckin(offender.crn, ScheduleAdHocCheckinRequest("XYZ0111", newDate))

    verify(notificationService).sendCheckinScheduleChangedNotification(offender.id, savedSnapshot, false, contactDetails, newDate)
  }

  @Test
  fun `scheduleAdHocCheckin - booking notification uses the saved preference`() {
    val offender = createOffender(UUID.randomUUID(), OffenderStatus.VERIFIED, CheckinMode.AD_HOC).apply {
      firstCheckin = null
    }
    val contactDetails = GeneratingStubDataProvider().provideCase(offender.crn)
    val newDate = clock.today().plusDays(7)
    val savedSnapshot = offender.dto().copy(firstCheckin = newDate)
    whenever(offenderRepository.findByCrn(offender.crn)).thenReturn(Optional.of(offender))
    whenever(offenderRepository.findByIdForUpdate(offender.id)).thenReturn(Optional.of(offender))
    whenever(offenderRepository.maybeUpdate(any(), any(), any(), any())).thenAnswer {
      offender.firstCheckin = newDate
      1
    }
    whenever(ndiliusApiClient.getContactDetailsStrict(offender.crn)).thenReturn(contactDetails)
    doAnswer {
      offender.contactPreference = ContactPreference.EMAIL
    }.whenever(upcomingCheckinService).scheduleNext(eq(offender.id), anyOrNull())

    resource.scheduleAdHocCheckin(offender.crn, ScheduleAdHocCheckinRequest("XYZ0111", newDate))

    verify(notificationService).sendAdHocCheckinScheduledNotification(offender.id, savedSnapshot, contactDetails, newDate)
  }

  @Test
  fun `scheduleAdHocCheckin - does not create today's checkin for ineligible contact`() {
    val ineligibleContactDetails = listOf(
      ContactDetails(
        crn = "X123456",
        name = Name("John", "Doe"),
        dateOfBirth = LocalDate.of(1980, 1, 1),
        events = emptyList(),
      ),
      ContactDetails(
        crn = "X123456",
        name = Name("John", "Doe"),
        dateOfBirth = LocalDate.of(1980, 1, 1),
        events = listOf(anEvent),
        contactSuspended = true,
      ),
    )

    for (contactDetails in ineligibleContactDetails) {
      val uuid = UUID.randomUUID()
      val offender = createOffender(uuid, OffenderStatus.VERIFIED, CheckinMode.AD_HOC).apply {
        firstCheckin = clock.today().plusDays(1)
      }
      whenever(offenderRepository.findByCrn(offender.crn)).thenReturn(Optional.of(offender))
      whenever(checkinRepository.findAllByOffenderAndStatus(offender, CheckinStatus.CREATED)).thenReturn(emptyList())
      whenever(offenderRepository.maybeUpdate(any(), any(), any(), any())).thenReturn(1)
      whenever(
        checkinRepository.findAllByOffenderAndDueDate(offender, clock.today()),
      ).thenReturn(emptyList())
      whenever(ndiliusApiClient.getContactDetailsStrict(offender.crn)).thenReturn(contactDetails)

      val exception = assertThrows(ResponseStatusException::class.java) {
        resource.scheduleAdHocCheckin(offender.crn, ScheduleAdHocCheckinRequest("XYZ0111", clock.today()))
      }

      assertEquals(HttpStatus.BAD_REQUEST, exception.statusCode)
    }

    verify(checkinCreationService, times(0)).createCheckinForOffender(any(), any(), any(), any())
  }

  private fun checkinWithStatus(status: CheckinStatus) = mock<uk.gov.justice.digital.hmpps.esupervisionapi.v2.OffenderCheckin>().also {
    whenever(it.status).thenReturn(status)
  }

  private fun stubUpdateInfo(offender: Offender) {
    val info = object : OffenderRepository.IOffenderUpdateInfo {
      override val id = offender.id
      override val uuid = offender.uuid
      override val crn = offender.crn
      override val status = offender.status
    }
    whenever(offenderRepository.findUpdateInfoByUuid(offender.uuid)).thenReturn(Optional.of(info))
  }

  private fun updateFirstCheckinToToday(offender: Offender): ResponseEntity<OffenderSummaryDto> {
    stubUpdateInfo(offender)
    whenever(offenderRepository.findByIdForUpdate(offender.id)).thenReturn(Optional.of(offender))
    whenever(offenderRepository.save(offender)).thenReturn(offender)
    val scheduleUpdate = CheckinScheduleUpdateRequest("XYZ0111", clock.today(), CheckinInterval.FOUR_WEEKS)
    return resource.updateDetails(offender.uuid, OffenderDetailsUpdateRequest(scheduleUpdate))
  }

  // A stop then a restart on the same day leaves a person with several check-in rows for today. The
  // update must still go through; the single-row lookup it used to make failed with a 500 instead.
  @Test
  fun `updateDetails - a cancelled and an open check in exist today - updates without creating another`() {
    val offender = createOffender(UUID.randomUUID(), OffenderStatus.VERIFIED)
    offender.firstCheckin = LocalDate.now(clock).minusDays(3)
    val todaysCheckins = listOf(checkinWithStatus(CheckinStatus.CANCELLED), checkinWithStatus(CheckinStatus.CREATED))
    whenever(checkinRepository.findAllByOffenderAndDueDate(offender, clock.today())).thenReturn(todaysCheckins)

    val result = updateFirstCheckinToToday(offender)

    verify(checkinCreationService, never()).createCheckin(any(), any(), any())
    assertEquals(HttpStatus.OK, result.statusCode)
    assertEquals(CheckinInterval.FOUR_WEEKS, result.body?.checkinInterval)
  }

  // Stopping check-ins leaves today's as a cancelled row. That is not a check-in the person can
  // complete, so moving their first check-in to today must still create one.
  @Test
  fun `updateDetails - only cancelled check ins exist today - creates today's check in`() {
    val offender = createOffender(UUID.randomUUID(), OffenderStatus.VERIFIED)
    offender.firstCheckin = LocalDate.now(clock).minusDays(3)
    val todaysCheckins = listOf(checkinWithStatus(CheckinStatus.CANCELLED), checkinWithStatus(CheckinStatus.EXPIRED))
    whenever(checkinRepository.findAllByOffenderAndDueDate(offender, clock.today())).thenReturn(todaysCheckins)

    val result = updateFirstCheckinToToday(offender)

    verify(checkinCreationService, times(1)).createCheckin(eq(offender.uuid), eq(clock.today()), eq("XYZ0111"))
    assertEquals(HttpStatus.OK, result.statusCode)
  }

  @Test
  fun `updateDetails - an offender whose setup isn't complete gets no check-in when their first check-in moves to today`() {
    val offender = createOffender(UUID.randomUUID(), OffenderStatus.INITIAL)
    offender.firstCheckin = LocalDate.now(clock).plusDays(3)

    val result = updateFirstCheckinToToday(offender)

    verify(checkinCreationService, never()).createCheckin(any(), any(), any())
    assertEquals(HttpStatus.OK, result.statusCode)
  }

  @Test
  fun `updateDetails - no update`() {
    val uuid = UUID.randomUUID()
    val offender = createOffender(uuid, OffenderStatus.VERIFIED)

    stubUpdateInfo(offender)
    whenever(offenderRepository.findByIdForUpdate(offender.id)).thenReturn(Optional.of(offender))
    whenever(offenderRepository.save(offender)).thenReturn(offender)

    val result = resource.updateDetails(uuid, OffenderDetailsUpdateRequest(checkinSchedule = null))

    verify(checkinCreationService, times(0)).createCheckin(any(), any(), any())
    assertEquals(HttpStatus.NO_CONTENT, result.statusCode)
  }

  @Test
  fun `updateDetails - checkin mode switch`() {
    val uuid = UUID.randomUUID()
    val offender = createOffender(uuid, OffenderStatus.VERIFIED)

    stubUpdateInfo(offender)
    whenever(offenderRepository.findByIdForUpdate(offender.id)).thenReturn(Optional.of(offender))
    whenever(offenderRepository.save(offender)).thenReturn(offender)

    val scheduleUpdate = CheckinScheduleUpdateRequest(
      mode = CheckinMode.AD_HOC,
      requestedBy = "BOB",
      checkinInterval = CheckinInterval.FOUR_WEEKS,
      firstCheckin = clock.today().plusDays(1),
    )
    var ex = assertThrows(ResponseStatusException::class.java) {
      resource.updateDetails(uuid, OffenderDetailsUpdateRequest(checkinSchedule = scheduleUpdate))
    }
    assertTrue(ex.statusCode.is4xxClientError)

    val result = resource.updateDetails(uuid, OffenderDetailsUpdateRequest(checkinSchedule = scheduleUpdate.copy(checkinInterval = null)))
    verify(checkinCreationService, times(0)).createCheckin(any(), any(), any())
    assertEquals(HttpStatus.OK, result.statusCode)

    val nullDateResult = resource.updateDetails(
      uuid,
      OffenderDetailsUpdateRequest(
        checkinSchedule = scheduleUpdate.copy(firstCheckin = null, checkinInterval = null),
      ),
    )
    assertEquals(HttpStatus.OK, nullDateResult.statusCode)
    assertNull(nullDateResult.body?.firstCheckin)
  }

  @Test
  fun `updateDetails - successful contact preference update`() {
    val uuid = UUID.randomUUID()
    val offender = createOffender(uuid, OffenderStatus.VERIFIED).apply {
      contactPreference = ContactPreference.PHONE
    }

    stubUpdateInfo(offender)
    whenever(offenderRepository.findByIdForUpdate(offender.id)).thenReturn(Optional.of(offender))
    whenever(offenderRepository.save(offender)).thenReturn(offender)

    val preferenceUpdate = ContactPreferenceUpdateRequest("XYZ0111", ContactPreference.EMAIL)

    val result = resource.updateDetails(
      uuid,
      OffenderDetailsUpdateRequest(checkinSchedule = null, contactPreference = preferenceUpdate),
    )

    verify(offenderRepository).save(offender)
    assertEquals(HttpStatus.OK, result.statusCode)
    assertEquals(ContactPreference.EMAIL, result.body?.contactPreference)
    assertEquals(ContactPreference.EMAIL, offender.contactPreference)
  }

  @Test
  fun `getOffenderByCrn - success`() {
    val offender = createOffender(UUID.randomUUID(), OffenderStatus.VERIFIED)
    whenever(offenderRepository.findByCrn(offender.crn)).thenReturn(Optional.of(offender))
    whenever(ndiliusApiClient.getContactDetails(offender.crn)).thenAnswer { GeneratingStubDataProvider().provideCase(crn = offender.crn) }

    val resultWithoutDetails = resource.getOffenderByCrn(offender.crn, includePersonalDetails = false)
    assertNotNull(resultWithoutDetails.body)
    assertNull(resultWithoutDetails.body?.details)
    verify(ndiliusApiClient, times(0)).getContactDetails(offender.crn)

    val resultWithDetails = resource.getOffenderByCrn(offender.crn, includePersonalDetails = true)
    assertNotNull(resultWithDetails.body?.details)
    verify(ndiliusApiClient, times(1)).getContactDetails(offender.crn)
  }

  @Test
  fun `getOffenderByCrn does not presign a photo for an INITIAL offender`() {
    val offender = createOffender(UUID.randomUUID(), OffenderStatus.INITIAL)
    whenever(offenderRepository.findByCrn(offender.crn)).thenReturn(Optional.of(offender))

    val result = resource.getOffenderByCrn(offender.crn, includePersonalDetails = false)

    assertEquals(HttpStatus.OK, result.statusCode)
    assertNull(result.body?.photoUrl)
    verify(offenderPhotoClient, never()).presignRead(any())
  }

  @Test
  fun `getOffenderHeaderByCrn - success - does not require local offender`() {
    val crn = "X123456"

    val headerDetails = OffenderHeaderDetails(
      crn = crn,
      dateOfBirth = LocalDate.of(1980, 1, 1),
      tierScore = "D2",
      tierProvisional = null,
      tierDetailsLink = "https://tier.link/$crn",
      overallRisk = "VERY_HIGH",
    )
    whenever(offenderService.getHeaderDetails(crn)).thenAnswer { headerDetails }

    val result = resource.getOffenderHeaderByCrn(crn)
    verify(offenderService, times(1)).getHeaderDetails(crn)
    verify(offenderRepository, times(0)).findByCrn(any())
    assertNotNull(result.body)
    assertEquals(headerDetails.crn, result.body?.crn)
    assertEquals(headerDetails.dateOfBirth, result.body?.dateOfBirth)
    assertEquals(headerDetails.tierScore, result.body?.tierScore)
    assertEquals(headerDetails.tierDetailsLink, result.body?.tierDetailsLink)
    assertEquals(headerDetails.overallRisk, result.body?.overallRisk)
  }

  @Test
  fun `getOffenderHeaderByCrn - crn not found in ndelius - propagates 404`() {
    val crn = "Y124365"
    whenever(offenderService.getHeaderDetails(crn)).thenAnswer {
      throw ResponseStatusException(
        HttpStatus.NOT_FOUND,
        "Could not find contact details in NDelius for $crn.",
      )
    }

    val exception = assertThrows(ResponseStatusException::class.java) {
      resource.getOffenderHeaderByCrn(crn)
    }

    assertEquals(HttpStatus.NOT_FOUND, exception.statusCode)
    assertEquals("Could not find contact details in NDelius for $crn.", exception.reason)
  }

  // ========================================
  // Personal Details Lookup Tests
  // ========================================

  @Test
  fun `getPersonalDetailsByCrn - happy path - returns details without requiring local offender`() {
    val crn = "x123456"
    val event = Event(
      number = 2L,
      mainOffence = CodedDescription("04300", "Abstracting electricity - 04300"),
      sentence = Event.Sentence(
        date = LocalDate.of(2026, 10, 26),
        description = "Adult Custody < 12m",
        expectedEndDate = LocalDate.of(2027, 9, 25),
        length = 11,
        lengthUnit = "Months",
      ),
    )
    val contactDetails = uk.gov.justice.digital.hmpps.esupervisionapi.v2.ContactDetails(
      crn = "X123456",
      name = uk.gov.justice.digital.hmpps.esupervisionapi.v2.Name("John", "Doe"),
      dateOfBirth = LocalDate.of(1980, 1, 1),
      mobile = "07700900123",
      email = "john.doe@example.com",
      events = listOf(event),
    )
    whenever(ndiliusApiClient.getContactDetails("X123456")).thenReturn(contactDetails)

    val result = resource.getPersonalDetailsByCrn(crn)

    assertEquals(HttpStatus.OK, result.statusCode)
    assertEquals("X123456", result.body?.crn)
    assertEquals("John", result.body?.name?.forename)
    assertEquals("07700900123", result.body?.mobile)
    assertEquals("john.doe@example.com", result.body?.email)
    assertEquals(listOf(event), result.body?.events)
    verify(offenderRepository, times(0)).findByCrn(any())
  }

  @Test
  fun `getPersonalDetailsByCrn - hides event choices when selection feature is disabled`() {
    whenever(appConfig.esup2305DeliusEventSelection).thenReturn(false)
    val contactDetails = uk.gov.justice.digital.hmpps.esupervisionapi.v2.ContactDetails(
      crn = "X123456",
      name = uk.gov.justice.digital.hmpps.esupervisionapi.v2.Name("John", "Doe"),
      dateOfBirth = LocalDate.of(1980, 1, 1),
      events = listOf(anEvent),
    )
    whenever(ndiliusApiClient.getContactDetails("X123456")).thenReturn(contactDetails)

    val result = resource.getPersonalDetailsByCrn("X123456")

    assertEquals(HttpStatus.OK, result.statusCode)
    assertEquals(emptyList<Event>(), result.body?.events)
  }

  @Test
  fun `getPersonalDetailsByCrn - not found in nDelius - returns 404`() {
    whenever(ndiliusApiClient.getContactDetails("X999999")).thenReturn(null)

    val result = resource.getPersonalDetailsByCrn("X999999")

    assertEquals(HttpStatus.NOT_FOUND, result.statusCode)
  }

  // ========================================
  // Practitioner Details Lookup Tests
  // ========================================

  @Test
  fun `getPractitionerDetailsByCrn - happy path - returns practitioner without requiring local offender`() {
    val crn = "x123456"
    val practitioner = uk.gov.justice.digital.hmpps.esupervisionapi.v2.PractitionerDetails(
      code = "N01A001",
      name = uk.gov.justice.digital.hmpps.esupervisionapi.v2.Name("Jane", "Smith"),
      email = "jane.smith@example.com",
      unallocated = false,
      username = "AUTH_USER",
      probationDeliveryUnit = uk.gov.justice.digital.hmpps.esupervisionapi.v2.OrganizationalUnit(
        code = "N01PDU",
        description = "London North PDU",
      ),
    )
    val contactDetails = uk.gov.justice.digital.hmpps.esupervisionapi.v2.ContactDetails(
      crn = "X123456",
      name = uk.gov.justice.digital.hmpps.esupervisionapi.v2.Name("John", "Doe"),
      dateOfBirth = LocalDate.of(1980, 1, 1),
      practitioner = practitioner,
    )
    whenever(ndiliusApiClient.getContactDetails("X123456")).thenReturn(contactDetails)

    val result = resource.getPractitionerDetailsByCrn(crn)

    assertEquals(HttpStatus.OK, result.statusCode)
    assertEquals("N01A001", result.body?.code)
    assertEquals("Jane", result.body?.name?.forename)
    assertEquals("jane.smith@example.com", result.body?.email)
    assertEquals(false, result.body?.unallocated)
    assertEquals("AUTH_USER", result.body?.username)
    assertEquals("N01PDU", result.body?.probationDeliveryUnit?.code)
    assertEquals("London North PDU", result.body?.probationDeliveryUnit?.description)
    verify(offenderRepository, times(0)).findByCrn(any())
  }

  @Test
  fun `getPractitionerDetailsByCrn - crn not found in nDelius - returns 404`() {
    whenever(ndiliusApiClient.getContactDetails("X999999")).thenReturn(null)

    val result = resource.getPractitionerDetailsByCrn("X999999")

    assertEquals(HttpStatus.NOT_FOUND, result.statusCode)
  }

  @Test
  fun `getPractitionerDetailsByCrn - no practitioner allocated - returns 404`() {
    val contactDetails = uk.gov.justice.digital.hmpps.esupervisionapi.v2.ContactDetails(
      crn = "X123456",
      name = uk.gov.justice.digital.hmpps.esupervisionapi.v2.Name("John", "Doe"),
      dateOfBirth = LocalDate.of(1980, 1, 1),
      practitioner = null,
    )
    whenever(ndiliusApiClient.getContactDetails("X123456")).thenReturn(contactDetails)

    val result = resource.getPractitionerDetailsByCrn("X123456")

    assertEquals(HttpStatus.NOT_FOUND, result.statusCode)
  }

  // ========================================
  // Update Contact Details Tests
  // ========================================

  @Test
  fun `updateContactDetails - happy path - forwards request and returns updated record`() {
    val crn = "x123456"
    val request = ContactDetailsUpdateRequest(practitionerId = "AUTH_USER", mobile = "07700900123", email = "john.smith@example.com")
    val response = ContactDetailsUpdateResponse(crn = "X123456", mobile = request.mobile, email = request.email)
    whenever(ndiliusApiClient.updateContactDetails("X123456", request)).thenReturn(response)

    val binding = BeanPropertyBindingResult(request, "request")
    val result = resource.updateContactDetails(crn, request, binding)

    assertEquals(HttpStatus.OK, result.statusCode)
    assertEquals(response, result.body)
    verify(ndiliusApiClient).updateContactDetails(eq("X123456"), eq(request))
  }

  @Test
  fun `updateContactDetails - no fields provided - no-op and does not call ndilius`() {
    val request = ContactDetailsUpdateRequest(practitionerId = "AUTH_USER", mobile = null, email = null)
    val binding = BeanPropertyBindingResult(request, "request")

    val result = resource.updateContactDetails("X123456", request, binding)

    assertEquals(HttpStatus.NO_CONTENT, result.statusCode)
    verify(ndiliusApiClient, times(0)).updateContactDetails(any(), any())
  }

  @Test
  fun `updateContactDetails - offender not registered locally - still forwards to ndilius`() {
    val crn = "X999999"
    val request = ContactDetailsUpdateRequest(practitionerId = "AUTH_USER", mobile = "07700900123", email = null)
    val response = ContactDetailsUpdateResponse(crn = "X999999", mobile = request.mobile, email = request.email)
    whenever(ndiliusApiClient.updateContactDetails("X999999", request)).thenReturn(response)

    val binding = BeanPropertyBindingResult(request, "request")
    val result = resource.updateContactDetails(crn, request, binding)

    assertEquals(HttpStatus.OK, result.statusCode)
    assertEquals(response, result.body)
    verify(ndiliusApiClient).updateContactDetails(eq("X999999"), eq(request))
  }

  @Test
  fun `updateContactDetails - CRN not found in ndilius - propagates 404`() {
    val crn = "x123456"
    val request = ContactDetailsUpdateRequest(practitionerId = "AUTH_USER", mobile = "07700900123", email = null)
    whenever(ndiliusApiClient.updateContactDetails("X123456", request)).thenThrow(
      ResponseStatusException(HttpStatus.NOT_FOUND, "Contact details not found in NDelius for X123456."),
    )

    val binding = BeanPropertyBindingResult(request, "request")
    val exception = assertThrows(ResponseStatusException::class.java) {
      resource.updateContactDetails(crn, request, binding)
    }

    assertEquals(HttpStatus.NOT_FOUND, exception.statusCode)
    assertEquals("Contact details not found in NDelius for X123456.", exception.reason)
  }

  @Test
  fun `updateContactDetails - validation error - returns 400`() {
    val request = ContactDetailsUpdateRequest(practitionerId = "AUTH_USER", mobile = "07700900123", email = "not-an-email")
    val binding = BeanPropertyBindingResult(request, "request").apply {
      rejectValue("email", "Email", "must be a well-formed email address")
    }

    val exception = assertThrows(ResponseStatusException::class.java) {
      resource.updateContactDetails("X123456", request, binding)
    }

    assertEquals(HttpStatus.BAD_REQUEST, exception.statusCode)
    verify(ndiliusApiClient, times(0)).updateContactDetails(any(), any())
  }

  // ========================================
  // Eligibility Tests
  // ========================================

  @Test
  fun `getEligibilityByCrn - eligible - returns eligible response`() {
    val crn = "x123456"
    whenever(ndiliusApiClient.getContactDetailsStrict(any())).thenReturn(makeContactDetails(crn))
    whenever(eligibilityEvaluationEngine.activeRuleSet).thenReturn(DEFAULT_RULE_SET)
    whenever(eligibilityEvaluationEngine.newFetchCache(any())).thenReturn(mock<EligibilityEvaluationEngine.FetchCache>())
    whenever(eligibilityEvaluationEngine.evaluate(any(), any(), any<EligibilityEvaluationEngine.FetchCache>())).thenReturn(
      java.util.concurrent.CompletableFuture.completedFuture(
        EligibilityResult(outcome = EligibilityCheckOutcome.ELIGIBLE, dashboardMessage = null, triggeredRuleCode = null),
      ),
    )

    val response = resource.getEligibilityByCrn(crn).join()

    assertEquals(HttpStatus.OK, response.statusCode)
    assertEquals(EligibilityCheckResponseOutcome.ELIGIBLE, response.body?.outcome)
    assertNull(response.body?.message)
  }

  @Test
  fun `getEligibilityByCrn - not eligible - returns reason message`() {
    val crn = "X123456"
    whenever(ndiliusApiClient.getContactDetailsStrict(any())).thenReturn(makeContactDetails(crn))
    whenever(eligibilityEvaluationEngine.activeRuleSet).thenReturn(DEFAULT_RULE_SET)
    whenever(eligibilityEvaluationEngine.newFetchCache(any())).thenReturn(mock<EligibilityEvaluationEngine.FetchCache>())
    whenever(eligibilityEvaluationEngine.evaluate(any(), any(), any<EligibilityEvaluationEngine.FetchCache>())).thenReturn(
      java.util.concurrent.CompletableFuture.completedFuture(
        EligibilityResult(
          outcome = EligibilityCheckOutcome.INELIGIBLE,
          dashboardMessage = "Not eligible: person is recorded as deceased.",
          triggeredRuleCode = "IS_ALIVE",
        ),
      ),
    )

    val response = resource.getEligibilityByCrn(crn).join()

    assertEquals(HttpStatus.OK, response.statusCode)
    assertEquals(EligibilityCheckResponseOutcome.INELIGIBLE, response.body?.outcome)
    assertEquals("Not eligible: person is recorded as deceased.", response.body?.message)
  }

  @ParameterizedTest
  @ValueSource(ints = [0, 1, 2])
  fun `getEligibilityByCrn - missing manual data - returns unknown`(wrapperCount: Int) {
    val crn = "X123456"
    var failure: Throwable = EligibilityDataUnavailableException("DEVICE_RESTRICTION", "MANUAL", RuntimeException("Missing data"))
    repeat(wrapperCount) { failure = CompletionException(failure) }
    whenever(ndiliusApiClient.getContactDetailsStrict(any())).thenReturn(makeContactDetails(crn))
    whenever(eligibilityEvaluationEngine.activeRuleSet).thenReturn(DEFAULT_RULE_SET)
    whenever(eligibilityEvaluationEngine.newFetchCache(any())).thenReturn(mock<EligibilityEvaluationEngine.FetchCache>())
    whenever(eligibilityEvaluationEngine.evaluate(any(), any(), any<EligibilityEvaluationEngine.FetchCache>())).thenReturn(
      CompletableFuture.failedFuture(failure),
    )

    val response = resource.getEligibilityByCrn(crn).join()

    assertEquals(HttpStatus.OK, response.statusCode)
    assertEquals(EligibilityCheckResponseOutcome.UNKNOWN, response.body?.outcome)
  }

  @Test
  fun `getEligibilityByCrn - missing upstream data - propagates failure`() {
    val crn = "X123456"
    val failure = EligibilityDataUnavailableException("IS_ALIVE", "NDELIUS", RuntimeException("Source unavailable"))
    whenever(ndiliusApiClient.getContactDetailsStrict(any())).thenReturn(makeContactDetails(crn))
    whenever(eligibilityEvaluationEngine.activeRuleSet).thenReturn(DEFAULT_RULE_SET)
    whenever(eligibilityEvaluationEngine.newFetchCache(any())).thenReturn(mock<EligibilityEvaluationEngine.FetchCache>())
    whenever(eligibilityEvaluationEngine.evaluate(any(), any(), any<EligibilityEvaluationEngine.FetchCache>())).thenReturn(
      CompletableFuture.failedFuture(failure),
    )

    val thrown = assertThrows(CompletionException::class.java) { resource.getEligibilityByCrn(crn).join() }

    assertSame(failure, thrown.cause)
  }

  @Test
  fun `getEligibilityByCrn - unrelated failure - propagates original wrapper`() {
    val crn = "X123456"
    val failure = CompletionException(IllegalStateException("Evaluation failed"))
    whenever(ndiliusApiClient.getContactDetailsStrict(any())).thenReturn(makeContactDetails(crn))
    whenever(eligibilityEvaluationEngine.activeRuleSet).thenReturn(DEFAULT_RULE_SET)
    whenever(eligibilityEvaluationEngine.newFetchCache(any())).thenReturn(mock<EligibilityEvaluationEngine.FetchCache>())
    whenever(eligibilityEvaluationEngine.evaluate(any(), any(), any<EligibilityEvaluationEngine.FetchCache>())).thenReturn(
      CompletableFuture.failedFuture(failure),
    )

    val thrown = assertThrows(CompletionException::class.java) { resource.getEligibilityByCrn(crn).join() }

    assertSame(failure, thrown)
  }

  private fun makeContactDetails(crn: String): ContactDetails = ContactDetails(crn = crn, name = Name("John", "Doe"), dateOfBirth = LocalDate.of(1980, 1, 1))

  @Test
  fun `getEligibilityByCrn - itemise - returns full report using shared cache`() {
    val crn = "x123456"
    val fetchCache = mock<EligibilityEvaluationEngine.FetchCache>()
    val rule = mock<OffenderEligibilityRule>()
    whenever(ndiliusApiClient.getContactDetailsStrict(any())).thenReturn(makeContactDetails(crn))
    whenever(rule.source).thenReturn("NDELIUS")
    whenever(rule.code).thenReturn("IS_ALIVE")
    whenever(rule.dataPoint).thenReturn("DECEASED_DATE")
    whenever(rule.ineligibilityMessage).thenReturn("Person is deceased")
    whenever(eligibilityEvaluationEngine.activeRuleSet).thenReturn(DEFAULT_RULE_SET)
    whenever(eligibilityEvaluationEngine.newFetchCache(any())).thenReturn(fetchCache)
    whenever(eligibilityEvaluationEngine.evaluate(any(), any(), any<EligibilityEvaluationEngine.FetchCache>())).thenReturn(
      java.util.concurrent.CompletableFuture.completedFuture(
        EligibilityResult(
          outcome = EligibilityCheckOutcome.INELIGIBLE,
          dashboardMessage = "Person is deceased",
          triggeredRuleCode = "IS_ALIVE",
        ),
      ),
    )
    whenever(eligibilityEvaluationEngine.itemise(any(), any(), any<EligibilityEvaluationEngine.FetchCache>())).thenReturn(
      java.util.concurrent.CompletableFuture.completedFuture(
        listOf(rule to EligibilityRuleOutcome.NOT_ELIGIBLE),
      ),
    )

    val response = resource.getEligibilityByCrn(crn, itemise = true).join()

    assertEquals(HttpStatus.OK, response.statusCode)
    assertEquals(
      EligibilityCheckResponse.RuleResult(
        source = "NDELIUS",
        code = "IS_ALIVE",
        dataPoint = "DECEASED_DATE",
        outcome = EligibilityRuleOutcome.NOT_ELIGIBLE,
        message = "Person is deceased",
      ),
      response.body?.allRules?.single(),
    )
    verify(eligibilityEvaluationEngine).evaluate(any(), any(), any<EligibilityEvaluationEngine.FetchCache>())
    verify(eligibilityEvaluationEngine).itemise(any(), any(), any<EligibilityEvaluationEngine.FetchCache>())
  }

  // ========================================
  // Helper Methods
  // ========================================

  private fun createOffender(uuid: UUID, status: OffenderStatus, checkinMode: CheckinMode = CheckinMode.SCHEDULED) = Offender(
    uuid = uuid,
    crn = "X123456",
    practitionerId = "PRACT001",
    status = status,
    firstCheckin = LocalDate.now(clock),
    checkinInterval = if (checkinMode == CheckinMode.SCHEDULED) CheckinInterval.WEEKLY.duration else null,
    mode = checkinMode,
    createdAt = clock.instant(),
    createdBy = "PRACT001",
    updatedAt = clock.instant(),
    contactPreference = ContactPreference.PHONE,
  )

  private fun mockSetupInfo(pk: Long, setupId: UUID): SetupInfo {
    val setupInfo = mock<SetupInfo>()
    whenever(setupInfo.setupId).thenReturn(setupId)
    whenever(setupInfo.primaryKey).thenReturn(pk)
    return setupInfo
  }
}
