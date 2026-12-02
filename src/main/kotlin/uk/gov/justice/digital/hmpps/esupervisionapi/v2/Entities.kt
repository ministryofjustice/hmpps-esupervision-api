package uk.gov.justice.digital.hmpps.esupervisionapi.v2

import com.fasterxml.jackson.annotation.JsonCreator
import com.fasterxml.jackson.annotation.JsonValue
import jakarta.persistence.CascadeType
import jakarta.persistence.Column
import jakarta.persistence.Embeddable
import jakarta.persistence.EmbeddedId
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.Id
import jakarta.persistence.Index
import jakarta.persistence.JoinColumn
import jakarta.persistence.ManyToOne
import jakarta.persistence.Table
import org.hibernate.annotations.Immutable
import org.hibernate.annotations.JdbcTypeCode
import org.hibernate.type.SqlTypes
import uk.gov.justice.digital.hmpps.esupervisionapi.utils.today
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.domain.AutomatedIdVerificationResult
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.domain.CheckinInterval
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.domain.CheckinMode
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.domain.ContactPreference
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.domain.ExternalUserId
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.domain.LivenessResult
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.domain.ManualIdVerificationResult
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.domain.OffenderStatus
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.infrastructure.persistence.V2BaseEntity
import java.math.BigDecimal
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.Period
import java.util.UUID

interface CheckinSchedule {
  val firstCheckin: LocalDate?
  val checkinInterval: Duration?
}

/**
 * Provides current event number for the offender.
 */
interface ActiveEvent {
  val currentEvent: Long?
}

/**
 * V2 Offender Entity (no PII, only CRN)
 */
@Entity
@Table(
  name = "offender_v2",
  indexes = [
    Index(name = "idx_offender_v2_crn", columnList = "crn", unique = false),
    Index(name = "idx_offender_v2_status", columnList = "status", unique = false),
    Index(name = "idx_offender_v2_practitioner", columnList = "practitioner_id", unique = false),
  ],
)
open class Offender(
  @Column(unique = true, nullable = false)
  open var uuid: UUID,

  @Column(name = "crn", nullable = false, unique = true, length = 7)
  open var crn: String,

  @Column(name = "practitioner_id", nullable = false)
  open var practitionerId: ExternalUserId,

  @Column(nullable = false)
  @Enumerated(EnumType.STRING)
  open var status: OffenderStatus = OffenderStatus.INITIAL,

  @Column(name = "first_checkin")
  open override var firstCheckin: LocalDate?,

  @Column(name = "checkin_mode", nullable = false)
  @JdbcTypeCode(SqlTypes.NAMED_ENUM)
  @Enumerated(EnumType.STRING)
  open var mode: CheckinMode = CheckinMode.SCHEDULED,

  @Column(name = "checkin_interval")
  open override var checkinInterval: Duration? = null,

  @Column(name = "created_at", nullable = false)
  open var createdAt: Instant,

  @Column(name = "created_by", nullable = false)
  open var createdBy: String,

  @Column(name = "updated_at", nullable = false)
  open var updatedAt: Instant,

  @Column(name = "contact_preference", nullable = false)
  @Enumerated(EnumType.STRING)
  open var contactPreference: ContactPreference,

  @Column(name = "current_event", nullable = true)
  open override var currentEvent: Long? = null,

  @Column(name = "in_pilot", nullable = false)
  open var inPilot: Boolean = false,

  /**
   * When a practitioner last set the check-in schedule. A check-in a practitioner cancelled holds
   * its date until then (see [OffenderCheckin.holdsCancelledDate]).
   */
  @Column(name = "schedule_updated_at", nullable = true)
  open var scheduleUpdatedAt: Instant? = null,
) : V2BaseEntity(),
  CheckinSchedule,
  ActiveEvent {
  fun dto(personalDetails: ContactDetails? = null): OffenderDto = OffenderDto(
    uuid = uuid,
    crn = crn,
    practitionerId = practitionerId,
    status = status,
    firstCheckin = firstCheckin,
    checkinInterval = checkinInterval?.let { CheckinInterval.fromDuration(it) },
    mode = mode,
    createdAt = createdAt,
    createdBy = createdBy,
    updatedAt = updatedAt,
    contactPreference = contactPreference,
    currentEvent = currentEvent,
    personalDetails = personalDetails,
  )
}

