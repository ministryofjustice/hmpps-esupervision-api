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
  val taskTimes: PractitionerTaskTimes = PractitionerTaskTimes(),
  val completionDays: CompletionDays = CompletionDays(),
  val deviceUse: DeviceUse = DeviceUse(),
  val checkinActivity: CheckinActivityStats = CheckinActivityStats(),
  val riskManagement: RiskManagementStats = RiskManagementStats(),
  val scheduling: SchedulingStats = SchedulingStats(),
  val links: LinkStats = LinkStats(),
  val additionalQuestions: AdditionalQuestionStats = AdditionalQuestionStats(),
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
  val taskTimes: PractitionerTaskTimes = PractitionerTaskTimes(),
  val completionDays: CompletionDays = CompletionDays(),
  val deviceUse: DeviceUse = DeviceUse(),
  val checkinActivity: CheckinActivityStats = CheckinActivityStats(),
  val riskManagement: RiskManagementStats = RiskManagementStats(),
  val scheduling: SchedulingStats = SchedulingStats(),
  val links: LinkStats = LinkStats(),
  val additionalQuestions: AdditionalQuestionStats = AdditionalQuestionStats(),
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

/** Average practitioner task times in hours. A value is null when there is no data for it. */
data class PractitionerTaskTimes(
  val avgHoursToRegister: Double? = null,
  val avgHoursFromSubmissionToReview: Double? = null,
  val avgHoursToReview: Double? = null,
)

/** Completed check-ins by the day they were submitted. Day 1 is the due date (window opens); totalCompleted counts days 1-3 only. */
data class CompletionDays(
  val day1: Long = 0,
  val day2: Long = 0,
  val day3: Long = 0,
  val totalCompleted: Long = 0,
) {
  fun pct(count: Long) = if (totalCompleted > 0) count.toDouble() / totalCompleted else 0.0
}

/** Completed check-ins by the device used. */
data class DeviceUse(
  val smartphone: Long = 0,
  val tablet: Long = 0,
  val desktopOrLaptop: Long = 0,
  val dataMissing: Long = 0,
) {
  private val total get() = smartphone + tablet + desktopOrLaptop + dataMissing

  fun counts() = mapOf(
    "smartphone" to smartphone,
    "tablet" to tablet,
    "desktopOrLaptop" to desktopOrLaptop,
    "dataMissing" to dataMissing,
  )

  fun percentages() = counts().mapValues { (_, count) -> if (total > 0) count.toDouble() / total else 0.0 }
}

data class CheckinActivityStats(
  val checkinsCancelledByPractitioner: Long = 0,
  val peopleAutomaticallyStopped: Long = 0,
  val peopleStoppedByPractitioner: Long = 0,
  val peopleRestartedByPractitioner: Long = 0,
  val peopleOnRecurringCheckins: Long = 0,
  val peopleOnAdHocCheckins: Long = 0,
) {
  fun pctPeopleAutomaticallyStopped(signedUp: Long) = proportion(peopleAutomaticallyStopped, signedUp)
  fun pctPeopleStoppedByPractitioner(signedUp: Long) = proportion(peopleStoppedByPractitioner, signedUp)
  fun pctPeopleRestartedByPractitioner(signedUp: Long) = proportion(peopleRestartedByPractitioner, signedUp)
  fun pctPeopleOnRecurringCheckins() = proportion(peopleOnRecurringCheckins, peopleOnRecurringCheckins + peopleOnAdHocCheckins)
  fun pctPeopleOnAdHocCheckins() = proportion(peopleOnAdHocCheckins, peopleOnRecurringCheckins + peopleOnAdHocCheckins)
}

/** Counts over the check-ins submitted in the period. Percentages are of [submitted]. */
data class RiskManagementStats(
  val submitted: Long = 0,
  val helpYes: Long = 0,
  val helpNo: Long = 0,
  /** Reviewed without answering whether the check-in helped with risk management. */
  val helpNotAnswered: Long = 0,
  /** Not reviewed, so there is no answer to record. */
  val helpDataMissing: Long = 0,
  val checkinsNeedingAttention: Long = 0,
  val itemsNeedingAttention: Long = 0,
  val idCheckFailed: Long = 0,
  val livenessCheckFailed: Long = 0,
  val photoReviewMismatch: Long = 0,
  val concerningImage: Long = 0,
  val unexpectedPerson: Long = 0,
) {
  fun pct(count: Long) = proportion(count, submitted)
  fun avgItemsNeedingAttention() = if (submitted > 0) itemsNeedingAttention.toDouble() / submitted else 0.0
}

