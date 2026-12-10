package uk.gov.justice.digital.hmpps.esupervisionapi.v2.offender

import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.Parameter
import io.swagger.v3.oas.annotations.media.Content
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.responses.ApiResponse
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.persistence.EntityManager
import jakarta.validation.Valid
import jakarta.validation.constraints.NotBlank
import org.springframework.context.ApplicationEventPublisher
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.transaction.support.TransactionTemplate
import org.springframework.validation.BindingResult
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.server.ResponseStatusException
import tools.jackson.databind.annotation.JsonDeserialize
import uk.gov.justice.digital.hmpps.esupervisionapi.config.AppConfig
import uk.gov.justice.digital.hmpps.esupervisionapi.photos.OffenderPhotoClient
import uk.gov.justice.digital.hmpps.esupervisionapi.utils.intoResponseStatusException
import uk.gov.justice.digital.hmpps.esupervisionapi.utils.logger
import uk.gov.justice.digital.hmpps.esupervisionapi.utils.today
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.AssignCustomQuestionsRequest
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.CheckinContactDetailsService
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.CheckinStatus
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.ContactDetails
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.ContactDetailsUpdateRequest
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.ContactDetailsUpdateResponse
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.EligibilityAnswers
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.Event
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.INamedPerson
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.INdiliusApiClient
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.Name
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.Offender
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.OffenderCheckinRepository
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.OffenderDto
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.OffenderPersistenceService
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.OffenderRepository
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.OrganizationalUnit
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.PartialOffenderReactivatedEvent
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.PractitionerDetails
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.PractitionerReconciliationService
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.audit.EventAuditService
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.audit.OffenderAuditEventType
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.checkin.CheckinCreationService
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.checkin.UpcomingCheckinService
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.checkin.activeEventNumber
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.checkin.checkinIneligibilityReason
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.checkin.nextCheckinDate
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.checkin.reactivationEventNumber
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.domain.CheckinInterval
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.domain.CheckinMode
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.domain.ContactPreference
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.domain.ExternalUserId
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.domain.OffenderStatus
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.domain.validateFirstCheckin
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.eligibility.EligibilityCheckOutcome
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.eligibility.EligibilityChecker
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.eligibility.EligibilityDataUnavailableException
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.eligibility.EligibilityEvaluationEngine
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.eligibility.EligibilityResult
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.eligibility.EligibilityRuleOutcome
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.eligibility.PilotPractitionerLookup
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.eligibility.allocatedPractitionerUsername
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.eligibility.applyTemplate
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.eligibility.eligibilityData
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.eligibility.makeCache
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.eligibility.nonOnboardedEligibilityData
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.eligibility.toResponseOutcome
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.infrastructure.dto.LocationInfo
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.infrastructure.dto.UploadHashRequest
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.infrastructure.dto.UploadLocationResponse
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.infrastructure.exceptions.findLastCompletionException
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.infrastructure.security.PiiSanitizer
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.infrastructure.storage.resolveUploadHash
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.notifications.NotificationOrchestratorService
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.question.QuestionService
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.setup.OffenderSetupService
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.supervisionpackages.SupervisionPackageService
import uk.gov.justice.hmpps.kotlin.common.ErrorResponse
import java.time.Clock
import java.time.Duration
import java.time.LocalDate
import java.util.UUID
import java.util.concurrent.CompletableFuture
import kotlin.jvm.optionals.getOrNull

