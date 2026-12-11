package uk.gov.justice.digital.hmpps.esupervisionapi.integration.v2.stats

import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.jdbc.core.JdbcTemplate
import uk.gov.justice.digital.hmpps.esupervisionapi.integration.IntegrationTestBase
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.StatsSummaryRepository
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.stats.CompletionDays
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.stats.DeviceUse
import java.time.LocalDate
import java.util.UUID

class DashboardTimingAndDeviceStatsIT : IntegrationTestBase() {

  @Autowired lateinit var jdbcTemplate: JdbcTemplate

  @Autowired lateinit var statsSummaryRepository: StatsSummaryRepository

  private val from = LocalDate.of(2026, 11, 1)
  private val to = LocalDate.of(2026, 12, 1)

  @BeforeEach
  @AfterEach
  fun clean() {
    jdbcTemplate.update("TRUNCATE TABLE event_audit_log_v2 RESTART IDENTITY CASCADE")
    jdbcTemplate.update("TRUNCATE TABLE offender_checkin_v2, offender_setup_v2, offender_v2 RESTART IDENTITY CASCADE")
  }

  @Test
  fun `practitioner task times average registration and review times and ignore missing data`() {
    // 0.5h and 2h => avg 1.25h. The setup without a start time and the one over 24h are ignored.
    setupCompleted("T000001", "2026-11-05T09:00:00Z", "2026-11-05T09:30:00Z")
    setupCompleted("T000002", "2026-11-05T10:00:00Z", "2026-11-05T12:00:00Z")
    setupCompleted("T000003", null, "2026-11-06T12:00:00Z")
    setupCompleted("T000004", "2026-11-06T08:00:00Z", "2026-11-07T14:00:00Z")

    reviewed("N03", timeToReview = 2.0, reviewDuration = 0.1)
    reviewed("N03", timeToReview = 4.0, reviewDuration = 0.3)
    reviewed("N04", timeToReview = 10.0, reviewDuration = 1.0)

    val times = statsSummaryRepository.getPractitionerTaskTimes(from, to)

    assertEquals(1.25, times.getValue("N03").avgHoursToRegister!!, 0.001)
    assertEquals(3.0, times.getValue("N03").avgHoursFromSubmissionToReview!!, 0.001)
    assertEquals(0.2, times.getValue("N03").avgHoursToReview!!, 0.001)
    assertNull(times.getValue("N04").avgHoursToRegister)
    assertEquals(10.0, times.getValue("N04").avgHoursFromSubmissionToReview!!, 0.001)
    assertEquals(16.0 / 3, times.getValue(null).avgHoursFromSubmissionToReview!!, 0.001)
  }

  @Test
  fun `completion days count submissions by day from the due date`() {
    submitted("N03", due = "2026-11-10", at = "2026-11-10T12:00:00Z", device = "Smartphone")
    submitted("N03", due = "2026-11-10", at = "2026-11-10T20:00:00Z", device = "Tablet")
    submitted("N03", due = "2026-11-10", at = "2026-11-11T12:00:00Z", device = "Desktop/Laptop")
    submitted("N04", due = "2026-11-10", at = "2026-11-12T12:00:00Z", device = null)

    val days = statsSummaryRepository.getCompletionDays(from, to)

    assertEquals(CompletionDays(day1 = 2, day2 = 1, day3 = 0, totalCompleted = 3), days.getValue("N03"))
    assertEquals(CompletionDays(day1 = 2, day2 = 1, day3 = 1, totalCompleted = 4), days.getValue(null))
    assertEquals(0.5, days.getValue(null).pct(2), 0.001)

    val devices = statsSummaryRepository.getDeviceUse(from, to)

    assertEquals(DeviceUse(smartphone = 1, tablet = 1, desktopOrLaptop = 1, dataMissing = 0), devices.getValue("N03"))
    assertEquals(DeviceUse(smartphone = 1, tablet = 1, desktopOrLaptop = 1, dataMissing = 1), devices.getValue(null))
    assertEquals(0.25, devices.getValue(null).percentages().getValue("dataMissing"), 0.001)
  }

