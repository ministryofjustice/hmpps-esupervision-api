package uk.gov.justice.digital.hmpps.esupervisionapi.v2.stats

import com.fasterxml.jackson.annotation.JsonUnwrapped
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.responses.ApiResponse
import io.swagger.v3.oas.annotations.tags.Tag
import org.slf4j.LoggerFactory
import org.springframework.http.ResponseEntity
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.infrastructure.exceptions.BadArgumentException
import java.lang.invoke.MethodHandles
import java.math.BigDecimal
import java.time.YearMonth

@RestController
@RequestMapping("/v2/stats", produces = ["application/json"])
@Tag(name = "Stats", description = "Aggregated statistics for dashboards and reporting")
class StatsResource(private val service: StatsService) {

  @PreAuthorize("hasRole('ROLE_ESUPERVISION__ESUPERVISION_UI')")
  @Operation(
    summary = "Get system statistics",
    description = """
    Returns aggregated system statistics. The recurring and ad hoc split describes currently verified users.
    Stop and restart percentages use the total sign-ups through the end of the selected range.

    Required Query params:
    - fromMonth=YYYY-MM&toMonth=YYYY-MM (where fromMonth inclusive, toMonth exclusive)
    """,
  )
  @ApiResponse(responseCode = "200", description = "Stats returned successfully")
  @GetMapping
  fun getStats(
    @RequestParam(required = true) fromMonth: String,
    @RequestParam(required = true) toMonth: String,
  ): ResponseEntity<StatsResponse> {
    val from = parseYearMonth(fromMonth).atDay(1)
    val to = parseYearMonth(toMonth).atDay(1)
    if (!from.isBefore(to)) {
      throw BadArgumentException("fromMonth must be < toMonth")
    }
    val result = service.getStatsForMonths(from, to)

    logger.info("Retrieved system stats for month range ({}, {})", from, to)

    return ResponseEntity.ok(
      StatsResponse(
        total = result.total.toStatsBlock(),
        providers = result.providers.map { it.toProviderBlock() },
      ),
    )
  }

  private fun parseYearMonth(value: String): YearMonth = try {
    YearMonth.parse(value) // expects YYYY-MM
  } catch (_: Exception) {
    throw BadArgumentException("Invalid month format '$value' (expected YYYY-MM)")
  }

  companion object {
    private val logger = LoggerFactory.getLogger(MethodHandles.lookup().lookupClass())
  }
}

data class StatsResponse(
  val total: StatsBlock,
  val providers: List<ProviderStatsBlock>,
)

data class StatsBlock(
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
  val updatedAt: String,
  val medianHoursToComplete: Double,
  val p90HoursToComplete: Double,
  val delayedSubmissions: Long,
  val avgHoursToRegister: Double?,
  val avgHoursFromSubmissionToReview: Double?,
  val avgHoursToReview: Double?,
  val completedOnDay1: Long,
  val completedOnDay2: Long,
  val completedOnDay3: Long,
  val pctCompletedOnDay1: Double,
  val pctCompletedOnDay2: Double,
  val pctCompletedOnDay3: Double,
  val deviceCounts: Map<String, Long>,
  val devicePct: Map<String, Double>,
  val checkinsCancelledByPractitioner: Long = 0,
  val peopleAutomaticallyStopped: Long = 0,
  val peopleStoppedByPractitioner: Long = 0,
  val peopleRestartedByPractitioner: Long = 0,
  val peopleOnRecurringCheckins: Long = 0,
  val peopleOnAdHocCheckins: Long = 0,
  val pctPeopleAutomaticallyStopped: Double = 0.0,
  val pctPeopleStoppedByPractitioner: Double = 0.0,
  val pctPeopleRestartedByPractitioner: Double = 0.0,
  val pctPeopleOnRecurringCheckins: Double = 0.0,
  val pctPeopleOnAdHocCheckins: Double = 0.0,
  @get:JsonUnwrapped val riskManagement: RiskManagementBlock = RiskManagementBlock(),
  @get:JsonUnwrapped val scheduling: SchedulingBlock = SchedulingBlock(),
  @get:JsonUnwrapped val links: LinkStatusBlock = LinkStatusBlock(),
  @get:JsonUnwrapped val additionalQuestions: AdditionalQuestionsBlock = AdditionalQuestionsBlock(),
)

