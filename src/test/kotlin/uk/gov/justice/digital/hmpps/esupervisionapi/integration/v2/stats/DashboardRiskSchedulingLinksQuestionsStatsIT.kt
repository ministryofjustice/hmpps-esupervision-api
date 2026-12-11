package uk.gov.justice.digital.hmpps.esupervisionapi.integration.v2.stats

import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.jdbc.core.JdbcTemplate
import uk.gov.justice.digital.hmpps.esupervisionapi.integration.IntegrationTestBase
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.StatsSummaryRepository
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.stats.AdditionalQuestionStats
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.stats.LinkStats
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.stats.SchedulingStats
import java.time.LocalDate
import java.util.UUID

class DashboardRiskSchedulingLinksQuestionsStatsIT : IntegrationTestBase() {

  @Autowired lateinit var jdbcTemplate: JdbcTemplate

  @Autowired lateinit var statsSummaryRepository: StatsSummaryRepository

  private val from = LocalDate.of(2026, 11, 1)
  private val to = LocalDate.of(2026, 12, 1)
  private val surveyVersion = "2026-04-16@questions"
  private var crnCounter = 0
  private val createdQuestions = mutableListOf<Long>()

  @BeforeEach
  @AfterEach
  fun clean() {
    jdbcTemplate.update("TRUNCATE TABLE event_audit_log_v2 RESTART IDENTITY CASCADE")
    // outbox_items has no foreign key, so rows for the check-ins removed here would collide with reused ids in other tests
    jdbcTemplate.update("TRUNCATE TABLE outbox_items, question_list_assignment, offender_checkin_v2, offender_v2 RESTART IDENTITY CASCADE")
    jdbcTemplate.update("DELETE FROM question_list WHERE author = 'stats-test'")
    createdQuestions.forEach { jdbcTemplate.update("DELETE FROM question WHERE id = ?", it) }
    createdQuestions.clear()
  }

  @Test
  fun `risk management counts flags, id checks and manual review outcomes`() {
    // flags: not great (1) + assistance (1) + callback (1) + auto id not a match (1) = 4
    submitted(
      "N03",
      survey = """{"version":"$surveyVersion","mentalHealth":"NOT_GREAT","assistance":["HOUSING"],"callback":"YES"}""",
      autoId = "NO_MATCH",
      liveness = "NOT_LIVE",
      manualId = "MATCH",
      riskFeedback = true,
      reviewed = true,
    )
    // no flags: nothing to report and matching ID checks
    submitted(
      "N03",
      survey = """{"version":"$surveyVersion","mentalHealth":"WELL","assistance":["NO_HELP"],"callback":"NO"}""",
      autoId = "MATCH",
      liveness = "LIVE",
      manualId = "MATCH_WITH_CONCERN",
      riskFeedback = false,
      reviewed = true,
    )
    // one flag from the failed auto ID check only, reviewed without answering the risk question
    submitted("N04", survey = """{"version":"$surveyVersion","mentalHealth":"WELL"}""", autoId = "ERROR", manualId = "NO_MATCH", reviewed = true)
    // not reviewed, and an unknown survey version gets no survey flags
    submitted("N04", survey = """{"version":"unknown","mentalHealth":"STRUGGLING"}""", autoId = "MATCH")

    val n03 = statsSummaryRepository.getRiskManagement(from, to).getValue("N03")
    assertEquals(2, n03.submitted)
    assertEquals(1, n03.helpYes)
    assertEquals(1, n03.helpNo)
    assertEquals(1, n03.checkinsNeedingAttention)
    assertEquals(4, n03.itemsNeedingAttention)
    assertEquals(1, n03.idCheckFailed)
    assertEquals(1, n03.livenessCheckFailed)
    assertEquals(1, n03.photoReviewMismatch)
    assertEquals(1, n03.concerningImage)

    val total = statsSummaryRepository.getRiskManagement(from, to).getValue(null)
    assertEquals(4, total.submitted)
    assertEquals(1, total.helpNotAnswered)
    assertEquals(1, total.helpDataMissing)
    assertEquals(2, total.checkinsNeedingAttention)
    assertEquals(5, total.itemsNeedingAttention)
    assertEquals(2, total.idCheckFailed)
    assertEquals(1, total.photoReviewMismatch)
    assertEquals(1, total.unexpectedPerson)
    assertEquals(1.25, total.avgItemsNeedingAttention(), 0.001)
  }