enum class EligibilityChoice {
  REPLACE_F2F,
  SUPPLEMENT_F2F,
}

/**
 * V2 Offender Setup Entity
 */
@Entity
@Table(
  name = "offender_setup_v2",
  indexes = [
    Index(name = "idx_setup_v2_offender", columnList = "offender_id", unique = false),
    Index(name = "idx_setup_v2_practitioner", columnList = "practitioner_id", unique = false),
  ],
)
open class OffenderSetup(
  @Column(unique = true, nullable = false)
  open var uuid: UUID,

  @ManyToOne(cascade = [CascadeType.DETACH])
  @JoinColumn(name = "offender_id", referencedColumnName = "id", nullable = false)
  open var offender: Offender,

  @Column(name = "practitioner_id", nullable = false)
  open var practitionerId: ExternalUserId,

  @Column(name = "created_at", nullable = false)
  open var createdAt: Instant,

  @Column(name = "started_at", nullable = true)
  open var startedAt: Instant? = null,

  @Column(name = "setup_counter", nullable = false)
  open var setupCounter: Int = 1,

  @Column(name = "eligibility_choice", nullable = true)
  @Enumerated(EnumType.STRING)
  open var eligibilityChoice: EligibilityChoice? = null,

  @Column(name = "rationale", nullable = true)
  open var rationale: String? = null,
) : V2BaseEntity() {
  fun setupId(): UUID = setupId(id, setupCounter)

  fun incrementSetupCounter() {
    setupCounter++
  }

  fun dto(): OffenderSetupDto = OffenderSetupDto(
    uuid = uuid,
    practitionerId = practitionerId,
    offenderUuid = offender.uuid,
    createdAt = createdAt,
    startedAt = startedAt,
    eligibilityChoice = eligibilityChoice,
    rationale = rationale,
    setupId = setupId(),
    currentEvent = offender.currentEvent,
  )

  companion object {
    fun setupId(id: Long, setupCounter: Int): UUID = UUID.nameUUIDFromBytes("$id:$setupCounter".toByteArray())
  }
}

/**
 * V2 Checkin Entity
 */
