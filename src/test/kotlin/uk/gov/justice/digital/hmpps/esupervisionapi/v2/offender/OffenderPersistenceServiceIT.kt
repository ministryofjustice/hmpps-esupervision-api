package uk.gov.justice.digital.hmpps.esupervisionapi.v2.offender

import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertNotNull
import org.junit.jupiter.api.assertNull
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.TestPropertySource
import org.springframework.test.context.event.ApplicationEvents
import org.springframework.test.context.event.RecordApplicationEvents
import uk.gov.justice.digital.hmpps.esupervisionapi.datagen.offenderTemplate
import uk.gov.justice.digital.hmpps.esupervisionapi.datagen.toEntity
import uk.gov.justice.digital.hmpps.esupervisionapi.integration.IntegrationTestBase
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.CheckinStatus
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.ContactDetails
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.Name
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.Offender
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.OffenderCheckin
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.OffenderCheckinRepository
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.OffenderDeactivatedEvent
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.OffenderPersistenceService
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.OffenderRepository
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.OffenderSetup
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.OffenderSetupRepository
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.OutboxItemRepository
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.OutboxItemType
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.PartialOffenderReactivatedEvent
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.QuestionListAssignment
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.QuestionListAssignmentRepository
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.SetupInfo
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.audit.CheckinsStopped
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.audit.EventAuditService
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.audit.OffenderAuditEventType
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.domain.OffenderStatus
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.util.UUID
import java.util.UUID.randomUUID

@TestPropertySource(properties = ["app.features.esup-2305=true"])
@RecordApplicationEvents
class OffenderPersistenceServiceIT : IntegrationTestBase() {

  @Autowired
  private lateinit var offenderPersistenceService: OffenderPersistenceService

  @Autowired
  private lateinit var offenderDeactivationService: OffenderDeactivationService

  @Autowired
  private lateinit var offenderRepository: OffenderRepository

  @Autowired
  private lateinit var checkinRepository: OffenderCheckinRepository

  @Autowired
  private lateinit var questionListAssignmentRepository: QuestionListAssignmentRepository

  @Autowired
  private lateinit var outboxItemRepository: OutboxItemRepository

  @Autowired
  private lateinit var offenderSetupRepository: OffenderSetupRepository

  @Autowired
  private lateinit var clock: Clock

  @Autowired
  private lateinit var applicationEvents: ApplicationEvents

  @Autowired
  private lateinit var jdbcTemplate: JdbcTemplate

  @Autowired
  private lateinit var eventAuditService: EventAuditService

  // Before as well as after: the outbox assertions count every item, so one left by another test class would fail them.
  @BeforeEach
  @AfterEach
  fun cleanUp() {
    questionListAssignmentRepository.deleteAll()
    checkinRepository.deleteAll()
    offenderSetupRepository.deleteAll()
    offenderSetupRepository.flush()
    offenderRepository.deleteAll()
    offenderRepository.flush()
    outboxItemRepository.deleteAll()
  }

  @Test
  fun `update projection returns identity and status without changing the saved offender`() {
    val offender = offenderRepository.save(offenderTemplate.copy(status = OffenderStatus.VERIFIED).toEntity())

    val info = offenderRepository.findUpdateInfoByUuid(offender.uuid).orElseThrow()

    assertEquals(offender.id, info.id)
    assertEquals(offender.uuid, info.uuid)
    assertEquals(offender.crn, info.crn)
    assertEquals(OffenderStatus.VERIFIED, info.status)
    assertTrue(offenderRepository.findUpdateInfoByUuid(randomUUID()).isEmpty)
  }