data class ProviderStatsBlock(
  val providerCode: String,
  val providerDescription: String?,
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
  val updatedAt: String,
  val medianHoursToComplete: Double,
  val p90HoursToComplete: Double,
  val delayedSubmissions: Long,
  val avgHoursToRegister: Double?,
  val avgHoursFromSubmissionToReview: Double?,
  val avgHoursToReview: Double?,
  val completedOnDay1: Long,
  val completedOnDay2: Long,
  val completedOnDay3: Long,
  val pctCompletedOnDay1: Double,
  val pctCompletedOnDay2: Double,
  val pctCompletedOnDay3: Double,
  val deviceCounts: Map<String, Long>,
  val devicePct: Map<String, Double>,
  val checkinsCancelledByPractitioner: Long = 0,
  val peopleAutomaticallyStopped: Long = 0,
  val peopleStoppedByPractitioner: Long = 0,
  val peopleRestartedByPractitioner: Long = 0,
  val peopleOnRecurringCheckins: Long = 0,
  val peopleOnAdHocCheckins: Long = 0,
  val pctPeopleAutomaticallyStopped: Double = 0.0,
  val pctPeopleStoppedByPractitioner: Double = 0.0,
  val pctPeopleRestartedByPractitioner: Double = 0.0,
  val pctPeopleOnRecurringCheckins: Double = 0.0,
  val pctPeopleOnAdHocCheckins: Double = 0.0,
  @get:JsonUnwrapped val riskManagement: RiskManagementBlock = RiskManagementBlock(),
  @get:JsonUnwrapped val scheduling: SchedulingBlock = SchedulingBlock(),
  @get:JsonUnwrapped val links: LinkStatusBlock = LinkStatusBlock(),
  @get:JsonUnwrapped val additionalQuestions: AdditionalQuestionsBlock = AdditionalQuestionsBlock(),
)

