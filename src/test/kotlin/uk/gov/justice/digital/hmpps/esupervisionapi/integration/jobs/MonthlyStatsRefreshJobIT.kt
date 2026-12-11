package uk.gov.justice.digital.hmpps.esupervisionapi.integration.jobs

import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.jdbc.core.JdbcTemplate
import uk.gov.justice.digital.hmpps.esupervisionapi.integration.IntegrationTestBase
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.StatsSummaryRepository
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.audit.OffenderAuditEventType
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.jobs.MonthlyStatsRefreshJob
import java.math.BigDecimal
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

class MonthlyStatsRefreshJobIT : IntegrationTestBase() {

  @Autowired lateinit var jdbcTemplate: JdbcTemplate

  @Autowired lateinit var statsSummaryRepository: StatsSummaryRepository

  private val fixedClock: Clock =
    Clock.fixed(Instant.parse("2026-02-22T12:00:00Z"), ZoneOffset.UTC)

  @BeforeEach
  fun setupDb() {
    jdbcTemplate.update("TRUNCATE TABLE event_audit_log_v2 RESTART IDENTITY CASCADE")
  }

  @AfterEach
  fun cleanDb() {
    jdbcTemplate.update("TRUNCATE TABLE event_audit_log_v2 RESTART IDENTITY CASCADE")
    jdbcTemplate.update("TRUNCATE TABLE monthly_stats RESTART IDENTITY CASCADE")
    jdbcTemplate.update("TRUNCATE TABLE monthly_feedback_stats RESTART IDENTITY CASCADE")
    jdbcTemplate.update("TRUNCATE TABLE feedback RESTART IDENTITY CASCADE")
  }

  @Test
  fun `we get valid ZERO results event when no data is available`() {
    val job = MonthlyStatsRefreshJob(jdbcTemplate, fixedClock)
    job.refresh()

    val fromMonth = LocalDate.of(2026, 1, 1)
    val toMonth = LocalDate.of(2026, 4, 1)
    val allResult = statsSummaryRepository.getSummary(fromMonth, toMonth, "ALL")
    assertEquals(1, allResult.size)
    assertEquals(0, allResult.first().totalSignedUp)

    val providerResult = statsSummaryRepository.getSummary(fromMonth, toMonth, "PROVIDER")
    assertEquals(1, providerResult.size)
    assertEquals("ALL", providerResult.first().providerCode)

    val feedbackResult = statsSummaryRepository.getFeedbackSummary(fromMonth, toMonth)
    assertEquals(0, feedbackResult.feedbackTotal)
  }