  @Test
  fun `guarded deactivation matches null selections and only updates verified offenders`() {
    val offender = offenderRepository.save(offenderTemplate.copy(status = OffenderStatus.VERIFIED).toEntity())
    val updatedAt = clock.instant()

    assertEquals(0, offenderRepository.deactivateIfUnchanged(offender.id, 101L, null, updatedAt))
    assertEquals(OffenderStatus.VERIFIED, offenderRepository.findById(offender.id).orElseThrow().status)
    assertEquals(1, offenderRepository.deactivateIfUnchanged(offender.id, null, null, updatedAt))
    assertEquals(OffenderStatus.INACTIVE, offenderRepository.findById(offender.id).orElseThrow().status)
    assertEquals(0, offenderRepository.deactivateIfUnchanged(offender.id, null, null, updatedAt))
  }

  @Test
  fun `batch setup lookup returns the latest setup for each requested offender`() {
    val offenders = (1..4).map {
      offenderRepository.save(offenderTemplate.copy(uuid = randomUUID(), crn = "X00000$it").toEntity())
    }
    val now = clock.instant()
    fun saveSetup(index: Int, createdAt: Instant) = offenderSetupRepository.saveAndFlush(
      OffenderSetup(randomUUID(), offenders[index], offenders[index].practitionerId, createdAt),
    )
    saveSetup(0, now.minusSeconds(60))
    val latestFirst = saveSetup(0, now)
    saveSetup(1, now)
    val latestSecond = saveSetup(1, now)
    saveSetup(3, now)

    latestSecond.incrementSetupCounter()
    offenderSetupRepository.saveAndFlush(latestSecond)

    val setups = offenderSetupRepository.findLatestByOffenderIdIn(offenders.take(3).map { it.id })
      .associateBy { it.offenderId }

    assertEquals(setOf(offenders[0].id, offenders[1].id), setups.keys)
    assertEquals(SetupInfo.from(latestFirst), SetupInfo.from(setups.getValue(offenders[0].id)))
    assertEquals(SetupInfo.from(latestSecond), SetupInfo.from(setups.getValue(offenders[1].id)))
    assertEquals(2, setups.getValue(offenders[1].id).setupCounter)
  }

  @Test
  fun `offenderDeactivation cancels checkins and deletes upcoming question assignments`() {
    var offender = offenderTemplate.copy(firstCheckin = LocalDate.now(), status = OffenderStatus.VERIFIED).toEntity()
    offender = offenderRepository.save(offender)

    var checkin = OffenderCheckin(
      uuid = UUID.randomUUID(),
      offender = offender,
      status = CheckinStatus.CREATED,
      dueDate = LocalDate.now(),
      createdAt = Instant.now(),
      createdBy = "test_user",
    )
    checkin = checkinRepository.save(checkin)

    var assignment = QuestionListAssignment(
      questionListId = 1L,
      offenderId = offender.id,
      checkinId = null,
      created_at = Instant.now(),
      updatedAt = Instant.now(),
    )
    assignment = questionListAssignmentRepository.save(assignment)

    val deactivatedAt = clock.instant()
    val event = OffenderDeactivatedEvent(
      offenderId = offender.id,
      offender = offender.dto().copy(status = OffenderStatus.INACTIVE, updatedAt = deactivatedAt),
      auditEventType = OffenderAuditEventType.OFFENDER_DEACTIVATED,
      setup = null,
      activeEventNumber = null,
    )

    assertEquals(true, deactivate(event))

    val updatedOffender = offenderRepository.findById(offender.id).orElseThrow()
    assertEquals(OffenderStatus.INACTIVE, updatedOffender.status)
    assertNotEquals(offender.updatedAt, updatedOffender.updatedAt)

    val updatedCheckin = checkinRepository.findById(checkin.id).orElseThrow()
    assertEquals(CheckinStatus.CANCELLED, updatedCheckin.status)
    val persistedDeactivatedAt = offenderRepository.findById(offender.id).orElseThrow().updatedAt
    assertTrue(Duration.between(deactivatedAt, persistedDeactivatedAt).abs() <= Duration.ofNanos(1_000))

    val assignments = questionListAssignmentRepository.findAll()
    assertEquals(0, assignments.size)
  }