private fun StatsTotalsDto.toStatsBlock() = StatsBlock(
  totalSignedUp = totalSignedUp,
  totalActiveUsers = totalActiveUsers,
  totalInactiveUsers = totalInactiveUsers,
  signedUp = signedUp,
  activeUsers = activeUsers,
  inactiveUsers = inactiveUsers,
  completedCheckins = completedCheckins,
  notCompletedOnTime = notCompletedOnTime,
  avgHoursToComplete = avgHoursToComplete,
  avgCompletedCheckinsPerPerson = avgCompletedCheckinsPerPerson,
  pctTotalActiveUsers = pctTotalActiveUsers,
  pctTotalInactiveUsers = pctTotalInactiveUsers,
  pctActiveUsers = pctActiveUsers,
  pctInactiveUsers = pctInactiveUsers,
  pctCompletedCheckins = pctCompletedCheckins,
  pctExpiredCheckins = pctExpiredCheckins,
  feedbackTotal = feedbackTotal,
  howEasyCounts = howEasyCounts,
  howEasyPct = howEasyPct,
  gettingSupportCounts = gettingSupportCounts,
  gettingSupportPct = gettingSupportPct,
  improvementsCounts = improvementsCounts,
  improvementsPct = improvementsPct,
  helpsFeelSupportedCounts = helpsFeelSupportedCounts,
  helpsFeelSupportedPct = helpsFeelSupportedPct,
  lessContactNeededCounts = lessContactNeededCounts,
  lessContactNeededPct = lessContactNeededPct,
  pctSignedUpOfTotal = pctSignedUpOfTotal,
  updatedAt = updatedAt.toString(),
  medianHoursToComplete = medianHoursToComplete,
  p90HoursToComplete = p90HoursToComplete,
  delayedSubmissions = delayedSubmissions,
  avgHoursToRegister = taskTimes.avgHoursToRegister,
  avgHoursFromSubmissionToReview = taskTimes.avgHoursFromSubmissionToReview,
  avgHoursToReview = taskTimes.avgHoursToReview,
  completedOnDay1 = completionDays.day1,
  completedOnDay2 = completionDays.day2,
  completedOnDay3 = completionDays.day3,
  pctCompletedOnDay1 = completionDays.pct(completionDays.day1),
  pctCompletedOnDay2 = completionDays.pct(completionDays.day2),
  pctCompletedOnDay3 = completionDays.pct(completionDays.day3),
  deviceCounts = deviceUse.counts(),
  devicePct = deviceUse.percentages(),
  checkinsCancelledByPractitioner = checkinActivity.checkinsCancelledByPractitioner,
  peopleAutomaticallyStopped = checkinActivity.peopleAutomaticallyStopped,
  peopleStoppedByPractitioner = checkinActivity.peopleStoppedByPractitioner,
  peopleRestartedByPractitioner = checkinActivity.peopleRestartedByPractitioner,
  peopleOnRecurringCheckins = checkinActivity.peopleOnRecurringCheckins,
  peopleOnAdHocCheckins = checkinActivity.peopleOnAdHocCheckins,
  pctPeopleAutomaticallyStopped = checkinActivity.pctPeopleAutomaticallyStopped(totalSignedUp),
  pctPeopleStoppedByPractitioner = checkinActivity.pctPeopleStoppedByPractitioner(totalSignedUp),
  pctPeopleRestartedByPractitioner = checkinActivity.pctPeopleRestartedByPractitioner(totalSignedUp),
  pctPeopleOnRecurringCheckins = checkinActivity.pctPeopleOnRecurringCheckins(),
  pctPeopleOnAdHocCheckins = checkinActivity.pctPeopleOnAdHocCheckins(),
  riskManagement = riskManagement.toBlock(),
  scheduling = scheduling.toBlock(totalSignedUp),
  links = links.toBlock(),
  additionalQuestions = additionalQuestions.toBlock(),
)

private fun StatsProviderDto.toProviderBlock() = ProviderStatsBlock(
  providerCode = providerCode,
  providerDescription = providerDescription,
  totalSignedUp = totalSignedUp,
  totalActiveUsers = totalActiveUsers,
  totalInactiveUsers = totalInactiveUsers,
  signedUp = signedUp,
  activeUsers = activeUsers,
  inactiveUsers = inactiveUsers,
  completedCheckins = completedCheckins,
  notCompletedOnTime = notCompletedOnTime,
  avgHoursToComplete = avgHoursToComplete,
  avgCompletedCheckinsPerPerson = avgCompletedCheckinsPerPerson,
  pctTotalActiveUsers = pctTotalActiveUsers,
  pctTotalInactiveUsers = pctTotalInactiveUsers,
  pctActiveUsers = pctActiveUsers,
  pctInactiveUsers = pctInactiveUsers,
  pctCompletedCheckins = pctCompletedCheckins,
  pctExpiredCheckins = pctExpiredCheckins,
  pctSignedUpOfTotal = pctSignedUpOfTotal,
  updatedAt = updatedAt.toString(),
  medianHoursToComplete = medianHoursToComplete,
  p90HoursToComplete = p90HoursToComplete,
  delayedSubmissions = delayedSubmissions,
  avgHoursToRegister = taskTimes.avgHoursToRegister,
  avgHoursFromSubmissionToReview = taskTimes.avgHoursFromSubmissionToReview,
  avgHoursToReview = taskTimes.avgHoursToReview,
  completedOnDay1 = completionDays.day1,
  completedOnDay2 = completionDays.day2,
  completedOnDay3 = completionDays.day3,
  pctCompletedOnDay1 = completionDays.pct(completionDays.day1),
  pctCompletedOnDay2 = completionDays.pct(completionDays.day2),
  pctCompletedOnDay3 = completionDays.pct(completionDays.day3),
  deviceCounts = deviceUse.counts(),
  devicePct = deviceUse.percentages(),
  checkinsCancelledByPractitioner = checkinActivity.checkinsCancelledByPractitioner,
  peopleAutomaticallyStopped = checkinActivity.peopleAutomaticallyStopped,
  peopleStoppedByPractitioner = checkinActivity.peopleStoppedByPractitioner,
  peopleRestartedByPractitioner = checkinActivity.peopleRestartedByPractitioner,
  peopleOnRecurringCheckins = checkinActivity.peopleOnRecurringCheckins,
  peopleOnAdHocCheckins = checkinActivity.peopleOnAdHocCheckins,
  pctPeopleAutomaticallyStopped = checkinActivity.pctPeopleAutomaticallyStopped(totalSignedUp),
  pctPeopleStoppedByPractitioner = checkinActivity.pctPeopleStoppedByPractitioner(totalSignedUp),
  pctPeopleRestartedByPractitioner = checkinActivity.pctPeopleRestartedByPractitioner(totalSignedUp),
  pctPeopleOnRecurringCheckins = checkinActivity.pctPeopleOnRecurringCheckins(),
  pctPeopleOnAdHocCheckins = checkinActivity.pctPeopleOnAdHocCheckins(),
  riskManagement = riskManagement.toBlock(),
  scheduling = scheduling.toBlock(totalSignedUp),
  links = links.toBlock(),
  additionalQuestions = additionalQuestions.toBlock(),
)

