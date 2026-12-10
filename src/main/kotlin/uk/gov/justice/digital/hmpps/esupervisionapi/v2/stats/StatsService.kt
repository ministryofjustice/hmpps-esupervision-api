package uk.gov.justice.digital.hmpps.esupervisionapi.v2.stats

import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.StatsSummaryRepository
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import kotlin.Double
import kotlin.Long

data class StatsTotalsDto(
  val totalSignedUp: Long,
  val totalActiveUsers: Long,
  val totalInactiveUsers: Long,
  val signedUp: Long,
  val activeUsers: Long,
  val inactiveUsers: Long,
  val completedCheckins: Long,
  val notCompletedOnTime: Long,
  val avgHoursToComplete: Double,
  val avgCompletedCheckinsPerPerson: Double,
  val pctTotalActiveUsers: Double,
  val pctTotalInactiveUsers: Double,
  val pctActiveUsers: Double,
  val pctInactiveUsers: Double,
  val pctCompletedCheckins: Double,
  val pctExpiredCheckins: Double,
  val feedbackTotal: Long,
  val howEasyCounts: Map<String, Long>,
  val howEasyPct: Map<String, BigDecimal>,
  val gettingSupportCounts: Map<String, Long>,
  val gettingSupportPct: Map<String, BigDecimal>,
  val improvementsCounts: Map<String, Long>,
  val improvementsPct: Map<String, BigDecimal>,
  val helpsFeelSupportedCounts: Map<String, Long> = emptyMap(),
  val helpsFeelSupportedPct: Map<String, BigDecimal> = emptyMap(),
  val lessContactNeededCounts: Map<String, Long> = emptyMap(),
  val lessContactNeededPct: Map<String, BigDecimal> = emptyMap(),
  val pctSignedUpOfTotal: Double,
  val updatedAt: Instant,
  val medianHoursToComplete: Double = 0.0,
  val p90HoursToComplete: Double = 0.0,
  val delayedSubmissions: Long = 0,
)

data class StatsProviderDto(
  val providerCode: String,
  val providerDescription: String,
  val totalSignedUp: Long,
  val totalActiveUsers: Long,
  val totalInactiveUsers: Long,
  val signedUp: Long,
  val activeUsers: Long,
  val inactiveUsers: Long,
  val completedCheckins: Long,
  val notCompletedOnTime: Long,
  val avgHoursToComplete: Double,
  val avgCompletedCheckinsPerPerson: Double,
  val pctTotalActiveUsers: Double,
  val pctTotalInactiveUsers: Double,
  val pctActiveUsers: Double,
  val pctInactiveUsers: Double,
  val pctCompletedCheckins: Double,
  val pctExpiredCheckins: Double,
  val pctSignedUpOfTotal: Double,
  val updatedAt: Instant,
  val medianHoursToComplete: Double = 0.0,
  val p90HoursToComplete: Double = 0.0,
  val delayedSubmissions: Long = 0,
)

/**
 * Median / P90 of time-to-complete-check-in and the count of delayed submissions, for one provider (or 'ALL')
 */
data class SubmitTimeDistributionDto(
  val providerCode: String,
  val medianHoursToComplete: Double,
  val p90HoursToComplete: Double,
  val delayedSubmissions: Long,
)

data class StatsDashboardDto(
  val total: StatsTotalsDto,
  val providers: List<StatsProviderDto>,
)