  @Test
  fun `refresh populates monthly tables and MV`() {
    jdbcTemplate.update(
      """
      INSERT INTO event_audit_log_v2 (
        id, event_type, occurred_at, crn, practitioner_id,
        local_admin_unit_code, local_admin_unit_description,
        pdu_code, pdu_description,
        provider_code, provider_description,
        checkin_uuid, checkin_status, checkin_due_date,
        time_to_submit_hours,
        time_to_review_hours, review_duration_hours,
        auto_id_check_result, manual_id_check_result, notes
      )
      VALUES
        (1, 'SETUP_COMPLETED', '2026-01-05T10:00:00Z', 'X968714', 'AutomatedTestUser',
         'WPTNWS', 'North Wales', 'WPTNWS', 'North Wales',
         'N03', 'Wales', NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL),

        (32, 'SETUP_COMPLETED', '2026-01-05T15:12:45.906Z', 'X374635', 'AutomatedTestUser2',
         'WPTNWS', 'North Wales', 'WPTNWS', 'North Wales',
         'N03', 'Wales', NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL),
        
        (120, 'SETUP_COMPLETED', '2026-02-03T11:12:45.000Z', 'X000011', 'AutomatedTestUser2',
         'WPTNWS', 'North Wales', 'WPTNWS', 'North Wales',
         'N03', 'Wales', NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL),

        (10, 'CHECKIN_SUBMITTED', '2026-01-09T14:14:11.695Z', 'X971072', 'P12345',
         'N04ALL', 'All NPS Midlands LDU', 'N04ALL', 'All NPS Midlands',
         'N04', 'NPS Midlands',
         '882bef16-97ae-4c34-a251-837845daa421'::uuid,
         'SUBMITTED', '2026-01-22', 1.97,
         NULL, NULL, 'MATCH', NULL, NULL),

        (11, 'CHECKIN_REVIEWED', '2026-01-09T14:21:57.482Z', 'X971072', 'P12345',
         'N04ALL', 'All NPS Midlands LDU', 'N04ALL', 'All NPS Midlands',
         'N04', 'NPS Midlands',
         '882bef16-97ae-4c34-a251-837845daa421'::uuid,
         'REVIEWED', '2026-01-25', NULL,
         NULL, NULL, NULL, 'MATCH', 'Reviewed'),

        (94, 'CHECKIN_EXPIRED', '2026-01-12T09:15:00.736Z', 'X971073', 'ABC123',
         'N07ALL', 'All London', 'N07ALL', 'All London',
         'N07', 'London',
         '927829aa-d061-4e6d-8cbb-50bbb691a2b3'::uuid,
         'EXPIRED', '2025-12-08',
         NULL, NULL, NULL, NULL, NULL, 'Expired')
      """,
    )

    jdbcTemplate.update(
      """
      INSERT INTO feedback (feedback, created_at)
      VALUES
        ('{"version":1,"howEasy":"veryEasy","gettingSupport":"yes","helpsFeelSupported":"yes","lessContactNeeded":"no"}'::jsonb, '2026-01-08T10:00:00Z'),
        ('{"version":1,"gettingSupport":"no","helpsFeelSupported":"no"}'::jsonb, '2026-01-11T10:00:00Z'),
        ('{"version":1,"gettingSupport":"no","helpsFeelSupported":"yes","lessContactNeeded":"maybe"}'::jsonb, '2026-02-01T10:00:00Z')
      """,
    )

    val job = MonthlyStatsRefreshJob(jdbcTemplate, fixedClock)
    job.refresh(LocalDate.of(2026, 1, 1))
    job.refresh(LocalDate.of(2026, 2, 1))

    val monthlyStatsCount =
      jdbcTemplate.queryForObject(
        "SELECT COUNT(*) FROM monthly_stats WHERE month = '2026-01-01'",
        Long::class.java,
      )!!

    // N03, N04, N07
    assertEquals(3L, monthlyStatsCount)

    val northWales =
      jdbcTemplate.queryForMap(
        """
        SELECT * FROM monthly_stats
        WHERE month = '2026-01-01'
          AND provider_code = 'N03'
        """,
      )

    assertEquals(2L, northWales["users_activated"])
    assertEquals(0L, northWales["users_deactivated"])

    val fromMonth = LocalDate.parse("2026-01-01")
    val toMonth = LocalDate.parse("2026-02-01")
    val feedbackSummary = statsSummaryRepository.getFeedbackSummary(fromMonth, toMonth)

    assertEquals(2L, feedbackSummary.feedbackTotal)
    assertEquals(1L, feedbackSummary.howEasyCounts["veryEasy"])
    assertEquals(0, BigDecimal("1.0000").compareTo(feedbackSummary.howEasyPct["veryEasy"]))
    assertEquals(1L, feedbackSummary.gettingSupportCounts["yes"])
    assertEquals(1L, feedbackSummary.gettingSupportCounts["no"])
    assertEquals(0, BigDecimal("0.5000").compareTo(feedbackSummary.gettingSupportPct["yes"]))
    assertEquals(0, BigDecimal("0.5000").compareTo(feedbackSummary.gettingSupportPct["no"]))
    assertEquals(2L, feedbackSummary.improvementsCounts["notAnswered"])
    assertEquals(0, feedbackSummary.improvementsPct.size)
    assertEquals(1L, feedbackSummary.helpsFeelSupportedCounts["yes"])
    assertEquals(1L, feedbackSummary.helpsFeelSupportedCounts["no"])
    assertEquals(0L, feedbackSummary.helpsFeelSupportedCounts["notAnswered"])
    assertEquals(0, BigDecimal("0.5000").compareTo(feedbackSummary.helpsFeelSupportedPct["yes"]))
    assertEquals(1L, feedbackSummary.lessContactNeededCounts["no"])
    // feedback from before the new questions went live was never asked them, so is not counted as notAnswered
    assertEquals(0L, feedbackSummary.lessContactNeededCounts["notAnswered"])
    assertEquals(0, BigDecimal("1.0000").compareTo(feedbackSummary.lessContactNeededPct["no"]))

    val feedbackRows =
      jdbcTemplate.queryForObject(
        """
        SELECT COUNT(*)
        FROM monthly_feedback_stats
        WHERE month = '2026-01-01'
          AND feedback_version = 1
        """,
        Long::class.java,
      )!!
    assertEquals(5L, feedbackRows) // 3 original questions + 2 yes/no questions, even where improvements has no answers

    val allRow =
      jdbcTemplate.queryForList(
        """
        SELECT * FROM stats_summary_provider_month
        WHERE row_type = 'ALL'
        """,
      )

    assertEquals(2L, allRow[0]["active_users"])

    val providerRowCount =
      jdbcTemplate.queryForObject(
        """
        SELECT COUNT(*)
        FROM stats_summary_provider_month
        WHERE row_type = 'PROVIDER'
          AND provider_code IN ('N03', 'N04', 'N07')
          AND month = '2026-01-01'
        """,
        Long::class.java,
      )!!

    assertEquals(3L, providerRowCount)

    val allSummary = statsSummaryRepository.getSummary(fromMonth, toMonth, "ALL").first()
    assertEquals(1, allSummary.completedCheckins)
    assertEquals(1, allSummary.notCompletedOnTime)

    val providerSummary = statsSummaryRepository.getSummary(fromMonth, toMonth, "PROVIDER")
    assertEquals(3, providerSummary.size)
    val midlandsSummary = providerSummary.find { it.providerCode == "N04" }!!
    assertEquals(1, midlandsSummary.completedCheckins)
    assertEquals(0, midlandsSummary.notCompletedOnTime)
    assertEquals(1.0, midlandsSummary.pctCompletedCheckins)
    assertEquals(0.0, midlandsSummary.pctExpiredCheckins)

    val extendedFeedbackSummary = statsSummaryRepository.getFeedbackSummary(fromMonth, toMonth.plusMonths(1))
    assertEquals(3, extendedFeedbackSummary.feedbackTotal)
    assertEquals(1L, extendedFeedbackSummary.gettingSupportCounts["yes"])
    assertEquals(2L, extendedFeedbackSummary.gettingSupportCounts["no"])
    assertEquals(BigDecimal("0.6667"), extendedFeedbackSummary.gettingSupportPct["no"])
    assertEquals(2L, extendedFeedbackSummary.helpsFeelSupportedCounts["yes"])
    assertEquals(1L, extendedFeedbackSummary.helpsFeelSupportedCounts["no"])
    assertEquals(BigDecimal("0.6667"), extendedFeedbackSummary.helpsFeelSupportedPct["yes"])
    // an unexpected value is never counted as an answer; this one is from before the new questions
    // went live, so it is not counted as notAnswered either
    assertEquals(null, extendedFeedbackSummary.lessContactNeededCounts["maybe"])
    assertEquals(0L, extendedFeedbackSummary.lessContactNeededCounts["notAnswered"])
  }

