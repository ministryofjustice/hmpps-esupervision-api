package uk.gov.justice.digital.hmpps.esupervisionapi.v2.eligibility

import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Service
import uk.gov.justice.digital.hmpps.esupervisionapi.utils.CRN
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.infrastructure.exceptions.ResourceNotFoundException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

enum class EligibilityCheckOutcome {
  ELIGIBLE,
  INELIGIBLE,
}

data class EligibilityResult(
  val outcome: EligibilityCheckOutcome,
  /**
   * A message describing the outcome of the eligibility check. This is going to be displayed on the dashboard.
   */
  val dashboardMessage: String?,
  /** Code of the rule that produced a terminal outcome, or null if every rule passed. */
  val triggeredRuleCode: String?,
  /** NDelius outcome code for the rule that produced the terminal decision, when available. */
  val deliusOutcomeCode: String? = null,
  /**
   * A fragment of the message to be included in the notification for the practitioner.
   */
  val messageFragment: String? = null,
  /**
   * Whether the rule that produced the terminal decision reads a practitioner's answer (MANUAL source),
   * either as its condition or as its applies-when guard. Callers that only have assumed answers (the
   * nightly sync) must not act on such a decision.
   */
  val triggeredRuleUsesManualAnswers: Boolean = false,
)

/** Thrown when a rule's source data can't be fetched or is missing - the engine throws rather than
 *  silently treating the offender as eligible/ineligible from a data gap. */
class EligibilityDataUnavailableException(val ruleCode: String, val source: String, cause: Throwable) : RuntimeException("Could not evaluate eligibility rule: '$ruleCode', source: '$source'", cause)

/**
 * Evaluates the ordered offender eligibility rule set against one CRN, fetching each rule's
 * source data lazily (only when a rule reached in the chain needs it) and memoizing repeated
 * sources within a single evaluation run.
 */
