package uk.gov.justice.digital.hmpps.esupervisionapi.v2.jobs

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.mockito.kotlin.any
import org.mockito.kotlin.argThat
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.eq
import org.mockito.kotlin.inOrder
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.same
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.springframework.dao.DataAccessResourceFailureException
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor
import org.springframework.test.util.ReflectionTestUtils
import uk.gov.justice.digital.hmpps.esupervisionapi.config.AppConfig
import uk.gov.justice.digital.hmpps.esupervisionapi.config.Feature
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.ContactDetails
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.INdiliusApiClient
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.JobLog
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.JobLogRepository
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.LatestOffenderSetup
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.Name
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.Offender
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.OffenderRepository
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.OffenderSetupRepository
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.PractitionerDetails
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.PractitionerReconciliationService
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.SetupInfo
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.audit.OffenderAuditEventType
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.domain.CheckinInterval
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.domain.ContactPreference
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.domain.OffenderStatus
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.eligibility.EligibilityCheckOutcome
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.eligibility.EligibilityChecker
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.eligibility.EligibilityEvaluationEngine
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.eligibility.EligibilityResult
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.eligibility.PilotPractitionerLookup
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.eligibility.eligibilityData
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.offender.OffenderDeactivationService
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

class OffenderEligibilitySyncJobTest {

  private val clock = Clock.fixed(Instant.parse("2026-06-01T12:00:00Z"), ZoneId.of("UTC"))
  private val jobLogRepository: JobLogRepository = mock {
    on { saveAndFlush(any<JobLog>()) } doAnswer { it.arguments[0] as JobLog }
  }
  private val offenderRepository: OffenderRepository = mock()
  private val offenderSetupRepository: OffenderSetupRepository = mock()
  private val ndiliusApiClient: INdiliusApiClient = mock()
  private val eligibilityChecker: EligibilityChecker = mock()
  private val practitionerReconciliationService: PractitionerReconciliationService = mock()
  private val deactivationService: OffenderDeactivationService = mock()
  private val appConfig: AppConfig = mock()
  private val offenderEventExecutor: ThreadPoolTaskExecutor = mock()
  private val eventPool: ThreadPoolExecutor = mock()

  @BeforeEach
  fun setUp() {
    whenever(appConfig.enabledFeatures).thenReturn(setOf(Feature.ESUP_2082))
    whenever(offenderEventExecutor.threadPoolExecutor).thenReturn(eventPool)
    whenever(eventPool.awaitTermination(Long.MAX_VALUE, TimeUnit.NANOSECONDS)).thenReturn(true)
  }

  private val pilotPractitionerLookup: PilotPractitionerLookup = mock()

  private fun job(batchEnabled: Boolean = true, dryRun: Boolean = false) = OffenderEligibilitySyncJob(
    clock = clock,
    jobLogRepository = jobLogRepository,
    offenderRepository = offenderRepository,
    offenderSetupRepository = offenderSetupRepository,
    ndiliusApiClient = ndiliusApiClient,
    eligibilityChecker = eligibilityChecker,
    offenderDeactivationService = deactivationService,
    chunkSize = 100,
    appConfig = appConfig,
    offenderEventExecutor = offenderEventExecutor,
    batchEnabled = batchEnabled,
    pilotPractitionerLookup = pilotPractitionerLookup,
    ruleSet = SYNC_RULE_SET,
    dryRun = dryRun,
    practitionerReconciliationService = practitionerReconciliationService,
  )

  private val job get() = job()

  @Test
  fun `batch drains event tasks before recording completion`() {
    job.process()

    inOrder(jobLogRepository, eventPool) {
      verify(jobLogRepository).saveAndFlush(any<JobLog>())
      verify(eventPool).shutdown()
      verify(eventPool).awaitTermination(Long.MAX_VALUE, TimeUnit.NANOSECONDS)
      verify(jobLogRepository).saveAndFlush(any<JobLog>())
    }
  }