@RestController
@RequestMapping("/v2/offenders", produces = ["application/json"])
@Tag(name = "V2 Offenders", description = "V2 offender endpoints")
class OffenderResource(
  private val offenderRepository: OffenderRepository,
  private val offenderPhotoClient: OffenderPhotoClient,
  private val clock: Clock,
  private val checkinCreationService: CheckinCreationService,
  private val eventAuditService: EventAuditService,
  private val ndiliusApiClient: INdiliusApiClient,
  private val notificationService: NotificationOrchestratorService,
  private val checkinRepository: OffenderCheckinRepository,
  private val offenderSetupService: OffenderSetupService,
  private val offenderDeactivationService: OffenderDeactivationService,
  private val appEventPublisher: ApplicationEventPublisher,
  private val offenderPersistenceService: OffenderPersistenceService,
  private val offenderService: OffenderService,
  private val eligibilityEvaluationEngine: EligibilityEvaluationEngine,
  private val eligibilityChecker: EligibilityChecker,
  private val pilotPractitionerLookup: PilotPractitionerLookup,
  private val supervisionPackageService: SupervisionPackageService,
  private val questionService: QuestionService,
  private val transactionTemplate: TransactionTemplate,
  private val entityManager: EntityManager,
  private val upcomingCheckinService: UpcomingCheckinService,
  private val appConfig: AppConfig,
  private val practitionerReconciliationService: PractitionerReconciliationService,
  private val checkinContactDetailsService: CheckinContactDetailsService,
) {

  @PreAuthorize("hasRole('ROLE_ESUPERVISION__ESUPERVISION_UI')")
  @Operation(
    summary = "Get offender by CRN",
    description = "Returns offender registration details. Does not include PII by default.",
  )
  @ApiResponse(responseCode = "200", description = "Offender found")
  @ApiResponse(responseCode = "404", description = "Offender not found")
  @GetMapping("/crn/{crn}")
  fun getOffenderByCrn(
    @Parameter(description = "Case Reference Number", required = true) @PathVariable crn: String,
    @Parameter(description = "Include PII from NDdelius", required = false)
    @RequestParam(name = "include-personal-details", required = false, defaultValue = "false") includePersonalDetails: Boolean,
  ): ResponseEntity<OffenderSummaryDto> {
    val normalisedCrn = crn.trim().uppercase()
    val offender = offenderRepository.findByCrn(normalisedCrn).orElse(null)
    if (offender == null) {
      LOGGER.info("Offender not found for crn={}", crn)
      return ResponseEntity.notFound().build()
    }
    val contactDetails = if (includePersonalDetails) checkinContactDetailsService.getContactDetails(offender) else null

    val detailsMesage = if (!includePersonalDetails) {
      "skipped"
    } else if (contactDetails != null) {
      "fetched"
    } else {
      "not found"
    }
    LOGGER.info("Found offender by CRN: crn={}, status={}, contactDetails={}", normalisedCrn, offender.status, detailsMesage)
    return ResponseEntity.ok(offender.toSummaryDto(getOffenderPhotoUrl(offender), contactDetails))
  }

  @PreAuthorize("hasRole('ROLE_ESUPERVISION__ESUPERVISION_UI')")
  @Operation(
    summary = "Get personal details by CRN",
    description = """Returns personal details straight from NDelius, without requiring the person to
      already be registered for e-supervision. Used to look up details before starting setup.""",
  )
  @ApiResponse(responseCode = "200", description = "Personal details found")
  @ApiResponse(responseCode = "404", description = "CRN not found in NDelius")
  @GetMapping("/crn/{crn}/personal-details")
  fun getPersonalDetailsByCrn(
    @Parameter(description = "Case Reference Number", required = true) @PathVariable crn: String,
  ): ResponseEntity<PersonalDetailsSummary> {
    val normalisedCrn = crn.trim().uppercase()
    val contactDetails = ndiliusApiClient.getContactDetails(normalisedCrn)
    if (contactDetails == null) {
      LOGGER.info("Personal details not found for crn={}", normalisedCrn)
      return ResponseEntity.notFound().build()
    }

    return ResponseEntity.ok(
      PersonalDetailsSummary(
        crn = contactDetails.crn,
        name = contactDetails.name,
        dateOfBirth = contactDetails.dateOfBirth,
        mobile = contactDetails.mobile,
        email = contactDetails.email,
        events = contactDetails.events.takeIf { appConfig.esup2305DeliusEventSelection }.orEmpty(),
      ),
    )
  }

  /**
   * We need to run through all the rules knowing that we may be missing MANUAL data.
   * We use this to signal that situation when requested itemised rules.
   */
  private enum class EvalIssue { MANUAL_DATA_MISSING, NONE; }

  @PreAuthorize("hasRole('ROLE_ESUPERVISION__ESUPERVISION_UI')")
  @Operation(
    summary = "Check eligibility by CRN",
    description = """Evaluates the offender eligibility rule set against NDelius/Nomis for the given CRN,
      without requiring the person to already be registered for e-supervision. Used to pre-check
      eligibility before starting setup. When itemise=false, unavailable MANUAL data produces an UNKNOWN outcome.""",
  )
  @ApiResponse(responseCode = "200", description = "Eligibility evaluated, or UNKNOWN when itemise=false and MANUAL data is unavailable")
  @ApiResponse(responseCode = "503", description = "A required data source could not be fetched")
  @GetMapping("/crn/{crn}/eligibility")
  fun getEligibilityByCrn(
    @Parameter(description = "Case Reference Number", required = true) @PathVariable crn: String,
    @Parameter(description = "Should the response contain outcomes for all rules") itemise: Boolean = false,
  ): CompletableFuture<ResponseEntity<EligibilityCheckResponse>> {
    val normalisedCrn = crn.trim().uppercase()
    val ruleSet = eligibilityEvaluationEngine.activeRuleSet

    val contactDetails = ndiliusApiClient.getContactDetailsStrict(normalisedCrn)
      ?: return CompletableFuture.completedFuture(ResponseEntity.status(HttpStatus.NOT_FOUND).build())

    val offender = offenderRepository.findByCrn(normalisedCrn).getOrNull()

    // If clients wants only the YES/NO eligibility answer, we can't do it without missing data points;
    // the MANUAL data provider will throw
    val cacheData = mutableMapOf(
      "NDELIUS" to CompletableFuture.completedFuture(contactDetails.eligibilityData()),
      // The pilot practitioner is the one the person is allocated to in NDelius, if any
      "ESUP" to CompletableFuture.completedFuture(
        pilotPractitionerLookup.hasHadPilotCase(contactDetails.allocatedPractitionerUsername()).let { practitionerPilot ->
          offender?.eligibilityData(practitionerPilot) ?: nonOnboardedEligibilityData(practitionerPilot)
        },
      ),
    )

    if (!itemise) {
      return evaluateEligibility(normalisedCrn, ruleSet, cacheData, contactDetails.name)
    }

    val cache = eligibilityEvaluationEngine.newFetchCache(cacheData)
    return eligibilityEvaluationEngine.evaluate(normalisedCrn, ruleSet, cache)
      .thenCompose { evalResult -> CompletableFuture.completedFuture(Pair(evalResult, EvalIssue.NONE)) }
      .exceptionallyCompose { throwable ->
        handleMissingManualData(throwable) {
          val result = EligibilityResult(EligibilityCheckOutcome.INELIGIBLE, null, null, null)
          CompletableFuture.completedFuture(Pair(result, EvalIssue.MANUAL_DATA_MISSING))
        }
      }
      .thenCompose { result ->
        val (evalResult, evalIssue) = result

        // this endpoint does not expect the practitioner supplied data, but we also don't want to throw an error
        // during the rule evaluation, so pre-populate the cache with a stubbed map.
        // The client is mostly interested in the messages
        val answers = EligibilityAnswers(false, false, false)
        val stubEligibilityData = answers.eligibilityData().mapValues { "<missing>" }
        val itemiseCacheData = cache.entries.map { Pair(it.key, it.value) } + Pair("MANUAL", CompletableFuture.completedFuture<Map<String, Any?>>(stubEligibilityData))
        val itemiseCache = eligibilityEvaluationEngine.newFetchCache(itemiseCacheData.toMap())

        eligibilityEvaluationEngine.itemise(normalisedCrn, ruleSet, itemiseCache)
          .thenApply { report ->
            ResponseEntity.ok(
              EligibilityCheckResponse(
                outcome = if (evalIssue == EvalIssue.MANUAL_DATA_MISSING) EligibilityCheckResponseOutcome.UNKNOWN else evalResult.outcome.toResponseOutcome(),
                message = if (evalIssue == EvalIssue.MANUAL_DATA_MISSING) {
                  applyTemplate(MAY_BE_ELIGIBLE_MESSAGE, contactDetails.name)
                } else {
                  evalResult.dashboardMessage?.let { applyTemplate(it, contactDetails.name) }
                },
                allRules = report
                  .filter { (rule, _) -> rule.source != "MANUAL" }
                  .map { (rule, outcome) ->
                    EligibilityCheckResponse.RuleResult(
                      source = rule.source,
                      code = rule.code,
                      dataPoint = rule.dataPoint,
                      outcome = outcome,
                      message = when (outcome) {
                        EligibilityRuleOutcome.CONTINUE -> null
                        EligibilityRuleOutcome.ELIGIBLE -> null // we don't care about the message here
                        // we need to extract the right message from the rule
                        EligibilityRuleOutcome.NOT_ELIGIBLE -> rule.ineligibilityMessage?.let { applyTemplate(it, contactDetails.name) }
                      },
                    )
                  },
              ),
            )
          }
      }
  }

  @PreAuthorize("hasRole('ROLE_ESUPERVISION__ESUPERVISION_UI')")
  @Operation(
    summary = "Check eligibility by CRN, with the practitioner's answers",
    description = """Evaluates the active eligibility rule set (`app.offender-eligibility.rule-set`) for the
      given CRN, using NDelius, Tier, Supervision Packages and e-supervision data, plus the practitioner's
      answers when supplied. Does not require the person to already be registered for e-supervision.

      Without `eligibilityAnswers`, rules are evaluated in order until the first one that needs an answer;
      a person not ruled out by then is UNKNOWN, so the UI can rule some people out before asking anything.
      Rules after the first answer-based rule (e.g. Tier C) are only evaluated once answers are supplied.
      With them, the outcome is ELIGIBLE or INELIGIBLE.
      `ruleCode` is the rule that decided the outcome, and `message` is that rule's reason; null when
      every rule passed or the outcome is UNKNOWN.""",
  )
  @ApiResponse(responseCode = "200", description = "Eligibility evaluated")
  @ApiResponse(responseCode = "400", description = "Invalid request", content = [Content()])
  @ApiResponse(responseCode = "404", description = "CRN not found in NDelius", content = [Content()])
  @ApiResponse(
    responseCode = "503",
    description = "A required data source could not be fetched",
    content = [Content(mediaType = "application/json", schema = Schema(implementation = ErrorResponse::class))],
  )
  @PostMapping("/crn/{crn}/eligibility")
  fun checkEligibilityByCrn(
    @Parameter(description = "Case Reference Number", required = true) @PathVariable crn: String,
    @RequestBody @Valid request: EligibilityCheckRequest,
    binding: BindingResult,
  ): CompletableFuture<ResponseEntity<EligibilityCheckResponse>> {
    if (binding.hasErrors()) {
      throw intoResponseStatusException(binding)
    }
    val normalisedCrn = crn.trim().uppercase()

    val contactDetails = ndiliusApiClient.getContactDetailsStrict(normalisedCrn)
      ?: return CompletableFuture.completedFuture(ResponseEntity.status(HttpStatus.NOT_FOUND).build())
    val offender = offenderRepository.findByCrn(normalisedCrn).getOrNull()
    // The allocated practitioner in NDelius, whoever is asking: request.practitionerId is ignored
    val practitionerPilot = pilotPractitionerLookup.hasHadPilotCase(contactDetails.allocatedPractitionerUsername())

    val cacheData = mutableMapOf(
      "NDELIUS" to CompletableFuture.completedFuture(contactDetails.eligibilityData()),
      "ESUP" to CompletableFuture.completedFuture(offender?.eligibilityData(practitionerPilot) ?: nonOnboardedEligibilityData(practitionerPilot)),
    )
    request.eligibilityAnswers?.let { cacheData["MANUAL"] = CompletableFuture.completedFuture(it.eligibilityData()) }

    return evaluateEligibility(normalisedCrn, eligibilityEvaluationEngine.activeRuleSet, cacheData, contactDetails.name)
  }

  /**
   * Evaluates [ruleSet] to a single outcome. Missing MANUAL data - no practitioner answers - is
   * UNKNOWN rather than an error, since the person may still be eligible once they're given.
   */
  private fun evaluateEligibility(
    crn: String,
    ruleSet: String,
    cacheData: EligibilityEvaluationEngine.Cache,
    name: Name,
  ): CompletableFuture<ResponseEntity<EligibilityCheckResponse>> = eligibilityEvaluationEngine
    .evaluate(crn, ruleSet, eligibilityEvaluationEngine.newFetchCache(cacheData))
    .thenApply { result ->
      ResponseEntity.ok(
        EligibilityCheckResponse(
          outcome = result.outcome.toResponseOutcome(),
          message = result.dashboardMessage?.let { applyTemplate(it, name) },
          ruleCode = result.triggeredRuleCode,
        ),
      )
    }
    .exceptionallyCompose { throwable ->
      handleMissingManualData(throwable) {
        CompletableFuture.completedFuture(
          ResponseEntity.ok(
            EligibilityCheckResponse(
              outcome = EligibilityCheckResponseOutcome.UNKNOWN,
              message = applyTemplate(MAY_BE_ELIGIBLE_MESSAGE, name),
            ),
          ),
        )
      }
    }

  /** Runs [body] when [throwable] is missing MANUAL data (no practitioner answers); otherwise propagates it. */
  private fun <R> handleMissingManualData(throwable: Throwable, body: () -> CompletableFuture<R>): CompletableFuture<R> {
    val cause = findLastCompletionException(throwable)
    if (cause is EligibilityDataUnavailableException && cause.source == "MANUAL") {
      return body()
    }
    return CompletableFuture.failedFuture(throwable)
  }

  @PreAuthorize("hasRole('ROLE_ESUPERVISION__ESUPERVISION_UI')")
  @Operation(
    summary = "Get probation practitioner by CRN",
    description = """Returns the allocated probation practitioner straight from NDelius, without requiring
      the person to already be registered for e-supervision. Used to look up details before starting setup.""",
  )
  @ApiResponse(responseCode = "200", description = "Practitioner found")
  @ApiResponse(responseCode = "404", description = "CRN not found in NDelius, or no practitioner allocated")
  @GetMapping("/crn/{crn}/practitioner-details")
  fun getPractitionerDetailsByCrn(
    @Parameter(description = "Case Reference Number", required = true) @PathVariable crn: String,
  ): ResponseEntity<PractitionerSummary> {
    val normalisedCrn = crn.trim().uppercase()
    val practitioner = ndiliusApiClient.getContactDetails(normalisedCrn)?.practitioner
    if (practitioner == null) {
      LOGGER.info("Practitioner not found for crn={}", normalisedCrn)
      return ResponseEntity.notFound().build()
    }

    return ResponseEntity.ok(practitioner.toSummary())
  }

  @PreAuthorize("hasRole('ROLE_ESUPERVISION__ESUPERVISION_UI')")
  @Operation(
    summary = "Get some of a person's supervision package details by CRN",
    description = """Returns details about the person's supervision package from the Supervision Packages API -
      If package is `SPA` to `SPG` then 'onSupervisionPackage' is true. No package, `SPNA` not applicable, `SPNK` not yet known and `SPX` supervised
      on another sentence are all false.
      If phase code is 'FTHRD' then 'inFinalThird' is true.
      If phase code is 'INIT' then 'inEarlyEngagement' is true.
      If any sentence's custody status is `C` recalled, and the person is not unlawfully at large on it,
      then 'recalled' is true.
      Does not require the person to already be registered for e-supervision.

      A CRN Supervision Packages does not know is a 404 rather than false, so callers can tell an
      invalid CRN apart from a person who is not on a package.""",
  )
  @ApiResponse(responseCode = "200", description = "Supervision package status returned")
  // Without an explicit content, springdoc gives every response the method's return schema, so the
  // errors would advertise a SupervisionPackageStatus body they never return.
  @ApiResponse(responseCode = "404", description = "CRN not known to Supervision Packages", content = [Content()])
  @ApiResponse(
    responseCode = "503",
    description = "Supervision Packages could not be asked; the status is unknown, not false",
    content = [Content(mediaType = "application/json", schema = Schema(implementation = ErrorResponse::class))],
  )
  @GetMapping("/crn/{crn}/supervision-package")
  fun getSupervisionPackageStatusByCrn(
    @Parameter(description = "Case Reference Number", required = true) @PathVariable crn: String,
  ): ResponseEntity<SupervisionPackageStatus> {
    val normalisedCrn = crn.trim().uppercase()
    val supervisionPackageStatus = supervisionPackageService.getSupervisionPackageDetails(normalisedCrn)
    // The client has already logged the unknown CRN.
    if (supervisionPackageStatus == null) return ResponseEntity.notFound().build()

    LOGGER.info("Retrieved supervision package status for crn={}, supervisionPackageStatus={}", normalisedCrn, supervisionPackageStatus)
    return ResponseEntity.ok(supervisionPackageStatus)
  }

  @PreAuthorize("hasRole('ROLE_ESUPERVISION__ESUPERVISION_UI')")
  @Operation(
    summary = "Update contact details by CRN",
    description = """Updates a person's mobile number and/or email address.
      Forwards the request to esupervision-and-delius's PUT /case/{crn}/contact-details endpoint (PI-4356).
      Does not require the person to already be registered for e-supervision.""",
  )
  @ApiResponse(responseCode = "200", description = "Contact details updated")
  @ApiResponse(responseCode = "204", description = "No update required")
  @ApiResponse(responseCode = "400", description = "Invalid input")
  @ApiResponse(responseCode = "404", description = "CRN not found in NDelius")
  @PutMapping("/crn/{crn}/contact-details")
  fun updateContactDetails(
    @Parameter(description = "Case Reference Number", required = true) @PathVariable crn: String,
    @RequestBody @Valid request: ContactDetailsUpdateRequest,
    binding: BindingResult,
  ): ResponseEntity<ContactDetailsUpdateResponse> {
    if (binding.hasErrors()) {
      throw intoResponseStatusException(binding)
    }

    val normalisedCrn = crn.trim().uppercase()

    if (request.mobile == null && request.email == null) {
      return ResponseEntity.noContent().build()
    }

    val updated = ndiliusApiClient.updateContactDetails(normalisedCrn, request)

    LOGGER.info("Updated contact details for CRN: {} requested by practitioner: {}", normalisedCrn, request.practitionerId)
    return ResponseEntity.ok(updated)
  }

  @PreAuthorize("hasRole('ROLE_ESUPERVISION__ESUPERVISION_UI')")
  @Operation(
    summary = "Get offender header by CRN",
    description = "Returns offender header details aggregated from NDelius, the Tier API and ARNS. " +
      "Returns 404 only when the CRN is unknown to NDelius. Any other lookup failure degrades the " +
      "response rather than failing it: the affected field is null and `errors` lists the field and why.",
  )
  @ApiResponse(responseCode = "200", description = "Header returned; NDelius did not report the CRN as unknown. Check `errors` for fields that could not be populated")
  @ApiResponse(responseCode = "404", description = "Offender not found in NDelius")
  @GetMapping("/header/{crn}")
  fun getOffenderHeaderByCrn(
    @Parameter(description = "Case Reference Number", required = true) @PathVariable crn: String,
  ): ResponseEntity<OffenderHeaderDetails> {
    val normalisedCrn = crn.trim().uppercase()
    val headerDetails = offenderService.getHeaderDetails(normalisedCrn)

    if (headerDetails.errors.isEmpty()) {
      LOGGER.info("Retrieved header details for offender by CRN: crn={}", normalisedCrn)
    } else {
      LOGGER.warn("Retrieved partial header details for offender by CRN: crn={} missing={}", normalisedCrn, headerDetails.errors)
    }
    return ResponseEntity.ok(headerDetails)
  }

  @PreAuthorize("hasRole('ROLE_ESUPERVISION__ESUPERVISION_UI')")
  @GetMapping("/{uuid}/proxy/photo")
  @Operation(
    summary = "Get photo proxy URL",
    description = "Returns presigned S3 URL for viewing offender's setup photo",
  )
  @ApiResponse(responseCode = "200", description = "Photo URL")
  @ApiResponse(responseCode = "404", description = "Offender or photo not found")
  fun getPhotoProxyUrl(
    @Parameter(description = "Offender UUID", required = true) @PathVariable uuid: UUID,
  ): ResponseEntity<Map<String, String>> {
    val offender = offenderRepository.findByUuid(uuid).orElse(null)
    if (offender == null) {
      LOGGER.info("Photo proxy request failed: offender not found for uuid={}", uuid)
      return ResponseEntity.notFound().build()
    }

    val photoUrl = getOffenderPhotoUrl(offender)
    if (photoUrl == null) {
      LOGGER.info("Photo proxy request failed: offender uuid={} status={}", uuid, offender.status)
      return ResponseEntity.notFound().build()
    }

    LOGGER.debug("Returning photo proxy URL for offender uuid={}", uuid)
    return ResponseEntity.ok(mapOf("url" to photoUrl))
  }

  @PreAuthorize("hasRole('ROLE_ESUPERVISION__ESUPERVISION_UI')")
  @Operation(
    summary = "Get photo upload location for offender",
    description = """Request a presigned S3 URL for uploading/updating the offender's reference photo.
      The returned URL expires after 5 minutes.
      Only VERIFIED offenders can have their photo updated.
      To upload the image, client must use PUT method with the specified content-type.""",
  )
  @ApiResponse(responseCode = "200", description = "Upload URL generated")
  @ApiResponse(responseCode = "400", description = "Invalid content type or offender not VERIFIED")
  @ApiResponse(responseCode = "404", description = "Offender not found")
  @PostMapping("/{uuid}/upload_location")
  fun getPhotoUploadLocation(
    @Parameter(description = "Offender UUID", required = true) @PathVariable uuid: UUID,
    @Parameter(description = "Content type of the image", required = true)
    @RequestParam(name = "content-type") contentType: String,
    @RequestBody(required = false) hashRequest: UploadHashRequest?,
  ): ResponseEntity<UploadLocationResponse> {
    val supportedContentTypes = setOf("image/jpeg", "image/jpg", "image/png")

    if (!supportedContentTypes.contains(contentType)) {
      return ResponseEntity.badRequest().body(
        UploadLocationResponse(
          locationInfo = null,
          errorMessage = "Supported content types: $supportedContentTypes",
        ),
      )
    }

    val offender = offenderRepository.findByUuid(uuid).orElse(null)
    if (offender == null) {
      LOGGER.warn("Upload location request failed: offender not found for uuid={}", uuid)
      return ResponseEntity.notFound().build()
    }

    if (offender.status != OffenderStatus.VERIFIED) {
      return ResponseEntity.badRequest().body(
        UploadLocationResponse(
          locationInfo = null,
          errorMessage = "Cannot update photo for offender with status ${offender.status}. Only VERIFIED offenders can have their photo updated.",
        ),
      )
    }

    val hash = resolveUploadHash(
      sha256Base64 = hashRequest?.sha256,
      slot = "offender-photo",
    )

    val duration = Duration.ofMinutes(5)
    val presigned = offenderPhotoClient.presignUpload(offender.uuid, contentType, duration, hash)

    LOGGER.info("Generated photo upload URL for offender uuid={}, crn={}", uuid, offender.crn)

    return ResponseEntity.ok(
      UploadLocationResponse(
        locationInfo = LocationInfo(
          url = presigned.url,
          contentType = contentType,
          duration = duration.toString(),
          requiredHeaders = presigned.requiredHeaders.takeIf { it.isNotEmpty() },
        ),
      ),
    )
  }

  @PreAuthorize("hasRole('ROLE_ESUPERVISION__ESUPERVISION_UI')")
  @Operation(
    summary = "Deactivate offender",
    description = """Deactivates a VERIFIED offender, changing their status to INACTIVE.
      This prevents further check-ins from being created or submitted.
      Only VERIFIED offenders can be deactivated.""",
  )
  @ApiResponse(responseCode = "200", description = "Offender deactivated")
  @ApiResponse(responseCode = "400", description = "Offender not in VERIFIED status")
  @ApiResponse(responseCode = "404", description = "Offender not found")
  @PostMapping("/{uuid}/deactivate")
  fun deactivateOffender(
    @Parameter(description = "Offender UUID", required = true) @PathVariable uuid: UUID,
    @Valid @RequestBody request: DeactivateOffenderRequest,
  ): ResponseEntity<OffenderSummaryDto> {
    val offender = offenderRepository.findByUuid(uuid).orElse(null)
      ?: throw ResponseStatusException(HttpStatus.NOT_FOUND, "Offender not found: $uuid")

    if (offender.status != OffenderStatus.VERIFIED) {
      throw ResponseStatusException(
        HttpStatus.BAD_REQUEST,
        "Cannot deactivate offender with status ${offender.status}. Only VERIFIED offenders can be deactivated.",
      )
    }

    val contactDetails = getContactDetails(offender)
    val deactivated = offenderDeactivationService.deactivateOffender(
      offender,
      reason = request.reason,
      practitionerMessageFragment = null, // notification not sent when deactivation requested by practitioner
      contactDetails = contactDetails,
      sensitive = request.sensitive,
    )
    if (!deactivated) {
      throw ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT, "Offender deactivation failed - record could not be updated")
    }
    // deactivation committed in its own transaction; refresh needs one, but not one held across the Delius call
    transactionTemplate.executeWithoutResult { entityManager.refresh(offender) }

    LOGGER.info(
      "Deactivated offender: uuid={}, crn={}, requestedBy={}, reason={}, sensitive={}",
      uuid,
      offender.crn,
      request.requestedBy,
      request.reason,
      request.sensitive,
    )

    return ResponseEntity.ok(offender.toSummaryDto(getOffenderPhotoUrl(offender)))
  }

  private fun getContactDetails(offender: Offender): ContactDetails {
    val contactDetails = try {
      ndiliusApiClient.getContactDetails(offender.crn)
        ?: throw Exception("NDelius returned null contact details")
    } catch (e: Exception) {
      LOGGER.error("Failed to fetch contact details from NDelius for CRN: ${offender.crn}", e)
      throw ResponseStatusException(
        HttpStatus.BAD_REQUEST,
        "Could not verify contact details in NDelius for ${offender.crn}.",
      )
    }
    practitionerReconciliationService.reconcile(offender, contactDetails)
    return contactDetails
  }

  @PreAuthorize("hasRole('ROLE_ESUPERVISION__ESUPERVISION_UI')")
  @Operation(
    summary = "Reactivate offender",
    description = """Reactivates an INACTIVE offender, changing their status back to VERIFIED.
      This allows check ins to be created and submitted again.
      Only INACTIVE offenders can be reactivated.
      This endpoint performs the following actions:
      1. Updates the offender's status to VERIFIED.
      2. Selects the active NDelius event and optionally updates the check in schedule (frequency and start date) and contact preferences.
         The start date is optional for AD_HOC check-ins and required for SCHEDULED check-ins.
      3. Sends a registration notification to the offender
      4. Automatically creates a check in record for the 'firstCheckin' date. 
         - If a check in  for that date already exists, it will skip creation to prevent duplicates.
         - If the date is in the future, the record is created in a 'CREATED' state for the background job to process later.""",
  )
  @ApiResponse(responseCode = "200", description = "Offender reactivated")
  @ApiResponse(responseCode = "400", description = "Offender not in INACTIVE status")
  @ApiResponse(responseCode = "404", description = "Offender not found")
  @PostMapping("/{uuid}/reactivate")
  fun reactivateOffender(
    @Parameter(description = "Offender UUID", required = true) @PathVariable uuid: UUID,
    @Valid @RequestBody request: ReactivateOffenderRequest,
  ): ResponseEntity<OffenderSummaryDto> {
    val offender = offenderRepository.findByUuid(uuid).orElse(null)
      ?: throw ResponseStatusException(HttpStatus.NOT_FOUND, "Offender not found: $uuid")

    if (offender.status != OffenderStatus.INACTIVE) {
      throw ResponseStatusException(HttpStatus.BAD_REQUEST, "Only INACTIVE offenders can be reactivated.")
    }

    val contactDetails = getContactDetails(offender)

    // Don't reactivate a POP who is no longer eligible for online check-ins (in reset, or no active
    // events). Otherwise reactivation would send a check-in invite that the daily job then undoes.
    // The pilot practitioner is the one allocated in NDelius, as at setup and in the nightly sync, so
    // they agree; the person restarting check ins may be someone else. No allocated username, no pilot.
    val cache = makeCache(offender, contactDetails, request.eligibilityAnswers, pilotPractitionerLookup.hasHadPilotCase(contactDetails.allocatedPractitionerUsername()))
    val outcome = eligibilityChecker.check(offender, contactDetails.name, cache)
    if (outcome.outcome == EligibilityCheckOutcome.INELIGIBLE) {
      throw ResponseStatusException(
        HttpStatus.UNPROCESSABLE_CONTENT,
        "Cannot reactivate ${offender.crn}: ${outcome.dashboardMessage ?: "ineligible for online check-ins."}",
      )
    }

    val eventSelectionEnabled = appConfig.esup2305DeliusEventSelection
    val selectedEventNumber = try {
      reactivationEventNumber(offender.currentEvent, request.currentEvent, contactDetails, eventSelectionEnabled)
    } catch (e: IllegalArgumentException) {
      throw ResponseStatusException(HttpStatus.BAD_REQUEST, e.message, e)
    } catch (e: IllegalStateException) {
      throw ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT, e.message, e)
    }

    val requestedPreference = request.contactPreference?.contactPreference ?: offender.contactPreference

    when (requestedPreference) {
      ContactPreference.PHONE -> {
        if (contactDetails.mobile.isNullOrBlank()) {
          throw ResponseStatusException(HttpStatus.BAD_REQUEST, "Cannot reactivate: ${offender.crn} does not have a mobile number in NDelius.")
        }
      }
      ContactPreference.EMAIL -> {
        if (contactDetails.email.isNullOrBlank()) {
          throw ResponseStatusException(HttpStatus.BAD_REQUEST, "Cannot reactivate: ${offender.crn} does not have an email address in NDelius.")
        }
      }
    }

    request.checkinSchedule?.let { schedule ->
      validate(schedule, offender.mode)
      val mode = schedule.mode ?: offender.mode
      offender.mode = mode
      validateFirstCheckin(mode, schedule.firstCheckin)
      offender.firstCheckin = schedule.firstCheckin
      offender.checkinInterval = schedule.checkinInterval?.duration
    }
    request.contactPreference?.let { pref ->
      offender.contactPreference = pref.contactPreference
    }

    val partialEvent = PartialOffenderReactivatedEvent(
      offenderId = offender.id,
      offender = offender.dto(contactDetails).copy(currentEvent = if (eventSelectionEnabled) selectedEventNumber else offender.currentEvent),
      currentEvent = selectedEventNumber,
      reason = request.reason,
    )
    offender.updatedAt = clock.instant()
    val event = offenderPersistenceService.offenderReactivation(offender.id, partialEvent)
    if (event != null && event.offender.status == OffenderStatus.VERIFIED) {
      val savedOffender = event.offender
      val today = clock.today()
      // only create a check in if the first check in date is set to today, otherwise cron job will handle creation
      val firstCheckin = savedOffender.firstCheckin
      if (firstCheckin == today) {
        val checkinExists = checkinRepository.findAllByOffenderIdAndDueDate(offender.id, today)
          .any { it.status == CheckinStatus.CREATED }

        if (!checkinExists) {
          checkinCreationService.createCheckin(
            offenderUuid = savedOffender.uuid,
            dueDate = today,
            createdBy = request.requestedBy,
          )
        } else {
          LOGGER.info("Check-in already exists for CRN ${savedOffender.crn}. Skipping creation.")
        }
      }
      upcomingCheckinService.scheduleNext(offender.id, activeEventNumber(offender, contactDetails, appConfig.esup2305DeliusEventSelection))
    } else {
      LOGGER.info("Offender reactivation failed: could not create setup recrod for CRN={}", offender.crn)
      throw ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT, "Could not reactivate offender")
    }

    LOGGER.info(
      "Reactivation: offender(uuid={}, crn={}, status={}), requestedBy={}, reason={}",
      uuid,
      offender.crn,
      offender.status,
      request.requestedBy,
      request.reason,
    )

    return ResponseEntity.ok(offender.toSummaryDto(getOffenderPhotoUrl(offender), contactDetails))
  }

  @PreAuthorize("hasRole('ROLE_ESUPERVISION__ESUPERVISION_UI')")
  @Operation(
    summary = "Update offender details",
    description = """Updates offender details. All fields need to be set to their desired value 
        (as in, no partial updates are allowed)

When updating the check-in schedule, the `mode` option determines whether the check-in interval is required. 
E.g., SCHEDULED requires a check-in interval, while AD_HOC does not.

Updating the check-in schedule settings may trigger a notification if the new first check in date
is *today*. Changes to the next check-in date or frequency notify the person on probation using
their preferred contact method.""",
  )
  @ApiResponse(responseCode = "200", description = "Offender details updated")
  @ApiResponse(responseCode = "204", description = "No update required")
  @ApiResponse(responseCode = "400", description = "Can't complete operation due to offender status or invalid input")
  @ApiResponse(responseCode = "404", description = "Offender not found")
  @PostMapping("/{uuid}/update_details")
  fun updateDetails(
    @Parameter(description = "Offender UUID", required = true) @PathVariable uuid: UUID,
    @Valid @RequestBody request: OffenderDetailsUpdateRequest,
  ): ResponseEntity<OffenderSummaryDto> {
    val offenderInfo = offenderRepository.findUpdateInfoByUuid(uuid).orElse(null)
      ?: throw ResponseStatusException(HttpStatus.NOT_FOUND, "Offender not found: $uuid")

    if (offenderInfo.status == OffenderStatus.INACTIVE) {
      throw ResponseStatusException(
        HttpStatus.BAD_REQUEST,
        "Cannot update offender with status ${offenderInfo.status}. Only offenders with status INITIAL | VERIFIED can be updated.",
      )
    }

    if (request.currentEvent != null && !appConfig.esup2305DeliusEventSelection) {
      throw ResponseStatusException(HttpStatus.BAD_REQUEST, "Delius event selection is not enabled")
    }
    val selectedEventDetails = if (request.currentEvent != null) {
      val contactDetails = ndiliusApiClient.getContactDetailsStrict(offenderInfo.crn)
      if (contactDetails?.events?.none { it.number == request.currentEvent } != false) {
        throw ResponseStatusException(
          HttpStatus.BAD_REQUEST,
          "Selected event ${request.currentEvent} is not active for offender ${offenderInfo.crn}",
        )
      }
      contactDetails
    } else {
      null
    }

    val updateResult = transactionTemplate.execute<UpdatedOffenderDetails?> {
      val offender = offenderRepository.findByIdForUpdate(offenderInfo.id).orElse(null)
        ?: throw ResponseStatusException(HttpStatus.NOT_FOUND, "Offender not found: $uuid")
      entityManager.refresh(offender)
      practitionerReconciliationService.reconcile(offender, selectedEventDetails)
      if (offender.status == OffenderStatus.INACTIVE) {
        throw ResponseStatusException(
          HttpStatus.BAD_REQUEST,
          "Cannot update offender with status ${offender.status}. Only offenders with status INITIAL | VERIFIED can be updated.",
        )
      }

      val offenderBefore = offender.toSummaryDto()
      val cancelledAdHocBooking = request.checkinSchedule != null && hasCancelledAdHocBooking(offender)
      val now = clock.instant()
      var changed = false
      request.checkinSchedule?.let { schedule ->
        val mode = schedule.mode ?: offender.mode
        validate(schedule, offender.mode)
        offender.mode = mode
        validateFirstCheckin(mode, schedule.firstCheckin)
        offender.firstCheckin = schedule.firstCheckin
        offender.checkinInterval = schedule.checkinInterval?.duration
        // Releases dates the practitioner cancelled, so this can rebook them.
        offender.scheduleUpdatedAt = now
        changed = true
      }

      request.contactPreference?.let { preferenceUpdate ->
        if (offender.contactPreference != preferenceUpdate.contactPreference) {
          offender.contactPreference = preferenceUpdate.contactPreference
          changed = true
        }
      }

      if (request.currentEvent != null && offender.currentEvent != request.currentEvent) {
        offender.currentEvent = request.currentEvent
        changed = true
      }

      if (!changed) return@execute null

      offender.updatedAt = now
      val saved = offenderRepository.save(offender)
      // Stopping check-ins cancels today's row but leaves it in the database, so only open or
      // completed check-ins occupy today.
      val today = clock.today()
      val todaysCheckins = checkinRepository.findAllByOffenderAndDueDate(saved, today)
      val todayIsOccupied = todaysCheckins.any { it.status in CHECKIN_STATUSES_OCCUPYING_DATE }
      val todayUnavailable = todaysCheckins.any { it.holdsDate() } &&
        todaysCheckins.none { it.status == CheckinStatus.CREATED }
      val notificationDate = if (request.checkinSchedule != null &&
        saved.mode == CheckinMode.SCHEDULED &&
        saved.firstCheckin == today &&
        todayUnavailable
      ) {
        nextCheckinDate(saved, today, checkinRepository.findAllByOffenderAndDueDateGreaterThanEqual(saved, today))
      } else {
        saved.firstCheckin
      }
      UpdatedOffenderDetails(offenderBefore, saved, saved.toSummaryDto(), saved.dto(), todayIsOccupied, todayUnavailable, notificationDate, cancelledAdHocBooking)
    }

    val result = updateResult ?: return ResponseEntity.noContent().build()
    val offenderAfter = result.offenderAfter
    LOGGER.info("Update offender details, CRN={}, updates: schedule={}, contact prefs?={}", offenderInfo.crn, request.checkinSchedule ?: "No update", request.contactPreference ?: "No update")
    // An INITIAL offender's setup isn't complete: completing it creates today's check-in.
    val createdToday = if (request.checkinSchedule != null &&
      offenderAfter.status == OffenderStatus.VERIFIED &&
      (
        newFirstCheckinDateIsToday(result.offenderBefore, offenderAfter, clock.today()) ||
          (result.cancelledAdHocBooking && offenderAfter.firstCheckin == clock.today())
        )
    ) {
      val created = !result.todayIsOccupied &&
        checkinCreationService.createCheckin(
          offenderAfter.uuid,
          requireNotNull(offenderAfter.firstCheckin) { "Cannot create a check-in without a first check-in date" },
          request.checkinSchedule.requestedBy,
        ) != null
      LOGGER.debug("{} check-in for offender {}", if (created) "created" else "skipped", offenderAfter.uuid)
      created
    } else {
      false
    }
    if (request.checkinSchedule != null) {
      try {
        upcomingCheckinService.scheduleNext(offenderInfo.id)
      } catch (e: Exception) {
        LOGGER.error(
          "Failed to schedule the next check-in for offender {}: {}",
          offenderInfo.crn,
          PiiSanitizer.sanitizeException(e, offenderInfo.crn, offenderAfter.uuid),
        )
      }

      if (offenderAfter.status == OffenderStatus.VERIFIED) {
        val dateChanged = result.offenderBefore.firstCheckin != offenderAfter.firstCheckin
        val frequencyChanged =
          result.offenderBefore.mode != offenderAfter.mode ||
            result.offenderBefore.checkinInterval != offenderAfter.checkinInterval

        if (dateChanged && !frequencyChanged && offenderAfter.mode == CheckinMode.AD_HOC && offenderAfter.firstCheckin == null) {
          LOGGER.debug("No date-change notification for offender {}: ad hoc check-in date cleared", offenderInfo.crn)
        } else if (frequencyChanged || ((dateChanged || result.cancelledAdHocBooking) && !createdToday && offenderAfter.firstCheckin != null)) {
          val contactDetails = selectedEventDetails ?: contactDetailsForScheduleNotification(result.offender)
          if (contactDetails != null) {
            if (frequencyChanged || offenderAfter.mode != CheckinMode.AD_HOC) {
              val notificationDate = if (createdToday) offenderAfter.firstCheckin else result.notificationDate
              notificationService.sendCheckinScheduleChangedNotification(offenderInfo.id, result.notificationOffender, frequencyChanged, contactDetails, notificationDate)
            }
            val adHocDate = offenderAfter.firstCheckin
            if (!createdToday && offenderAfter.mode == CheckinMode.AD_HOC && adHocDate != null) {
              if (adHocDate == clock.today() && result.todayUnavailable) {
                LOGGER.warn("Skipping ad hoc scheduling notification for offender {}: today's check-in date is unavailable", offenderInfo.crn)
              } else if (!frequencyChanged && !result.cancelledAdHocBooking && result.offenderBefore.firstCheckin?.let { !it.isBefore(clock.today()) } == true) {
                notificationService.sendCheckinScheduleChangedNotification(offenderInfo.id, result.notificationOffender, false, contactDetails, adHocDate)
              } else {
                notificationService.sendAdHocCheckinScheduledNotification(offenderInfo.id, result.notificationOffender, contactDetails, adHocDate)
              }
            }
          }
        }
      }
    }
    return ResponseEntity.ok(offenderAfter)
  }

  private fun contactDetailsForScheduleNotification(offender: Offender): ContactDetails? {
    val contactDetails = try {
      ndiliusApiClient.getContactDetailsStrict(offender.crn)
    } catch (e: Exception) {
      LOGGER.warn(
        "Failed to fetch contact details to send check-in schedule change notification for offender {}: {}",
        offender.crn,
        PiiSanitizer.sanitizeException(e, offender.crn, offender.uuid),
      )
      return null
    }
    if (contactDetails == null) {
      LOGGER.warn("Skipping check-in schedule change notification for offender {}: contact details not found", offender.crn)
    }
    return contactDetails
  }

  private fun hasCancelledAdHocBooking(offender: Offender): Boolean {
    val date = offender.firstCheckin
    return offender.mode == CheckinMode.AD_HOC &&
      date != null &&
      !date.isBefore(clock.today()) &&
      checkinRepository.findAllByOffenderAndDueDate(offender, date).any { it.holdsCancelledDate() }
  }

  @PreAuthorize("hasRole('ROLE_ESUPERVISION__ESUPERVISION_UI')")
  @Operation(
    summary = "Schedule an ad hoc check-in",
    description = "Schedules an ad hoc check-in and optionally assigns custom questions to it.",
  )
  @ApiResponse(responseCode = "200", description = "Ad hoc check-in scheduled")
  @ApiResponse(responseCode = "400", description = "Offender is not configured for ad hoc check-ins or the date is invalid")
  @ApiResponse(responseCode = "422", description = "The schedule conflicts with an existing check-in, contact details are unavailable, or custom questions cannot be assigned")
  @ApiResponse(responseCode = "404", description = "Offender not found")
  @PostMapping("/crn/{crn}/schedule-ad-hoc-check-in")
  fun scheduleAdHocCheckin(
    @Parameter(description = "Case Reference Number", required = true) @PathVariable crn: String,
    @Valid @RequestBody request: ScheduleAdHocCheckinRequest,
  ): ResponseEntity<OffenderSummaryDto> {
    val normalisedCrn = crn.trim().uppercase()
    val offender = offenderRepository.findByCrn(normalisedCrn).orElse(null)
      ?: throw ResponseStatusException(HttpStatus.NOT_FOUND, "Offender not found for CRN: $normalisedCrn")
    validateAdHocSchedule(offender, request.firstCheckin)

    val contactDetails = checkinContactDetailsService.getContactDetailsStrict(offender)
      ?: throw ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "Failed to fetch contact details for CRN=${offender.crn}")
    validateSameDayCheckinEligibility(offender, contactDetails)

    val today = clock.today()
    val checkinsBeforeUpdate = if (request.firstCheckin == today) {
      checkinRepository.findAllByOffenderAndDueDate(offender, today)
        .filter { it.status in CHECKIN_STATUSES_OCCUPYING_DATE }
    } else {
      emptyList()
    }
    if (request.questions != null && checkinsBeforeUpdate.isNotEmpty()) {
      throw ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT, "Questions must be assigned before the check-in due date")
    }

    val offenderId = offender.id
    val previousBooking = requireNotNull(
      transactionTemplate.execute {
        val lockedOffender = offenderRepository.findByIdForUpdate(offenderId).orElseThrow {
          ResponseStatusException(HttpStatus.NOT_FOUND, "Offender not found for CRN: $normalisedCrn")
        }
        entityManager.refresh(lockedOffender)
        validateAdHocSchedule(lockedOffender, request.firstCheckin)
        val previousDate = lockedOffender.firstCheckin
        val cancelled = hasCancelledAdHocBooking(lockedOffender)
        val updated = offenderRepository.maybeUpdate(offenderId, request.firstCheckin, today, clock.instant()) > 0
        if (updated) {
          entityManager.refresh(lockedOffender)
          if (request.firstCheckin == today) {
            request.questions?.let { questionService.assignCustomQuestions(lockedOffender.crn, it) }
            checkinCreationService.createCheckinForOffender(lockedOffender, today, request.requestedBy, contactDetails)
          } else {
            request.questions?.let { questionService.assignCustomQuestions(lockedOffender.crn, it) }
          }
        } else {
          throw ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "Check-in schedule cannot be updated: possibly too late to assign questions")
        }
        PreviousAdHocBooking(lockedOffender, lockedOffender.dto(), previousDate, cancelled)
      },
    ) { "Ad hoc check-in scheduling transaction returned no result" }
    val updatedOffender = previousBooking.offender
    upcomingCheckinService.scheduleNext(offenderId, activeEventNumber(updatedOffender, contactDetails, appConfig.esup2305DeliusEventSelection))

    val shouldNotifyScheduledDate = previousBooking.date != request.firstCheckin || previousBooking.cancelled
    if (shouldNotifyScheduledDate) {
      if (!previousBooking.cancelled && previousBooking.date?.let { !it.isBefore(today) } == true) {
        notificationService.sendCheckinScheduleChangedNotification(offenderId, previousBooking.notificationOffender, false, contactDetails, request.firstCheckin)
      } else {
        notificationService.sendAdHocCheckinScheduledNotification(offenderId, previousBooking.notificationOffender, contactDetails, request.firstCheckin)
      }
    }
    return ResponseEntity.ok(updatedOffender.toSummaryDto())
  }

  private fun validateAdHocSchedule(offender: Offender, firstCheckin: LocalDate) {
    if (offender.status != OffenderStatus.VERIFIED) {
      throw ResponseStatusException(HttpStatus.BAD_REQUEST, "Only VERIFIED offenders can be scheduled for an ad hoc check-in.")
    }
    if (offender.mode != CheckinMode.AD_HOC) {
      throw ResponseStatusException(HttpStatus.BAD_REQUEST, "Only offenders configured for ad hoc check-ins can use this endpoint.")
    }
    if (firstCheckin.isBefore(clock.today())) {
      throw ResponseStatusException(HttpStatus.BAD_REQUEST, "First check-in date cannot be in the past")
    }
  }

  private fun validateSameDayCheckinEligibility(offender: Offender, contactDetails: ContactDetails) {
    val ineligibilityReason = checkinIneligibilityReason(offender, contactDetails)
    if (ineligibilityReason != null) {
      throw ResponseStatusException(HttpStatus.BAD_REQUEST, "Cannot create a check-in because ${ineligibilityReason.description}.")
    }
  }

  private fun recordOffenderAuditEvent(eventType: OffenderAuditEventType, offender: Offender, reason: String, sensitive: Boolean = false) {
    assert(eventType in listOf(OffenderAuditEventType.OFFENDER_DEACTIVATED, OffenderAuditEventType.OFFENDER_REACTIVATED))
    var contactDetails: ContactDetails? = null
    try {
      contactDetails = ndiliusApiClient.getContactDetails(offender.crn)
    } catch (e: Exception) {
      // exception already logged and sanitised elsewhere
      LOGGER.info("Failed to get contact details for offender ${offender.crn} from NDelius. Using missing details instead.")
    }
    val details = contactDetails ?: missingDetails(offender.crn)
    eventAuditService.recordOffenderEvent(eventType, offender.dto(details), details, reason, sensitive)
  }

  private fun validate(scheduleUpdate: CheckinScheduleUpdateRequest, currentMode: CheckinMode) {
    val mode = scheduleUpdate.mode ?: currentMode
    if (scheduleUpdate.firstCheckin != null && scheduleUpdate.firstCheckin.isBefore(LocalDate.now(clock))) {
      throw ResponseStatusException(HttpStatus.BAD_REQUEST, "First check-in date cannot be in the past")
    }
    when (mode) {
      CheckinMode.AD_HOC -> if (scheduleUpdate.checkinInterval != null) {
        throw ResponseStatusException(HttpStatus.BAD_REQUEST, "Check-in interval cannot be specified for ad-hoc check-ins.")
      }
      CheckinMode.SCHEDULED -> if (scheduleUpdate.checkinInterval == null) {
        throw ResponseStatusException(HttpStatus.BAD_REQUEST, "Check-in interval is required for scheduled check-ins.")
      }
    }
    if (scheduleUpdate.firstCheckin == null && mode == CheckinMode.SCHEDULED) {
      throw ResponseStatusException(HttpStatus.BAD_REQUEST, "First check-in date is required for scheduled check-ins.")
    }
  }

  private fun getOffenderPhotoUrl(offender: Offender): String? {
    if (offender.status == OffenderStatus.INITIAL) {
      return null
    }
    return offenderPhotoClient.presignRead(offender.uuid).toString()
  }

  companion object {
    private val CHECKIN_STATUSES_OCCUPYING_DATE = setOf(CheckinStatus.CREATED, CheckinStatus.SUBMITTED, CheckinStatus.REVIEWED)
    private val LOGGER = logger<OffenderResource>()
    private const val MAY_BE_ELIGIBLE_MESSAGE = "{{offender}} may be eligible for online check ins."
  }
}

