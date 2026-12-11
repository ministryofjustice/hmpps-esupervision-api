package uk.gov.justice.digital.hmpps.esupervisionapi.integration.v2.stats

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.transaction.annotation.Transactional
import uk.gov.justice.digital.hmpps.esupervisionapi.integration.IntegrationTestBase
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.StatsSummaryRepository
import java.time.LocalDate

class StatsIntegrationTest : IntegrationTestBase() {
  @Autowired private lateinit var jdbcTemplate: JdbcTemplate

  @Autowired private lateinit var repository: StatsSummaryRepository

  @Test
  @Transactional
  fun `counts activity by provider and deduplicates people across providers and months`() {
    jdbcTemplate.update(
      """
      INSERT INTO event_audit_log_v2 (event_type, occurred_at, crn, provider_code, checkin_uuid)
      VALUES
        ('OFFENDER_DEACTIVATED', '2020-01-02T12:00:00Z', 'T000001', 'T01', NULL),
        ('OFFENDER_DEACTIVATED', '2020-02-02T12:00:00Z', 'T000001', 'T02', NULL),
        ('OFFENDER_AUTO_DEACTIVATED_INELIGIBLE', '2020-02-03T12:00:00Z', 'T000002', 'T01', NULL),
        ('OFFENDER_REACTIVATED', '2020-02-04T12:00:00Z', 'T000001', NULL, NULL),
        ('OFFENDER_REACTIVATED', '2020-03-01T00:00:00Z', 'T000003', 'T02', NULL),
        ('CHECKIN_CANCELLED', '2020-02-05T12:00:00Z', 'T000001', 'T02', '00000000-0000-0000-0000-000000000001')
      """,
    )

    val stats = repository.getCheckinActivity(LocalDate.of(2020, 1, 1), LocalDate.of(2020, 3, 1))

    assertEquals(1L, stats.getValue(null).peopleStoppedByPractitioner)
    assertEquals(1L, stats.getValue("T01").peopleStoppedByPractitioner)
    assertEquals(1L, stats.getValue("T02").peopleStoppedByPractitioner)
    assertEquals(1L, stats.getValue("T01").peopleAutomaticallyStopped)
    assertEquals(1L, stats.getValue("T02").peopleRestartedByPractitioner)
    assertEquals(1L, stats.getValue("T02").checkinsCancelledByPractitioner)
  }

  @Test
  fun `get stats returns 200 with empty stats when no data exists for range`() {
    webTestClient.get()
      .uri("/v2/stats?fromMonth=2020-01&toMonth=2020-02")
      .headers(setAuthorisation(roles = listOf("ROLE_ESUPERVISION__ESUPERVISION_UI")))
      .exchange()
      .expectStatus().isOk
      .expectBody()
      .jsonPath("$.total.totalSignedUp").isEqualTo(0)
      .jsonPath("$.total.feedbackTotal").isEqualTo(0)
      .jsonPath("$.total.checkinsCancelledByPractitioner").isEqualTo(0)
      .jsonPath("$.total.peopleAutomaticallyStopped").isEqualTo(0)
      .jsonPath("$.total.peopleStoppedByPractitioner").isEqualTo(0)
      .jsonPath("$.total.peopleRestartedByPractitioner").isEqualTo(0)
      .jsonPath("$.total.pctPeopleRestartedByPractitioner").isEqualTo(0.0)
      .jsonPath("$.total.peopleOnRecurringCheckins").exists()
      .jsonPath("$.total.peopleOnAdHocCheckins").exists()
      .jsonPath("$.total.riskManagementHelpCounts.yes").isEqualTo(0)
      .jsonPath("$.total.checkinsNeedingAttention").isEqualTo(0)
      .jsonPath("$.total.scheduledWeekly").isEqualTo(0)
      .jsonPath("$.total.linksSent").isEqualTo(0)
      .jsonPath("$.total.withAdditionalQuestions").isEqualTo(0)
      .jsonPath("$.total.onlyFillInTheBlankQuestions").isEqualTo(0)
  }
}
