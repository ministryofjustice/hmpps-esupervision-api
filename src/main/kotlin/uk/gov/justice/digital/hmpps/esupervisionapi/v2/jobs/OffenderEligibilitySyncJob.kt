package uk.gov.justice.digital.hmpps.esupervisionapi.v2.jobs

import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.beans.factory.annotation.Value
import org.springframework.dao.DataAccessException
import org.springframework.data.domain.PageRequest
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor
import org.springframework.stereotype.Component
import uk.gov.justice.digital.hmpps.esupervisionapi.config.AppConfig
import uk.gov.justice.digital.hmpps.esupervisionapi.config.Feature
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.ContactDetails
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.EligibilityAnswers
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.INdiliusApiClient
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.JobLog
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.JobLogRepository
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.Offender
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.OffenderDeactivatedEvent
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.OffenderRepository
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.OffenderSetupRepository
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.PractitionerReconciliationService
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.SetupInfo
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.audit.OffenderAuditEventType
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.domain.OffenderStatus
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.eligibility.EligibilityCheckOutcome
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.eligibility.EligibilityChecker
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.eligibility.EligibilityResult
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.eligibility.PilotPractitionerLookup
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.eligibility.allocatedPractitionerUsername
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.eligibility.makeCache
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.offender.OffenderDeactivationService
import java.time.Clock
import java.time.Duration
import java.util.concurrent.TimeUnit
import kotlin.math.min

/**
 * Runs as a one-shot K8s CronJob pod (see docs/HELM-AND-K8s-CRON-JOBS), not @Scheduled —
 * single-run safety comes from the CronJob's concurrencyPolicy: Forbid, dispatched via
 * BatchManager based on BATCH_TYPE=OFFENDER_ELIGIBILITY_SYNC.
 */