  @Test
  fun `check ins submitted outside days 1 to 3 are ignored so the percentages add up`() {
    val wideTo = to.plusDays(2)
    submitted("N03", due = "2026-11-10", at = "2026-11-10T12:00:00Z", device = null)
    submitted("N03", due = "2026-11-10", at = "2026-11-11T12:00:00Z", device = null)
    submitted("N03", due = "2026-11-10", at = "2026-11-08T12:00:00Z", device = null)

    val days = statsSummaryRepository.getCompletionDays(from, wideTo).getValue("N03")

    assertEquals(CompletionDays(day1 = 1, day2 = 1, day3 = 0, totalCompleted = 2), days)
    assertEquals(1.0, days.pct(days.day1) + days.pct(days.day2) + days.pct(days.day3), 0.001)
  }

  @Test
  fun `a provider code named ALL does not replace the total`() {
    val wideTo = to.plusDays(1)
    submitted("N03", due = "2026-11-10", at = "2026-11-10T12:00:00Z", device = "Smartphone")
    submitted("N03", due = "2026-11-10", at = "2026-11-10T13:00:00Z", device = "Smartphone")
    submitted("ALL", due = "2026-11-10", at = "2026-11-10T14:00:00Z", device = "Tablet")

    val days = statsSummaryRepository.getCompletionDays(from, wideTo)
    val devices = statsSummaryRepository.getDeviceUse(from, wideTo)

    assertEquals(3L, days.getValue(null).totalCompleted)
    assertEquals(1L, days.getValue("ALL").totalCompleted)
    assertEquals(2L, days.getValue("N03").totalCompleted)
    assertEquals(DeviceUse(smartphone = 2, tablet = 1), devices.getValue(null))
    assertEquals(DeviceUse(tablet = 1), devices.getValue("ALL"))
  }

  @Test
  fun `registration time is not taken from an earlier attempt when the latest setup has no start time`() {
    val retryTo = to.plusDays(3)
    setupCompleted("T000010", "2026-11-08T08:50:00Z", "2026-11-08T10:30:00Z")
    retrySetup("T000010", createdAt = "2026-11-08T10:00:00Z", startedAt = null)

    assertNull(statsSummaryRepository.getPractitionerTaskTimes(from, retryTo)[null]?.avgHoursToRegister)
  }

  @Test
  fun `month bounds are London time, so an event just after midnight in BST belongs to that month`() {
    val may = LocalDate.of(2026, 5, 1)
    val june = LocalDate.of(2026, 6, 1)
    submitted("N03", due = "2026-05-01", at = "2026-04-30T23:30:00Z", device = "Tablet")
    submitted("N03", due = "2026-05-31", at = "2026-05-31T23:30:00Z", device = "Tablet")
    setupCompleted("T000011", "2026-04-30T23:00:00Z", "2026-04-30T23:30:00Z")
    reviewed("N03", timeToReview = 2.0, reviewDuration = 0.5, at = "2026-04-30T23:30:00Z")

    assertEquals(CompletionDays(day1 = 1, totalCompleted = 1), statsSummaryRepository.getCompletionDays(may, june).getValue(null))
    assertEquals(DeviceUse(tablet = 1), statsSummaryRepository.getDeviceUse(may, june).getValue(null))
    val times = statsSummaryRepository.getPractitionerTaskTimes(may, june).getValue(null)
    assertEquals(0.5, times.avgHoursToRegister!!, 0.001)
    assertEquals(2.0, times.avgHoursFromSubmissionToReview!!, 0.001)
  }

  @Test
  fun `no data gives empty results`() {
    val emptyFrom = LocalDate.of(2020, 1, 1)
    val emptyTo = LocalDate.of(2020, 2, 1)

    assertNull(statsSummaryRepository.getPractitionerTaskTimes(emptyFrom, emptyTo)[null]?.avgHoursToReview)
    assertEquals(0L, statsSummaryRepository.getCompletionDays(emptyFrom, emptyTo)[null]?.totalCompleted ?: 0L)
    assertEquals(0L, statsSummaryRepository.getDeviceUse(emptyFrom, emptyTo)[null]?.smartphone ?: 0L)
  }