data class RiskManagementBlock(
  val riskManagementHelpCounts: Map<String, Long> = emptyMap(),
  val riskManagementHelpPct: Map<String, Double> = emptyMap(),
  val checkinsNeedingAttention: Long = 0,
  val pctCheckinsNeedingAttention: Double = 0.0,
  val avgItemsNeedingAttentionPerCheckin: Double = 0.0,
  val idCheckFailed: Long = 0,
  val pctIdCheckFailed: Double = 0.0,
  val livenessCheckFailed: Long = 0,
  val pctLivenessCheckFailed: Double = 0.0,
  val photoReviewMismatch: Long = 0,
  val pctPhotoReviewMismatch: Double = 0.0,
  val concerningImage: Long = 0,
  val pctConcerningImage: Double = 0.0,
  val unexpectedPerson: Long = 0,
  val pctUnexpectedPerson: Double = 0.0,
)

data class SchedulingBlock(
  val scheduledWeekly: Long = 0,
  val scheduledEvery2Weeks: Long = 0,
  val scheduledEvery4Weeks: Long = 0,
  val scheduledEvery8Weeks: Long = 0,
  val pctScheduledWeekly: Double = 0.0,
  val pctScheduledEvery2Weeks: Double = 0.0,
  val pctScheduledEvery4Weeks: Double = 0.0,
  val pctScheduledEvery8Weeks: Double = 0.0,
)

data class LinkStatusBlock(
  val linksSent: Long = 0,
  val linksDelivered: Long = 0,
  val pctLinksDelivered: Double = 0.0,
  val linksFailedPermanently: Long = 0,
  val pctLinksFailedPermanently: Double = 0.0,
  val linksFailedTemporarily: Long = 0,
  val pctLinksFailedTemporarily: Double = 0.0,
  val linksSending: Long = 0,
  val pctLinksSending: Double = 0.0,
)

data class AdditionalQuestionsBlock(
  val withAdditionalQuestions: Long = 0,
  val pctWithAdditionalQuestions: Double = 0.0,
  val withoutAdditionalQuestions: Long = 0,
  val pctWithoutAdditionalQuestions: Double = 0.0,
  val withOneAdditionalQuestion: Long = 0,
  val pctWithOneAdditionalQuestion: Double = 0.0,
  val withTwoAdditionalQuestions: Long = 0,
  val pctWithTwoAdditionalQuestions: Double = 0.0,
  val withThreeAdditionalQuestions: Long = 0,
  val pctWithThreeAdditionalQuestions: Double = 0.0,
  val onlyWriteYourOwnQuestions: Long = 0,
  val pctOnlyWriteYourOwnQuestions: Double = 0.0,
  val writeYourOwnAndFillInTheBlankQuestions: Long = 0,
  val pctWriteYourOwnAndFillInTheBlankQuestions: Double = 0.0,
  val onlyFillInTheBlankQuestions: Long = 0,
  val pctOnlyFillInTheBlankQuestions: Double = 0.0,
)

