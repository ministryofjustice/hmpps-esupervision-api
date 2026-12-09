package uk.gov.justice.digital.hmpps.esupervisionapi.v2.eligibility

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import uk.gov.justice.digital.hmpps.esupervisionapi.integration.IntegrationTestBase
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.eligibility.EligibilityEvaluationEngine.Companion.AUTO_STOP_RULE_SET
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.eligibility.EligibilityEvaluationEngine.Companion.DEFAULT_RULE_SET
import java.util.concurrent.CompletableFuture

/**
 * The rules the nightly eligibility sync stops people already signed up on (AUTO_STOP), as stored
 * in the database. ESUP-2443: people already signed up aren't held to every setup rule.
 *
 *  1. Anyone - no active sentence, suspended (in reset), recalled, final third.
 *  2. Signed up after the pilot (1 Oct 2026) - also no tier, not on a supervision package, or Tier C
 *     with a practitioner who has never had a pilot case.
 *  3. Nothing else stops anyone, a missing practitioner included - Tier C only counts once someone
 *     is allocated, as there's no practitioner yet to have had a pilot case.
 *
 * No practitioner answers are given: the sync has none, and none of these rules needs them.
 */
class AutoStopRulesIT : IntegrationTestBase() {

  @Autowired
  private lateinit var engine: EligibilityEvaluationEngine

  @Autowired
  private lateinit var ruleRepository: EligibilityRuleRepository

  @Test
  fun `the rules, in order`() {
    val rules = ruleRepository.findByRuleSetAndEnabledTrueOrderByRuleOrderAsc(AUTO_STOP_RULE_SET)

    assertThat(rules.associate { it.code to it.deliusOutcomeCode }).containsExactlyEntriesOf(
      linkedMapOf(
        "HAS_ACTIVE_EVENT" to "ESPNA",
        "IS_CONTACT_SUSPENDED" to "ESPRS",
        "IS_RECALLED" to "ESPRC",
        "IN_FINAL_THIRD" to "ESPFT",
        "IS_PILOT_USER" to null,
        "IS_TIER_MISSING" to "ESPME",
        "ON_SUPERVISION_PACKAGE" to "ESPSP",
        "PRACTITIONER_HAS_PILOT_CASE_TIER_C" to null,
        "IS_TIER_C" to "ESPIT",
      ),
    )
  }

  @Test
  fun `only Tier C rules have an applies-when condition`() {
    val conditions = ruleRepository.findByRuleSetAndEnabledTrueOrderByRuleOrderAsc(AUTO_STOP_RULE_SET)
      .filter { it.appliesWhenSource != null }
      .associate { it.code to "${it.appliesWhenSource}.${it.appliesWhenDataPoint} ${it.appliesWhenOperator} ${it.appliesWhenComparisonValue}" }

    assertThat(conditions).containsExactlyInAnyOrderEntriesOf(
      mapOf(
        "PRACTITIONER_HAS_PILOT_CASE_TIER_C" to "TIER.TIER EQUALS C",
        "IS_TIER_C" to "NDELIUS.PRACTITIONER_ASSIGNED EQUALS true",
      ),
    )
  }

  @Test
  fun `each rule is worded as in the setup rules`() {
    val setupRules = ruleRepository.findByRuleSetAndEnabledTrueOrderByRuleOrderAsc(DEFAULT_RULE_SET).associateBy { it.code }

    ruleRepository.findByRuleSetAndEnabledTrueOrderByRuleOrderAsc(AUTO_STOP_RULE_SET).forEach { rule ->
      val setupRule = setupRules.getValue(rule.code)
      assertThat(rule.ineligibilityMessage).describedAs(rule.code).isEqualTo(setupRule.ineligibilityMessage)
      assertThat(rule.ineligibilityAutoMessage).describedAs(rule.code).isEqualTo(setupRule.ineligibilityAutoMessage)
    }
  }

  @Nested
  inner class `Stopped, whenever they signed up` {
    @Test
    fun `no active sentence`() {
      assertThat(decideForBoth(tierD.copy(hasActiveSentence = false))).isEqualTo(stopped("HAS_ACTIVE_EVENT"))
    }

    @Test
    fun `suspended (in reset)`() {
      assertThat(decideForBoth(tierD.copy(suspended = true))).isEqualTo(stopped("IS_CONTACT_SUSPENDED"))
    }

    @Test
    fun recalled() {
      assertThat(decideForBoth(tierD.copy(recalled = true))).isEqualTo(stopped("IS_RECALLED"))
    }

    @Test
    fun `in the final third`() {
      assertThat(decideForBoth(tierD.copy(inFinalThird = true))).isEqualTo(stopped("IN_FINAL_THIRD"))
    }

    @Test
    fun `ahead of the reasons that only apply after the pilot`() {
      val recalledWithNoTierOrPackage = tierD.copy(recalled = true, tier = "MISSING", onSupervisionPackage = false)

      assertThat(decideForBoth(recalledWithNoTierOrPackage)).isEqualTo(stopped("IS_RECALLED"))
    }
  }