@Entity
@Table(
  name = "offender_checkin_v2",
  indexes = [
    Index(name = "idx_checkin_v2_offender", columnList = "offender_id", unique = false),
    Index(name = "idx_checkin_v2_status", columnList = "status", unique = false),
    Index(name = "idx_checkin_v2_due_date", columnList = "due_date", unique = false),
    Index(name = "idx_checkin_v2_created_by", columnList = "created_by", unique = false),
  ],
)
open class OffenderCheckin(
  @Column(unique = true, nullable = false)
  open var uuid: UUID,

  @ManyToOne(cascade = [CascadeType.DETACH])
  @JoinColumn(name = "offender_id", referencedColumnName = "id", nullable = false)
  open var offender: Offender,

  @Column(nullable = false)
  @Enumerated(EnumType.STRING)
  open var status: CheckinStatus,

  @Column(name = "due_date", nullable = false)
  open var dueDate: LocalDate,

  @Column(name = "survey_response", nullable = true)
  @JdbcTypeCode(SqlTypes.JSON)
  open var surveyResponse: Map<String, Any>? = null,

  @Column(name = "created_at", nullable = false)
  open var createdAt: Instant,

  @Column(name = "created_by", nullable = false)
  open var createdBy: String,

  @Column(name = "submitted_at", nullable = true)
  open var submittedAt: Instant? = null,

  @Column(name = "review_started_at", nullable = true)
  open var reviewStartedAt: Instant? = null,

  @Column(name = "review_started_by", nullable = true)
  open var reviewStartedBy: String? = null,

  @Column(name = "reviewed_at", nullable = true)
  open var reviewedAt: Instant? = null,

  @Column(name = "reviewed_by", nullable = true)
  open var reviewedBy: String? = null,

  /**
   * This marks the time of the first submission attempt by the offender
   */
  @Column(name = "checkin_started_at", nullable = true)
  open var checkinStartedAt: Instant? = null,

  @Column(name = "auto_id_check", nullable = true, length = 50)
  @Enumerated(EnumType.STRING)
  open var autoIdCheck: AutomatedIdVerificationResult? = null,

  @Column(name = "auto_id_check_score", nullable = true)
  open var autoIdCheckScore: Float? = null,

  @Column(name = "liveness_result", nullable = true, length = 10)
  @Enumerated(EnumType.STRING)
  open var livenessResult: LivenessResult? = null,

  @Column(name = "liveness_confidence", nullable = true)
  open var livenessConfidence: Float? = null,

  @Column(name = "liveness_enabled", nullable = false)
  open var livenessEnabled: Boolean = false,

  @Column(name = "manual_id_check", nullable = true, length = 50)
  @Enumerated(EnumType.STRING)
  open var manualIdCheck: ManualIdVerificationResult? = null,

  @Column(name = "risk_feedback", nullable = true)
  open var riskFeedback: Boolean? = null,
  @Column(name = "sensitive", nullable = false)
  open var sensitive: Boolean = false,

  @Column(name = "image_deleted_at", nullable = true)
  open var imageDeletedAt: Instant? = null,

  /**
   * Null for check-ins created before ESUP-2223; those are not subject to the link-sent gate.
   *
   * Written on insert, and after that only by the repository's conditional updates (markLink*):
   * not updatable, so saving a check-in read before one of those can't write back its old value.
   */
  @Column(name = "link_status", nullable = true, updatable = false)
  @Enumerated(EnumType.STRING)
  open var linkStatus: CheckinLinkStatus? = null,

  @Column(name = "link_status_updated_at", nullable = true, updatable = false)
  open var linkStatusUpdatedAt: Instant? = null,

  /** Set only when a practitioner cancelled the check-in, not when the system did. */
  @Column(name = "cancelled_at", nullable = true)
  open var cancelledAt: Instant? = null,

  @Column(name = "cancelled_by", nullable = true)
  open var cancelledBy: String? = null,
) : V2BaseEntity() {
  /**
   * Whether this check-in takes its date, so no other check-in is created or scheduled for it:
   * one that was opened (whatever happened next), one whose invite couldn't be sent, or one a
   * practitioner cancelled (see [holdsCancelledDate]). Must match the SQL function
   * checkin_holds_date (changeset 99), which CheckinHoldsDateParityIT checks.
   */
  fun holdsDate(): Boolean = status in STATUSES_HOLDING_DATE ||
    linkStatus == CheckinLinkStatus.FAILED ||
    holdsCancelledDate()

  /**
   * Whether a practitioner cancelled this check-in after the schedule was last set, so its date
   * is held: no other check-in is created or scheduled for it until the practitioner sets the
   * schedule again.
   */
  fun holdsCancelledDate(): Boolean {
    if (status != CheckinStatus.CANCELLED || cancelledBy == null) return false
    val cancelledAt = cancelledAt ?: return false
    val scheduleUpdatedAt = offender.scheduleUpdatedAt ?: return true
    return cancelledAt > scheduleUpdatedAt
  }

  fun dto(
    personalDetails: ContactDetails? = null,
    videoUrl: java.net.URL? = null,
    snapshotUrl: java.net.URL? = null,
    checkinLogs: CheckinLogsDto = CheckinLogsDto(CheckinLogsHint.OMITTED, emptyList()),
    photoUrl: java.net.URL? = null,
    clock: Clock? = null,
    checkinWindow: Period = Period.ofDays(3),
  ): CheckinDto {
    var checkinStatus = status
    if (clock != null && status == CheckinStatus.CREATED && isPastSubmissionDate(clock, checkinWindow)) {
      checkinStatus = CheckinStatus.EXPIRED
    }

    return CheckinDto(
      uuid = uuid,
      crn = offender.crn,
      status = checkinStatus,
      dueDate = dueDate,
      createdAt = createdAt,
      createdBy = createdBy,
      submittedAt = submittedAt,
      reviewedAt = reviewedAt,
      reviewedBy = reviewedBy,
      checkinStartedAt = checkinStartedAt,
      autoIdCheck = autoIdCheck,
      autoIdCheckScore = autoIdCheckScore,
      livenessResult = livenessResult,
      livenessConfidence = livenessConfidence,
      livenessEnabled = livenessEnabled,
      manualIdCheck = manualIdCheck,
      riskFeedback = riskFeedback,
      sensitive = sensitive,
      surveyResponse = surveyResponse,
      personalDetails = personalDetails,
      videoUrl = videoUrl,
      snapshotUrl = snapshotUrl,
      checkinLogs = checkinLogs,
      photoUrl = photoUrl,
      cancelledAt = cancelledAt,
      cancelledBy = cancelledBy,
    )
  }
}

