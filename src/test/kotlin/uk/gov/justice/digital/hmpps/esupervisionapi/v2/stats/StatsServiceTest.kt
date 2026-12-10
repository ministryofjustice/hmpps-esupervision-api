package uk.gov.justice.digital.hmpps.esupervisionapi.v2.stats

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.StatsSummaryProviderMonthRepository
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.StatsSummaryRepository
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.TotalFeedbackMonthlyRepository
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.TotalFeedbackSummary
import java.time.Instant
import java.time.LocalDate

class StatsServiceTest {

  private val monthlyFeedbackRepository: TotalFeedbackMonthlyRepository = mock()
  private val monthRepository: StatsSummaryProviderMonthRepository = mock()
  private val statsSummaryRepository: StatsSummaryRepository = mock()

  private val service =
    StatsService(
      statsSummaryRepository = statsSummaryRepository,
    )

  @Test
  fun `getStatsForMonths throws when fromMonth is not less than toMonth`() {
    var exception =
      assertThrows(IllegalArgumentException::class.java) {
        service.getStatsForMonths(
          fromMonth = LocalDate.parse("2026-02-01"),
          toMonth = LocalDate.parse("2026-01-01"),
        )
      }
    assertEquals("fromMonth must be < toMonth", exception.message)

    exception =
      assertThrows(IllegalArgumentException::class.java) {
        service.getStatsForMonths(
          fromMonth = LocalDate.parse("2026-01-01"),
          toMonth = LocalDate.parse("2026-01-01"),
        )
      }
    assertEquals("fromMonth must be < toMonth", exception.message)
  }

  // More people stopped than signed up within the period, which used to push active users below zero.
  private fun summaryRow(providerCode: String) = StatsProviderDto(
    providerCode = providerCode,
    providerDescription = "",
    totalSignedUp = 1000,
    totalActiveUsers = 400,
    totalInactiveUsers = 600,
    signedUp = 10,
    activeUsers = -490,
    inactiveUsers = 500,
    completedCheckins = 7,
    notCompletedOnTime = 3,
    avgHoursToComplete = 0.0,
    avgCompletedCheckinsPerPerson = 0.0,
    pctTotalActiveUsers = 0.4,
    pctTotalInactiveUsers = 0.6,
    pctActiveUsers = -49.0,
    pctInactiveUsers = 50.0,
    pctCompletedCheckins = 0.7,
    pctExpiredCheckins = 0.3,
    pctSignedUpOfTotal = 1.0,
    updatedAt = Instant.EPOCH,
  )

  @Test
  fun `people figures are totals to the end of the range, while check ins stay per period`() {
    val from = LocalDate.parse("2026-11-01")
    val to = LocalDate.parse("2026-12-01")
    whenever(statsSummaryRepository.getSummary(from, to, "ALL")).thenReturn(listOf(summaryRow("ALL")))
    whenever(statsSummaryRepository.getSummary(from, to, "PROVIDER")).thenReturn(listOf(summaryRow("N07")))
    whenever(statsSummaryRepository.getFeedbackSummary(from, to)).thenReturn(
      TotalFeedbackSummary(0, emptyMap(), emptyMap(), emptyMap(), emptyMap(), emptyMap(), emptyMap()),
    )
    whenever(statsSummaryRepository.getSubmitTimeDistribution(any(), any())).thenReturn(emptyList())

    val result = service.getStatsForMonths(from, to)

    assertEquals(1000L, result.total.signedUp)
    assertEquals(1000L, result.providers.single().signedUp)
    assertEquals(400L, result.total.activeUsers)
    assertEquals(600L, result.total.inactiveUsers)
    assertEquals(0.4, result.total.pctActiveUsers)
    assertEquals(0.6, result.total.pctInactiveUsers)
    assertEquals(400L, result.providers.single().activeUsers)
    assertEquals(600L, result.providers.single().inactiveUsers)
    assertEquals(0.4, result.providers.single().pctActiveUsers)
    assertEquals(0.6, result.providers.single().pctInactiveUsers)
    assertEquals(7L, result.total.completedCheckins)
    assertEquals(3L, result.total.notCompletedOnTime)
  }

  @Test
  fun `task times, completion days and device use are attached to the total and the matching provider`() {
    val from = LocalDate.parse("2026-11-01")
    val to = LocalDate.parse("2026-12-01")
    whenever(statsSummaryRepository.getSummary(from, to, "ALL")).thenReturn(listOf(summaryRow("ALL")))
    whenever(statsSummaryRepository.getSummary(from, to, "PROVIDER")).thenReturn(listOf(summaryRow("N07"), summaryRow("N03")))
    whenever(statsSummaryRepository.getFeedbackSummary(from, to)).thenReturn(
      TotalFeedbackSummary(0, emptyMap(), emptyMap(), emptyMap(), emptyMap(), emptyMap(), emptyMap()),
    )
    whenever(statsSummaryRepository.getSubmitTimeDistribution(any(), any())).thenReturn(emptyList())
    whenever(statsSummaryRepository.getPractitionerTaskTimes(from, to)).thenReturn(
      mapOf("ALL" to PractitionerTaskTimes(1.0, 2.0, 3.0), "N07" to PractitionerTaskTimes(4.0, null, 6.0)),
    )
    whenever(statsSummaryRepository.getCompletionDays(from, to)).thenReturn(
      mapOf("ALL" to CompletionDays(day1 = 3, day2 = 1, day3 = 0, totalCompleted = 4)),
    )
    whenever(statsSummaryRepository.getDeviceUse(from, to)).thenReturn(
      mapOf("ALL" to DeviceUse(smartphone = 3, tablet = 1)),
    )

    val result = service.getStatsForMonths(from, to)

    assertEquals(PractitionerTaskTimes(1.0, 2.0, 3.0), result.total.taskTimes)
    assertEquals(0.75, result.total.completionDays.pct(result.total.completionDays.day1))
    assertEquals(mapOf("smartphone" to 0.75, "tablet" to 0.25, "desktopOrLaptop" to 0.0, "dataMissing" to 0.0), result.total.deviceUse.percentages())
    assertEquals(PractitionerTaskTimes(4.0, null, 6.0), result.providers.first { it.providerCode == "N07" }.taskTimes)
    assertEquals(PractitionerTaskTimes(), result.providers.first { it.providerCode == "N03" }.taskTimes)
  }
}