@Service
class StatsService(
  private val statsSummaryRepository: StatsSummaryRepository,
) {

  /**
   * Calculates stats for given month range [fromMonth, toMonth) using the following tables:
   * - stats_summary_provider_month (stats)
   * - total_feedback_monthly (feedback)
   * - event_audit_log_v2 (submit-time distribution: median/p90/delayed submissions)
   *
   * `signedUp`, `activeUsers`, `inactiveUsers` and their percentages are cumulative: everyone from the start of
   * the service to the end of the selected range, so active users can't go negative when more people stop than
   * sign up within the range. All other figures (check-ins, feedback) count only the selected months.
   *
   * Most figures come from the summary/feedback views, which are updated periodically. The submit-time distribution
   * figures are read live from the raw `event_audit_log_v2` because percentiles are non-additive and cannot be
   * reconstructed from the per-month sums those views store.
   * Two things to note:
   * - the three fields reflect live data and so may differ slightly from the refresh-based `avgHoursToComplete`,
   *   especially for the current (incomplete) month;
   * - they add a query over `event_audit_log_v2` per call, scoped to CHECKIN_SUBMITTED events in the range.
   *
   *   @param fromMonth inclusive
   *   @param toMonth exclusive
   */
  @Transactional(readOnly = true)
  fun getStatsForMonths(fromMonth: LocalDate, toMonth: LocalDate): StatsDashboardDto {
    require(fromMonth.isBefore(toMonth)) { "fromMonth must be < toMonth" }

    val allRows = statsSummaryRepository.getSummary(fromMonth, toMonth, "ALL")
    val providerRows = statsSummaryRepository.getSummary(fromMonth, toMonth, "PROVIDER")
    val feedback = statsSummaryRepository.getFeedbackSummary(fromMonth, toMonth)

    val distributionByProvider = statsSummaryRepository
      .getSubmitTimeDistribution(fromMonth, toMonth)
      .associateBy { it.providerCode }
    val allDistribution = distributionByProvider["ALL"]

    val baseTotal = allRows.first().let {
      StatsTotalsDto(
        totalSignedUp = it.totalSignedUp,
        totalActiveUsers = it.totalActiveUsers,
        totalInactiveUsers = it.totalInactiveUsers,
        signedUp = it.totalSignedUp,
        activeUsers = it.totalActiveUsers,
        inactiveUsers = it.totalInactiveUsers,
        completedCheckins = it.completedCheckins,
        notCompletedOnTime = it.notCompletedOnTime,
        avgHoursToComplete = it.avgHoursToComplete,
        avgCompletedCheckinsPerPerson = it.avgCompletedCheckinsPerPerson,
        pctTotalActiveUsers = it.pctTotalActiveUsers,
        pctTotalInactiveUsers = it.pctTotalInactiveUsers,
        pctActiveUsers = it.pctTotalActiveUsers,
        pctInactiveUsers = it.pctTotalInactiveUsers,
        pctCompletedCheckins = it.pctCompletedCheckins,
        pctExpiredCheckins = it.pctExpiredCheckins,
        feedbackTotal = feedback.feedbackTotal,
        howEasyCounts = feedback.howEasyCounts,
        howEasyPct = feedback.howEasyPct,
        gettingSupportCounts = feedback.gettingSupportCounts,
        gettingSupportPct = feedback.gettingSupportPct,
        improvementsCounts = feedback.improvementsCounts,
        improvementsPct = feedback.improvementsPct,
        helpsFeelSupportedCounts = feedback.helpsFeelSupportedCounts,
        helpsFeelSupportedPct = feedback.helpsFeelSupportedPct,
        lessContactNeededCounts = feedback.lessContactNeededCounts,
        lessContactNeededPct = feedback.lessContactNeededPct,
        updatedAt = it.updatedAt,
        pctSignedUpOfTotal = it.pctSignedUpOfTotal,
        medianHoursToComplete = allDistribution?.medianHoursToComplete ?: 0.0,
        p90HoursToComplete = allDistribution?.p90HoursToComplete ?: 0.0,
        delayedSubmissions = allDistribution?.delayedSubmissions ?: 0,
      )
    }

    val providersWithDistribution = providerRows.map { row ->
      val distribution = distributionByProvider[row.providerCode]
      row.copy(
        signedUp = row.totalSignedUp,
        activeUsers = row.totalActiveUsers,
        inactiveUsers = row.totalInactiveUsers,
        pctActiveUsers = row.pctTotalActiveUsers,
        pctInactiveUsers = row.pctTotalInactiveUsers,
        medianHoursToComplete = distribution?.medianHoursToComplete ?: 0.0,
        p90HoursToComplete = distribution?.p90HoursToComplete ?: 0.0,
        delayedSubmissions = distribution?.delayedSubmissions ?: 0,
      )
    }

    return StatsDashboardDto(total = baseTotal, providers = providersWithDistribution)
  }
}
