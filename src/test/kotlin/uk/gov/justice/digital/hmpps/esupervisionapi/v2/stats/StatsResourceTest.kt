package uk.gov.justice.digital.hmpps.esupervisionapi.v2.stats

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.springframework.http.HttpStatus
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.infrastructure.exceptions.BadArgumentException
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate

class StatsResourceTest {

  private val service: StatsService = mock()
  private val resource = StatsResource(service)

  @Test
  fun `getStats - month param calls getStatsForMonth and maps response`() {
    val howEasyCounts =
      mapOf(
        "veryEasy" to 1L,
        "difficult" to 1L,
        "notAnswered" to 2L,
      )

    val howEasyPct =
      mapOf(
        "veryEasy" to BigDecimal("0.2500"),
        "difficult" to BigDecimal("0.2500"),
      )

    val gettingSupportCounts =
      mapOf(
        "no" to 1L,
        "yes" to 2L,
        "notAnswered" to 1L,
      )

    val gettingSupportPct =
      mapOf(
        "no" to BigDecimal("0.3333"),
        "yes" to BigDecimal("0.6667"),
      )

    val improvementsCounts =
      mapOf(
        "gettingHelp" to 1L,
        "checkInQuestions" to 2L,
        "notAnswered" to 1L,
      )

    val improvementsPct =
      mapOf(
        "gettingHelp" to BigDecimal("0.5000"),
        "checkInQuestions" to BigDecimal("1.0000"),
      )

    val totalsUpdatedAt = Instant.parse("2026-01-28T12:02:00.020175Z")
    val providerUpdatedAt = Instant.parse("2026-01-28T12:02:00.000000Z")

    val helpsFeelSupportedCounts = mapOf("yes" to 3L, "no" to 1L, "notAnswered" to 2L)
    val helpsFeelSupportedPct = mapOf("yes" to BigDecimal("0.7500"), "no" to BigDecimal("0.2500"))
    val lessContactNeededCounts = mapOf("yes" to 1L, "no" to 1L, "notAnswered" to 4L)
    val lessContactNeededPct = mapOf("yes" to BigDecimal("0.5000"), "no" to BigDecimal("0.5000"))

    val totals =
      StatsTotalsDto(
        totalSignedUp = 10,
        totalActiveUsers = 7,
        totalInactiveUsers = 3,
        signedUp = 10,
        activeUsers = 7,
        inactiveUsers = 3,
        completedCheckins = 20,
        notCompletedOnTime = 2,
        avgHoursToComplete = 5.5,
        avgCompletedCheckinsPerPerson = 2.86,
        pctTotalActiveUsers = 0.7,
        pctTotalInactiveUsers = 0.3,
        pctActiveUsers = 0.7,
        pctInactiveUsers = 0.3,
        pctCompletedCheckins = 1.0,
        pctExpiredCheckins = 0.1,
        feedbackTotal = 10,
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
        pctSignedUpOfTotal = 1.0,
        updatedAt = totalsUpdatedAt,
        medianHoursToComplete = 0.02,
        p90HoursToComplete = 0.15,
        delayedSubmissions = 3,
      )

    val provider1 =
      StatsProviderDto(
        providerCode = "WPTNWS",
        providerDescription = "North Wales",
        totalSignedUp = 4,
        totalActiveUsers = 3,
        totalInactiveUsers = 1,
        signedUp = 4,
        activeUsers = 3,
        inactiveUsers = 1,
        completedCheckins = 8,
        notCompletedOnTime = 1,
        avgHoursToComplete = 4.25,
        avgCompletedCheckinsPerPerson = 2.00,
        pctTotalActiveUsers = 0.75,
        pctTotalInactiveUsers = 0.25,
        pctActiveUsers = 0.75,
        pctInactiveUsers = 0.25,
        pctCompletedCheckins = 0.8889,
        pctExpiredCheckins = 0.1111,
        pctSignedUpOfTotal = 0.4,
        updatedAt = providerUpdatedAt,
        medianHoursToComplete = 0.03,
        p90HoursToComplete = 0.20,
        delayedSubmissions = 1,
      )

    val provider2 =
      StatsProviderDto(
        providerCode = "N07ALL",
        providerDescription = "All London",
        totalSignedUp = 6,
        totalActiveUsers = 4,
        totalInactiveUsers = 2,
        signedUp = 6,
        activeUsers = 4,
        inactiveUsers = 2,
        completedCheckins = 12,
        notCompletedOnTime = 1,
        avgHoursToComplete = 6.00,
        avgCompletedCheckinsPerPerson = 3.00,
        pctTotalActiveUsers = 0.6667,
        pctTotalInactiveUsers = 0.3333,
        pctActiveUsers = 0.6667,
        pctInactiveUsers = 0.3333,
        pctCompletedCheckins = 0.9231,
        pctExpiredCheckins = 0.0769,
        pctSignedUpOfTotal = 0.6,
        updatedAt = providerUpdatedAt,
        medianHoursToComplete = 0.04,
        p90HoursToComplete = 0.25,
        delayedSubmissions = 2,
      )

    whenever(service.getStatsForMonths(LocalDate.parse("2026-01-01"), LocalDate.parse("2026-02-01")))
      .thenReturn(
        StatsDashboardDto(
          total = totals,
          providers = listOf(provider1, provider2),
        ),
      )

    val response = resource.getStats(fromMonth = "2026-01", toMonth = "2026-02")

    assertEquals(HttpStatus.OK, response.statusCode)
    val body = response.body!!

    // totals mapping
    val total = body.total
    assertEquals(10L, total.totalSignedUp)
    assertEquals(7L, total.totalActiveUsers)
    assertEquals(3L, total.totalInactiveUsers)
    assertEquals(10L, total.signedUp)
    assertEquals(7L, total.activeUsers)
    assertEquals(3L, total.inactiveUsers)
    assertEquals(20L, total.completedCheckins)
    assertEquals(2L, total.notCompletedOnTime)
    assertEquals(5.5, total.avgHoursToComplete)
    assertEquals(2.86, total.avgCompletedCheckinsPerPerson)
    assertEquals(0.7, total.pctTotalActiveUsers)
    assertEquals(0.3, total.pctTotalInactiveUsers)
    assertEquals(0.7, total.pctActiveUsers)
    assertEquals(0.3, total.pctInactiveUsers)
    assertEquals(1.0, total.pctCompletedCheckins)
    assertEquals(0.1, total.pctExpiredCheckins)
    assertEquals(1.0, total.pctSignedUpOfTotal)
    assertEquals(totalsUpdatedAt.toString(), total.updatedAt)
    assertEquals(0.02, total.medianHoursToComplete)
    assertEquals(0.15, total.p90HoursToComplete)
    assertEquals(3L, total.delayedSubmissions)

    assertEquals(10L, total.feedbackTotal)
    assertEquals(howEasyCounts, total.howEasyCounts)
    assertEquals(howEasyPct, total.howEasyPct)
    assertEquals(gettingSupportCounts, total.gettingSupportCounts)
    assertEquals(gettingSupportPct, total.gettingSupportPct)
    assertEquals(improvementsCounts, total.improvementsCounts)
    assertEquals(improvementsPct, total.improvementsPct)
    assertEquals(helpsFeelSupportedCounts, total.helpsFeelSupportedCounts)
    assertEquals(helpsFeelSupportedPct, total.helpsFeelSupportedPct)
    assertEquals(lessContactNeededCounts, total.lessContactNeededCounts)
    assertEquals(lessContactNeededPct, total.lessContactNeededPct)

    // providers mapping
    assertEquals(2, body.providers.size)

    val first = body.providers[0]
    assertEquals("WPTNWS", first.providerCode)
    assertEquals("North Wales", first.providerDescription)
    assertEquals(4L, first.totalSignedUp)
    assertEquals(3L, first.totalActiveUsers)
    assertEquals(1L, first.totalInactiveUsers)
    assertEquals(4L, first.signedUp)
    assertEquals(3L, first.activeUsers)
    assertEquals(1L, first.inactiveUsers)
    assertEquals(8L, first.completedCheckins)
    assertEquals(1L, first.notCompletedOnTime)
    assertEquals(4.25, first.avgHoursToComplete)
    assertEquals(2.0, first.avgCompletedCheckinsPerPerson)
    assertEquals(0.75, first.pctTotalActiveUsers)
    assertEquals(0.25, first.pctTotalInactiveUsers)
    assertEquals(0.75, first.pctActiveUsers)
    assertEquals(0.25, first.pctInactiveUsers)
    assertEquals(0.8889, first.pctCompletedCheckins)
    assertEquals(0.1111, first.pctExpiredCheckins)
    assertEquals(0.4, first.pctSignedUpOfTotal)
    assertEquals(providerUpdatedAt.toString(), first.updatedAt)
    assertEquals(0.03, first.medianHoursToComplete)
    assertEquals(0.20, first.p90HoursToComplete)
    assertEquals(1L, first.delayedSubmissions)

    val second = body.providers[1]
    assertEquals("N07ALL", second.providerCode)
    assertEquals("All London", second.providerDescription)
    assertEquals(6L, second.totalSignedUp)
    assertEquals(4L, second.totalActiveUsers)
    assertEquals(2L, second.totalInactiveUsers)
    assertEquals(6L, second.signedUp)
    assertEquals(4L, second.activeUsers)
    assertEquals(2L, second.inactiveUsers)
    assertEquals(12L, second.completedCheckins)
    assertEquals(1L, second.notCompletedOnTime)
    assertEquals(6.0, second.avgHoursToComplete)
    assertEquals(3.0, second.avgCompletedCheckinsPerPerson)
    assertEquals(0.6667, second.pctTotalActiveUsers)
    assertEquals(0.3333, second.pctTotalInactiveUsers)
    assertEquals(0.6667, second.pctActiveUsers)
    assertEquals(0.3333, second.pctInactiveUsers)
    assertEquals(0.9231, second.pctCompletedCheckins)
    assertEquals(0.0769, second.pctExpiredCheckins)
    assertEquals(0.6, second.pctSignedUpOfTotal)
    assertEquals(providerUpdatedAt.toString(), second.updatedAt)
    assertEquals(0.04, second.medianHoursToComplete)
    assertEquals(0.25, second.p90HoursToComplete)
    assertEquals(2L, second.delayedSubmissions)
  }