  @Test
  fun `new feedback questions only count as not answered after they went live`() {
    jdbcTemplate.update(
      """
      INSERT INTO feedback (feedback, created_at)
      VALUES
        -- old form, before the new questions went live
        ('{"version":1,"howEasy":"easy"}'::jsonb, '2026-10-20T10:00:00Z'),
        ('{"version":1,"howEasy":"easy"}'::jsonb, '2026-11-03T15:08:57Z'),
        -- new form
        ('{"version":1,"howEasy":"easy"}'::jsonb, '2026-11-03T15:08:58Z'),
        ('{"version":1,"howEasy":"easy","helpsFeelSupported":"yes"}'::jsonb, '2026-11-04T10:00:00Z'),
        ('{"version":1,"howEasy":"easy","helpsFeelSupported":"no","lessContactNeeded":"yes"}'::jsonb, '2026-11-05T10:00:00Z'),
        ('{"version":1,"howEasy":"easy","helpsFeelSupported":"yes","lessContactNeeded":"maybe"}'::jsonb, '2026-11-06T10:00:00Z')
      """,
    )

    val job = MonthlyStatsRefreshJob(jdbcTemplate, fixedClock)
    job.refresh(LocalDate.of(2026, 10, 1), LocalDate.of(2026, 11, 1))

    val summary = statsSummaryRepository.getFeedbackSummary(LocalDate.of(2026, 10, 1), LocalDate.of(2026, 12, 1))

    assertEquals(6L, summary.feedbackTotal)
    // existing questions are unaffected
    assertEquals(6L, summary.howEasyCounts["easy"])
    assertEquals(mapOf("yes" to 2L, "no" to 1L, "notAnswered" to 1L), summary.helpsFeelSupportedCounts)
    assertEquals(0, BigDecimal("0.6667").compareTo(summary.helpsFeelSupportedPct["yes"]))
    assertEquals(0, BigDecimal("0.3333").compareTo(summary.helpsFeelSupportedPct["no"]))
    // an unexpected value counts as not answered
    assertEquals(mapOf("yes" to 1L, "notAnswered" to 3L), summary.lessContactNeededCounts)
    assertEquals(0, BigDecimal("1.0000").compareTo(summary.lessContactNeededPct["yes"]))

    val monthlyNotAnswered =
      jdbcTemplate.queryForList(
        """
        SELECT month, feedback_key, (counts->>'notAnswered')::bigint AS not_answered
        FROM monthly_feedback_stats
        WHERE feedback_key IN ('helpsFeelSupported', 'lessContactNeeded')
        ORDER BY month, feedback_key
        """,
      ).map { Triple(it["month"].toString(), it["feedback_key"], it["not_answered"]) }
    assertEquals(
      listOf(
        Triple("2026-10-01", "helpsFeelSupported", 0L),
        Triple("2026-10-01", "lessContactNeeded", 0L),
        Triple("2026-11-01", "helpsFeelSupported", 1L),
        Triple("2026-11-01", "lessContactNeeded", 3L),
      ),
      monthlyNotAnswered,
    )
  }