/**
 * Whether GOV.UK Notify accepted the check-in invite (the link). We don't get delivery receipts,
 * so [SENT] means accepted by Notify, not delivered.
 */
enum class CheckinLinkStatus {
  /** The check-in is live, the invite not yet accepted by Notify. */
  SENDING,

  /**
   * Notify accepted the invite. Published to NDelius as `link.delivered`. Also used, without telling
   * NDelius, when it's unknown whether Notify sent it (see CheckinLinkService.linkMaybeSent).
   */
  SENT,

  /** Notify rejected the invite, or it couldn't be sent (for example no contact details). Published to NDelius as `link.not_delivered`. */
  FAILED,
}

/** The last day a check-in due on [dueDate] can be completed, to 11:59pm. */
fun finalCheckinDate(dueDate: LocalDate, checkinWindow: Period): LocalDate = if (checkinWindow.days <= 1) {
  dueDate
} else {
  dueDate.plus(checkinWindow.minusDays(1))
}

fun OffenderCheckin.isPastSubmissionDate(clock: Clock, checkinWindow: Period): Boolean = finalCheckinDate(dueDate, checkinWindow) < clock.today()

/**
 * V2 Generic Notification Entity
 */
@Entity
@Table(
  name = "generic_notification_v2",
  indexes = [
    Index(name = "idx_notification_v2_offender", columnList = "offender_id", unique = false),
    Index(name = "idx_notification_v2_event_type", columnList = "event_type", unique = false),
    Index(name = "idx_notification_v2_reference", columnList = "reference", unique = false),
  ],
)
open class GenericNotification(
  @Column(name = "notification_id", unique = true, nullable = false)
  open var notificationId: UUID,

  @Column(name = "event_type", nullable = false, length = 100)
  open var eventType: String,

  @Column(name = "recipient_type", nullable = false, length = 50)
  open var recipientType: String, // OFFENDER or PRACTITIONER

  @Column(name = "channel", nullable = false, length = 50)
  open var channel: String, // SMS or EMAIL

  @Column(name = "offender_id", nullable = true)
  open var offenderId: Long? = null,

  @Column(name = "practitioner_id", nullable = true)
  open var practitionerId: String? = null,

  @Column(name = "status", nullable = true, length = 50)
  open var status: String? = null,

  @Column(name = "reference", nullable = false)
  open var reference: String,

  @Column(name = "template_id", nullable = true)
  open var templateId: String? = null,

  @Column(name = "created_at", nullable = false)
  open var createdAt: Instant,

  @Column(name = "sent_at", nullable = true)
  open var sentAt: Instant? = null,

  @Column(name = "updated_at", nullable = true)
  open var updatedAt: Instant? = null,

  @Column(name = "error_message", nullable = true, length = 1000)
  open var errorMessage: String? = null,
) : V2BaseEntity()