/** People currently on recurring check-ins, by how often they check in. */
data class SchedulingStats(
  val weekly: Long = 0,
  val everyTwoWeeks: Long = 0,
  val everyFourWeeks: Long = 0,
  val everyEightWeeks: Long = 0,
)

/** Check-ins created in the period that have a link status. Percentages are of [total]. */
data class LinkStats(
  val total: Long = 0,
  val delivered: Long = 0,
  val failed: Long = 0,
  val sending: Long = 0,
) {
  fun pct(count: Long) = proportion(count, total)
}

/** Check-ins submitted in the period, by the customisable questions asked. Percentages are of [total]. */
data class AdditionalQuestionStats(
  val total: Long = 0,
  val withoutQuestions: Long = 0,
  val withOneQuestion: Long = 0,
  val withTwoQuestions: Long = 0,
  val withThreeQuestions: Long = 0,
  val onlyWriteYourOwn: Long = 0,
  val writeYourOwnAndFillInTheBlank: Long = 0,
  val onlyFillInTheBlank: Long = 0,
) {
  val withQuestions get() = total - withoutQuestions

  fun pct(count: Long) = proportion(count, total)
}

internal fun proportion(count: Long, total: Long) = if (total > 0) count.toDouble() / total else 0.0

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
   * - event_audit_log_v2 (submit-time distribution: median/p90/delayed submissions; review times; completion day)
   * - offender_checkin_v2 / offender_setup_v2 (device used; time to register)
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
    val activityByProvider = statsSummaryRepository.getCheckinActivity(fromMonth, toMonth)
    val feedback = statsSummaryRepository.getFeedbackSummary(fromMonth, toMonth)

    val distributionByProvider = statsSummaryRepository
      .getSubmitTimeDistribution(fromMonth, toMonth)
      .associateBy { it.providerCode }
    val allDistribution = distributionByProvider["ALL"]

    val taskTimesByProvider = statsSummaryRepository.getPractitionerTaskTimes(fromMonth, toMonth)
    val completionDaysByProvider = statsSummaryRepository.getCompletionDays(fromMonth, toMonth)
    val deviceUseByProvider = statsSummaryRepository.getDeviceUse(fromMonth, toMonth)
    val riskManagementByProvider = statsSummaryRepository.getRiskManagement(fromMonth, toMonth)
    val schedulingByProvider = statsSummaryRepository.getScheduling()
    val linksByProvider = statsSummaryRepository.getLinkStatus(fromMonth, toMonth)
    val additionalQuestionsByProvider = statsSummaryRepository.getAdditionalQuestions(fromMonth, toMonth)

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
        taskTimes = taskTimesByProvider[null] ?: PractitionerTaskTimes(),
        completionDays = completionDaysByProvider[null] ?: CompletionDays(),
        deviceUse = deviceUseByProvider[null] ?: DeviceUse(),
        checkinActivity = activityByProvider[null] ?: CheckinActivityStats(),
        riskManagement = riskManagementByProvider[null] ?: RiskManagementStats(),
        scheduling = schedulingByProvider[null] ?: SchedulingStats(),
        links = linksByProvider[null] ?: LinkStats(),
        additionalQuestions = additionalQuestionsByProvider[null] ?: AdditionalQuestionStats(),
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
        taskTimes = taskTimesByProvider[row.providerCode] ?: PractitionerTaskTimes(),
        completionDays = completionDaysByProvider[row.providerCode] ?: CompletionDays(),
        deviceUse = deviceUseByProvider[row.providerCode] ?: DeviceUse(),
        checkinActivity = activityByProvider[row.providerCode] ?: CheckinActivityStats(),
        riskManagement = riskManagementByProvider[row.providerCode] ?: RiskManagementStats(),
        scheduling = schedulingByProvider[row.providerCode] ?: SchedulingStats(),
        links = linksByProvider[row.providerCode] ?: LinkStats(),
        additionalQuestions = additionalQuestionsByProvider[row.providerCode] ?: AdditionalQuestionStats(),
      )
    }

    return StatsDashboardDto(total = baseTotal, providers = providersWithDistribution)
  }
}