/**
 * Personal details looked up directly from NDelius by CRN, ahead of setup - before an [Offender] exists locally.
 */
data class PersonalDetailsSummary(
  val crn: String,
  override val name: Name,
  val dateOfBirth: LocalDate,
  val mobile: String? = null,
  val email: String? = null,
  val events: List<Event> = emptyList(),
) : INamedPerson

data class SupervisionPackageStatus(
  @field:Schema(description = "Whether the person is on a supervision package, SPA to SPG")
  val onSupervisionPackage: Boolean,
  @field:Schema(description = "Whether the person is in the final third of their supervision package")
  val inFinalThird: Boolean,
  @field:Schema(description = "Whether the person is in early engagement")
  val inEarlyEngagement: Boolean,
  @field:Schema(
    description = "Whether the person has been recalled to prison on any sentence. False for someone recalled " +
      "but unlawfully at large, and for a recall request not yet decided",
  )
  val recalled: Boolean,
)

enum class EligibilityCheckResponseOutcome {
  ELIGIBLE,
  INELIGIBLE,

  /**
   * We're potentially missing data
   */
  UNKNOWN,
}

/** Request to check eligibility for a CRN. */
data class EligibilityCheckRequest(
  @field:Schema(
    description = "Ignored, and may be omitted: the rules judge the practitioner the person is allocated to in NDelius",
    required = false,
    deprecated = true,
  )
  val practitionerId: ExternalUserId? = null,

  @field:Schema(description = "The practitioner's answers. Omit to check only the rules that need no answers.", required = false)
  @field:Valid
  val eligibilityAnswers: EligibilityAnswers? = null,
)