  @ParameterizedTest
  @EnumSource(value = OffenderStatus::class, names = ["INITIAL", "INACTIVE"])
  fun `offenderDeactivation skips downstream updates when the stored status is not VERIFIED`(status: OffenderStatus) {
    val originalUpdatedAt = Instant.parse("2026-10-28T10:00:00Z")
    val offender = offenderRepository.saveAndFlush(
      offenderTemplate.copy(status = status).toEntity().apply { updatedAt = originalUpdatedAt },
    )
    val (checkin, assignment) = savePendingWork(offender)
    val setup = offenderSetupRepository.saveAndFlush(OffenderSetup(randomUUID(), offender, offender.practitionerId, clock.instant()))
    offender.status = OffenderStatus.INACTIVE
    offender.updatedAt = originalUpdatedAt.plusSeconds(60)
    val event = deactivationEvent(offender).copy(setup = SetupInfo.from(setup))

    assertEquals(false, deactivate(event))

    val persistedOffender = offenderRepository.findById(offender.id).orElseThrow()
    assertEquals(status, persistedOffender.status)
    assertEquals(originalUpdatedAt, persistedOffender.updatedAt)
    assertEquals(CheckinStatus.CREATED, checkinRepository.findById(checkin.id).orElseThrow().status)
    assertEquals(assignment.id, questionListAssignmentRepository.findById(assignment.id).orElseThrow().id)
    assertTrue(outboxItemRepository.findByTypeAndEntityId(OutboxItemType.OFFENDER_DEACTIVATED, setup.id).isEmpty)
  }

  @Test
  fun `offenderDeactivation does not overwrite unrelated fields from a stale entity`() {
    val offender = offenderRepository.saveAndFlush(offenderTemplate.copy(status = OffenderStatus.VERIFIED).toEntity())
    val latestOffender = offenderRepository.findById(offender.id).orElseThrow()
    latestOffender.practitionerId = "NEW_PRACTITIONER"
    latestOffender.firstCheckin = LocalDate.of(2026, 11, 1)
    offenderRepository.saveAndFlush(latestOffender)
    offender.status = OffenderStatus.INACTIVE

    assertEquals(true, deactivate(deactivationEvent(offender)))

    val persistedOffender = offenderRepository.findById(offender.id).orElseThrow()
    assertEquals(OffenderStatus.INACTIVE, persistedOffender.status)
    assertEquals(latestOffender.practitionerId, persistedOffender.practitionerId)
    assertEquals(latestOffender.firstCheckin, persistedOffender.firstCheckin)
  }

  @Test
  fun `repeated offenderDeactivation leaves the timestamp and subsequent pending work unchanged`() {
    val offender = offenderRepository.saveAndFlush(offenderTemplate.copy(status = OffenderStatus.VERIFIED).toEntity())
    offender.status = OffenderStatus.INACTIVE
    offender.updatedAt = Instant.parse("2026-10-29T10:00:00Z")
    val event = deactivationEvent(offender)
    assertEquals(true, deactivate(event))
    val firstDeactivatedAt = offenderRepository.findById(offender.id).orElseThrow().updatedAt
    val (checkin, assignment) = savePendingWork(offender)
    offender.updatedAt = offender.updatedAt.plusSeconds(60)

    assertEquals(false, deactivate(event))

    val persistedOffender = offenderRepository.findById(offender.id).orElseThrow()
    assertEquals(OffenderStatus.INACTIVE, persistedOffender.status)
    assertEquals(firstDeactivatedAt, persistedOffender.updatedAt)
    assertEquals(CheckinStatus.CREATED, checkinRepository.findById(checkin.id).orElseThrow().status)
    assertEquals(assignment.id, questionListAssignmentRepository.findById(assignment.id).orElseThrow().id)
  }