private fun RiskManagementStats.toBlock() = RiskManagementBlock(
  riskManagementHelpCounts = mapOf("yes" to helpYes, "no" to helpNo, "notAnswered" to helpNotAnswered, "dataMissing" to helpDataMissing),
  riskManagementHelpPct = mapOf("yes" to pct(helpYes), "no" to pct(helpNo), "notAnswered" to pct(helpNotAnswered), "dataMissing" to pct(helpDataMissing)),
  checkinsNeedingAttention = checkinsNeedingAttention,
  pctCheckinsNeedingAttention = pct(checkinsNeedingAttention),
  avgItemsNeedingAttentionPerCheckin = avgItemsNeedingAttention(),
  idCheckFailed = idCheckFailed,
  pctIdCheckFailed = pct(idCheckFailed),
  livenessCheckFailed = livenessCheckFailed,
  pctLivenessCheckFailed = pct(livenessCheckFailed),
  photoReviewMismatch = photoReviewMismatch,
  pctPhotoReviewMismatch = pct(photoReviewMismatch),
  concerningImage = concerningImage,
  pctConcerningImage = pct(concerningImage),
  unexpectedPerson = unexpectedPerson,
  pctUnexpectedPerson = pct(unexpectedPerson),
)

private fun SchedulingStats.toBlock(totalSignedUp: Long) = SchedulingBlock(
  scheduledWeekly = weekly,
  scheduledEvery2Weeks = everyTwoWeeks,
  scheduledEvery4Weeks = everyFourWeeks,
  scheduledEvery8Weeks = everyEightWeeks,
  pctScheduledWeekly = proportion(weekly, totalSignedUp),
  pctScheduledEvery2Weeks = proportion(everyTwoWeeks, totalSignedUp),
  pctScheduledEvery4Weeks = proportion(everyFourWeeks, totalSignedUp),
  pctScheduledEvery8Weeks = proportion(everyEightWeeks, totalSignedUp),
)

// A failed link is final: the check-in is cancelled, and there is no retrying state to count.
private fun LinkStats.toBlock() = LinkStatusBlock(
  linksSent = total,
  linksDelivered = delivered,
  pctLinksDelivered = pct(delivered),
  linksFailedPermanently = failed,
  pctLinksFailedPermanently = pct(failed),
  linksSending = sending,
  pctLinksSending = pct(sending),
)

private fun AdditionalQuestionStats.toBlock() = AdditionalQuestionsBlock(
  withAdditionalQuestions = withQuestions,
  pctWithAdditionalQuestions = pct(withQuestions),
  withoutAdditionalQuestions = withoutQuestions,
  pctWithoutAdditionalQuestions = pct(withoutQuestions),
  withOneAdditionalQuestion = withOneQuestion,
  pctWithOneAdditionalQuestion = pct(withOneQuestion),
  withTwoAdditionalQuestions = withTwoQuestions,
  pctWithTwoAdditionalQuestions = pct(withTwoQuestions),
  withThreeAdditionalQuestions = withThreeQuestions,
  pctWithThreeAdditionalQuestions = pct(withThreeQuestions),
  onlyWriteYourOwnQuestions = onlyWriteYourOwn,
  pctOnlyWriteYourOwnQuestions = pct(onlyWriteYourOwn),
  writeYourOwnAndFillInTheBlankQuestions = writeYourOwnAndFillInTheBlank,
  pctWriteYourOwnAndFillInTheBlankQuestions = pct(writeYourOwnAndFillInTheBlank),
  onlyFillInTheBlankQuestions = onlyFillInTheBlank,
  pctOnlyFillInTheBlankQuestions = pct(onlyFillInTheBlank),
)