/** Result of evaluating the offender eligibility rule set for a CRN. */
data class EligibilityCheckResponse(
  val outcome: EligibilityCheckResponseOutcome,
  val message: String? = null,
  val allRules: List<RuleResult>? = null,
  @field:Schema(description = "Code of the rule that decided the outcome; null when every rule passed or the outcome is UNKNOWN", required = false)
  val ruleCode: String? = null,
) {
  data class RuleResult(
    val source: String,
    val code: String,
    val dataPoint: String,
    val outcome: EligibilityRuleOutcome,
    val message: String? = null,
  )
}

/**
 * Subset of [ContactDetails] that is returned in the summary DTO.
 */
data class OffenderSummaryDetails(
  override val name: Name,
  val dateOfBirth: LocalDate,
  val mobile: String? = null,
  val email: String? = null,
  val practitioner: PractitionerSummary? = null,
  val events: List<Event> = emptyList(),
  val contactSuspended: Boolean = false,
  @field:Schema(description = "Date the person was recorded as deceased in NDelius; null if they are not", required = false)
  val dateOfDeath: LocalDate? = null,
) : INamedPerson

/**
 * Probation practitioner details available via NDelius's GET /case/{crn}.
 */
data class PractitionerSummary(
  override val name: Name,
  val code: String? = null,
  val email: String? = null,
  val unallocated: Boolean? = null,
  val username: String? = null,
  @field:Schema(description = "Probation Delivery Unit", required = false)
  val probationDeliveryUnit: OrganizationalUnit? = null,
) : INamedPerson