  @Test
  fun `refresh counts automated deactivations as deactivations`() {
    jdbcTemplate.update(
      """
      INSERT INTO event_audit_log_v2 (id, event_type, occurred_at, crn, practitioner_id, provider_code, provider_description)
      VALUES
        (1, 'SETUP_COMPLETED', '2026-01-05T10:00:00Z', 'X000001', 'P1', 'N03', 'Wales'),
        (2, 'SETUP_COMPLETED', '2026-01-05T10:00:00Z', 'X000002', 'P1', 'N03', 'Wales'),
        (3, 'SETUP_COMPLETED', '2026-01-05T10:00:00Z', 'X000003', 'P1', 'N03', 'Wales'),
        (4, 'SETUP_COMPLETED', '2026-01-05T10:00:00Z', 'X000004', 'P1', 'N03', 'Wales'),
        (5, 'OFFENDER_DEACTIVATED', '2026-01-10T10:00:00Z', 'X000001', 'P1', 'N03', 'Wales'),
        (6, 'OFFENDER_AUTO_DEACTIVATED_CONTACT_SUSPENDED', '2026-01-11T10:00:00Z', 'X000002', 'P1', 'N03', 'Wales'),
        (7, 'OFFENDER_AUTO_DEACTIVATED_NO_ACTIVE_EVENTS', '2026-01-12T10:00:00Z', 'X000003', 'P1', 'N03', 'Wales'),
        (8, 'OFFENDER_AUTO_DEACTIVATED_SELECTED_EVENT_NO_LONGER_ACTIVE', '2026-01-13T10:00:00Z', 'X000004', 'P1', 'N03', 'Wales')
      """,
    )

    MonthlyStatsRefreshJob(jdbcTemplate, fixedClock).refresh(LocalDate.of(2026, 1, 1))

    val summary = statsSummaryRepository.getSummary(LocalDate.of(2026, 1, 1), LocalDate.of(2026, 2, 1), "ALL").first()
    assertEquals(4, summary.totalSignedUp)
    assertEquals(4, summary.totalInactiveUsers)
    assertEquals(0, summary.totalActiveUsers)
  }

  @ParameterizedTest
  @EnumSource(OffenderAuditEventType::class)
  fun `refresh applies each offender audit event type's change to the active count`(eventType: OffenderAuditEventType) {
    jdbcTemplate.update(
      """
      INSERT INTO event_audit_log_v2 (id, event_type, occurred_at, crn, practitioner_id, provider_code, provider_description)
      VALUES (1, ?, '2026-01-05T10:00:00Z', 'X000001', 'P1', 'N03', 'Wales')
      """,
      eventType.name,
    )

    MonthlyStatsRefreshJob(jdbcTemplate, fixedClock).refresh(LocalDate.of(2026, 1, 1))

    val summary = statsSummaryRepository.getSummary(LocalDate.of(2026, 1, 1), LocalDate.of(2026, 2, 1), "ALL").first()
    assertEquals(eventType.activeCountChange.toLong(), summary.totalActiveUsers)
  }