  @Nested
  inner class `Signed up after the pilot` {
    @Test
    fun `stopped with no tier`() {
      assertThat(decide(tierD.copy(tier = "MISSING", onSupervisionPackage = false))).isEqualTo(stopped("IS_TIER_MISSING"))
    }

    @Test
    fun `stopped when not on a supervision package`() {
      assertThat(decide(tierD.copy(onSupervisionPackage = false))).isEqualTo(stopped("ON_SUPERVISION_PACKAGE"))
    }

    @Test
    fun `stopped in Tier C when their practitioner has never had a pilot case`() {
      assertThat(decide(tierC)).isEqualTo(stopped("IS_TIER_C"))
    }

    @Test
    fun `kept in Tier C when their practitioner has had a pilot case`() {
      assertThat(decide(tierC.copy(practitionerHasHadPilotCase = true))).isEqualTo(kept("PRACTITIONER_HAS_PILOT_CASE_TIER_C"))
    }
  }

  @Nested
  inner class `Signed up in the pilot (on or before 1 Oct 2026)` {
    @Test
    fun `kept with no tier, no supervision package or in Tier C`() {
      assertThat(decide(tierD.copy(wasPilotCase = true, tier = "MISSING", onSupervisionPackage = false))).isEqualTo(kept("IS_PILOT_USER"))
      assertThat(decide(tierD.copy(wasPilotCase = true, onSupervisionPackage = false))).isEqualTo(kept("IS_PILOT_USER"))
      assertThat(decide(tierC.copy(wasPilotCase = true))).isEqualTo(kept("IS_PILOT_USER"))
    }
  }

  @Nested
  inner class `Never stopped` {
    @Test
    fun `with no practitioner allocated, usually fixed within a day or two`() {
      assertThat(decideForBoth(tierD.copy(practitionerAssigned = false))).isEqualTo(kept(null))
    }

    @Test
    fun `in Tier C with no practitioner allocated, so no practitioner to have had a pilot case`() {
      assertThat(decideForBoth(tierC.copy(practitionerAssigned = false))).isEqualTo(kept(null))
    }

    @Test
    fun `with a provisional tier`() {
      assertThat(decideForBoth(tierD.copy(tierProvisional = true))).isEqualTo(kept(null))
    }

    @Test
    fun `in Tier A or B, early engagement or not`() {
      assertThat(decideForBoth(tierD.copy(tier = "B"))).isEqualTo(kept(null))
      assertThat(decideForBoth(tierD.copy(tier = "A", inEarlyEngagement = true))).isEqualTo(kept(null))
    }

    @Test
    fun `in Tier D to G`() {
      listOf("D", "E", "F", "G").forEach { tier ->
        assertThat(decide(tierD.copy(tier = tier))).describedAs("Tier $tier").isEqualTo(kept(null))
      }
    }
  }

  /** One person, in the facts the rules look at. The defaults pass every rule. */
  private data class Person(
    val tier: String,
    val tierProvisional: Boolean = false,
    val hasActiveSentence: Boolean = true,
    val suspended: Boolean = false,
    val practitionerAssigned: Boolean = true,
    val onSupervisionPackage: Boolean = true,
    val recalled: Boolean = false,
    val inFinalThird: Boolean = false,
    val inEarlyEngagement: Boolean = false,
    val wasPilotCase: Boolean = false,
    val practitionerHasHadPilotCase: Boolean = false,
  )

  private val tierD = Person(tier = "D")
  private val tierC = Person(tier = "C")

  private data class Decision(val outcome: EligibilityCheckOutcome, val by: String?)

  private fun kept(by: String?) = Decision(EligibilityCheckOutcome.ELIGIBLE, by)
  private fun stopped(by: String) = Decision(EligibilityCheckOutcome.INELIGIBLE, by)

  /**
   * The decision for [person] if they signed up after the pilot. Whether they're stopped must be the
   * same had they been a pilot case, though a pilot case may be kept by a different rule.
   */
  private fun decideForBoth(person: Person): Decision {
    val afterPilot = decide(person.copy(wasPilotCase = false))
    val inPilot = decide(person.copy(wasPilotCase = true))
    if (afterPilot.outcome == EligibilityCheckOutcome.INELIGIBLE) {
      assertThat(inPilot).describedAs("pilot case").isEqualTo(afterPilot)
    } else {
      assertThat(inPilot.outcome).describedAs("pilot case").isEqualTo(EligibilityCheckOutcome.ELIGIBLE)
    }
    return afterPilot
  }

  private fun decide(person: Person): Decision {
    val data: Map<String, Map<String, Any?>> = mapOf(
      "NDELIUS" to mapOf(
        "ACTIVE_EVENT" to (if (person.hasActiveSentence) "event 1" else null),
        "CONTACT_SUSPENDED" to person.suspended,
        "PRACTITIONER_ASSIGNED" to person.practitionerAssigned,
      ),
      "SUP-PACK" to mapOf(
        "ON_PACKAGE" to person.onSupervisionPackage,
        "RECALLED" to person.recalled,
        "FINAL_THIRD" to person.inFinalThird,
        "EARLY_ENGAGEMENT" to person.inEarlyEngagement,
      ),
      "TIER" to mapOf("TIER" to person.tier, "PROVISIONAL" to person.tierProvisional),
      "ESUP" to mapOf("PILOT_USER" to person.wasPilotCase, "PRACTITIONER_PILOT" to person.practitionerHasHadPilotCase),
    )
    val cache = data.mapValues { CompletableFuture.completedFuture<Map<String, Any?>>(it.value) }

    val result = engine.evaluate("X123456", AUTO_STOP_RULE_SET, cache).join()
    return Decision(result.outcome, result.triggeredRuleCode)
  }
}