@Service
class EligibilityEvaluationEngine(
  private val ruleRepository: EligibilityRuleRepository,
  private val providerRegistry: EligibilityDataProviderRegistry,
  /** Used by setup, reactivation and both GET and POST /crn/{crn}/eligibility. The nightly sync has its own. */
  @Value($$"${app.offender-eligibility.rule-set}") val activeRuleSet: String,
  @Value($$"${app.offender-eligibility.source-timeout-ms:2000}") val sourceTimeoutMs: Long,
) {
  typealias DataSource = String // e.g. "NDELIUS", "NOMIS" etc
  typealias Cache = Map<DataSource, CompletableFuture<Map<String, Any?>>>

  /** We use get-or-fetch to hide whether sources are resolved lazily or supplied up front. */
  interface FetchCache {
    val entries: Set<Map.Entry<DataSource, CompletableFuture<Map<String, Any?>>>>
    fun getOrFetch(source: DataSource, crn: CRN): CompletableFuture<Map<String, Any?>>
  }

  /** Starts empty; fetches each source on demand. */
  private class LazyFetchCache(private val providerRegistry: EligibilityDataProviderRegistry) : FetchCache {
    private val cache = ConcurrentHashMap<DataSource, CompletableFuture<Map<String, Any?>>>()
    override val entries: Set<Map.Entry<DataSource, CompletableFuture<Map<String, Any?>>>>
      get() = cache.entries

    override fun getOrFetch(source: DataSource, crn: CRN): CompletableFuture<Map<String, Any?>> = cache.computeIfAbsent(source) { providerRegistry.get(source).fetch(crn) }
  }

  /**
   * Uses [supplied] as-is - never copied/wrapped - so a fully resolved cache needs no
   * concurrent-safe mutation. A source missing from [supplied] falls back to the provider registry,
   * memoized per evaluation run so rules sharing a missing source still only fetch once.
   */
  private class PrePopulatedFetchCache(
    private val supplied: Cache,
    private val providerRegistry: EligibilityDataProviderRegistry,
  ) : FetchCache {
    private val fallback = ConcurrentHashMap<DataSource, CompletableFuture<Map<String, Any?>>>()
    override val entries: Set<Map.Entry<DataSource, CompletableFuture<Map<String, Any?>>>>
      get() = supplied.entries + fallback.entries

    override fun getOrFetch(source: DataSource, crn: CRN): CompletableFuture<Map<String, Any?>> = supplied[source] ?: fallback.computeIfAbsent(source) { providerRegistry.get(source).fetch(crn) }
  }

  fun newFetchCache(): FetchCache = LazyFetchCache(providerRegistry)

  /**
   * Note: Prefer overload accepting a [FetchCache] instance over this one.
   */
  fun newFetchCache(cache: Cache): FetchCache = PrePopulatedFetchCache(cache, providerRegistry)

  fun evaluate(crn: CRN, ruleSet: String): CompletableFuture<EligibilityResult> = evaluate(
    crn,
    ruleSet,
    newFetchCache(),
  )

  fun evaluate(
    crn: CRN,
    ruleSet: String,
    fetchCache: FetchCache,
  ): CompletableFuture<EligibilityResult> = evaluateFrom(
    ruleSet,
    ruleRepository.findByRuleSetAndEnabledTrueOrderByRuleOrderAsc(ruleSet),
    0,
    crn,
    fetchCache,
  )

  /**
   * [prePopulatedCache] is used as-is; a partial or empty map is valid - any source it doesn't
   * cover is fetched lazily and memoized for this call.
   */
  fun evaluate(
    crn: CRN,
    ruleSet: String,
    prePopulatedCache: Cache,
  ): CompletableFuture<EligibilityResult> = evaluate(
    crn,
    ruleSet,
    PrePopulatedFetchCache(prePopulatedCache, providerRegistry),
  )

  private fun evaluateFrom(
    ruleSet: String,
    rules: List<OffenderEligibilityRule>,
    index: Int,
    crn: String,
    fetchCache: FetchCache,
  ): CompletableFuture<EligibilityResult> {
    require(rules.isNotEmpty()) { "No rules found for ruleSet $ruleSet" }
    if (index >= rules.size) {
      return CompletableFuture.completedFuture(EligibilityResult(outcome = EligibilityCheckOutcome.ELIGIBLE, dashboardMessage = null, triggeredRuleCode = null, deliusOutcomeCode = null))
    }
    val rule = rules[index]
    return evaluateRule(rule, crn, fetchCache).thenCompose { (outcome, message) ->
      when (outcome) {
        EligibilityRuleOutcome.CONTINUE -> evaluateFrom(ruleSet, rules, index + 1, crn, fetchCache)
        EligibilityRuleOutcome.ELIGIBLE -> CompletableFuture.completedFuture(EligibilityResult(EligibilityCheckOutcome.ELIGIBLE, message, rule.code, rule.deliusOutcomeCode, rule.ineligibilityAutoMessage, rule.usesManualAnswers()))
        EligibilityRuleOutcome.NOT_ELIGIBLE -> CompletableFuture.completedFuture(EligibilityResult(EligibilityCheckOutcome.INELIGIBLE, message, rule.code, rule.deliusOutcomeCode, rule.ineligibilityAutoMessage, rule.usesManualAnswers()))
      }
    }
  }

  private fun evaluateRule(
    rule: OffenderEligibilityRule,
    crn: CRN,
    fetchCache: FetchCache,
  ): CompletableFuture<Pair<EligibilityRuleOutcome, String?>> {
    val guardSource = rule.appliesWhenSource
    val guardDataPoint = rule.appliesWhenDataPoint
    val guardOperator = rule.appliesWhenOperator
    if (guardSource == null || guardDataPoint == null || guardOperator == null) {
      return evaluateCondition(rule, crn, fetchCache)
    }
    return fetchDataPoint(rule, guardSource, guardDataPoint, crn, fetchCache).thenCompose { value ->
      if (EligibilityConditionEvaluator.evaluate(guardOperator, value, rule.appliesWhenComparisonValue)) {
        evaluateCondition(rule, crn, fetchCache)
      } else {
        // the rule doesn't apply on this branch
        CompletableFuture.completedFuture(EligibilityRuleOutcome.CONTINUE to null)
      }
    }
  }

  private fun evaluateCondition(
    rule: OffenderEligibilityRule,
    crn: CRN,
    fetchCache: FetchCache,
  ): CompletableFuture<Pair<EligibilityRuleOutcome, String?>> = fetchDataPoint(rule, rule.source, rule.dataPoint, crn, fetchCache)
    .thenApply { value ->
      val matched = EligibilityConditionEvaluator.evaluate(rule.operator, value, rule.comparisonValue)
      val outcome = if (matched) rule.outcomeOnMatch else rule.outcomeOnNoMatch
      outcome to rule.ineligibilityMessage.takeIf { outcome == EligibilityRuleOutcome.NOT_ELIGIBLE }
    }

  /** [dataPoint] from [source] for [rule], failing with [EligibilityDataUnavailableException] when it can't be had. */
  private fun fetchDataPoint(
    rule: OffenderEligibilityRule,
    source: DataSource,
    dataPoint: String,
    crn: CRN,
    fetchCache: FetchCache,
  ): CompletableFuture<Any?> {
    val sourceFuture = try {
      // NOTE: the WebClient executing the actual request should have
      // appropriate timeouts configured
      fetchCache.getOrFetch(source, crn).thenApply { it }.orTimeout(sourceTimeoutMs, TimeUnit.MILLISECONDS)
    } catch (e: Exception) {
      return CompletableFuture.failedFuture(e)
    }

    return sourceFuture
      .exceptionallyCompose { throwable ->
        val cause = throwable.cause ?: throwable
        when (cause) {
          is ResourceNotFoundException -> CompletableFuture.failedFuture(cause)
          else -> CompletableFuture.failedFuture(EligibilityDataUnavailableException(rule.code, source, cause))
        }
      }
      .thenApply { sourceData ->
        if (!sourceData.containsKey(dataPoint)) {
          // we could get here if our data providers and rules are not in sync
          throw EligibilityDataUnavailableException(rule.code, source, RuntimeException("Data point $dataPoint missing for source=$source, rule=${rule.code}"))
        }
        sourceData[dataPoint]
      }
  }

  /**
   * Returns a list of rules and their outcomes for the given CRN and rule set.
   */
  fun itemise(
    crn: CRN,
    ruleSet: String,
    cache: Cache,
  ): CompletableFuture<List<Pair<OffenderEligibilityRule, EligibilityRuleOutcome>>> = itemise(
    crn,
    ruleSet,
    PrePopulatedFetchCache(cache, providerRegistry),
  )

  fun itemise(
    crn: CRN,
    ruleSet: String,
    fetchCache: FetchCache,
  ): CompletableFuture<List<Pair<OffenderEligibilityRule, EligibilityRuleOutcome>>> {
    val rules = ruleRepository.findByRuleSetAndEnabledTrueOrderByRuleOrderAsc(ruleSet)
    require(rules.isNotEmpty()) { "Empty rule set: $ruleSet" }

    return rules.fold(CompletableFuture.completedFuture(emptyList())) { resultsFuture, rule ->
      resultsFuture.thenCompose { results ->
        evaluateRule(rule, crn, fetchCache).thenApply { (outcome, _) ->
          results + (rule to outcome)
        }
      }
    }
  }

  private fun OffenderEligibilityRule.usesManualAnswers(): Boolean = source == MANUAL_SOURCE || appliesWhenSource == MANUAL_SOURCE

  companion object {
    /** Practitioner-answered data points (setup checkboxes), see [ManualEligibilityDataProvider]. */
    const val MANUAL_SOURCE = "MANUAL"
    const val DEFAULT_RULE_SET = "OFFENDER_ELIGIBILITY"
    const val PILOT_RULE_SET = "PILOT_2026_08"

    /** What the nightly eligibility sync stops people already signed up on; see changeset 105. */
    const val AUTO_STOP_RULE_SET = "AUTO_STOP"
  }
}