  private fun deactivationEvent(offender: Offender) = OffenderDeactivatedEvent(
    offenderId = offender.id,
    offender = offender.dto(),
    auditEventType = OffenderAuditEventType.OFFENDER_DEACTIVATED,
    setup = null,
    activeEventNumber = null,
  )

  private fun savePendingWork(offender: Offender): Pair<OffenderCheckin, QuestionListAssignment> {
    val checkin = checkinRepository.saveAndFlush(
      OffenderCheckin(
        uuid = randomUUID(),
        offender = offender,
        status = CheckinStatus.CREATED,
        dueDate = LocalDate.now(clock),
        createdAt = clock.instant(),
        createdBy = "test_user",
      ),
    )
    val assignment = questionListAssignmentRepository.saveAndFlush(
      QuestionListAssignment(
        questionListId = 1L,
        offenderId = offender.id,
        checkinId = null,
        created_at = clock.instant(),
        updatedAt = clock.instant(),
      ),
    )
    return checkin to assignment
  }

  @Test
  fun `stale backfill deactivation does not deactivate an offender whose event was selected concurrently`() {
    val offender = offenderTemplate.copy(firstCheckin = LocalDate.now(), status = OffenderStatus.VERIFIED).toEntity().apply {
      currentEvent = 202L
    }
    offenderRepository.save(offender)
    val staleEvent = OffenderDeactivatedEvent(
      offenderId = offender.id,
      offender = offender.dto().copy(status = OffenderStatus.INACTIVE, currentEvent = null),
      auditEventType = OffenderAuditEventType.OFFENDER_AUTO_DEACTIVATED_NO_ACTIVE_EVENTS,
      setup = null,
      activeEventNumber = null,
      reason = "Automatically deactivated: no active sentence in NDelius",
    )

    assertEquals(false, deactivate(staleEvent))

    val persisted = offenderRepository.findById(offender.id).orElseThrow()
    assertEquals(OffenderStatus.VERIFIED, persisted.status)
    assertEquals(202L, persisted.currentEvent)
  }

  @Test
  fun `stale selected-event decision is compared with the selection captured before Delius lookup`() {
    val offender = offenderTemplate.copy(firstCheckin = LocalDate.now(), status = OffenderStatus.VERIFIED).toEntity().apply {
      currentEvent = 202L
    }
    offenderRepository.save(offender)
    val staleEvent = OffenderDeactivatedEvent(
      offenderId = offender.id,
      offender = offender.dto().copy(status = OffenderStatus.INACTIVE, currentEvent = 202L),
      auditEventType = OffenderAuditEventType.OFFENDER_AUTO_DEACTIVATED_SELECTED_EVENT_NO_LONGER_ACTIVE,
      setup = null,
      activeEventNumber = null,
      expectedCurrentEvent = 101L,
      reason = "Automatically deactivated: the selected probation event is no longer active in NDelius",
    )

    assertEquals(false, deactivate(staleEvent))

    val persisted = offenderRepository.findById(offender.id).orElseThrow()
    assertEquals(OffenderStatus.VERIFIED, persisted.status)
    assertEquals(202L, persisted.currentEvent)
  }

  @Test
  fun `deactivation without setup id publishes saved event number when Delius returns no events`() {
    val offender = offenderTemplate.copy(firstCheckin = LocalDate.now(), status = OffenderStatus.VERIFIED).toEntity().apply {
      currentEvent = 101L
    }
    offenderRepository.save(offender)
    val details = ContactDetails(
      crn = offender.crn,
      name = Name("John", "Doe"),
      dateOfBirth = LocalDate.of(1980, 1, 1),
    )
    offenderDeactivationService.deactivateOffender(
      offender,
      reason = "Automatically deactivated: the selected probation event is no longer active in NDelius",
      practitionerMessageFragment = null,
      contactDetails = details,
      auditEventType = OffenderAuditEventType.OFFENDER_AUTO_DEACTIVATED_SELECTED_EVENT_NO_LONGER_ACTIVE,
    )

    val publishedEvent = applicationEvents.stream(OffenderDeactivatedEvent::class.java)
      .filter { it.offenderId == offender.id }
      .findFirst()
      .orElseThrow()
    assertEquals(101L, publishedEvent.activeEventNumber)
  }