  @Test
  fun `refresh attributes a deactivation without a provider to the CRN's previous provider`() {
    jdbcTemplate.update(
      """
      INSERT INTO event_audit_log_v2 (id, event_type, occurred_at, crn, practitioner_id, provider_code, provider_description)
      VALUES
        (1, 'SETUP_COMPLETED', '2025-12-05T10:00:00Z', 'X000001', 'P1', 'N03', 'Wales'),
        (2, 'SETUP_COMPLETED', '2026-01-05T10:00:00Z', 'X000002', 'P1', 'N04', 'Midlands'),
        (3, 'OFFENDER_AUTO_DEACTIVATED_CONTACT_SUSPENDED', '2026-01-11T10:00:00Z', 'X000001', 'P1', NULL, NULL)
      """,
    )

    val job = MonthlyStatsRefreshJob(jdbcTemplate, fixedClock)
    job.refresh(LocalDate.of(2025, 12, 1), LocalDate.of(2026, 1, 1))

    val wales = statsSummaryRepository.getSummary(LocalDate.of(2026, 1, 1), LocalDate.of(2026, 2, 1), "PROVIDER")
      .single { it.providerCode == "N03" }
    assertEquals(1, wales.totalInactiveUsers)
    assertEquals(0, wales.totalActiveUsers)
  }

  @Test
  fun `a provider with no activity in the selected months still shows its totals`() {
    jdbcTemplate.update(
      """
      INSERT INTO event_audit_log_v2 (id, event_type, occurred_at, crn, practitioner_id, provider_code, provider_description)
      VALUES
        (1, 'SETUP_COMPLETED', '2026-01-05T10:00:00Z', 'X000001', 'P1', 'N03', 'Wales'),
        (2, 'SETUP_COMPLETED', '2026-01-06T10:00:00Z', 'X000002', 'P1', 'N03', 'Wales'),
        (3, 'OFFENDER_AUTO_DEACTIVATED_NO_ACTIVE_EVENTS', '2026-01-11T10:00:00Z', 'X000002', 'P1', NULL, NULL),
        (4, 'SETUP_COMPLETED', '2026-02-05T10:00:00Z', 'X000003', 'P1', 'N04', 'Midlands')
      """,
    )

    val job = MonthlyStatsRefreshJob(jdbcTemplate, fixedClock)
    job.refresh(LocalDate.of(2026, 1, 1), LocalDate.of(2026, 2, 1))

    val february = statsSummaryRepository.getSummary(LocalDate.of(2026, 2, 1), LocalDate.of(2026, 3, 1), "PROVIDER")
    val wales = february.single { it.providerCode == "N03" }

    assertEquals(2, wales.totalSignedUp)
    assertEquals(1, wales.totalActiveUsers)
    assertEquals(1, wales.totalInactiveUsers)
    assertEquals(0, wales.completedCheckins)
    assertEquals(0, wales.signedUp)
    assertEquals(1, february.single { it.providerCode == "N04" }.totalSignedUp)
  }

  @Test
  fun `share of sign ups uses the same as-of month as the totals when the range has no activity`() {
    jdbcTemplate.update(
      """
      INSERT INTO event_audit_log_v2 (id, event_type, occurred_at, crn, practitioner_id, provider_code, provider_description)
      VALUES
        (1, 'SETUP_COMPLETED', '2026-01-05T10:00:00Z', 'X000001', 'P1', 'N03', 'Wales'),
        (2, 'SETUP_COMPLETED', '2026-01-06T10:00:00Z', 'X000002', 'P1', 'N04', 'Midlands')
      """,
    )

    MonthlyStatsRefreshJob(jdbcTemplate, fixedClock).refresh(LocalDate.of(2026, 1, 1), LocalDate.of(2026, 2, 1))

    val from = LocalDate.of(2026, 2, 1)
    val to = LocalDate.of(2026, 3, 1)
    val total = statsSummaryRepository.getSummary(from, to, "ALL").single()
    val providers = statsSummaryRepository.getSummary(from, to, "PROVIDER")

    assertEquals(2, total.totalSignedUp)
    assertEquals(1.0, total.pctSignedUpOfTotal, 0.0001)
    assertEquals(0.5, providers.single { it.providerCode == "N03" }.pctSignedUpOfTotal, 0.0001)
    assertEquals(0.5, providers.single { it.providerCode == "N04" }.pctSignedUpOfTotal, 0.0001)
  }