@Component
class OffenderEligibilitySyncJob(
  private val clock: Clock,
  private val jobLogRepository: JobLogRepository,
  private val offenderRepository: OffenderRepository,
  private val offenderSetupRepository: OffenderSetupRepository,
  private val ndiliusApiClient: INdiliusApiClient,
  private val eligibilityChecker: EligibilityChecker,
  private val offenderDeactivationService: OffenderDeactivationService,
  @param:Value("\${app.scheduling.v2-offender-eligibility-sync.chunk-size:100}") private val chunkSize: Int,
  private val appConfig: AppConfig,
  @param:Qualifier("offenderEventExecutor") private val offenderEventExecutor: ThreadPoolTaskExecutor,
  @param:Value("\${app.batch.enabled:false}") private val batchEnabled: Boolean,
  private val pilotPractitionerLookup: PilotPractitionerLookup,
  @param:Value("\${app.offender-eligibility.sync-rule-set}") private val ruleSet: String,
  @param:Value("\${app.offender-eligibility.sync-dry-run:false}") private val dryRun: Boolean,
  private val practitionerReconciliationService: PractitionerReconciliationService,
) {
  fun process() {
    if (!appConfig.enabledFeatures.contains(Feature.ESUP_2082)) {
      LOGGER.info("ESUP-2082 feature is disabled, skipping job execution")
      return
    }

    val pageSize = min(chunkSize, INdiliusApiClient.MAX_BATCH_SIZE)
    require(pageSize > 0) { "Eligibility sync chunk size must be greater than zero" }

    val now = clock.instant()
    val logEntry = jobLogRepository.saveAndFlush(JobLog(jobType = JOB_TYPE, createdAt = now))
    LOGGER.info("Offender Eligibility Sync Job(id={}) started: ruleSet={}, dryRun={}", logEntry.id, ruleSet, dryRun)

    var pages = 0
    var processed = 0
    var deactivated = 0
    var wouldDeactivate = 0
    var skippedOnAssumedAnswers = 0
    var failed = 0
    var processingFailure: Throwable? = null

    try {
      // One lookup for the whole run rather than one per person
      val pilotPractitionerIds = pilotPractitionerLookup.allPilotPractitionerIds()
      var lastOffenderId = 0L
      while (true) {
        val offenders = offenderRepository.findAllByStatusAndIdGreaterThanOrderByIdAsc(
          OffenderStatus.VERIFIED,
          lastOffenderId,
          PageRequest.of(0, pageSize),
        )
        if (offenders.isEmpty()) break

        lastOffenderId = offenders.last().id
        pages += 1
        val contactDetailsByCrn = try {
          ndiliusApiClient.getContactDetailsForMultiple(offenders.map { it.crn })
            .associateBy { it.crn }
        } catch (e: Exception) {
          LOGGER.warn("Could not fetch NDelius contact details for eligibility sync page {}", pages, e)
          failed += offenders.size
          continue
        }

        val missingContactDetails = offenders.filter { it.crn !in contactDetailsByCrn }
        if (missingContactDetails.isNotEmpty()) {
          LOGGER.warn(
            "NDelius returned no contact details for {} CRNs in eligibility sync page {}: {}",
            missingContactDetails.size,
            pages,
            missingContactDetails.map { it.crn },
          )
        }

        val ineligible = mutableListOf<IneligibleOffender>()
        for (offender in offenders) {
          val contactDetails = contactDetailsByCrn[offender.crn]
          if (contactDetails == null) {
            failed += 1
            continue
          }

          try {
            val result = eligibilityChecker.check(
              offender,
              contactDetails.name,
              makeCache(
                offender,
                contactDetails,
                // Assumed: we have no source for these. Decisions resting on them are skipped below.
                EligibilityAnswers(accreditedProgramme = true, deviceRestriction = false, youthSentence = false),
                // The practitioner allocated in NDelius now, not the one recorded at setup
                PilotPractitionerLookup.isPilotPractitioner(pilotPractitionerIds, contactDetails.allocatedPractitionerUsername()),
              ),
              ruleSet,
            )
            processed += 1
            if (result.outcome == EligibilityCheckOutcome.INELIGIBLE) {
              if (result.triggeredRuleUsesManualAnswers) {
                // The answers above are assumed, not the practitioner's, so a decision resting on
                // them says nothing about this person: they passed these rules at setup.
                skippedOnAssumedAnswers += 1
                LOGGER.info("Not stopping online check-ins for CRN {}: triggered rule code={} depends on practitioner answers", offender.crn, result.triggeredRuleCode)
              } else {
                ineligible += IneligibleOffender(offender, contactDetails, result)
              }
            }
          } catch (e: Exception) {
            failed += 1
            LOGGER.warn("Failed eligibility sync for CRN {} on page {}", offender.crn, pages, e)
          }
        }

        if (ineligible.isEmpty()) continue

        if (dryRun) {
          wouldDeactivate += ineligible.size
          for ((offender, _, result) in ineligible) {
            LOGGER.info("Dry run: would stop online check-ins for CRN {}: triggered rule code={}", offender.crn, result.triggeredRuleCode)
          }
          continue
        }

        val setupsByOffenderId = try {
          offenderSetupRepository.findLatestByOffenderIdIn(ineligible.map { it.offender.id })
            .associateBy { it.offenderId }
        } catch (e: Exception) {
          LOGGER.warn("Could not fetch offender setups for eligibility sync page {}", pages, e)
          failed += ineligible.size
          continue
        }

        for ((offender, contactDetails, result) in ineligible) {
          try {
            try {
              practitionerReconciliationService.reconcile(offender, contactDetails)
            } catch (e: DataAccessException) {
              LOGGER.error("Failed to reconcile practitioner for eligibility sync for CRN {}; continuing with stored attribution", offender.crn, e)
            }
            val reason = "Eligibility rule ${result.triggeredRuleCode ?: "UNKNOWN"} found the offender ineligible for online check-ins."
            val event = OffenderDeactivatedEvent(
              offenderId = offender.id,
              offender = offender.dto(contactDetails),
              auditEventType = OffenderAuditEventType.OFFENDER_AUTO_DEACTIVATED_INELIGIBLE,
              setup = setupsByOffenderId[offender.id]?.let { SetupInfo.from(it) },
              activeEventNumber = null, // resolved by OffenderDeactivationService
              reason = reason,
              sensitive = false,
              deliusOutcomeCode = result.deliusOutcomeCode,
              practitionerMessageFragment = result.messageFragment,
            )

            if (offenderDeactivationService.deactivateOffender(offender, event)) {
              deactivated += 1
              LOGGER.info("Stopped online check-ins for CRN {}: triggered rule code={}, outcome={}", offender.crn, result.triggeredRuleCode, result.outcome)
            }
          } catch (e: Exception) {
            failed += 1
            LOGGER.warn("Failed eligibility sync for CRN {} on page {}", offender.crn, pages, e)
          }
        }
      }
    } catch (e: Throwable) {
      processingFailure = e
      throw e
    } finally {
      if (batchEnabled) {
        try {
          drainOffenderEvents()
        } catch (e: Exception) {
          LOGGER.error("Offender Eligibility Sync Job(id={}) failed to drain offender events", logEntry.id, e)
          if (processingFailure != null) {
            processingFailure.addSuppressed(e)
            throw processingFailure
          }
          throw e
        }
      }

      val endTime = clock.instant()
      logEntry.endedAt = endTime
      jobLogRepository.saveAndFlush(logEntry)
      LOGGER.info(
        "Offender Eligibility Sync Job(id={}) {}: processed={}, deactivated={}, wouldDeactivate={}, skippedOnAssumedAnswers={}, failed={}, pages={}, took={}",
        logEntry.id,
        if (processingFailure == null) "completed" else "failed",
        processed,
        deactivated,
        wouldDeactivate,
        skippedOnAssumedAnswers,
        failed,
        pages,
        Duration.between(now, endTime),
      )
    }
  }

  private fun drainOffenderEvents() {
    // Every deactivation transaction has returned, so its AFTER_COMMIT listener has submitted its work.
    val pool = offenderEventExecutor.threadPoolExecutor
    LOGGER.info("Waiting for queued and running offender events before completing the batch job")
    pool.shutdown()
    try {
      check(pool.awaitTermination(Long.MAX_VALUE, TimeUnit.NANOSECONDS)) {
        "Offender event executor did not terminate"
      }
    } catch (e: InterruptedException) {
      Thread.currentThread().interrupt()
      throw e
    }
  }

  private data class IneligibleOffender(
    val offender: Offender,
    val contactDetails: ContactDetails,
    val result: EligibilityResult,
  )

  companion object {
    const val JOB_TYPE = "V2_OFFENDER_ELIGIBILITY_SYNC"
    private val LOGGER = LoggerFactory.getLogger(OffenderEligibilitySyncJob::class.java)
  }
}