  @Test
  fun `stale selected-event deactivation compares against the selection checked before Delius lookup`() {
    val offender = offenderTemplate.copy(firstCheckin = LocalDate.now(), status = OffenderStatus.VERIFIED).toEntity().apply {
      currentEvent = 202L
    }
    offenderRepository.save(offender)
    val staleEvent = OffenderDeactivatedEvent(
      offenderId = offender.id,
      offender = offender.dto().copy(status = OffenderStatus.INACTIVE, currentEvent = 202L),
      auditEventType = OffenderAuditEventType.OFFENDER_AUTO_DEACTIVATED_SELECTED_EVENT_NO_LONGER_ACTIVE,
      setup = null,
      activeEventNumber = null,
      expectedCurrentEvent = 101L,
      reason = "Automatically deactivated: the selected probation event is no longer active in NDelius",
    )

    val deactivated = deactivate(staleEvent)

    assertEquals(false, deactivated)
    val persisted = offenderRepository.findById(offender.id).orElseThrow()
    assertEquals(OffenderStatus.VERIFIED, persisted.status)
    assertEquals(202L, persisted.currentEvent)
    assertEquals(0, applicationEvents.stream(OffenderDeactivatedEvent::class.java).count())
  }

  @ParameterizedTest
  @EnumSource(OffenderAuditEventType::class, names = ["OFFENDER_DEACTIVATED", "OFFENDER_AUTO_DEACTIVATED_CONTACT_SUSPENDED"])
  fun `deactivation is rejected when the selection changed after the offender was read`(auditEventType: OffenderAuditEventType) {
    val offender = offenderTemplate.copy(firstCheckin = LocalDate.now(), status = OffenderStatus.VERIFIED).toEntity().apply {
      currentEvent = 101L
    }
    offenderRepository.save(offender)
    jdbcTemplate.update("UPDATE offender_v2 SET current_event = ? WHERE id = ?", 202L, offender.id)

    assertEquals(
      false,
      offenderDeactivationService.deactivateOffender(
        offender,
        "Stop check-ins",
        practitionerMessageFragment = null,
        auditEventType = auditEventType,
      ),
    )

    val persisted = offenderRepository.findById(offender.id).orElseThrow()
    assertEquals(OffenderStatus.VERIFIED, persisted.status)
    assertEquals(202L, persisted.currentEvent)
    assertEquals(0, applicationEvents.stream(OffenderDeactivatedEvent::class.java).count())
  }

  @Test
  fun `deactivation resolves the latest setup after a stop and reactivation with the same event`() {
    val offender = offenderRepository.save(offenderTemplate.copy(status = OffenderStatus.VERIFIED).toEntity().apply { currentEvent = 101L })
    val originalSetup = offenderSetupRepository.save(OffenderSetup(randomUUID(), offender, offender.practitionerId, clock.instant().minusSeconds(60)))
    assertEquals(1, offenderRepository.deactivateIfUnchanged(offender.id, 101L, originalSetup.id, clock.instant()))
    val reactivated = offenderPersistenceService.offenderReactivation(
      offender.id,
      PartialOffenderReactivatedEvent(offender.id, offender.dto().copy(status = OffenderStatus.INACTIVE), 101L, "Reactivate"),
    )
    assertNotNull(reactivated)
    assertTrue(originalSetup.id != reactivated.setup.primaryKey)

    assertEquals(true, offenderDeactivationService.deactivateOffender(offender, "Stop again", null))

    val event = applicationEvents.stream(OffenderDeactivatedEvent::class.java).findFirst().orElseThrow()
    assertEquals(reactivated.setup, event.setup)
    assertTrue(outboxItemRepository.findByTypeAndEntityId(OutboxItemType.OFFENDER_DEACTIVATED, reactivated.setup.primaryKey).isPresent)
    assertTrue(outboxItemRepository.findByTypeAndEntityId(OutboxItemType.OFFENDER_DEACTIVATED, originalSetup.id).isEmpty)
  }