  @Test
  fun `refresh keeps a provider that has no description`() {
    jdbcTemplate.update(
      """
      INSERT INTO event_audit_log_v2 (id, event_type, occurred_at, crn, practitioner_id, provider_code, provider_description)
      VALUES
        (1, 'SETUP_COMPLETED', '2026-01-05T10:00:00Z', 'X000001', 'P1', 'N03', NULL),
        (2, 'SETUP_COMPLETED', '2026-01-05T10:00:00Z', 'X000002', 'P1', 'N03', NULL),
        (3, 'OFFENDER_AUTO_DEACTIVATED_NO_ACTIVE_EVENTS', '2026-01-11T10:00:00Z', 'X000001', 'P1', NULL, NULL)
      """,
    )

    MonthlyStatsRefreshJob(jdbcTemplate, fixedClock).refresh(LocalDate.of(2026, 1, 1))

    val provider = statsSummaryRepository.getSummary(LocalDate.of(2026, 1, 1), LocalDate.of(2026, 2, 1), "PROVIDER")
      .single { it.providerCode == "N03" }
    assertEquals(2, provider.totalSignedUp)
    assertEquals(1, provider.totalActiveUsers)
  }

  @Test
  fun `scheduled refresh also refreshes the previous month`() {
    jdbcTemplate.update(
      """
      INSERT INTO event_audit_log_v2 (id, event_type, occurred_at, crn, practitioner_id, provider_code, provider_description)
      VALUES (1, 'SETUP_COMPLETED', '2026-01-31T23:00:00Z', 'X000001', 'P1', 'N03', 'Wales')
      """,
    )

    MonthlyStatsRefreshJob(jdbcTemplate, fixedClock).refresh()

    val activated = jdbcTemplate.queryForObject(
      "SELECT users_activated FROM monthly_stats WHERE month = '2026-01-01' AND provider_code = 'N03'",
      Long::class.java,
    )
    assertEquals(1L, activated)
  }

  @Test
  fun `refresh ignores excluded 'XXX' provider code`() {
    // This provider should be excluded by the refresh_monthly_stats function filter
    jdbcTemplate.update(
      """
      INSERT INTO event_audit_log_v2 (
        id, event_type, occurred_at, crn, practitioner_id,
        local_admin_unit_code, local_admin_unit_description,
        pdu_code, pdu_description,
        provider_code, provider_description,
        checkin_uuid, checkin_status, checkin_due_date,
        time_to_submit_hours,
        time_to_review_hours, review_duration_hours,
        auto_id_check_result, manual_id_check_result, notes
      )
      VALUES
        (2001, 'SETUP_COMPLETED', '2026-01-06T10:00:00Z', 'X000001', 'AutomatedTestUser',
         'ZZZZZZ', 'ZZ Test', 'ZZZZZZ', 'ZZ Test',
         'XXX', 'ZZ BAST Public Provider 1', NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL),

        (2002, 'CHECKIN_SUBMITTED', '2026-01-10T10:00:00Z', 'X000002', 'P99999',
         'ZZZZZZ', 'ZZ Test', 'ZZZZZZ', 'ZZ Test',
         'XXX', 'ZZ BAST Public Provider 1',
         '11111111-1111-1111-1111-111111111111'::uuid,
         'SUBMITTED', '2026-01-22', 2.5,
         NULL, NULL, 'MATCH', NULL, NULL)
      """,
    )

    val job = MonthlyStatsRefreshJob(jdbcTemplate, fixedClock)
    job.refresh()

    // Should NOT create a row for the excluded provider
    val excludedProviderRows =
      jdbcTemplate.queryForObject(
        """
        SELECT COUNT(*)
        FROM monthly_stats
        WHERE month = '2026-01-01'
          AND provider_code = 'XXX'
        """,
        Long::class.java,
      )!!
    assertEquals(0L, excludedProviderRows)

    // January should still be empty (we inserted only XXX events)
    val monthlyStatsCount =
      jdbcTemplate.queryForObject(
        "SELECT COUNT(*) FROM monthly_stats WHERE month = '2026-01-01'",
        Long::class.java,
      )!!
    assertEquals(0L, monthlyStatsCount)
  }
}