private fun PractitionerDetails.toSummary() = PractitionerSummary(
  name = name,
  code = code,
  email = email,
  unallocated = unallocated,
  username = username,
  probationDeliveryUnit = probationDeliveryUnit,
)

/** Simple DTO for offender lookup - no PII by default */
data class OffenderSummaryDto(
  val uuid: UUID,
  val crn: String,
  val status: OffenderStatus,
  val firstCheckin: LocalDate?,
  val checkinInterval: CheckinInterval?,
  val mode: CheckinMode,
  val contactPreference: ContactPreference,
  val currentEvent: Long? = null,
  val photoUrl: String? = null,
  val details: OffenderSummaryDetails? = null,
)

private fun Offender.toSummaryDto(photoUrl: String? = null, contactDetails: ContactDetails? = null) = OffenderSummaryDto(
  uuid = uuid,
  crn = crn,
  status = status,
  firstCheckin = firstCheckin,
  checkinInterval = checkinInterval?.let { CheckinInterval.fromDuration(it) },
  mode = mode,
  contactPreference = contactPreference,
  currentEvent = currentEvent,
  photoUrl = photoUrl,
  details = contactDetails?.let {
    OffenderSummaryDetails(
      name = it.name,
      dateOfBirth = it.dateOfBirth,
      mobile = it.mobile,
      email = it.email,
      practitioner = it.practitioner?.toSummary(),
      events = it.events,
      contactSuspended = it.contactSuspended,
      dateOfDeath = it.dateOfDeath,
    )
  },
)

