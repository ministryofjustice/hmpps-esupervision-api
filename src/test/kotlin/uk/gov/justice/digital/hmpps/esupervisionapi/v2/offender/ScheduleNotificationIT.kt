package uk.gov.justice.digital.hmpps.esupervisionapi.v2.offender

import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.eq
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.util.ReflectionTestUtils
import uk.gov.justice.digital.hmpps.esupervisionapi.config.AppConfig
import uk.gov.justice.digital.hmpps.esupervisionapi.config.Feature
import uk.gov.justice.digital.hmpps.esupervisionapi.datagen.offenderTemplate
import uk.gov.justice.digital.hmpps.esupervisionapi.datagen.toEntity
import uk.gov.justice.digital.hmpps.esupervisionapi.integration.IntegrationTestBase
import uk.gov.justice.digital.hmpps.esupervisionapi.utils.today
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.CheckinLinkStatus
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.CheckinStatus
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.CodedDescription
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.ContactDetails
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.Event
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.INdiliusApiClient
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.Name
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.OffenderCheckin
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.OffenderCheckinRepository
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.OffenderRepository
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.domain.CheckinInterval
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.domain.CheckinMode
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.domain.OffenderStatus
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.notifications.NotificationOrchestratorService
import java.time.Clock
import java.time.LocalDate
import java.util.UUID

class ScheduleNotificationIT : IntegrationTestBase() {
  @Autowired private lateinit var offenderRepository: OffenderRepository

  @Autowired private lateinit var checkinRepository: OffenderCheckinRepository

  @Autowired private lateinit var appConfig: AppConfig

  @Autowired private lateinit var clock: Clock

  @Autowired private lateinit var jdbcTemplate: JdbcTemplate

  @MockitoBean private lateinit var ndiliusApiClient: INdiliusApiClient

  @MockitoBean private lateinit var notificationService: NotificationOrchestratorService

  private lateinit var featuresBefore: Set<Feature>

  @BeforeEach
  fun enableUpcomingCheckins() {
    featuresBefore = appConfig.enabledFeatures
    ReflectionTestUtils.setField(appConfig, "enabledFeatures", featuresBefore + Feature.ESUP_2223)
  }

  @AfterEach
  fun cleanUp() {
    ReflectionTestUtils.setField(appConfig, "enabledFeatures", featuresBefore)
    jdbcTemplate.update("TRUNCATE TABLE checkin_delius_event_v2 RESTART IDENTITY CASCADE")
    jdbcTemplate.update("TRUNCATE TABLE event_audit_log_v2 RESTART IDENTITY CASCADE")
    jdbcTemplate.update("TRUNCATE TABLE outbox_items RESTART IDENTITY CASCADE")
    jdbcTemplate.update("TRUNCATE TABLE offender_checkin_v2 RESTART IDENTITY CASCADE")
    jdbcTemplate.update("TRUNCATE TABLE offender_v2 RESTART IDENTITY CASCADE")
  }

  @Test
  fun `failed invite prevents today being advertised for recurring and ad hoc schedules`() {
    val today = clock.today()
    val offender = offenderRepository.save(
      offenderTemplate.copy(
        uuid = UUID.randomUUID(),
        crn = "X000123",
        status = OffenderStatus.VERIFIED,
        firstCheckin = today.plusWeeks(1),
        checkinInterval = CheckinInterval.WEEKLY,
      ).toEntity(),
    )
    checkinRepository.saveAndFlush(
      OffenderCheckin(
        uuid = UUID.randomUUID(),
        offender = offender,
        status = CheckinStatus.CANCELLED,
        dueDate = today,
        createdAt = clock.instant(),
        createdBy = "SYSTEM",
        linkStatus = CheckinLinkStatus.FAILED,
      ),
    )
    val details = ContactDetails(
      crn = offender.crn,
      name = Name("John", "Smith"),
      dateOfBirth = LocalDate.of(1980, 1, 1),
      events = listOf(Event(number = 1L, mainOffence = CodedDescription("OFF01", "Test"), sentence = null)),
    )
    whenever(ndiliusApiClient.getContactDetails(offender.crn)).thenReturn(details)
    whenever(ndiliusApiClient.getContactDetailsStrict(offender.crn)).thenReturn(details)

    updateSchedule(offender.uuid, """{"requestedBy":"PRACT001","firstCheckin":"$today","checkinInterval":"TWO_WEEKS","mode":"SCHEDULED"}""")
    verify(notificationService).sendCheckinScheduleChangedNotification(any(), any(), eq(true), eq(details), eq(today.plusWeeks(2)))
    assertTrue(checkinRepository.findAllByOffenderAndStatus(offender, CheckinStatus.CREATED).isEmpty())

    updateSchedule(offender.uuid, """{"requestedBy":"PRACT001","firstCheckin":"$today","checkinInterval":null,"mode":"AD_HOC"}""")
    verify(notificationService).sendCheckinScheduleChangedNotification(any(), any(), eq(true), eq(details), eq(today))
    verify(notificationService, never()).sendAdHocCheckinScheduledNotification(any(), any(), any(), any())
    verify(notificationService, never()).sendCheckinScheduleChangedNotification(any(), any(), eq(false), any(), anyOrNull())
  }