/**
 * V2 Event Audit Log Entity
 * Records all major events for reporting and analytics
 */
@Entity
@Table(
  name = "event_audit_log_v2",
  indexes = [
    Index(name = "idx_audit_v2_occurred_at", columnList = "occurred_at", unique = false),
    Index(name = "idx_audit_v2_event_type", columnList = "event_type", unique = false),
    Index(name = "idx_audit_v2_crn", columnList = "crn", unique = false),
    Index(name = "idx_audit_v2_practitioner", columnList = "practitioner_id", unique = false),
    Index(name = "idx_audit_v2_lau_code", columnList = "local_admin_unit_code", unique = false),
    Index(name = "idx_audit_v2_pdu_code", columnList = "pdu_code", unique = false),
    Index(name = "idx_audit_v2_provider_code", columnList = "provider_code", unique = false),
    Index(name = "idx_audit_v2_checkin_uuid", columnList = "checkin_uuid", unique = false),
    Index(name = "idx_audit_v2_checkin_status", columnList = "checkin_status", unique = false),
  ],
)
open class EventAudit(
  @Column(name = "event_type", nullable = false, length = 100)
  open var eventType: String,

  @Column(name = "occurred_at", nullable = false)
  open var occurredAt: Instant,

  @Column(name = "crn", nullable = false, length = 7)
  open var crn: String,

  @Column(name = "practitioner_id", nullable = true)
  open var practitionerId: String? = null,

  @Column(name = "local_admin_unit_code", nullable = true, length = 50)
  open var localAdminUnitCode: String? = null,

  @Column(name = "local_admin_unit_description", nullable = true)
  open var localAdminUnitDescription: String? = null,

  @Column(name = "pdu_code", nullable = true, length = 50)
  open var pduCode: String? = null,

  @Column(name = "pdu_description", nullable = true)
  open var pduDescription: String? = null,

  @Column(name = "provider_code", nullable = true, length = 50)
  open var providerCode: String? = null,

  @Column(name = "provider_description", nullable = true)
  open var providerDescription: String? = null,

  @Column(name = "checkin_uuid", nullable = true)
  open var checkinUuid: UUID? = null,

  @Column(name = "checkin_status", nullable = true, length = 50)
  open var checkinStatus: String? = null,

  @Column(name = "checkin_due_date", nullable = true)
  open var checkinDueDate: LocalDate? = null,

  @Column(name = "time_to_submit_hours", nullable = true, precision = 10, scale = 2)
  open var timeToSubmitHours: BigDecimal? = null,

  @Column(name = "time_to_review_hours", nullable = true, precision = 10, scale = 2)
  open var timeToReviewHours: BigDecimal? = null,

  @Column(name = "review_duration_hours", nullable = true, precision = 10, scale = 2)
  open var reviewDurationHours: BigDecimal? = null,

  @Column(name = "auto_id_check_result", nullable = true, length = 50)
  open var autoIdCheckResult: String? = null,

  @Column(name = "liveness_result", nullable = true, length = 10)
  open var livenessResult: String? = null,

  @Column(name = "manual_id_check_result", nullable = true, length = 50)
  open var manualIdCheckResult: String? = null,

  @Column(name = "notes", nullable = true, columnDefinition = "TEXT")
  open var notes: String? = null,

  @Column(name = "sensitive", nullable = false)
  open val sensitive: Boolean = false,

  /** Why online check ins were stopped, worded for the practitioner: fits '... because ((name)) ((reason))'. */
  @Column(name = "practitioner_message", nullable = true, columnDefinition = "TEXT")
  open var practitionerMessage: String? = null,
) : V2BaseEntity()

/**
 * V2 Job Log Entity
 * Separate from V1 job_log for complete decoupling
 */