  @Test
  fun `batch drains submitted event tasks when processing fails`() {
    val failure = IllegalStateException("database unavailable")
    whenever(offenderRepository.findAllByStatusAndIdGreaterThanOrderByIdAsc(any(), any(), any()))
      .thenThrow(failure)

    assertThat(assertThrows<IllegalStateException> { job.process() }).isSameAs(failure)

    inOrder(eventPool, jobLogRepository) {
      verify(eventPool).shutdown()
      verify(eventPool).awaitTermination(Long.MAX_VALUE, TimeUnit.NANOSECONDS)
      verify(jobLogRepository).saveAndFlush(any<JobLog>())
    }
  }

  @Test
  fun `interrupted drain restores interrupt flag and does not record completion`() {
    whenever(eventPool.awaitTermination(Long.MAX_VALUE, TimeUnit.NANOSECONDS))
      .thenThrow(InterruptedException("interrupted drain"))

    try {
      assertThrows<InterruptedException> { job.process() }
      assertThat(Thread.currentThread().isInterrupted).isTrue()
      val log = argumentCaptor<JobLog>()
      verify(jobLogRepository).saveAndFlush(log.capture())
      assertThat(log.firstValue.endedAt).isNull()
    } finally {
      Thread.interrupted()
    }
  }

  @Test
  fun `drain failure does not replace the original processing failure`() {
    val processingFailure = IllegalStateException("database unavailable")
    val drainFailure = InterruptedException("interrupted drain")
    whenever(offenderRepository.findAllByStatusAndIdGreaterThanOrderByIdAsc(any(), any(), any()))
      .thenThrow(processingFailure)
    whenever(eventPool.awaitTermination(Long.MAX_VALUE, TimeUnit.NANOSECONDS)).thenThrow(drainFailure)

    try {
      val failure = assertThrows<IllegalStateException> { job.process() }
      assertThat(failure).isSameAs(processingFailure)
      assertThat(failure.suppressed).containsExactly(drainFailure)
      assertThat(Thread.currentThread().isInterrupted).isTrue()
      verify(jobLogRepository).saveAndFlush(any<JobLog>())
    } finally {
      Thread.interrupted()
    }
  }

  @Test
  fun `manual non-batch runs leave the event executor open`() {
    job(batchEnabled = false).process()

    verify(offenderEventExecutor, never()).threadPoolExecutor
    verify(eventPool, never()).shutdown()
    verify(jobLogRepository, times(2)).saveAndFlush(any<JobLog>())
  }

  @Test
  fun `disabled feature does not shut down the event executor`() {
    whenever(appConfig.enabledFeatures).thenReturn(emptySet())

    job.process()

    verify(offenderEventExecutor, never()).threadPoolExecutor
    verify(jobLogRepository, never()).saveAndFlush(any<JobLog>())
  }

  @Test
  fun `process records a job log with the expected type and end time`() {
    whenever(
      offenderRepository.findAllByStatusAndIdGreaterThanOrderByIdAsc(
        eq(OffenderStatus.VERIFIED),
        any(),
        any(),
      ),
    ).thenReturn(emptyList())

    job.process()

    val captor = argumentCaptor<JobLog>()
    verify(jobLogRepository, times(2)).saveAndFlush(captor.capture())
    val logEntry = captor.firstValue
    assertThat(logEntry.jobType).isEqualTo(OffenderEligibilitySyncJob.JOB_TYPE)
    assertThat(logEntry.createdAt).isEqualTo(clock.instant())
    assertThat(logEntry.endedAt).isEqualTo(clock.instant())
  }