  private fun createOffender(crn: String): Long {
    jdbcTemplate.update(
      """
      INSERT INTO offender_v2 (uuid, crn, practitioner_id, status, first_checkin, checkin_interval, created_at, created_by, updated_at)
      VALUES (?, ?, 'P1', 'VERIFIED', '2026-11-01', interval '7 days', now(), 'test', now())
      ON CONFLICT DO NOTHING
      """,
      UUID.randomUUID(),
      crn,
    )
    return jdbcTemplate.queryForObject("SELECT id FROM offender_v2 WHERE crn = ?", Long::class.java, crn)!!
  }

  private fun setupCompleted(crn: String, startedAt: String?, completedAt: String) {
    val offenderId = createOffender(crn)
    jdbcTemplate.update(
      "INSERT INTO offender_setup_v2 (uuid, offender_id, practitioner_id, created_at, started_at) VALUES (?, ?, 'P1', COALESCE(?::timestamptz, ?::timestamptz - interval '1 minute'), ?::timestamptz)",
      UUID.randomUUID(),
      offenderId,
      startedAt,
      completedAt,
      startedAt,
    )
    jdbcTemplate.update(
      """
      INSERT INTO event_audit_log_v2 (event_type, occurred_at, crn, practitioner_id, provider_code, provider_description)
      VALUES ('SETUP_COMPLETED', ?::timestamptz, ?, 'P1', 'N03', 'Wales')
      """,
      completedAt,
      crn,
    )
  }

  private fun retrySetup(crn: String, createdAt: String, startedAt: String?) {
    jdbcTemplate.update(
      "INSERT INTO offender_setup_v2 (uuid, offender_id, practitioner_id, created_at, started_at) VALUES (?, ?, 'P1', ?::timestamptz, ?::timestamptz)",
      UUID.randomUUID(),
      createOffender(crn),
      createdAt,
      startedAt,
    )
  }

  private fun reviewed(provider: String, timeToReview: Double, reviewDuration: Double, at: String = "2026-11-15T10:00:00Z") {
    jdbcTemplate.update(
      """
      INSERT INTO event_audit_log_v2 (event_type, occurred_at, crn, practitioner_id, provider_code, provider_description, time_to_review_hours, review_duration_hours)
      VALUES ('CHECKIN_REVIEWED', ?::timestamptz, 'R000001', 'P1', ?, ?, ?, ?)
      """,
      at,
      provider,
      provider,
      timeToReview,
      reviewDuration,
    )
  }

  private fun submitted(provider: String, due: String, at: String, device: String?) {
    val crn = "S" + (jdbcTemplate.queryForObject("SELECT count(*) FROM offender_v2", Long::class.java)!! + 1).toString().padStart(6, '0')
    val offenderId = createOffender(crn)
    val checkinUuid = UUID.randomUUID()
    val survey = if (device == null) "{}" else """{"device":{"deviceType":"$device"}}"""
    jdbcTemplate.update(
      """
      INSERT INTO offender_checkin_v2 (uuid, offender_id, status, due_date, created_at, created_by, survey_response)
      VALUES (?, ?, 'SUBMITTED', ?::date, now(), 'test', ?::jsonb)
      """,
      checkinUuid,
      offenderId,
      due,
      survey,
    )
    jdbcTemplate.update(
      """
      INSERT INTO event_audit_log_v2 (event_type, occurred_at, crn, practitioner_id, provider_code, provider_description, checkin_uuid, checkin_due_date)
      VALUES ('CHECKIN_SUBMITTED', ?::timestamptz, ?, 'P1', ?, ?, ?, ?::date)
      """,
      at,
      crn,
      provider,
      provider,
      checkinUuid,
      due,
    )
  }
}