  @Test
  fun `scheduling counts verified people on recurring check ins by interval`() {
    person("N03", "7 days")
    person("N03", "7 days")
    person("N03", "14 days")
    person("N04", "28 days")
    person("N04", "56 days")
    person("N04", "7 days", mode = "AD_HOC")
    person("N04", "7 days", status = "INITIAL")

    val result = statsSummaryRepository.getScheduling()

    assertEquals(SchedulingStats(weekly = 2, everyTwoWeeks = 1), result.getValue("N03"))
    assertEquals(SchedulingStats(weekly = 2, everyTwoWeeks = 1, everyFourWeeks = 1, everyEightWeeks = 1), result.getValue(null))
  }

  @Test
  fun `link status counts check ins created in the period by status`() {
    link("N03", "SENT", createdAt = "2026-11-10T10:00:00Z")
    link("N03", "SENT", createdAt = "2026-11-11T10:00:00Z")
    link("N03", "FAILED", createdAt = "2026-11-12T10:00:00Z")
    link("N04", "SENDING", createdAt = "2026-11-12T10:00:00Z")
    link("N04", null, createdAt = "2026-11-12T10:00:00Z")
    link("N04", "SENT", createdAt = "2026-10-12T10:00:00Z")

    val result = statsSummaryRepository.getLinkStatus(from, to)

    assertEquals(LinkStats(total = 3, delivered = 2, failed = 1), result.getValue("N03"))
    assertEquals(LinkStats(total = 4, delivered = 2, failed = 1, sending = 1), result.getValue(null))
    assertEquals(0.5, result.getValue(null).pct(2), 0.001)
  }

  @Test
  fun `additional questions count only customisable questions and their types`() {
    val fixed = question("SYSTEM", "FIXED")
    val fillInTheBlank = question("SYSTEM", "CUSTOMISABLE")
    val ownA = question("stats-test", "CUSTOMISABLE")
    val ownB = question("stats-test", "CUSTOMISABLE")

    submitted("N03", questions = listOf(fixed))
    submitted("N03", questions = listOf(fixed, ownA))
    submitted("N03", questions = listOf(fixed, fillInTheBlank, ownA))
    submitted("N04", questions = listOf(fixed, fillInTheBlank))
    submitted("N04", questions = listOf(fixed, ownA, ownB, fillInTheBlank))

    val n03 = statsSummaryRepository.getAdditionalQuestions(from, to).getValue("N03")
    assertEquals(
      AdditionalQuestionStats(total = 3, withoutQuestions = 1, withOneQuestion = 1, withTwoQuestions = 1, onlyWriteYourOwn = 1, writeYourOwnAndFillInTheBlank = 1),
      n03,
    )

    val total = statsSummaryRepository.getAdditionalQuestions(from, to).getValue(null)
    assertEquals(
      AdditionalQuestionStats(
        total = 5,
        withoutQuestions = 1,
        withOneQuestion = 2,
        withTwoQuestions = 1,
        withThreeQuestions = 1,
        onlyWriteYourOwn = 1,
        writeYourOwnAndFillInTheBlank = 2,
        onlyFillInTheBlank = 1,
      ),
      total,
    )
    assertEquals(4, total.withQuestions)
  }

  @Test
  fun `no data gives empty results`() {
    val emptyFrom = LocalDate.of(2020, 1, 1)
    val emptyTo = LocalDate.of(2020, 2, 1)

    assertEquals(emptyMap<String?, Any>(), statsSummaryRepository.getRiskManagement(emptyFrom, emptyTo).filterKeys { it != null })
    assertEquals(0L, statsSummaryRepository.getLinkStatus(emptyFrom, emptyTo)[null]?.total ?: 0L)
    assertEquals(0L, statsSummaryRepository.getAdditionalQuestions(emptyFrom, emptyTo)[null]?.total ?: 0L)
  }

  private fun nextCrn() = "Q" + (++crnCounter).toString().padStart(6, '0')

  private fun auditEvent(type: String, crn: String, provider: String, at: String = "2026-11-10T10:00:00Z", checkinUuid: UUID? = null) {
    jdbcTemplate.update(
      """
      INSERT INTO event_audit_log_v2 (event_type, occurred_at, crn, practitioner_id, provider_code, provider_description, checkin_uuid)
      VALUES (?, ?::timestamptz, ?, 'P1', ?, ?, ?)
      """,
      type,
      at,
      crn,
      provider,
      provider,
      checkinUuid,
    )
  }