@Entity
@Table(
  name = "job_log_v2",
  indexes = [
    Index(name = "idx_job_log_v2_created_at", columnList = "created_at"),
    Index(name = "idx_job_log_v2_job_type", columnList = "job_type"),
  ],
)
open class JobLog(
  @Column(name = "job_type", nullable = false)
  open var jobType: String,

  @Column(name = "created_at", nullable = false)
  open var createdAt: Instant,

  @Column(name = "ended_at", nullable = true)
  open var endedAt: Instant? = null,
) : V2BaseEntity()

/**
 * V2 Offender Event Log Entity
 * Separate from V1 offender_event_log for complete decoupling
 */
@Entity
@Table(
  name = "offender_event_log_v2",
  indexes = [
    Index(name = "idx_offender_event_log_v2_entry_type", columnList = "log_entry_type", unique = false),
    Index(name = "idx_offender_event_log_v2_checkin", columnList = "checkin", unique = false),
  ],
)
open class OffenderEventLog(
  @Column(name = "comment", nullable = true)
  open var comment: String,

  @Column(name = "sensitive", nullable = false)
  open var sensitive: Boolean = false,

  @Column(name = "created_at", nullable = true)
  open var createdAt: Instant,

  @Column(name = "log_entry_type", nullable = false)
  @Enumerated(EnumType.STRING)
  open var logEntryType: LogEntryType,

  @Column(name = "practitioner", nullable = true)
  open var practitioner: String,

  @Column(name = "uuid", nullable = false)
  open var uuid: UUID,

  @Column(name = "checkin", nullable = true)
  open var checkin: Long,

  @ManyToOne(cascade = [CascadeType.DETACH])
  @JoinColumn(name = "offender_id", referencedColumnName = "id", nullable = true)
  open var offender: Offender? = null,
) : V2BaseEntity()

/**
 * Feedback table
 */
@Entity
@Table(name = "feedback")
open class Feedback(
  @JdbcTypeCode(SqlTypes.JSON)
  @Column(nullable = false)
  open var feedback: Map<String, Any>,

  @Column(name = "created_at", nullable = false)
  open var createdAt: Instant,
) : V2BaseEntity()

@Embeddable
data class StatsSummaryId(
  @Column(name = "row_type")
  val rowType: String,

  @Column(name = "provider_code")
  val providerCode: String?,
)

@Immutable
@Entity
@Table(name = "total_feedback_monthly")
open class TotalFeedbackMonthly(

  @Id
  @Column(name = "month", nullable = false)
  open val month: LocalDate,

  @Column(name = "feedback_total", nullable = false)
  open val feedbackTotal: Long,

  @JdbcTypeCode(SqlTypes.JSON)
  @Column(name = "how_easy_counts", nullable = false, columnDefinition = "jsonb")
  open val howEasyCounts: Map<String, Long>,

  @JdbcTypeCode(SqlTypes.JSON)
  @Column(name = "how_easy_pct", nullable = false, columnDefinition = "jsonb")
  open val howEasyPct: Map<String, BigDecimal>,

  @JdbcTypeCode(SqlTypes.JSON)
  @Column(name = "getting_support_counts", nullable = false, columnDefinition = "jsonb")
  open val gettingSupportCounts: Map<String, Long>,

  @JdbcTypeCode(SqlTypes.JSON)
  @Column(name = "getting_support_pct", nullable = false, columnDefinition = "jsonb")
  open val gettingSupportPct: Map<String, BigDecimal>,

  @JdbcTypeCode(SqlTypes.JSON)
  @Column(name = "improvements_counts", nullable = false, columnDefinition = "jsonb")
  open val improvementsCounts: Map<String, Long>,

  @JdbcTypeCode(SqlTypes.JSON)
  @Column(name = "improvements_pct", nullable = false, columnDefinition = "jsonb")
  open val improvementsPct: Map<String, BigDecimal>,

  @JdbcTypeCode(SqlTypes.JSON)
  @Column(name = "helps_feel_supported_counts", nullable = false, columnDefinition = "jsonb")
  open val helpsFeelSupportedCounts: Map<String, Long>,

  @JdbcTypeCode(SqlTypes.JSON)
  @Column(name = "helps_feel_supported_pct", nullable = false, columnDefinition = "jsonb")
  open val helpsFeelSupportedPct: Map<String, BigDecimal>,

  @JdbcTypeCode(SqlTypes.JSON)
  @Column(name = "less_contact_needed_counts", nullable = false, columnDefinition = "jsonb")
  open val lessContactNeededCounts: Map<String, Long>,

  @JdbcTypeCode(SqlTypes.JSON)
  @Column(name = "less_contact_needed_pct", nullable = false, columnDefinition = "jsonb")
  open val lessContactNeededPct: Map<String, BigDecimal>,
)