  @Test
  fun `deactivation is rejected when the offender was stopped and reactivated after its setup was read`() {
    val offender = offenderRepository.save(offenderTemplate.copy(status = OffenderStatus.VERIFIED).toEntity().apply { currentEvent = 101L })
    val originalSetup = offenderSetupRepository.save(OffenderSetup(randomUUID(), offender, offender.practitionerId, clock.instant().minusSeconds(60)))
    val staleEvent = deactivationEvent(offender).copy(
      offender = offender.dto().copy(status = OffenderStatus.INACTIVE, updatedAt = clock.instant()),
      setup = SetupInfo.from(originalSetup),
    )

    // stopped and reactivated with the same event after the stale event was built
    assertEquals(true, deactivate(staleEvent))
    val reactivated = offenderPersistenceService.offenderReactivation(
      offender.id,
      PartialOffenderReactivatedEvent(offender.id, offender.dto().copy(status = OffenderStatus.INACTIVE), 101L, "Reactivate"),
    )
    assertNotNull(reactivated)
    applicationEvents.clear()

    assertEquals(false, deactivate(staleEvent))

    assertEquals(OffenderStatus.VERIFIED, offenderRepository.findById(offender.id).orElseThrow().status)
    assertTrue(outboxItemRepository.findByTypeAndEntityId(OutboxItemType.OFFENDER_DEACTIVATED, reactivated.setup.primaryKey).isEmpty)
    assertEquals(0, applicationEvents.stream(OffenderDeactivatedEvent::class.java).count())
  }

  @Test
  fun `reactivation preserves an unselected offender while publishing the legacy resolved event`() {
    val offender = offenderRepository.save(offenderTemplate.copy(status = OffenderStatus.INACTIVE).toEntity())
    val partialEvent = PartialOffenderReactivatedEvent(
      offenderId = offender.id,
      offender = offender.dto(),
      currentEvent = 1001L,
      reason = "reactivate without changing selection",
    )

    val result = offenderPersistenceService.offenderReactivation(offender.id, partialEvent)

    assertNotNull(result)
    assertEquals(1001L, result.currentEvent)
    assertNull(offenderRepository.findById(offender.id).orElseThrow().currentEvent)
  }

  @Test
  fun `offenderReactivation tests`() {
    var offender = offenderTemplate.copy(firstCheckin = LocalDate.now(), status = OffenderStatus.VERIFIED).toEntity()
    offender = offenderRepository.save(offender)

    val event1 = PartialOffenderReactivatedEvent(
      offenderId = offender.id,
      offender = offender.dto(),
      currentEvent = 1001L,
      reason = "test",
    )

    var result = offenderPersistenceService.offenderReactivation(offender.id, event1)
    assertNull(result)

    // pretend we deactivated the offender
    offender.status = OffenderStatus.INACTIVE
    offenderRepository.save(offender)

    val event2 = event1.copy(offender = offender.dto().copy(currentEvent = 1002L), currentEvent = 1002L)
    result = offenderPersistenceService.offenderReactivation(offender.id, event2)

    assertNotNull(result)
    assertEquals(OffenderStatus.VERIFIED, result.offender.status)
    assertEquals(1002L, offenderRepository.findById(offender.id).orElseThrow().currentEvent)

    val outboxItems = outboxItemRepository.findAll()
    assertEquals(1, outboxItems.size)
    assertEquals(1, outboxItems.filter { it.type == OutboxItemType.OFFENDER_REACTIVATED }.size)
  }