  @Test
  fun `getStats - range params call getStatsForMonths and accepts single-sided range`() {
    val totalsUpdatedAt = Instant.parse("2026-01-28T12:02:00Z")

    val totals =
      StatsTotalsDto(
        totalSignedUp = 1,
        totalActiveUsers = 1,
        totalInactiveUsers = 0,
        signedUp = 1,
        activeUsers = 1,
        inactiveUsers = 0,
        completedCheckins = 0,
        notCompletedOnTime = 0,
        avgHoursToComplete = 0.0,
        avgCompletedCheckinsPerPerson = 0.0,
        pctTotalActiveUsers = 1.0,
        pctTotalInactiveUsers = 0.0,
        pctActiveUsers = 1.0,
        pctInactiveUsers = 0.0,
        pctCompletedCheckins = 0.0,
        pctExpiredCheckins = 0.0,
        feedbackTotal = 0,
        howEasyCounts = emptyMap(),
        howEasyPct = emptyMap(),
        gettingSupportCounts = emptyMap(),
        gettingSupportPct = emptyMap(),
        improvementsCounts = emptyMap(),
        improvementsPct = emptyMap(),
        pctSignedUpOfTotal = 1.0,
        updatedAt = totalsUpdatedAt,
      )

    whenever(service.getStatsForMonths(LocalDate.parse("2026-01-01"), LocalDate.parse("2026-03-01")))
      .thenReturn(
        StatsDashboardDto(
          total = totals,
          providers = emptyList(),
        ),
      )

    val response = resource.getStats(fromMonth = "2026-01", toMonth = "2026-03")

    assertEquals(HttpStatus.OK, response.statusCode)
    verify(service).getStatsForMonths(LocalDate.parse("2026-01-01"), LocalDate.parse("2026-03-01"))
  }