/**
 * Case header aggregated from several upstreams. NDelius must answer; the other fields are
 * best-effort and null when their lookup failed, with the reason recorded in [errors].
 */
data class OffenderHeaderDetails(
  val crn: String,
  @field:Schema(description = "From NDelius. Null if the lookup failed (see errors)")
  val dateOfBirth: LocalDate?,
  @field:Schema(
    description = "From the Tier API: 'D2' style on v2, a single letter A-G or 'NOT_SUPERVISED' on v3 " +
      "(from 1 October 2026 in production). Null if the lookup failed or the case has no tier (see errors)",
    example = "D",
  )
  val tierScore: String?,
  @field:Schema(description = "From the Tier API (v3 only). True if the tier is a provisional calculation. Omitted on v2, when the case has no tier, or if the lookup failed (see errors)")
  val tierProvisional: Boolean?,
  val tierDetailsLink: String,
  @field:Schema(description = "From ARNS. Null if the lookup failed or no assessment exists (see errors)")
  val overallRisk: String?,
  @field:Schema(description = "One entry per field that could not be populated. Empty on full success")
  val errors: List<ErrorDetails> = emptyList(),
)

data class ErrorDetails(
  @field:Schema(description = "Name of the OffenderHeaderDetails field that is missing", example = "tierScore")
  val field: String,
  val code: HeaderErrorCode,
)