  @Test
  fun `repeated reactivation does not create duplicate outbox items`() {
    var offender = offenderTemplate.copy(firstCheckin = LocalDate.now(), status = OffenderStatus.VERIFIED).toEntity()
    offenderRepository.save(offender)
    assert(offenderSetupRepository.findByOffender(offender).isEmpty, { "Some test possibly didn't clean up correctly" })
    val setup = OffenderSetup(randomUUID(), offender, offender.practitionerId, clock.instant())
    offenderSetupRepository.save(setup)

    val deactivationEvent = OffenderDeactivatedEvent(
      offenderId = offender.id,
      offender = offender.dto().copy(status = OffenderStatus.INACTIVE, updatedAt = clock.instant()),
      auditEventType = OffenderAuditEventType.OFFENDER_DEACTIVATED,
      setup = SetupInfo.from(setup),
      activeEventNumber = 101L,
      reason = "deactivate 1",
    )
    deactivate(deactivationEvent)

    val dtoAfterDeactivation = deactivationEvent.offender
    val dtoForReactivation = dtoAfterDeactivation.copy(firstCheckin = dtoAfterDeactivation.firstCheckin?.plusWeeks(1))
    val partialEvent = PartialOffenderReactivatedEvent(
      offenderId = offender.id,
      offender = dtoForReactivation,
      currentEvent = 102L,
      reason = "reactivate 1",
    )
    val event = offenderPersistenceService.offenderReactivation(offender.id, partialEvent)
    assertNotNull(event)

    val offenderAfterReactivation = offenderRepository.findById(offender.id).orElseThrow()
    assertEquals(dtoForReactivation.firstCheckin, offenderAfterReactivation.firstCheckin)
    assertEquals(OffenderStatus.VERIFIED, offenderAfterReactivation.status)

    val setup2 = offenderSetupRepository.findByOffender(offender).get()
    deactivate(
      deactivationEvent.copy(
        offender = offenderAfterReactivation.dto().copy(status = OffenderStatus.INACTIVE, updatedAt = clock.instant()),
        setup = SetupInfo.from(setup2),
        reason = "deactivate 2",
      ),
    )

    val offenderAfterSecondDeactivation = offenderRepository.findById(offender.id).orElseThrow()
    val reactivation = offenderPersistenceService.offenderReactivation(offenderAfterSecondDeactivation.id, partialEvent.copy(reason = "reactivate 2"))
    assertNotNull(reactivation)
  }

  @Test
  fun `automated offenderDeactivation records why check ins were stopped until they are restarted`() {
    val crn = "X429429"
    jdbcTemplate.update("delete from event_audit_log_v2 where crn = ?", crn)
    val offender = offenderRepository.save(offenderTemplate.copy(crn = crn, uuid = randomUUID(), status = OffenderStatus.VERIFIED).toEntity())
    val event = OffenderDeactivatedEvent(
      offenderId = offender.id,
      offender = offender.dto().copy(status = OffenderStatus.INACTIVE, updatedAt = clock.instant()),
      auditEventType = OffenderAuditEventType.OFFENDER_AUTO_DEACTIVATED_INELIGIBLE,
      setup = null,
      activeEventNumber = null,
      reason = "Eligibility rule IS_RECALLED found the offender ineligible for online check-ins.",
      practitionerMessageFragment = "has been recalled to prison",
    )

    assertEquals(true, deactivate(event))

    val stopped = eventAuditService.findCheckinsStopped(crn)!!
    assertEquals(CheckinsStopped(stopped.stoppedAt, automated = true, reason = "has been recalled to prison"), stopped)

    eventAuditService.recordOffenderEvent(OffenderAuditEventType.OFFENDER_REACTIVATED, offender.dto(), null, "restarted")

    assertNull(eventAuditService.findCheckinsStopped(crn))
    jdbcTemplate.update("delete from event_audit_log_v2 where crn = ?", crn)
  }

  private fun deactivate(event: OffenderDeactivatedEvent): Boolean = offenderPersistenceService.offenderDeactivation(event)
}
