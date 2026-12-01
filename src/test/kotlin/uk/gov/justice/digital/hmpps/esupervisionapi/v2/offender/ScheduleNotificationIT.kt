package uk.gov.justice.digital.hmpps.esupervisionapi.v2.offender

import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.eq
import org.mockito.kotlin.never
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
    verify(notificationService).sendCheckinScheduleChangedNotification(any(), eq(true), eq(details), eq(today.plusWeeks(2)))
    assertTrue(checkinRepository.findAllByOffenderAndStatus(offender, CheckinStatus.CREATED).isEmpty())

    updateSchedule(offender.uuid, """{"requestedBy":"PRACT001","firstCheckin":"$today","checkinInterval":null,"mode":"AD_HOC"}""")
    verify(notificationService).sendCheckinScheduleChangedNotification(any(), eq(true), eq(details), eq(today))
    verify(notificationService, never()).sendAdHocCheckinScheduledNotification(any(), any(), any())
    verify(notificationService, never()).sendCheckinScheduleChangedNotification(any(), eq(false), any(), anyOrNull())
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