  @Test
  fun `ineligible offender is deactivated with the engine message and prefilled eligibility data`() {
    val offender = offender("X000001", id = 1)
    val details = contactDetails(offender.crn)
    givenPage(listOf(offender), listOf(details))
    val reason = "John Doe is not eligible for online check ins because they have been recalled to prison."
    whenever(eligibilityChecker.check(same(offender), eq(details.name), any(), eq(SYNC_RULE_SET)))
      .thenReturn(EligibilityResult(EligibilityCheckOutcome.INELIGIBLE, reason, "IS_RECALLED", "ESPRC"))

    job.process()

    verify(ndiliusApiClient).getContactDetailsForMultiple(listOf(offender.crn))
    val cacheCaptor = argumentCaptor<EligibilityEvaluationEngine.Cache>()
    verify(eligibilityChecker).check(same(offender), eq(details.name), cacheCaptor.capture(), eq(SYNC_RULE_SET))
    val cache = cacheCaptor.firstValue
    assertThat(cache.getValue("NDELIUS").get()).isEqualTo(details.eligibilityData())
    assertThat(cache.getValue("MANUAL").get()).isEqualTo(
      mapOf(
        "DEVICE_RESTRICTION" to false,
        "ACCREDITED_PROGRAMME" to true,
        "YOUTH_SENTENCE" to false,
      ),
    )

    verify(deactivationService).deactivateOffender(
      same(offender),
      argThat {
        !sensitive && this.reason != null && auditEventType == OffenderAuditEventType.OFFENDER_AUTO_DEACTIVATED_INELIGIBLE && deliusOutcomeCode == "ESPRC"
      },
    )
  }

  @Test
  fun `reconciles allocation before building deactivation event`() {
    val offender = offender("X000001", id = 1).apply { practitionerId = "OLD" }
    val details = contactDetails(offender.crn, allocatedUsername = "NEW")
    givenPage(listOf(offender), listOf(details))
    whenever(eligibilityChecker.check(same(offender), eq(details.name), any(), eq(SYNC_RULE_SET)))
      .thenReturn(EligibilityResult(EligibilityCheckOutcome.INELIGIBLE, "Ineligible", "RULE"))
    doAnswer { offender.practitionerId = "NEW" }.whenever(practitionerReconciliationService).reconcile(offender, details)

    job.process()

    verify(deactivationService).deactivateOffender(
      same(offender),
      argThat { this.offender.practitionerId == "NEW" },
    )
    verify(ndiliusApiClient).getContactDetailsForMultiple(listOf(offender.crn))
  }

  @Test
  fun `reconciliation failure does not prevent deactivation`() {
    val offender = offender("X000001", id = 1).apply { practitionerId = "OLD" }
    val details = contactDetails(offender.crn, allocatedUsername = "NEW")
    givenPage(listOf(offender), listOf(details))
    whenever(eligibilityChecker.check(same(offender), eq(details.name), any(), eq(SYNC_RULE_SET)))
      .thenReturn(EligibilityResult(EligibilityCheckOutcome.INELIGIBLE, "Ineligible", "RULE"))
    doThrow(DataAccessResourceFailureException("database failure")).whenever(practitionerReconciliationService).reconcile(offender, details)

    job.process()

    verify(deactivationService).deactivateOffender(same(offender), argThat { this.offender.practitionerId == "OLD" })
  }