  @Test
  fun `both schedule endpoints notify when a booked ad hoc date changes`() {
    val today = clock.today()
    val offender = offenderRepository.save(
      offenderTemplate.copy(
        uuid = UUID.randomUUID(),
        crn = "X000123",
        status = OffenderStatus.VERIFIED,
        mode = CheckinMode.AD_HOC,
        firstCheckin = today.plusWeeks(1),
        checkinInterval = null,
      ).toEntity(),
    )
    val details = ContactDetails(
      crn = offender.crn,
      name = Name("John", "Smith"),
      dateOfBirth = LocalDate.of(1980, 1, 1),
      events = listOf(Event(number = 1L, mainOffence = CodedDescription("OFF01", "Test"), sentence = null)),
    )
    whenever(ndiliusApiClient.getContactDetailsStrict(offender.crn)).thenReturn(details)

    val updatedDate = today.plusWeeks(2)
    updateSchedule(offender.uuid, """{"requestedBy":"PRACT001","firstCheckin":"$updatedDate","checkinInterval":null,"mode":"AD_HOC"}""")
    verify(notificationService).sendCheckinScheduleChangedNotification(any(), any(), eq(false), eq(details), eq(updatedDate))

    val rescheduledDate = today.plusWeeks(3)
    webTestClient.post()
      .uri("/v2/offenders/crn/${offender.crn}/schedule-ad-hoc-check-in")
      .headers(setAuthorisation(roles = listOf("ROLE_ESUPERVISION__ESUPERVISION_UI")))
      .contentType(MediaType.APPLICATION_JSON)
      .bodyValue("""{"requestedBy":"PRACT001","firstCheckin":"$rescheduledDate"}""")
      .exchange()
      .expectStatus().isOk
    verify(notificationService).sendCheckinScheduleChangedNotification(any(), any(), eq(false), eq(details), eq(rescheduledDate))
    verify(notificationService, never()).sendAdHocCheckinScheduledNotification(any(), any(), any(), any())
  }