  @Test
  fun `getStats maps risk, scheduling, link and question stats with the right percentage denominators`() {
    val risk = RiskManagementStats(
      submitted = 10, helpYes = 5, helpNo = 2, helpNotAnswered = 1, helpDataMissing = 2,
      checkinsNeedingAttention = 4, itemsNeedingAttention = 15, idCheckFailed = 3, livenessCheckFailed = 1,
      photoReviewMismatch = 2, concerningImage = 1, unexpectedPerson = 1,
    )
    val totals = StatsTotalsDto(
      totalSignedUp = 200, totalActiveUsers = 150, totalInactiveUsers = 50, signedUp = 200, activeUsers = 150, inactiveUsers = 50,
      completedCheckins = 0, notCompletedOnTime = 0, avgHoursToComplete = 0.0, avgCompletedCheckinsPerPerson = 0.0,
      pctTotalActiveUsers = 0.0, pctTotalInactiveUsers = 0.0, pctActiveUsers = 0.0, pctInactiveUsers = 0.0,
      pctCompletedCheckins = 0.0, pctExpiredCheckins = 0.0, feedbackTotal = 0,
      howEasyCounts = emptyMap(), howEasyPct = emptyMap(), gettingSupportCounts = emptyMap(), gettingSupportPct = emptyMap(),
      improvementsCounts = emptyMap(), improvementsPct = emptyMap(), pctSignedUpOfTotal = 1.0, updatedAt = Instant.EPOCH,
      riskManagement = risk,
      scheduling = SchedulingStats(weekly = 50, everyTwoWeeks = 20, everyFourWeeks = 10, everyEightWeeks = 4),
      links = LinkStats(total = 20, delivered = 12, failed = 6, sending = 2),
      additionalQuestions = AdditionalQuestionStats(
        total = 8,
        withoutQuestions = 2,
        withOneQuestion = 3,
        withTwoQuestions = 2,
        withThreeQuestions = 1,
        onlyWriteYourOwn = 2,
        writeYourOwnAndFillInTheBlank = 1,
        onlyFillInTheBlank = 3,
      ),
    )
    val provider = StatsProviderDto(
      providerCode = "N07", providerDescription = "London", totalSignedUp = 100, totalActiveUsers = 80, totalInactiveUsers = 20,
      signedUp = 100, activeUsers = 80, inactiveUsers = 20, completedCheckins = 0, notCompletedOnTime = 0,
      avgHoursToComplete = 0.0, avgCompletedCheckinsPerPerson = 0.0, pctTotalActiveUsers = 0.0, pctTotalInactiveUsers = 0.0,
      pctActiveUsers = 0.0, pctInactiveUsers = 0.0, pctCompletedCheckins = 0.0, pctExpiredCheckins = 0.0,
      pctSignedUpOfTotal = 0.5, updatedAt = Instant.EPOCH,
      riskManagement = RiskManagementStats(submitted = 4, helpYes = 1),
      scheduling = SchedulingStats(weekly = 25),
      links = LinkStats(total = 5, delivered = 5),
      additionalQuestions = AdditionalQuestionStats(total = 4, withoutQuestions = 1),
    )
    val noResultProvider = provider.copy(
      providerCode = "N03",
      riskManagement = RiskManagementStats(),
      scheduling = SchedulingStats(),
      links = LinkStats(),
      additionalQuestions = AdditionalQuestionStats(),
    )
    whenever(service.getStatsForMonths(LocalDate.parse("2026-11-01"), LocalDate.parse("2026-12-01")))
      .thenReturn(StatsDashboardDto(total = totals, providers = listOf(provider, noResultProvider)))

    val body = resource.getStats(fromMonth = "2026-11", toMonth = "2026-12").body!!
    val total = body.total

    assertEquals(mapOf("yes" to 5L, "no" to 2L, "notAnswered" to 1L, "dataMissing" to 2L), total.riskManagement.riskManagementHelpCounts)
    assertEquals(mapOf("yes" to 0.5, "no" to 0.2, "notAnswered" to 0.1, "dataMissing" to 0.2), total.riskManagement.riskManagementHelpPct)
    assertEquals(0.4, total.riskManagement.pctCheckinsNeedingAttention)
    assertEquals(1.5, total.riskManagement.avgItemsNeedingAttentionPerCheckin)
    assertEquals(0.3, total.riskManagement.pctIdCheckFailed)
    assertEquals(0.1, total.riskManagement.pctLivenessCheckFailed)
    assertEquals(0.2, total.riskManagement.pctPhotoReviewMismatch)
    assertEquals(0.1, total.riskManagement.pctConcerningImage)
    assertEquals(0.1, total.riskManagement.pctUnexpectedPerson)

    // scheduling is a share of everyone signed up
    assertEquals(50L, total.scheduling.scheduledWeekly)
    assertEquals(0.25, total.scheduling.pctScheduledWeekly)
    assertEquals(0.1, total.scheduling.pctScheduledEvery2Weeks)
    assertEquals(0.05, total.scheduling.pctScheduledEvery4Weeks)
    assertEquals(0.02, total.scheduling.pctScheduledEvery8Weeks)

    assertEquals(20L, total.links.linksSent)
    assertEquals(0.6, total.links.pctLinksDelivered)
    assertEquals(0.3, total.links.pctLinksFailedPermanently)
    assertEquals(0.1, total.links.pctLinksSending)
    assertEquals(0L, total.links.linksFailedTemporarily)

    assertEquals(6L, total.additionalQuestions.withAdditionalQuestions)
    assertEquals(0.75, total.additionalQuestions.pctWithAdditionalQuestions)
    assertEquals(0.25, total.additionalQuestions.pctWithoutAdditionalQuestions)
    assertEquals(0.375, total.additionalQuestions.pctWithOneAdditionalQuestion)
    assertEquals(0.25, total.additionalQuestions.pctWithTwoAdditionalQuestions)
    assertEquals(0.125, total.additionalQuestions.pctWithThreeAdditionalQuestions)
    assertEquals(0.25, total.additionalQuestions.pctOnlyWriteYourOwnQuestions)
    assertEquals(0.125, total.additionalQuestions.pctWriteYourOwnAndFillInTheBlankQuestions)
    assertEquals(0.375, total.additionalQuestions.pctOnlyFillInTheBlankQuestions)

    // provider percentages use that provider's own denominators
    val n07 = body.providers.first { it.providerCode == "N07" }
    assertEquals(0.25, n07.riskManagement.riskManagementHelpPct.getValue("yes"))
    assertEquals(0.25, n07.scheduling.pctScheduledWeekly)
    assertEquals(1.0, n07.links.pctLinksDelivered)
    assertEquals(0.75, n07.additionalQuestions.pctWithAdditionalQuestions)

    // a provider with no query results maps to zeros, not nulls or errors
    val n03 = body.providers.first { it.providerCode == "N03" }
    assertEquals(
      RiskManagementBlock(
        riskManagementHelpCounts = mapOf("yes" to 0L, "no" to 0L, "notAnswered" to 0L, "dataMissing" to 0L),
        riskManagementHelpPct = mapOf("yes" to 0.0, "no" to 0.0, "notAnswered" to 0.0, "dataMissing" to 0.0),
      ),
      n03.riskManagement,
    )
    assertEquals(SchedulingBlock(), n03.scheduling)
    assertEquals(LinkStatusBlock(), n03.links)
    assertEquals(AdditionalQuestionsBlock(), n03.additionalQuestions)
  }

  @Test
  fun `getStats throws when invalid month format`() {
    val ex = assertThrows(BadArgumentException::class.java) {
      resource.getStats(fromMonth = "2026/01", toMonth = "2026-01")
    }
    assertEquals("Invalid month format '2026/01' (expected YYYY-MM)", ex.message)
  }

  @Test
  fun `getStats throws when fromMonth after toMonth`() {
    val ex = assertThrows(IllegalArgumentException::class.java) {
      resource.getStats(fromMonth = "2026-03", toMonth = "2026-01")
    }
    assertEquals("fromMonth must be < toMonth", ex.message)
  }
}