enum class HeaderErrorCode {
  /** The upstream has no record for this CRN. */
  NOT_FOUND,

  /** The upstream failed, timed out, or its circuit breaker is open. Expected to be transient. */
  SERVICE_UNAVAILABLE,

  /** The upstream rejected our request (4xx other than 404), e.g. missing role. Not transient. */
  REQUEST_REJECTED,
}

/** Request to deactivate an offender */
data class DeactivateOffenderRequest(
  @Schema(description = "Practitioner ID who requested the deactivation", required = true)
  @field:NotBlank
  val requestedBy: ExternalUserId,

  @Schema(description = "Reason for deactivation", required = true)
  @field:NotBlank
  val reason: String,

  @JsonDeserialize(using = StrictBooleanDeserializer::class)
  @Schema(description = "Whether the deactivation reason contains sensitive information", required = false)
  val sensitive: Boolean = false,
)

/** Request to reactivate an offender */
data class ReactivateOffenderRequest(
  @Schema(description = "Practitioner ID who requested the reactivation", required = true)
  @field:NotBlank
  val requestedBy: ExternalUserId,

  @Schema(description = "Reason for reactivation", required = true)
  @field:NotBlank
  val reason: String,

  val checkinSchedule: CheckinScheduleUpdateRequest? = null,
  val contactPreference: ContactPreferenceUpdateRequest? = null,

  @field:Schema(description = "Eligibility answers", required = false)
  @field:Valid
  val eligibilityAnswers: EligibilityAnswers? = null,

  @field:Schema(description = "Selected active NDelius event number. Required when multiple events are active and no existing selection remains active.")
  val currentEvent: Long? = null,
)