  private fun person(provider: String, interval: String, mode: String = "SCHEDULED", status: String = "VERIFIED"): Long {
    val crn = nextCrn()
    jdbcTemplate.update(
      """
      INSERT INTO offender_v2 (uuid, crn, practitioner_id, status, first_checkin, checkin_interval, checkin_mode, created_at, created_by, updated_at)
      VALUES (?, ?, 'P1', ?::offender_status_v2, '2026-11-01', CASE WHEN ? = 'AD_HOC' THEN NULL ELSE ?::interval END, ?::checkin_mode, now(), 'test', now())
      """,
      UUID.randomUUID(),
      crn,
      status,
      mode,
      interval,
      mode,
    )
    auditEvent("SETUP_COMPLETED", crn, provider)
    return jdbcTemplate.queryForObject("SELECT id FROM offender_v2 WHERE crn = ?", Long::class.java, crn)!!
  }

  private fun link(provider: String, status: String?, createdAt: String) {
    val offenderId = person(provider, "7 days")
    jdbcTemplate.update(
      """
      INSERT INTO offender_checkin_v2 (uuid, offender_id, status, due_date, created_at, created_by, link_status)
      VALUES (?, ?, 'CREATED', '2026-11-10', ?::timestamptz, 'test', ?::checkin_link_status_v2)
      """,
      UUID.randomUUID(),
      offenderId,
      createdAt,
      status,
    )
  }

  // A question needs both translations, which are checked at the end of the statement
  private fun question(author: String, policy: String): Long = jdbcTemplate.queryForObject(
    """
    WITH q AS (INSERT INTO question (author, policy, uuid) VALUES (?, ?::question_policy, ?) RETURNING id),
    i AS (
      INSERT INTO question_info (question_id, lang, question_template, response_format)
      SELECT q.id, l, 'Question text', 'TEXT'::response_format FROM q, (VALUES ('en-GB'::text_language), ('cy-GB'::text_language)) AS v(l)
    )
    SELECT id FROM q
    """,
    Long::class.java,
    author,
    policy,
    UUID.randomUUID(),
  )!!.also { createdQuestions.add(it) }

  private fun submitted(
    provider: String,
    survey: String = "{}",
    autoId: String? = null,
    liveness: String? = null,
    manualId: String? = null,
    riskFeedback: Boolean? = null,
    reviewed: Boolean = false,
    questions: List<Long> = emptyList(),
  ) {
    val offenderId = person(provider, "7 days")
    val crn = jdbcTemplate.queryForObject("SELECT crn FROM offender_v2 WHERE id = ?", String::class.java, offenderId)!!
    val checkinUuid = UUID.randomUUID()
    val checkinId = jdbcTemplate.queryForObject(
      """
      INSERT INTO offender_checkin_v2 (uuid, offender_id, status, due_date, created_at, created_by, survey_response, auto_id_check, liveness_result, manual_id_check, risk_feedback, reviewed_at)
      VALUES (?, ?, 'SUBMITTED', '2026-11-10', now(), 'test', ?::jsonb, ?::verify_id_auto_result_v2, ?::liveness_result, ?::verify_id_manual_result_v2, ?, CASE WHEN ? THEN now() ELSE NULL END)
      RETURNING id
      """,
      Long::class.java,
      checkinUuid,
      offenderId,
      survey,
      autoId,
      liveness,
      manualId,
      riskFeedback,
      reviewed,
    )!!
    auditEvent("CHECKIN_SUBMITTED", crn, provider, checkinUuid = checkinUuid)

    if (questions.isNotEmpty()) {
      val listId = jdbcTemplate.queryForObject(
        "INSERT INTO question_list (author) VALUES ('stats-test') RETURNING id",
        Long::class.java,
      )!!
      questions.forEachIndexed { index, questionId ->
        jdbcTemplate.update("INSERT INTO question_list_item (question_list_id, question_id, \"position\") VALUES (?, ?, ?)", listId, questionId, index)
      }
      jdbcTemplate.update("INSERT INTO question_list_assignment (question_list_id, offender_id, checkin_id) VALUES (?, ?, ?)", listId, offenderId, checkinId)
    }
  }
}