  @Test
  fun `eligibility failure for one offender does not stop later pages`() {
    val failing = offender("X000002", id = 2)
    val ineligible = offender("X000003", id = 3)
    val failingDetails = contactDetails(failing.crn)
    val ineligibleDetails = contactDetails(ineligible.crn)
    whenever(
      offenderRepository.findAllByStatusAndIdGreaterThanOrderByIdAsc(
        eq(OffenderStatus.VERIFIED),
        any(),
        any(),
      ),
    ).thenReturn(listOf(failing), listOf(ineligible), emptyList())
    whenever(ndiliusApiClient.getContactDetailsForMultiple(listOf(failing.crn))).thenReturn(listOf(failingDetails))
    whenever(ndiliusApiClient.getContactDetailsForMultiple(listOf(ineligible.crn))).thenReturn(listOf(ineligibleDetails))
    whenever(eligibilityChecker.check(same(failing), any(), any(), eq(SYNC_RULE_SET))).thenThrow(IllegalStateException("source unavailable"))
    whenever(eligibilityChecker.check(same(ineligible), any(), any(), eq(SYNC_RULE_SET)))
      .thenReturn(EligibilityResult(EligibilityCheckOutcome.INELIGIBLE, "Ineligible reason", "RULE"))

    job.process()

    verify(offenderRepository, times(3)).findAllByStatusAndIdGreaterThanOrderByIdAsc(
      eq(OffenderStatus.VERIFIED),
      any(),
      any(),
    )
    verify(deactivationService).deactivateOffender(
      same(ineligible),
      argThat {
        reason != null && !sensitive && auditEventType == OffenderAuditEventType.OFFENDER_AUTO_DEACTIVATED_INELIGIBLE
      },
    )
  }

  @Test
  fun `dry run reports ineligible offenders without deactivating them`() {
    val offender = offender("X000011", id = 11)
    val details = contactDetails(offender.crn)
    givenPage(listOf(offender), listOf(details))
    whenever(eligibilityChecker.check(same(offender), eq(details.name), any(), eq(SYNC_RULE_SET)))
      .thenReturn(EligibilityResult(EligibilityCheckOutcome.INELIGIBLE, "Ineligible reason", "IS_TIER_C"))

    job(dryRun = true).process()

    verify(eligibilityChecker).check(same(offender), eq(details.name), any(), eq(SYNC_RULE_SET))
    verify(deactivationService, never()).deactivateOffender(any(), any())
    verify(practitionerReconciliationService, never()).reconcile(any<Offender>(), any())
    verify(offenderSetupRepository, never()).findLatestByOffenderIdIn(any())
  }

  @Test
  fun `ineligibility resting on assumed practitioner answers does not stop anyone`() {
    val offender = offender("X000014", id = 14)
    val details = contactDetails(offender.crn)
    givenPage(listOf(offender), listOf(details))
    whenever(eligibilityChecker.check(same(offender), eq(details.name), any(), eq(SYNC_RULE_SET)))
      .thenReturn(
        EligibilityResult(
          EligibilityCheckOutcome.INELIGIBLE,
          "Ineligible reason",
          "IN_EARLY_ENGAGEMENT",
          "ESPEE",
          triggeredRuleUsesManualAnswers = true,
        ),
      )

    job.process()

    verify(deactivationService, never()).deactivateOffender(any(), any())
    verify(offenderSetupRepository, never()).findLatestByOffenderIdIn(any())
  }

  @Test
  fun `pilot practitioners are looked up once and passed as ESUP data`() {
    // Judged on the practitioner allocated in NDelius now, not the one recorded at setup: the two
    // are swapped here to show it.
    val pilotCase = offender("X000012", id = 12).also { it.practitionerId = "OTHER01" }
    val otherCase = offender("X000013", id = 13).also { it.practitionerId = "PRACT001" }
    givenPage(
      listOf(pilotCase, otherCase),
      listOf(contactDetails(pilotCase.crn, allocatedUsername = "pract001"), contactDetails(otherCase.crn, allocatedUsername = "OTHER01")),
    )
    whenever(pilotPractitionerLookup.allPilotPractitionerIds()).thenReturn(setOf("PRACT001"))
    whenever(eligibilityChecker.check(any(), any(), any(), eq(SYNC_RULE_SET)))
      .thenReturn(EligibilityResult(EligibilityCheckOutcome.ELIGIBLE, null, null))

    job.process()

    verify(pilotPractitionerLookup, times(1)).allPilotPractitionerIds()
    val pilotCache = argumentCaptor<EligibilityEvaluationEngine.Cache>()
    verify(eligibilityChecker).check(same(pilotCase), any(), pilotCache.capture(), eq(SYNC_RULE_SET))
    assertThat(pilotCache.firstValue.getValue("ESUP").get()["PRACTITIONER_PILOT"]).isEqualTo(true)
    val otherCache = argumentCaptor<EligibilityEvaluationEngine.Cache>()
    verify(eligibilityChecker).check(same(otherCase), any(), otherCache.capture(), eq(SYNC_RULE_SET))
    assertThat(otherCache.firstValue.getValue("ESUP").get()["PRACTITIONER_PILOT"]).isEqualTo(false)
  }