/** Request to update offender check in schedule */
data class CheckinScheduleUpdateRequest(
  @field:Schema(description = "Id of the user requesting the change", required = true)
  val requestedBy: ExternalUserId,
  @field:Schema(description = "Date of first check-in. Optional for AD_HOC check-ins; required for SCHEDULED check-ins.", required = false)
  @field:JsonDeserialize(using = uk.gov.justice.digital.hmpps.esupervisionapi.utils.LocalDateDeserializer::class)
  val firstCheckin: LocalDate?,
  val checkinInterval: CheckinInterval?,
  @field:Schema(description = "Checkin mode, SCHEDULED or AD_HOC", required = false)
  val mode: CheckinMode? = null,
)

@Schema(
  description = "Schedules an ad hoc check-in. Optionally include one to three custom questions, using question template IDs returned by GET /v2/questions/templates for the selected language.",
)
/** Request to schedule an ad hoc check-in, optionally including questions. */
data class ScheduleAdHocCheckinRequest(
  @field:Schema(description = "Id of the user requesting the change", required = true)
  @field:NotBlank
  val requestedBy: ExternalUserId,
  @field:JsonDeserialize(using = uk.gov.justice.digital.hmpps.esupervisionapi.utils.LocalDateDeserializer::class) val firstCheckin: LocalDate,
  @field:Schema(description = "Optional complete custom-question assignment; include one to three questions.")
  @field:Valid
  val questions: AssignCustomQuestionsRequest? = null,
)

/** Request to update offender contact details */
data class ContactPreferenceUpdateRequest(
  @Schema(description = "Id of the user requesting the change", required = true)
  val requestedBy: ExternalUserId,
  val contactPreference: ContactPreference,
)

/**
 * Container for various offender details updates.
 *
 * Note: try grouping related details into a single data class (like schedule update)
 * and avoid adding top level fields for random bits of information. This will
 * make it clear what the semantics of the update is/should be and make validation easier.
 */
data class OffenderDetailsUpdateRequest(
  val checkinSchedule: CheckinScheduleUpdateRequest? = null,
  val contactPreference: ContactPreferenceUpdateRequest? = null,
  val currentEvent: Long? = null,
)

private data class UpdatedOffenderDetails(
  val offenderBefore: OffenderSummaryDto,
  val offender: Offender,
  val offenderAfter: OffenderSummaryDto,
  val notificationOffender: OffenderDto,
  val todayIsOccupied: Boolean,
  val todayUnavailable: Boolean,
  val notificationDate: LocalDate?,
  val cancelledAdHocBooking: Boolean,
)

private data class PreviousAdHocBooking(
  val offender: Offender,
  val notificationOffender: OffenderDto,
  val date: LocalDate?,
  val cancelled: Boolean,
)

private fun newFirstCheckinDateIsToday(
  beforeChange: OffenderSummaryDto,
  afterChange: OffenderSummaryDto,
  today: LocalDate,
): Boolean = beforeChange.firstCheckin != afterChange.firstCheckin && afterChange.firstCheckin == today

/**
 * Used only for audit events. We should log audit events if we have the CRN, but were unable
 * to get the full details from Ndelius for some reason
 */
private fun missingDetails(crn: String) = ContactDetails(crn, Name(forename = "missing", surname = "missing"), dateOfBirth = LocalDate.now())
