package uk.gov.justice.digital.hmpps.esupervisionapi.v2.audit

import com.google.common.collect.Lists
import io.swagger.v3.oas.annotations.media.Schema
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.support.TransactionTemplate
import uk.gov.justice.digital.hmpps.esupervisionapi.utils.CRN
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.CheckinCancelledEvent
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.CheckinCreatedEvent
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.CheckinReviewedEvent
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.CheckinSubmittedEvent
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.ContactDetails
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.EventAudit
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.EventAuditRepository
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.ICheckinEvent
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.Offender
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.OffenderCheckin
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.OffenderDto
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.OffenderSetupDto
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.checkin.CheckinIneligibilityReason
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.domain.ExternalUserId
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.infrastructure.security.PiiSanitizer
import java.math.BigDecimal
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.UUID

/**
 * @param deliusOutcomeCode the code sent to NDelius on the V2_SETUP_REMOVED domain event to convey
 *   why online check-ins were stopped. Null for event types that do not stop check-ins.
 */
enum class OffenderAuditEventType(
  val deliusOutcomeCode: String? = null,
  val automated: Boolean = false,
) {
  SETUP_COMPLETED,

  /** Practitioner-initiated deactivation via the deactivate endpoint. */
  OFFENDER_DEACTIVATED("ESPMP"),
  OFFENDER_REACTIVATED,

  /** Automated deactivation by a scheduled job because the POP's NDelius contact is suspended (in reset). */
  OFFENDER_AUTO_DEACTIVATED_CONTACT_SUSPENDED("ESPRS", automated = true),

  /** Automated deactivation by a scheduled job because the POP has no active probation events in NDelius. */
  OFFENDER_AUTO_DEACTIVATED_NO_ACTIVE_EVENTS("ESPNA", automated = true),

  /** Automated deactivation by a scheduled job because the POP's selected event is no longer active in NDelius. */
  OFFENDER_AUTO_DEACTIVATED_SELECTED_EVENT_NO_LONGER_ACTIVE("ESPNA", automated = true),

  /** Automated deactivation because an eligibility rule no longer passes. */
  OFFENDER_AUTO_DEACTIVATED_INELIGIBLE(automated = true),
  ;

  /**
   * How this event changes the dashboard's active PoP count. Deliberately exhaustive, so a new
   * event type must be classified here, and must also be added to the event type lists in the
   * refresh_monthly_stats database function (MonthlyStatsRefreshJobIT checks they agree).
   */
  val activeCountChange: Int
    get() = when (this) {
      SETUP_COMPLETED, OFFENDER_REACTIVATED -> 1
      OFFENDER_DEACTIVATED,
      OFFENDER_AUTO_DEACTIVATED_CONTACT_SUSPENDED,
      OFFENDER_AUTO_DEACTIVATED_NO_ACTIVE_EVENTS,
      OFFENDER_AUTO_DEACTIVATED_SELECTED_EVENT_NO_LONGER_ACTIVE,
      OFFENDER_AUTO_DEACTIVATED_INELIGIBLE,
      -> -1
    }
}

/**
 * Why a person's online check ins were stopped, as recorded by their latest deactivation audit event.
 *
 * @param reason the practitioner-facing wording of an automated stop, fitting
 *   '... because ((name)) ((reason))'. Null for a stop requested by a practitioner, whose free-text
 *   reason may be sensitive, and for an automated stop recorded without one.
 */
data class CheckinsStopped(
  @Schema(description = "When online check ins were stopped")
  val stoppedAt: Instant,
  @Schema(description = "True when the service stopped them automatically, false when a practitioner did")
  val automated: Boolean,
  @Schema(
    description = "Why they were stopped automatically, worded to follow the person's name. Null when a practitioner stopped them.",
    example = "has no active sentence",
  )
  val reason: String?,
)

enum class CheckinAuditEventType {
  CHECKIN_CREATED,
  CHECKIN_SUBMITTED,
  CHECKIN_REVIEWED,
  CHECKIN_EXPIRED,
  CHECKIN_REMINDER,
  CHECKIN_IMAGE_DELETED,
  CHECKIN_CANCELLED,
}