  @Test
  fun `missing NDelius details are skipped without stopping the page`() {
    val missingDetailsOffender = offender("X000004", id = 4)
    val ineligible = offender("X000005", id = 5)
    val details = contactDetails(ineligible.crn)
    givenPage(listOf(missingDetailsOffender, ineligible), listOf(details))
    whenever(eligibilityChecker.check(same(ineligible), any(), any(), eq(SYNC_RULE_SET)))
      .thenReturn(EligibilityResult(EligibilityCheckOutcome.INELIGIBLE, "Ineligible reason", "RULE"))

    job.process()

    verify(eligibilityChecker, times(1)).check(any(), any(), any(), eq(SYNC_RULE_SET))
    verify(deactivationService).deactivateOffender(
      same(ineligible),
      argThat {
        !sensitive && this.reason != null && auditEventType == OffenderAuditEventType.OFFENDER_AUTO_DEACTIVATED_INELIGIBLE
      },
    )
  }

  @Test
  fun `setups are fetched once per batch for ineligible offenders only`() {
    val first = offender("X000006", id = 6)
    val eligible = offender("X000007", id = 7)
    val second = offender("X000008", id = 8)
    val withoutSetup = offender("X000009", id = 9)
    val allEligible = offender("X000010", id = 10)
    whenever(
      offenderRepository.findAllByStatusAndIdGreaterThanOrderByIdAsc(
        eq(OffenderStatus.VERIFIED),
        any(),
        any(),
      ),
    ).thenReturn(listOf(first, eligible, second), listOf(withoutSetup), listOf(allEligible), emptyList())
    whenever(ndiliusApiClient.getContactDetailsForMultiple(any())).thenAnswer { invocation ->
      (invocation.arguments[0] as List<*>).map { contactDetails(it as String) }
    }
    whenever(eligibilityChecker.check(any(), any(), any(), eq(SYNC_RULE_SET)))
      .thenReturn(EligibilityResult(EligibilityCheckOutcome.INELIGIBLE, "Ineligible reason", "RULE"))
    whenever(eligibilityChecker.check(same(eligible), any(), any(), eq(SYNC_RULE_SET)))
      .thenReturn(EligibilityResult(EligibilityCheckOutcome.ELIGIBLE, null, null))
    whenever(eligibilityChecker.check(same(allEligible), any(), any(), eq(SYNC_RULE_SET)))
      .thenReturn(EligibilityResult(EligibilityCheckOutcome.ELIGIBLE, null, null))
    val firstSetup = latestSetup(first.id, setupPrimaryKey = 61, setupCounter = 1)
    val secondSetup = latestSetup(second.id, setupPrimaryKey = 81, setupCounter = 2)
    whenever(offenderSetupRepository.findLatestByOffenderIdIn(listOf(first.id, second.id)))
      .thenReturn(listOf(secondSetup, firstSetup))
    whenever(offenderSetupRepository.findLatestByOffenderIdIn(listOf(withoutSetup.id))).thenReturn(emptyList())

    job.process()

    verify(offenderSetupRepository, times(2)).findLatestByOffenderIdIn(any())
    verify(offenderSetupRepository).findLatestByOffenderIdIn(listOf(first.id, second.id))
    verify(offenderSetupRepository).findLatestByOffenderIdIn(listOf(withoutSetup.id))
    verify(offenderSetupRepository, never()).findByOffender(any())
    verify(deactivationService).deactivateOffender(same(first), argThat { setup == SetupInfo.from(firstSetup) })
    verify(deactivationService).deactivateOffender(same(second), argThat { setup == SetupInfo.from(secondSetup) })
    verify(deactivationService).deactivateOffender(same(withoutSetup), argThat { setup == null })
    verify(deactivationService, never()).deactivateOffender(same(eligible), any())
    verify(deactivationService, never()).deactivateOffender(same(allEligible), any())
  }