  @ParameterizedTest
  @CsvSource("false, false", "false, true", "true, false", "true, true")
  fun `rebooking a cancelled ad hoc check-in sends a booking notification`(useAdHocEndpoint: Boolean, changeDate: Boolean) {
    val today = clock.today()
    val oldDate = today.plusWeeks(1)
    val newDate = if (changeDate) today.plusWeeks(2) else oldDate
    val offender = offenderRepository.save(
      offenderTemplate.copy(
        uuid = UUID.randomUUID(),
        crn = "X000123",
        status = OffenderStatus.VERIFIED,
        mode = CheckinMode.AD_HOC,
        firstCheckin = oldDate,
        checkinInterval = null,
      ).toEntity().apply { scheduleUpdatedAt = clock.instant().minusSeconds(60) },
    )
    checkinRepository.saveAndFlush(
      OffenderCheckin(
        uuid = UUID.randomUUID(),
        offender = offender,
        status = CheckinStatus.CANCELLED,
        dueDate = oldDate,
        createdAt = clock.instant().minusSeconds(120),
        createdBy = "SYSTEM",
        cancelledAt = clock.instant().minusSeconds(30),
        cancelledBy = "PRACT001",
      ),
    )
    val details = ContactDetails(
      crn = offender.crn,
      name = Name("John", "Smith"),
      dateOfBirth = LocalDate.of(1980, 1, 1),
      events = listOf(Event(number = 1L, mainOffence = CodedDescription("OFF01", "Test"), sentence = null)),
    )
    whenever(ndiliusApiClient.getContactDetailsStrict(offender.crn)).thenReturn(details)

    fun book() {
      if (useAdHocEndpoint) {
        webTestClient.post()
          .uri("/v2/offenders/crn/${offender.crn}/schedule-ad-hoc-check-in")
          .headers(setAuthorisation(roles = listOf("ROLE_ESUPERVISION__ESUPERVISION_UI")))
          .contentType(MediaType.APPLICATION_JSON)
          .bodyValue("""{"requestedBy":"PRACT001","firstCheckin":"$newDate"}""")
          .exchange()
          .expectStatus().isOk
      } else {
        updateSchedule(offender.uuid, """{"requestedBy":"PRACT001","firstCheckin":"$newDate","checkinInterval":null,"mode":"AD_HOC"}""")
      }
    }

    book()
    verify(notificationService).sendAdHocCheckinScheduledNotification(any(), any(), eq(details), eq(newDate))
    verify(notificationService, never()).sendCheckinScheduleChangedNotification(any(), any(), any(), any(), anyOrNull())
    assertTrue(checkinRepository.findAllByOffenderAndStatus(offender, CheckinStatus.SCHEDULED).any { it.dueDate == newDate })

    book()
    verify(notificationService, times(1)).sendAdHocCheckinScheduledNotification(any(), any(), eq(details), eq(newDate))
  }

  @Test
  fun `rebooking a cancelled ad hoc check-in for today creates a check-in`() {
    val today = clock.today()
    val offender = offenderRepository.save(
      offenderTemplate.copy(
        uuid = UUID.randomUUID(),
        crn = "X000123",
        status = OffenderStatus.VERIFIED,
        mode = CheckinMode.AD_HOC,
        firstCheckin = today,
        checkinInterval = null,
      ).toEntity().apply { scheduleUpdatedAt = clock.instant().minusSeconds(60) },
    )
    checkinRepository.saveAndFlush(
      OffenderCheckin(
        uuid = UUID.randomUUID(),
        offender = offender,
        status = CheckinStatus.CANCELLED,
        dueDate = today,
        createdAt = clock.instant().minusSeconds(120),
        createdBy = "SYSTEM",
        cancelledAt = clock.instant().minusSeconds(30),
        cancelledBy = "PRACT001",
      ),
    )
    val details = ContactDetails(
      crn = offender.crn,
      name = Name("John", "Smith"),
      dateOfBirth = LocalDate.of(1980, 1, 1),
      events = listOf(Event(number = 1L, mainOffence = CodedDescription("OFF01", "Test"), sentence = null)),
    )
    whenever(ndiliusApiClient.getContactDetails(offender.crn)).thenReturn(details)
    whenever(ndiliusApiClient.getContactDetailsStrict(offender.crn)).thenReturn(details)

    updateSchedule(offender.uuid, """{"requestedBy":"PRACT001","firstCheckin":"$today","checkinInterval":null,"mode":"AD_HOC"}""")

    assertTrue(checkinRepository.findAllByOffenderAndStatus(offender, CheckinStatus.CREATED).any { it.dueDate == today })
    verify(notificationService, never()).sendAdHocCheckinScheduledNotification(any(), any(), any(), any())
    verify(notificationService, never()).sendCheckinScheduleChangedNotification(any(), any(), any(), any(), anyOrNull())
  }

  private fun updateSchedule(uuid: UUID, schedule: String) {
    webTestClient.post()
      .uri("/v2/offenders/$uuid/update_details")
      .headers(setAuthorisation(roles = listOf("ROLE_ESUPERVISION__ESUPERVISION_UI")))
      .contentType(MediaType.APPLICATION_JSON)
      .bodyValue("""{"checkinSchedule":$schedule}""")
      .exchange()
      .expectStatus().isOk
  }
}