/**
 * V2 Event Audit Service
 * Records all major events for reporting and analytics
 * NO PII stored - only organizational data and metrics
 *
 * Callers must provide all required data - this service does not fetch external data
 */
@Service
class EventAuditService(
  private val auditRepository: EventAuditRepository,
  private val clock: Clock,
  private val transactionTemplate: TransactionTemplate,
) {
  /**
   * Record setup completed event
   */
  fun recordSetupCompleted(offender: Offender, contactDetails: ContactDetails?, setup: OffenderSetupDto) = recordOffenderEvent(
    OffenderAuditEventType.SETUP_COMPLETED,
    offender = offender.dto(contactDetails),
    contactDetails = contactDetails,
    notes = "Eligibility: ${setup.eligibilityChoice?.name ?: "not provided"}\nRationale provided: ${!setup.rationale.isNullOrBlank()}",
    sensitive = false,
  )

  fun recordCheckinEvent(eventType: CheckinAuditEventType, checkin: OffenderCheckin, event: ICheckinEvent) {
    if (event.checkin.personalDetails?.practitioner == null) {
      LOGGER.warn("Cannot record audit event {} for checkin {}: practitioner details not found", eventType.name, checkin.uuid)
      return
    }

    try {
      val payload = event.toAudit(eventType, checkin)
      transactionTemplate.execute { auditRepository.save(payload) }
      LOGGER.info("Recorded {} audit event for checkin {}", eventType.name, checkin.uuid)
    } catch (e: Exception) {
      LOGGER.error("Failed to record {} audit event: {}", eventType.name, PiiSanitizer.sanitizeException(e, event.checkin.crn, checkin.uuid))
    }
  }

  fun recordCheckinEvents(eventType: CheckinAuditEventType, checkins: Iterable<Pair<OffenderCheckin, ContactDetails?>>) {
    assert(eventType == CheckinAuditEventType.CHECKIN_EXPIRED || eventType == CheckinAuditEventType.CHECKIN_REMINDER) // those events are not using the event pattern yet
    val skipped = mutableListOf<UUID>()
    val audits = Lists.newArrayListWithCapacity<EventAudit>(checkins.count())
    for ((checkin, contactDetails) in checkins) {
      when (contactDetails?.practitioner) {
        null -> skipped.add(checkin.uuid)
        else -> audits.add(checkin.toAudit(eventType, contactDetails))
      }
    }
    try {
      if (audits.isNotEmpty()) {
        transactionTemplate.execute { auditRepository.saveAll(audits) }
      }
      LOGGER.info("Audit event of type {} - {}, {} skipped", eventType.name, if (audits.isEmpty()) "none to record" else "${audits.size} recorded", skipped.size)
    } catch (e: Exception) {
      val ids = checkins.map { "${it.first.offender.crn}:${it.first.uuid}" }.toTypedArray()
      LOGGER.error("Failed to record {} audit events: {}  {}", eventType.name, ids, PiiSanitizer.sanitizeException(e, null, null))
    } finally {
      if (skipped.isNotEmpty()) {
        LOGGER.warn("Skipped recording {} audit events for {} checkins - no contact details: {}", eventType.name, skipped.size, skipped)
      }
    }
  }

  /**
   * Record checkin created event
   */
  fun recordCheckinCreated(checkin: OffenderCheckin, event: ICheckinEvent) = recordCheckinEvent(CheckinAuditEventType.CHECKIN_CREATED, checkin, event)

  /**
   * Record checkin submitted event
   */
  fun recordCheckinSubmitted(checkin: OffenderCheckin, event: CheckinSubmittedEvent) = recordCheckinEvent(CheckinAuditEventType.CHECKIN_SUBMITTED, checkin, event)

  /**
   * Record checkin reviewed event
   */
  fun recordCheckinReviewed(checkin: OffenderCheckin, event: CheckinReviewedEvent) = recordCheckinEvent(CheckinAuditEventType.CHECKIN_REVIEWED, checkin, event)

  /**
   * Record checkin cancelled (by a practitioner) event
   */
  fun recordCheckinCancelled(checkin: OffenderCheckin, event: CheckinCancelledEvent) = recordCheckinEvent(CheckinAuditEventType.CHECKIN_CANCELLED, checkin, event)

  /**
   * Record checkin expired event
   */
  fun recordCheckinExpired(checkins: Iterable<Pair<OffenderCheckin, ContactDetails?>>) = recordCheckinEvents(CheckinAuditEventType.CHECKIN_EXPIRED, checkins)

  /**
   * Record checkin reminder event
   */
  fun recordCheckinReminded(checkins: Iterable<Pair<OffenderCheckin, ContactDetails?>>) = recordCheckinEvents(CheckinAuditEventType.CHECKIN_REMINDER, checkins)

  /**
   * Record a check-in image deletion event (ESUP-2057 retention job).
   * Recorded unconditionally, regardless of whether practitioner contact details are
   * available - this is a system-initiated retention action, not a practitioner action.
   */
  fun recordCheckinImageDeleted(checkin: OffenderCheckin) {
    try {
      val audit = buildAudit(
        eventType = CheckinAuditEventType.CHECKIN_IMAGE_DELETED.name,
        crn = checkin.offender.crn,
        practitionerId = checkin.offender.practitionerId,
        contactDetails = null,
        checkin = checkin,
        manualIdCheckResult = checkin.manualIdCheck?.name,
        notes = "Check-in image deleted by scheduled retention job",
      )
      transactionTemplate.execute { auditRepository.save(audit) }
      LOGGER.info("Recorded CHECKIN_IMAGE_DELETED audit event for checkin {}", checkin.uuid)
    } catch (e: Exception) {
      LOGGER.error("Failed to record CHECKIN_IMAGE_DELETED audit event for checkin {}", checkin.uuid, e)
    }
  }

  fun recordOffenderEvent(
    eventType: OffenderAuditEventType,
    offender: OffenderDto,
    contactDetails: ContactDetails?,
    notes: String?,
    sensitive: Boolean = false,
    practitionerMessage: String? = null,
  ) {
    if (contactDetails?.practitioner == null) {
      // Still record the event (e.g. an automated deactivation of a POP in reset) - the practitioner
      // org-unit columns are nullable, so we keep the audit trail rather than dropping it entirely.
      LOGGER.warn("Recording audit event {} for CRN {} without practitioner organisation details", eventType.name, offender.crn)
    }

    try {
      transactionTemplate.execute { auditRepository.save(offender.toAudit(eventType, contactDetails, notes, sensitive, practitionerMessage)) }
      LOGGER.info("Recorded {} event audit for offender {}", eventType.name, offender.crn)
    } catch (e: Exception) {
      LOGGER.error("Failed to record {} audit event for CRN={}: {}", eventType.name, offender.crn, PiiSanitizer.sanitizeException(e, offender.crn))
    }
  }

  /**
   * Why the person's online check ins were stopped, from their latest status-changing audit event.
   * Null when that event isn't a stop (e.g. they were restarted since) or nothing was recorded.
   */
  fun findCheckinsStopped(crn: CRN): CheckinsStopped? {
    val latest = auditRepository.findFirstByCrnAndEventTypeInOrderByOccurredAtDesc(crn, STATUS_EVENT_TYPES) ?: return null
    val eventType = OffenderAuditEventType.valueOf(latest.eventType)
    if (eventType.activeCountChange >= 0) return null
    val reason = if (eventType.automated) {
      latest.practitionerMessage ?: CheckinIneligibilityReason.entries.firstOrNull { it.auditEventType == eventType }?.practitionerMessageFragment
    } else {
      null
    }
    return CheckinsStopped(stoppedAt = latest.occurredAt, automated = eventType.automated, reason = reason)
  }

  private fun buildAudit(
    eventType: String,
    crn: CRN,
    practitionerId: ExternalUserId,
    contactDetails: ContactDetails?,
    checkin: OffenderCheckin? = null,
    timeToSubmitHours: BigDecimal? = null,
    timeToReviewHours: BigDecimal? = null,
    reviewDurationHours: BigDecimal? = null,
    autoIdCheckResult: String? = null,
    livenessResult: String? = null,
    manualIdCheckResult: String? = null,
    notes: String? = null,
    sensitive: Boolean = false,
    practitionerMessage: String? = null,
  ): EventAudit = EventAudit(
    eventType = eventType,
    occurredAt = clock.instant(),
    crn = crn,
    practitionerId = practitionerId,
    localAdminUnitCode = contactDetails?.practitioner?.localAdminUnit?.code,
    localAdminUnitDescription = contactDetails?.practitioner?.localAdminUnit?.description,
    pduCode = contactDetails?.practitioner?.probationDeliveryUnit?.code,
    pduDescription = contactDetails?.practitioner?.probationDeliveryUnit?.description,
    providerCode = contactDetails?.practitioner?.provider?.code,
    providerDescription = contactDetails?.practitioner?.provider?.description,
    checkinUuid = checkin?.uuid,
    checkinStatus = checkin?.status?.name,
    checkinDueDate = checkin?.dueDate,
    timeToSubmitHours = timeToSubmitHours,
    timeToReviewHours = timeToReviewHours,
    reviewDurationHours = reviewDurationHours,
    autoIdCheckResult = autoIdCheckResult,
    livenessResult = livenessResult,
    manualIdCheckResult = manualIdCheckResult,
    notes = notes,
    sensitive = sensitive,
    practitionerMessage = practitionerMessage,
  )

  private fun OffenderDto.toAudit(
    eventType: OffenderAuditEventType,
    contactDetails: ContactDetails?,
    notes: String?,
    sensitive: Boolean = false,
    practitionerMessage: String? = null,
  ): EventAudit {
    val offender = this
    return when (eventType) {
      OffenderAuditEventType.SETUP_COMPLETED,
      OffenderAuditEventType.OFFENDER_REACTIVATED,
      OffenderAuditEventType.OFFENDER_DEACTIVATED,
      OffenderAuditEventType.OFFENDER_AUTO_DEACTIVATED_CONTACT_SUSPENDED,
      OffenderAuditEventType.OFFENDER_AUTO_DEACTIVATED_NO_ACTIVE_EVENTS,
      OffenderAuditEventType.OFFENDER_AUTO_DEACTIVATED_SELECTED_EVENT_NO_LONGER_ACTIVE,
      OffenderAuditEventType.OFFENDER_AUTO_DEACTIVATED_INELIGIBLE,
      -> buildAudit(
        eventType.name,
        offender.crn,
        offender.practitionerId,
        contactDetails,
        notes = notes,
        sensitive = sensitive,
        practitionerMessage = practitionerMessage,
      )
    }
  }

  private fun ICheckinEvent.toAudit(eventType: CheckinAuditEventType, checkin: OffenderCheckin): EventAudit {
    val checkinDto = this.checkin
    require(checkinDto.personalDetails != null)
    return when (eventType) {
      CheckinAuditEventType.CHECKIN_CREATED -> buildAudit(
        eventType = eventType.name,
        crn = checkinDto.crn,
        practitionerId = this.practitionerId,
        contactDetails = checkinDto.personalDetails,
        checkin = checkin,
        notes = "mode=${(this as CheckinCreatedEvent).checkinMode}",
      )

      CheckinAuditEventType.CHECKIN_SUBMITTED -> buildAudit(
        eventType = eventType.name,
        crn = checkinDto.crn,
        practitionerId = this.practitionerId,
        contactDetails = checkinDto.personalDetails,
        checkin = checkin,
        timeToSubmitHours = checkin.hoursToSubmit(),
        autoIdCheckResult = checkin.autoIdCheck?.name,
        livenessResult = checkin.livenessResult?.name,
      )

      CheckinAuditEventType.CHECKIN_REVIEWED -> {
        val notes = if (checkin.reviewedBy != null && !checkin.reviewedBy.equals(this.practitionerId, ignoreCase = true)) {
          "Reviewed by ${checkin.reviewedBy} (possibly covering for ${this.practitionerId})"
        } else {
          null
        }
        buildAudit(
          eventType = eventType.name,
          crn = checkinDto.crn,
          practitionerId = this.practitionerId,
          contactDetails = checkinDto.personalDetails,
          checkin = checkin,
          timeToReviewHours = checkin.hoursToReview(),
          reviewDurationHours = checkin.reviewDurationHours(),
          manualIdCheckResult = checkin.manualIdCheck?.name,
          notes = notes,
          sensitive = checkin.sensitive,
        )
      }

      CheckinAuditEventType.CHECKIN_EXPIRED -> buildAudit(
        eventType = eventType.name,
        crn = checkinDto.crn,
        practitionerId = this.practitionerId,
        contactDetails = checkinDto.personalDetails,
        checkin = checkin,
        notes = "Expired by scheduled job",
      )

      CheckinAuditEventType.CHECKIN_REMINDER -> buildAudit(
        eventType = eventType.name,
        crn = checkinDto.crn,
        practitionerId = this.practitionerId,
        contactDetails = checkinDto.personalDetails,
        checkin = checkin,
        notes = "Reminder sent by scheduled job",
      )

      // No reason here: the audit log holds no PII, and the reason may be sensitive.
      CheckinAuditEventType.CHECKIN_CANCELLED -> buildAudit(
        eventType = eventType.name,
        crn = checkinDto.crn,
        practitionerId = this.practitionerId,
        contactDetails = checkinDto.personalDetails,
        checkin = checkin,
        notes = if (checkin.cancelledBy != this.practitionerId) "Cancelled by ${checkin.cancelledBy}" else null,
        sensitive = checkin.sensitive,
      )

      CheckinAuditEventType.CHECKIN_IMAGE_DELETED -> {
        LOGGER.warn("Building CHECKIN_IMAGE_DELETED audit event for checkin {}, but recordCheckinImageDeleted() should be used", checkin.uuid)
        buildAudit(
          eventType = CheckinAuditEventType.CHECKIN_IMAGE_DELETED.name,
          crn = checkin.offender.crn,
          practitionerId = checkin.offender.practitionerId,
          contactDetails = null,
          checkin = checkin,
          manualIdCheckResult = checkin.manualIdCheck?.name,
          notes = "Check-in image deleted by scheduled retention job",
        )
      }
    }
  }

  private fun OffenderCheckin.toAudit(event: CheckinAuditEventType, contactDetails: ContactDetails): EventAudit {
    val checkin = this
    return when (event) {
      CheckinAuditEventType.CHECKIN_EXPIRED -> buildAudit(
        event.name,
        checkin.offender.crn,
        checkin.offender.practitionerId,
        contactDetails,
        checkin,
        notes = "Expired by scheduled job",
      )

      CheckinAuditEventType.CHECKIN_REMINDER -> buildAudit(
        event.name,
        checkin.offender.crn,
        checkin.offender.practitionerId,
        contactDetails,
        checkin,
        notes = "Reminder sent by scheduled job",
      )
      else -> throw IllegalArgumentException("Unexpected event type: $event")
    }
  }

  companion object {
    private val LOGGER = LoggerFactory.getLogger(EventAuditService::class.java)

    /** Audit event types that set whether a person's online check ins are running. */
    private val STATUS_EVENT_TYPES = OffenderAuditEventType.entries.filter { it.activeCountChange != 0 }.map { it.name }

    private fun duration(duration: Duration): BigDecimal = BigDecimal.valueOf(duration.toMinutes()).divide(BigDecimal.valueOf(60), 2, java.math.RoundingMode.HALF_UP)

    fun OffenderCheckin.hoursToSubmit(): BigDecimal? = if (checkinStartedAt != null && submittedAt != null) {
      duration(Duration.between(checkinStartedAt, submittedAt))
    } else {
      null
    }

    fun OffenderCheckin.hoursToReview(): BigDecimal? = if (this.reviewStartedAt != null && this.submittedAt != null) {
      duration(Duration.between(this.submittedAt, this.reviewStartedAt))
    } else {
      null
    }

    fun OffenderCheckin.reviewDurationHours(): BigDecimal? = if (this.reviewedAt != null && this.reviewStartedAt != null) {
      duration(Duration.between(this.reviewStartedAt, this.reviewedAt))
    } else {
      null
    }
  }
}