  @Test
  fun `setup batch failure does not stop later pages`() {
    val failing = offender("X000011", id = 11)
    val ineligible = offender("X000012", id = 12)
    whenever(
      offenderRepository.findAllByStatusAndIdGreaterThanOrderByIdAsc(
        eq(OffenderStatus.VERIFIED),
        any(),
        any(),
      ),
    ).thenReturn(listOf(failing), listOf(ineligible), emptyList())
    whenever(ndiliusApiClient.getContactDetailsForMultiple(listOf(failing.crn))).thenReturn(listOf(contactDetails(failing.crn)))
    whenever(ndiliusApiClient.getContactDetailsForMultiple(listOf(ineligible.crn))).thenReturn(listOf(contactDetails(ineligible.crn)))
    whenever(eligibilityChecker.check(any(), any(), any(), eq(SYNC_RULE_SET)))
      .thenReturn(EligibilityResult(EligibilityCheckOutcome.INELIGIBLE, "Ineligible reason", "RULE"))
    whenever(offenderSetupRepository.findLatestByOffenderIdIn(listOf(failing.id)))
      .thenThrow(IllegalStateException("database unavailable"))

    job.process()

    verify(deactivationService, never()).deactivateOffender(same(failing), any())
    verify(deactivationService).deactivateOffender(same(ineligible), argThat { setup == null })
  }

  private fun givenPage(offenders: List<Offender>, details: List<ContactDetails>) {
    whenever(
      offenderRepository.findAllByStatusAndIdGreaterThanOrderByIdAsc(
        eq(OffenderStatus.VERIFIED),
        any(),
        any(),
      ),
    ).thenReturn(offenders, emptyList())
    whenever(ndiliusApiClient.getContactDetailsForMultiple(any())).thenReturn(details)
    whenever(eligibilityChecker.check(any(), any(), any(), eq(SYNC_RULE_SET)))
      .thenReturn(EligibilityResult(EligibilityCheckOutcome.ELIGIBLE, null, null))
  }

  private fun offender(crn: String, id: Long) = Offender(
    uuid = UUID.randomUUID(),
    crn = crn,
    practitionerId = "PRACT001",
    status = OffenderStatus.VERIFIED,
    firstCheckin = LocalDate.now(clock),
    checkinInterval = CheckinInterval.WEEKLY.duration,
    createdAt = clock.instant(),
    createdBy = "SYSTEM",
    updatedAt = clock.instant(),
    contactPreference = ContactPreference.EMAIL,
  ).also { ReflectionTestUtils.setField(it, "id", id) }

  private fun latestSetup(offenderId: Long, setupPrimaryKey: Long, setupCounter: Int) = object : LatestOffenderSetup {
    override val offenderId = offenderId
    override val setupPrimaryKey = setupPrimaryKey
    override val setupCounter = setupCounter
  }

  private fun contactDetails(crn: String, allocatedUsername: String? = null) = ContactDetails(
    crn = crn,
    name = Name("John", "Doe"),
    events = emptyList(),
    contactSuspended = false,
    dateOfBirth = LocalDate.of(1980, 1, 1),
    practitioner = allocatedUsername?.let { PractitionerDetails(name = Name("Jane", "Smith"), username = it) },
  )

  companion object {
    const val SYNC_RULE_SET = "SYNC_RULES"
  }
}