data class TotalFeedbackSummary(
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
)

@Embeddable
data class StatsSummaryProviderMonthId(
  @Column(name = "row_type", nullable = false)
  val rowType: String,

  @Column(name = "month", nullable = false)
  val month: LocalDate,

  @Column(name = "provider_code", nullable = false)
  val providerCode: String, // empty string for ALL rows
)

@Immutable
@Entity
@Table(name = "stats_summary_provider_month")
open class StatsSummaryProviderMonth(

  @EmbeddedId
  open val id: StatsSummaryProviderMonthId,

  @Column(name = "provider_description")
  open val providerDescription: String?, // NULL for ALL rows

  @Column(name = "active_users", nullable = false)
  open val activeUsers: Long,

  @Column(name = "inactive_users", nullable = false)
  open val inactiveUsers: Long,

  @Column(name = "total_signed_up", nullable = false)
  open val totalSignedUp: Long,

  @Column(name = "completed_checkins", nullable = false)
  open val completedCheckins: Long,

  @Column(name = "not_completed_on_time", nullable = false)
  open val notCompletedOnTime: Long,

  @Column(name = "total_hours_to_complete", nullable = false)
  open val totalHoursToComplete: BigDecimal,

  @Column(name = "unique_checkin_crns", nullable = false)
  open val uniqueCheckinCrns: Long,

  @Column(name = "avg_hours_to_complete", nullable = false)
  open val avgHoursToComplete: BigDecimal,

  @Column(name = "avg_completed_checkins_per_person", nullable = false)
  open val avgCompletedCheckinsPerPerson: BigDecimal,

  @Column(name = "pct_active_users", nullable = false)
  open val pctActiveUsers: BigDecimal,

  @Column(name = "pct_inactive_users", nullable = false)
  open val pctInactiveUsers: BigDecimal,

  @Column(name = "pct_completed_checkins", nullable = false)
  open val pctCompletedCheckins: BigDecimal,

  @Column(name = "pct_expired_checkins", nullable = false)
  open val pctExpiredCheckins: BigDecimal,

  @Column(name = "updated_at", nullable = false)
  open val updatedAt: Instant,
)

@Entity
@Table(name = "migration_control")
open class MigrationControl(
  @Column(nullable = false)
  open var crn: String,
  @Column(name = "offender_events", nullable = false)
  open var offenderEvents: Boolean = false,
  @Column(name = "checkin_created", nullable = false)
  open var checkinCreated: Boolean = false,
  @Column(name = "checkin_submitted", nullable = false)
  open var checkinSubmitted: Boolean = false,
  @Column(name = "checkin_reviewed", nullable = false)
  open var checkinReviewed: Boolean = false,
  @Column(name = "checkin_expired", nullable = false)
  open var checkinExpired: Boolean = false,
) : V2BaseEntity()

@Entity
@Table(
  name = "setup_event_backfill_v2",
  indexes = [
    Index(name = "idx_setup_event_backfill_v2_offender", columnList = "offender_id", unique = true),
  ],
)
open class SetupEventBackfill(
  @Column(name = "offender_id", nullable = false, unique = true)
  open var offenderId: Long,

  @Column(name = "setup_row_created", nullable = false)
  open var setupRowCreated: Boolean = false,

  @Column(name = "event_sent", nullable = false)
  open var eventSent: Boolean = false,

  @Column(name = "event_sent_at", nullable = true)
  open var eventSentAt: Instant? = null,

  @Column(name = "created_at", nullable = false)
  open var createdAt: Instant,
) : V2BaseEntity()

@Entity
@Table(name = "migration_events_to_send")
open class MigrationEventsToSend(
  @Column()
  open var checkin: UUID,
  @Column(name = "sent_at")
  open var sentAt: Instant? = null,
  @Column
  open var notes: String? = null,
) : V2BaseEntity()

/**
 * Work list for resending check-in answers to NDelius as corrective notes (ESUP-1956).
 * Rows are seeded manually; the resend job drains rows where sent_at is null.
 */
@Entity
@Table(name = "checkin_note_resend")
open class CheckinNoteResend(
  @Column(nullable = false, unique = true)
  open var checkin: UUID,
  @Column(name = "annotation_uuid")
  open var annotationUuid: UUID? = null,
  @Column(name = "sent_at")
  open var sentAt: Instant? = null,
  @Column
  open var notes: String? = null,
) : V2BaseEntity()

enum class Language(@get:JsonValue val dbString: String) {
  ENGLISH("en-GB"),
  WELSH("cy-GB"),
  ;

  companion object {
    /**
     * value must be "en-GB" or "cy-GB"
     */
    @JvmStatic
    @JsonCreator
    fun fromString(value: String): Language = when (value) {
      "en-GB" -> ENGLISH
      "cy-GB" -> WELSH
      else -> throw IllegalArgumentException("Invalid Language value: $value")
    }
  }
}

enum class QuestionResponseFormat {
  TEXT,
  SINGLE_CHOICE,
  MULTIPLE_CHOICE,
  ;

  companion object {
    fun fromString(value: String): QuestionResponseFormat = when (value) {
      "TEXT" -> TEXT
      "SINGLE_CHOICE" -> SINGLE_CHOICE
      "MULTIPLE_CHOICE" -> MULTIPLE_CHOICE
      else -> throw IllegalArgumentException("Invalid QuestionResponseFormat value: $value")
    }
  }
}

@Entity
@Table(name = "question_list_assignment")
open class QuestionListAssignment(
  @Column("question_list_id", nullable = false)
  open var questionListId: Long,

  @Column("offender_id", nullable = false)
  open var offenderId: Long,

  @Column("checkin_id")
  open var checkinId: Long? = null,

  @Column(name = "created_at", nullable = false)
  open var created_at: Instant,

  @Column(name = "updated_at", nullable = false)
  open val updatedAt: Instant,
) : V2BaseEntity()

enum class OutboxItemType {
  OFFENDER_SETUP_COMPLETE,
  OFFENDER_DEACTIVATED,
  OFFENDER_REACTIVATED,
  CHECKIN_CREATED,
  CHECKIN_SUBMITTED,
  CHECKIN_REVIEWED,
  CHECKIN_EXPIRED,
  CHECKIN_ANNOTATED,
}

enum class OutboxItemStatus {
  INITIAL,
  SENT,
}

/**
 * Keeps track of the delivery status of NDelius messages.
 *
 * For the delivery status of GOV.UK Notify messages, see [GenericNotification].
 */
@Entity
@Table(name = "outbox_items")
open class OutboxItem(
  @Column("type", nullable = false)
  @Enumerated(EnumType.STRING)
  open var type: OutboxItemType,

  @Column("entity_id", nullable = false)
  open var entityId: Long,

  @Column("status")
  @Enumerated(EnumType.STRING)
  open var status: OutboxItemStatus,

  @Column("created_at", nullable = false)
  open var createdAt: Instant,

  @Column("updated_at", nullable = true)
  open var updatedAt: Instant? = null,
) : V2BaseEntity()

/** A check-in in one of these statuses was opened, so it takes its date (see [OffenderCheckin.holdsDate]). */
private val STATUSES_HOLDING_DATE = setOf(CheckinStatus.CREATED, CheckinStatus.SUBMITTED, CheckinStatus.REVIEWED, CheckinStatus.EXPIRED)
