package uk.gov.justice.digital.hmpps.esupervisionapi.v2

import jakarta.persistence.LockModeType
import jakarta.persistence.QueryHint
import org.springframework.cache.annotation.Cacheable
import org.springframework.data.domain.Page
import org.springframework.data.domain.Pageable
import org.springframework.data.jpa.repository.EntityGraph
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.jpa.repository.QueryHints
import org.springframework.data.repository.query.Param
import org.springframework.stereotype.Component
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import tools.jackson.core.type.TypeReference
import uk.gov.justice.digital.hmpps.esupervisionapi.utils.CRN
import uk.gov.justice.digital.hmpps.esupervisionapi.utils.logger
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.domain.CheckinMode
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.domain.ContactPreference
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.domain.ExternalUserId
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.domain.ManualIdVerificationResult
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.domain.OffenderStatus
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.question.replacePlaceholder
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.stats.AdditionalQuestionStats
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.stats.CheckinActivityStats
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.stats.CompletionDays
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.stats.DeviceUse
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.stats.LinkStats
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.stats.PractitionerTaskTimes
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.stats.RiskManagementStats
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.stats.SchedulingStats
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.stats.StatsProviderDto
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.stats.SubmitTimeDistributionDto
import java.lang.reflect.ParameterizedType
import java.math.BigDecimal
import java.sql.ResultSet
import java.time.Instant
import java.time.LocalDate
import java.util.Optional
import java.util.UUID
import java.util.stream.Stream

/**
 * Repository for V2 Offenders
 */
@Repository
interface OffenderRepository : JpaRepository<Offender, Long> {
  fun findByUuid(uuid: UUID): Optional<Offender>

  // Pilot cases: people in online check ins before the pilot cut-off (`in_pilot`), leaving out setups
  // that never completed (INITIAL). Practitioner ids are matched ignoring case, using the
  // upper(practitioner_id) indexes. See PilotPractitionerLookup.

  /** Is a pilot case allocated to [practitionerId] now? */
  @Query(
    """
    SELECT COUNT(o) > 0 FROM Offender o
    WHERE UPPER(o.practitionerId) = UPPER(:practitionerId) AND o.inPilot = true
      AND o.status <> uk.gov.justice.digital.hmpps.esupervisionapi.v2.domain.OffenderStatus.INITIAL
    """,
  )
  fun isAllocatedPilotCase(@Param("practitionerId") practitionerId: ExternalUserId): Boolean

  /** Did [practitionerId] ever set up a pilot case? */
  @Query(
    """
    SELECT COUNT(s) > 0 FROM OffenderSetup s
    WHERE UPPER(s.practitionerId) = UPPER(:practitionerId) AND s.offender.inPilot = true
      AND s.offender.status <> uk.gov.justice.digital.hmpps.esupervisionapi.v2.domain.OffenderStatus.INITIAL
    """,
  )
  fun hasSetUpPilotCase(@Param("practitionerId") practitionerId: ExternalUserId): Boolean

  /** Every practitioner a pilot case is allocated to now, upper-cased. */
  @Query(
    """
    SELECT DISTINCT UPPER(o.practitionerId) FROM Offender o
    WHERE o.inPilot = true AND o.status <> uk.gov.justice.digital.hmpps.esupervisionapi.v2.domain.OffenderStatus.INITIAL
    """,
  )
  fun findPilotCaseAllocatedPractitionerIds(): Set<String>

  /** Every practitioner who set up a pilot case, upper-cased. */
  @Query(
    """
    SELECT DISTINCT UPPER(s.practitionerId) FROM OffenderSetup s
    WHERE s.offender.inPilot = true AND s.offender.status <> uk.gov.justice.digital.hmpps.esupervisionapi.v2.domain.OffenderStatus.INITIAL
    """,
  )
  fun findPilotCaseSetupPractitionerIds(): Set<String>

  @Query("SELECT o.id AS id, o.uuid AS uuid, o.crn AS crn, o.status AS status FROM Offender o WHERE o.uuid = :uuid")
  fun findUpdateInfoByUuid(@Param("uuid") uuid: UUID): Optional<IOffenderUpdateInfo>

  interface IOffenderUpdateInfo {
    val id: Long
    val uuid: UUID
    val crn: CRN
    val status: OffenderStatus
  }

  /**
   * ESUP-2223 backfill: verified offenders with neither an upcoming (SCHEDULED) nor an open
   * (CREATED) check-in, in id order after [afterId].
   */
  @Query(
    """
    select o.id from offender_v2 o
    where o.status = 'VERIFIED' and o.id > :afterId
      and not exists (select 1 from offender_checkin_v2 c where c.offender_id = o.id and c.status in ('SCHEDULED', 'CREATED'))
    order by o.id
    limit :limit
    """,
    nativeQuery = true,
  )
  fun findIdsWithoutUpcomingCheckin(afterId: Long, limit: Int): List<Long>

  @Transactional(readOnly = true)
  fun findByCrn(crn: String): Optional<Offender>

  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("SELECT o FROM Offender o WHERE o.id = :offenderId")
  fun findByIdForUpdate(@Param("offenderId") offenderId: Long): Optional<Offender>

  @Modifying
  @Transactional
  @Query(
    nativeQuery = true,
    value = """
    UPDATE offender_v2 SET status = 'INACTIVE', updated_at = :updatedAt
    WHERE id = :id AND status = 'VERIFIED'
      AND current_event IS NOT DISTINCT FROM :expectedEvent
      AND (
        SELECT s.id FROM offender_setup_v2 s
        WHERE s.offender_id = :id
        ORDER BY s.created_at DESC, s.id DESC
        LIMIT 1
      ) IS NOT DISTINCT FROM :expectedSetupId
    """,
  )
  fun deactivateIfUnchanged(
    @Param("id") id: Long,
    @Param("expectedEvent") expectedEvent: Long?,
    @Param("expectedSetupId") expectedSetupId: Long?,
    @Param("updatedAt") updatedAt: Instant,
  ): Int

  @Modifying
  @Transactional
  @Query(
    """
    UPDATE Offender o
    SET o.currentEvent = :eventNumber, o.updatedAt = :updatedAt
    WHERE o.id = :offenderId
      AND o.status = :status
      AND o.currentEvent IS NULL
    """,
  )
  fun setCurrentEventIfMissing(
    @Param("offenderId") offenderId: Long,
    @Param("status") status: OffenderStatus,
    @Param("eventNumber") eventNumber: Long,
    @Param("updatedAt") updatedAt: Instant,
  ): Int

  @Query(
    """
    SELECT o FROM Offender o
    WHERE o.status = :status
      AND o.currentEvent IS NULL
      AND o.id > :afterId
    ORDER BY o.id ASC
    """,
  )
  fun findVerifiedWithoutCurrentEventAfterId(
    @Param("status") status: OffenderStatus,
    @Param("afterId") afterId: Long,
    pageable: Pageable,
  ): List<Offender>

  fun findAllByStatusAndIdGreaterThanOrderByIdAsc(status: OffenderStatus, id: Long, pageable: Pageable): List<Offender>

  /**
   * Locks the offender's row until the transaction ends, so stopping check-ins (which updates it)
   * waits for this transaction, and returns the offender's committed status. It doesn't flush
   * pending changes first, so it can't write anything the caller then decides not to save.
   */
  @Query("select cast(status as text) from offender_v2 where id = :id for update", nativeQuery = true)
  @QueryHints(QueryHint(name = "org.hibernate.flushMode", value = "COMMIT"))
  fun lockAndGetStatus(id: Long): String?

  /** The offender's status in the database, not a cached entity's. */
  @Query("select cast(status as text) from offender_v2 where id = :id", nativeQuery = true)
  @QueryHints(QueryHint(name = "org.hibernate.flushMode", value = "COMMIT"))
  fun findStatus(id: Long): String?

  /**
   * Update an offender based on new due_date and today's date.
   *
   * If update didn't happen, we should  not be creating a check-in
   */
  @Query(
    """
        with update_data as (
          select
           id,
           status,
           due_date,
           case 
              when status = 'CREATED' and due_date <> :newDueDate 
                then 'An active check-in already exists for a different date'
              when status in ('SUBMITTED', 'REVIEWED') and :newDueDate = :today and due_date = :today 
                then 'Questions must be assigned before the check-in due date'
              when :newDueDate < :today
                then 'Check-in due date cannot be in the past'
              when due_date > :today
                then 'A check-in cannot be created in the future' -- we assume this never happens, but for completeness...
              else NULL
           end as hint
          from offender_checkin_v2
          where offender_id = :offenderId
            and due_date > (cast(:today as date) - '3 day'::interval)
            -- an upcoming check-in moves with the schedule, and a cancelled one (possibly
            -- future-dated, if it was upcoming) is gone, so neither blocks a change
            and status not in ('SCHEDULED', 'CANCELLED')
        )
        update offender_v2 o
        set first_checkin = :newDueDate,
            updated_at = now(),
            schedule_updated_at = :scheduleUpdatedAt
        where o.id = :offenderId
          and :newDueDate >= :today
          and not exists (
            select 1 from update_data u
            where u.hint is not null
          )""",
    nativeQuery = true,
  )
  @Modifying
  fun maybeUpdate(offenderId: Long, newDueDate: LocalDate, today: LocalDate, scheduleUpdatedAt: Instant): Int

  @Query(
    value = """
    SELECT
        o.id as id, 
        o.crn as crn, 
        o.practitioner_id as practitionerId, 
        o.contact_preference as contactPreference,
        o.checkin_mode as checkinMode,
        o.current_event as currentEvent FROM offender_v2 o
    WHERE o.status = 'VERIFIED'
      AND (
        (o.checkin_mode = 'SCHEDULED'
          AND o.first_checkin IS NOT NULL
          AND o.first_checkin <= :lowerBoundInclusive
          AND MOD(CAST(:lowerBoundInclusive - o.first_checkin AS integer), CAST(EXTRACT(DAY FROM o.checkin_interval) AS integer)) = 0)
        OR (o.checkin_mode = 'AD_HOC' AND o.first_checkin IS NOT NULL AND o.first_checkin = :lowerBoundInclusive)
      )
      AND NOT EXISTS (
        SELECT 1 FROM offender_checkin_v2 c
        WHERE c.offender_id = o.id
          AND :lowerBoundInclusive <= c.due_date
          AND c.due_date < :upperBoundExclusive
          -- including one a practitioner cancelled, until they set the schedule again (changeset 99)
          AND checkin_holds_date(c, o)
      )
      AND o.id > coalesce(:lastOffenderId, 0)
    ORDER BY o.id
    FETCH FIRST :chunkSize ROWS ONLY
    """,
    nativeQuery = true,
  )
  fun findEligibleForCheckinCreation(
    lowerBoundInclusive: LocalDate,
    upperBoundExclusive: LocalDate,
    chunkSize: Int = 10,
    lastOffenderId: Long? = null,
  ): List<IOffenderCheckinCreationInfo>

  interface IOffenderCheckinCreationInfo : ActiveEvent {
    val id: Long
    val crn: CRN
    val practitionerId: ExternalUserId
    val contactPreference: ContactPreference
    val checkinMode: CheckinMode
    override val currentEvent: Long?
  }

  /**
   * Find offenders whose next checkin due date matches specific offsets from :today
   * - Status = VERIFIED
   * - Next checkin due date matches (today + 4)
   * - No reminder sent yet for the next checkin
   * - No (upcoming) question list assignment for the offender exists
   * - The practitioner hasn't cancelled the check-in on that date
   */
  @Query(
    value = """
      with the_offenders as (
          select o.*, qla.id as question_list_assignment_id, gn.id as generic_notification_id
          from offender_v2 o
          left join question_list_assignment qla
              on qla.offender_id = o.id and qla.checkin_id is null
          left join generic_notification_v2 gn
              on gn.offender_id = o.id
                     and gn.event_type = :notificationType
                     and gn.created_at >= :reminderWindowStart
          where o.status = 'VERIFIED'
          and (
            (o.checkin_mode = 'SCHEDULED'
              and o.first_checkin is not null
              and o.first_checkin != :today
              and MOD(CAST(((cast(:today as date) + '4 day'::interval)::date - o.first_checkin) AS integer), CAST(EXTRACT(DAY FROM o.checkin_interval) AS integer)) = 0)
            or (o.checkin_mode = 'AD_HOC' and o.first_checkin is not null and o.first_checkin = (cast(:today as date) + '4 day'::interval)::date)
          )
          -- no check-in will be created for a date the practitioner cancelled, so there is nothing to
          -- ask questions for (changeset 99)
          and not exists (
            select 1 from offender_checkin_v2 c
            where c.offender_id = o.id
              and c.due_date = (cast(:today as date) + '4 day'::interval)::date
              and checkin_holds_date(c, o)
          )
      )
      select * from the_offenders
      where question_list_assignment_id is null and generic_notification_id is null;
    """,
    nativeQuery = true,
  )
  fun findEligibleForPractitionerCustomQuestionsReminder(
    @Param("today") today: LocalDate,
    @Param("notificationType") notificationType: String,
    @Param("reminderWindowStart") reminderWindowStart: Instant,
  ): Stream<Offender>

  @Query(
    """
    SELECT o FROM Offender o
    JOIN MigrationControl mc ON mc.crn = o.crn
    WHERE EXISTS (
        SELECT 1 FROM EventAudit a
        WHERE a.crn = o.crn AND a.eventType = 'SETUP_COMPLETED'
        AND a.notes like '%Created by migration from V1%'
    )
""",
  )
  fun findMigratedWithoutAudit(pageable: Pageable): List<Offender>
}

interface LatestOffenderSetup {
  val offenderId: Long
  val setupPrimaryKey: Long
  val setupCounter: Int
}

/**
 * Repository for V2 Offender Setup
 */
@Repository
interface OffenderSetupRepository : JpaRepository<OffenderSetup, Long> {
  @EntityGraph(attributePaths = ["offender"])
  fun findByUuid(uuid: UUID): Optional<OffenderSetup>

  @Query(
    """
    SELECT s FROM OffenderSetup s
    WHERE s.offender = :offender
    ORDER BY s.createdAt DESC, s.id DESC
    LIMIT 1
  """,
  )
  fun findByOffender(offender: Offender): Optional<OffenderSetup>

  @Query(
    """
    SELECT DISTINCT ON (s.offender_id)
      s.offender_id AS "offenderId",
      s.id AS "setupPrimaryKey",
      s.setup_counter AS "setupCounter"
    FROM offender_setup_v2 s
    WHERE s.offender_id IN (:offenderIds)
    ORDER BY s.offender_id, s.created_at DESC, s.id DESC
  """,
    nativeQuery = true,
  )
  fun findLatestByOffenderIdIn(offenderIds: Collection<Long>): List<LatestOffenderSetup>

  /**
   * Creates a new setup record for the given offender and updates the
   * offender's status to VERIFIED only if the offender is INACTIVE.
   */
  @Query(
    """
      with updated_offender as (
            update offender_v2
            set status = 'VERIFIED'
            where status = 'INACTIVE' and id = :#{#offender.id}
            returning id, practitioner_id
        )
        insert into offender_setup_v2 (uuid, offender_id, practitioner_id, rationale, created_at, started_at)
        select uuid_generate_v4(), id, practitioner_id, :rationale, now(), now()
        from updated_offender
        returning *
  """,
    nativeQuery = true,
  )
  fun reactivateOffenderAndCreateSetup(offender: Offender, rationale: String?): Optional<OffenderSetup>
}

/**
 * Repository for V2 Checkins
 */
@Repository
interface OffenderCheckinRepository : JpaRepository<OffenderCheckin, Long> {
  @EntityGraph(attributePaths = ["offender"])
  fun findByUuid(uuid: UUID): Optional<OffenderCheckin>

  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @EntityGraph(attributePaths = ["offender"])
  @Query("select c from OffenderCheckin c where c.id = :checkinId")
  fun findByIdForUpdate(checkinId: Long): Optional<OffenderCheckin>

  fun findAllByOffenderAndStatus(offender: Offender, status: CheckinStatus): List<OffenderCheckin>

  /** Cancels the offender's check-ins in [status]. @return the ids of those it cancelled */
  @Query(
    """
    update offender_checkin_v2 set status = 'CANCELLED'
    where offender_id = :offenderId and status = cast(:status as offender_checkin_status_v2)
    returning id
    """,
    nativeQuery = true,
  )
  fun cancelForOffender(offenderId: Long, status: String): List<Long>

  @Query("""select c from OffenderCheckin c where c.id in :ids""")
  @EntityGraph(attributePaths = ["offender"])
  fun findAllByIds(ids: List<Long>): List<OffenderCheckin>

  @Query(
    """
    select o.crn
    from offender_checkin_v2 c
    join offender_v2 o on o.id = c.offender_id
    where c.id in :ids
     """,
    nativeQuery = true,
  )
  fun findCrnsByCheckinIds(ids: List<Long>): List<String>

  @Query(
    """
    UPDATE OffenderCheckin c
    SET c.status = :newStatus
    WHERE c.offender.id = :offenderId
      AND c.status = :currentStatus
    """,
  )
  @Modifying
  fun updateStatusForOffenderId(offenderId: Long, currentStatus: CheckinStatus, newStatus: CheckinStatus): Int

  @Query(
    """
    UPDATE OffenderCheckin c
    SET c.status = :newStatus
    WHERE c.id = :checkinId
      AND c.status = :currentStatus
    """,
  )
  @Modifying
  fun updateStatusForCheckinId(checkinId: Long, currentStatus: CheckinStatus, newStatus: CheckinStatus): Int

  @Query(
    """
    SELECT c FROM OffenderCheckin c
    JOIN FETCH c.offender
    WHERE c.status = 'CREATED'
      AND c.dueDate <= :expiryDate
    """,
  )
  fun findEligibleForExpiry(expiryDate: LocalDate): Stream<OffenderCheckin>

  @Query(
    """
    SELECT c FROM OffenderCheckin c
    JOIN FETCH c.offender o
    WHERE c.status = 'CREATED'
      AND c.dueDate = :checkinStartDate
      AND (c.linkStatus IS NULL OR c.linkStatus = 'SENT')
      AND NOT EXISTS (
          SELECT n FROM GenericNotification n
          WHERE n.offenderId = o.id
            AND n.eventType = :notificationType
            AND n.createdAt >= :checkinWindowStart
      )
    """,
  )
  fun findEligibleForReminder(
    @Param("checkinStartDate") checkinStartDate: LocalDate,
    @Param("notificationType") notificationType: String,
    @Param("checkinWindowStart") checkinWindowStart: Instant,
  ): Stream<OffenderCheckin>

  @Query(
    """
    SELECT c FROM OffenderCheckin c
    JOIN FETCH c.offender
    WHERE c.status IN ('SUBMITTED', 'REVIEWED')
      AND c.manualIdCheck in (:criteria)
      AND c.submittedAt <= :cutoff
      AND c.imageDeletedAt IS NULL
      AND c.id > :afterId
    ORDER BY c.id ASC
    """,
  )
  fun findEligibleForImageDeletion(criteria: Set<ManualIdVerificationResult>, cutoff: Instant, afterId: Long, pageable: Pageable): List<OffenderCheckin>

  // A person can have several check-in rows for one day, for example one cancelled by stopping
  // their check-ins and another created by restarting them, so lookups by day never assume one row.
  fun findAllByOffenderAndDueDate(offender: Offender, dueDate: LocalDate): List<OffenderCheckin>

  fun findAllByOffenderAndDueDateGreaterThanEqual(offender: Offender, dueDate: LocalDate): List<OffenderCheckin>

  @Query(
    """
    SELECT c FROM OffenderCheckin c
    WHERE c.offender.id = :offenderId
      AND c.dueDate = :dueDate
    """,
  )
  fun findAllByOffenderIdAndDueDate(offenderId: Long, dueDate: LocalDate): List<OffenderCheckin>

  /** The offenders' upcoming (SCHEDULED) check-ins due on [dueDate]. */
  @Query(
    """
    SELECT c FROM OffenderCheckin c
    JOIN FETCH c.offender
    WHERE c.offender.id IN :offenderIds
      AND c.dueDate = :dueDate
      AND c.status = 'SCHEDULED'
    """,
  )
  fun findScheduledForOffenders(offenderIds: Collection<Long>, dueDate: LocalDate): List<OffenderCheckin>

  /** ESUP-2223: the check-in's invite was accepted by GOV.UK Notify. Only from SENDING, so a repeat is a no-op. */
  @Query(
    "update offender_checkin_v2 set link_status = 'SENT', link_status_updated_at = :at where id = :id and link_status = 'SENDING'",
    nativeQuery = true,
  )
  @Modifying
  fun markLinkSent(id: Long, at: Instant): Int

  /**
   * ESUP-2223: the check-in's invite couldn't be sent. The check-in is cancelled rather than left
   * to be missed. Only from SENDING, so a repeat is a no-op.
   */
  @Query(
    "update offender_checkin_v2 set link_status = 'FAILED', link_status_updated_at = :at, status = 'CANCELLED' where id = :id and link_status = 'SENDING' and status = 'CREATED'",
    nativeQuery = true,
  )
  @Modifying
  fun markLinkFailed(id: Long, at: Instant): Int

  /** An activated upcoming check-in's invite is about to be sent. */
  @Query(
    "update offender_checkin_v2 set link_status = 'SENDING', link_status_updated_at = :at where id = :id",
    nativeQuery = true,
  )
  @Modifying
  fun markLinkSending(id: Long, at: Instant): Int

  /** Offenders whose upcoming (SCHEDULED) check-in's due date has passed without it being created. */
  @Query("SELECT c.offender.id FROM OffenderCheckin c WHERE c.status = 'SCHEDULED' AND c.dueDate < :today")
  fun findOffenderIdsWithScheduledBefore(today: LocalDate): List<Long>

  /**
   * ESUP-2223: locks the check-in row and returns its status in the database, not a cached entity's.
   * It doesn't flush first, so a change to the check-in pending in this transaction isn't counted.
   */
  @Query("select cast(status as text) from offender_checkin_v2 where id = :id for update", nativeQuery = true)
  @QueryHints(QueryHint(name = "org.hibernate.flushMode", value = "COMMIT"))
  fun lockAndGetStatus(id: Long): String?

  /**
   * ESUP-2223: locks the check-in row and returns its due date in the database if it's still
   * upcoming (SCHEDULED), else null. Doesn't flush first, as [lockAndGetStatus].
   */
  @Query("select due_date from offender_checkin_v2 where id = :id and status = 'SCHEDULED' for update", nativeQuery = true)
  @QueryHints(QueryHint(name = "org.hibernate.flushMode", value = "COMMIT"))
  fun lockAndGetScheduledDueDate(id: Long): LocalDate?

  /**
   * ESUP-2223: the offender's upcoming check-in, locked, so moving or cancelling it and activating
   * it (which locks it too) take turns. Refresh it: a cached copy may be out of date.
   */
  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("select c from OffenderCheckin c where c.offender = :offender and c.status = 'SCHEDULED'")
  fun findScheduledForUpdate(offender: Offender): OffenderCheckin?

  /**
   * ESUP-2128: a practitioner cancels the check-in, if it is still [expectedStatus]. Writes only the
   * cancellation columns, and [sensitive] can only set the flag, not clear it.
   * @return 1 if cancelled, 0 if its status had changed
   */
  @Modifying
  @Query(
    """
    UPDATE OffenderCheckin c
    SET c.status = uk.gov.justice.digital.hmpps.esupervisionapi.v2.CheckinStatus.CANCELLED,
        c.cancelledAt = :cancelledAt,
        c.cancelledBy = :cancelledBy,
        c.sensitive = CASE WHEN :sensitive = true THEN true ELSE c.sensitive END
    WHERE c.id = :id
      AND c.status = :expectedStatus
    """,
  )
  fun cancel(id: Long, expectedStatus: CheckinStatus, cancelledAt: Instant, cancelledBy: String, sensitive: Boolean): Int

  /** Whether the offender has a CREATED check-in for [dueDate] in the database. Doesn't flush first, as [lockAndGetStatus]. */
  @Query(
    "select exists(select 1 from offender_checkin_v2 where offender_id = :offenderId and due_date = :dueDate and status = 'CREATED')",
    nativeQuery = true,
  )
  @QueryHints(QueryHint(name = "org.hibernate.flushMode", value = "COMMIT"))
  fun existsCreated(offenderId: Long, dueDate: LocalDate): Boolean

  /** ESUP-2223: whether the offender has a check-in for [dueDate] whose invite failed. Doesn't flush first, as [lockAndGetStatus]. */
  @Query(
    "select exists(select 1 from offender_checkin_v2 where offender_id = :offenderId and due_date = :dueDate and link_status = 'FAILED')",
    nativeQuery = true,
  )
  @QueryHints(QueryHint(name = "org.hibernate.flushMode", value = "COMMIT"))
  fun existsLinkFailed(offenderId: Long, dueDate: LocalDate): Boolean

  @Query("select offender_id from offender_checkin_v2 where id = :id", nativeQuery = true)
  fun findOffenderId(id: Long): Long?

  /** Find all checkins by practitioner (created by), excluding upcoming (SCHEDULED) ones */
  @Query(
    """
    SELECT c FROM OffenderCheckin c
    JOIN FETCH c.offender o
    WHERE o.practitionerId = :practitionerId
      AND (:offenderUuid IS NULL OR o.uuid = :offenderUuid)
      AND c.status <> 'SCHEDULED'
    """,
  )
  fun findAllByCreatedBy(
    practitionerId: ExternalUserId,
    offenderUuid: UUID?,
    pageable: Pageable,
  ): Page<OffenderCheckin>

  /** Find checkins needing attention (SUBMITTED or EXPIRED without review) */
  @Query(
    """
    SELECT c FROM OffenderCheckin c
    JOIN FETCH c.offender o
    WHERE o.practitionerId = :practitionerId
      AND (:offenderUuid IS NULL OR o.uuid = :offenderUuid)
      AND (c.status = 'SUBMITTED' OR (c.status = 'EXPIRED' AND c.reviewedAt IS NULL))
    """,
  )
  fun findNeedsAttention(
    practitionerId: ExternalUserId,
    offenderUuid: UUID?,
    pageable: Pageable,
  ): Page<OffenderCheckin>

  /** Find reviewed checkins (REVIEWED or EXPIRED with review) */
  @Query(
    """
    SELECT c FROM OffenderCheckin c
    JOIN FETCH c.offender o
    WHERE o.practitionerId = :practitionerId
      AND (:offenderUuid IS NULL OR o.uuid = :offenderUuid)
      AND (c.status = 'REVIEWED' OR (c.status = 'EXPIRED' AND c.reviewedAt IS NOT NULL))
    """,
  )
  fun findReviewed(
    practitionerId: ExternalUserId,
    offenderUuid: UUID?,
    pageable: Pageable,
  ): Page<OffenderCheckin>

  /** Find checkins awaiting offender submission (CREATED) */
  @Query(
    """
    SELECT c FROM OffenderCheckin c
    JOIN FETCH c.offender o
    WHERE o.practitionerId = :practitionerId
      AND (:offenderUuid IS NULL OR o.uuid = :offenderUuid)
      AND c.status = 'CREATED'
    """,
  )
  fun findAwaitingCheckin(
    practitionerId: ExternalUserId,
    offenderUuid: UUID?,
    pageable: Pageable,
  ): Page<OffenderCheckin>

  @Query(
    """
    SELECT c FROM OffenderCheckin c
    JOIN Offender o ON o = c.offender
    JOIN MigrationControl mc ON mc.crn = o.crn
    WHERE c.status = :status
    AND EXISTS (
        SELECT 1 FROM EventAudit a
        WHERE a.checkinUuid = c.uuid
        AND a.notes like '%Created by migration from V1%'
    )
""",
  )
  fun findMigratedByStatus(status: CheckinStatus, pageable: Pageable): List<OffenderCheckin>

  /** Returns the inserted checkin, or null if a CREATED checkin already exists for this offender and due date. */
  @Query(
    """
    INSERT INTO offender_checkin_v2 (uuid, offender_id, status, due_date, created_at, created_by, link_status, link_status_updated_at)
    VALUES (:#{#checkin.uuid}, :#{#checkin.offender.id}, :#{#checkin.status.name()}, :#{#checkin.dueDate}, :#{#checkin.createdAt}, :#{#checkin.createdBy},
      :#{#checkin.linkStatus?.name()}, :#{#checkin.linkStatusUpdatedAt})
    ON CONFLICT (offender_id, due_date) WHERE status = 'CREATED'
    DO NOTHING
    RETURNING id
    """,
    nativeQuery = true,
  )
  fun maybeInsert(checkin: OffenderCheckin): Long?
}

/**
 * Repository for V2 Generic Notifications
 */
@Repository
interface GenericNotificationRepository : JpaRepository<GenericNotification, Long> {
  @Query(
    """
      SELECT COUNT(n) > 0 
      FROM GenericNotification n 
      WHERE n.offenderId = :#{#offender.id}
        AND n.eventType = :eventType 
        AND n.createdAt >= :cutoffTime
  """,
  )
  @Transactional(readOnly = true)
  fun hasNotificationBeenSent(
    offender: Offender,
    eventType: String,
    cutoffTime: Instant,
  ): Boolean
}

/**
 * Repository for V2 Event Audit Log
 */
@Repository
interface EventAuditRepository : JpaRepository<EventAudit, Long> {
  fun findAllByEventType(eventType: String): List<EventAudit>

  @Query(
    """
    SELECT a FROM EventAudit a
    WHERE a.crn in :crns
    ORDER BY a.occurredAt
    """,
  )
  fun findByCrnOrderByOccurredAt(crns: Set<String>): List<EventAudit>
}

/**
 * Repository for V2 Job Log
 * Separate from V1 job_log for complete decoupling
 */
@Repository
interface JobLogRepository : JpaRepository<JobLog, Long> {
  fun existsByJobTypeAndCreatedAtGreaterThanEqual(jobType: String, createdAt: Instant): Boolean

  fun existsByJobTypeAndCreatedAtGreaterThanEqualAndEndedAtIsNull(jobType: String, createdAt: Instant): Boolean
}

enum class LogEntryType {
  OFFENDER_SETUP_COMPLETE,
  OFFENDER_DEACTIVATED,
  OFFENDER_CHECKIN_NOT_SUBMITTED,
  OFFENDER_CHECKIN_REVIEW_SUBMITTED,
  OFFENDER_CHECKIN_ANNOTATED,
  OFFENDER_CHECKIN_RESCHEDULED,
  OFFENDER_CHECKIN_OUTSIDE_ACCESS,
  OFFENDER_CHECKIN_LIVENESS_FAILED,
  OFFENDER_CHECKIN_FACE_MATCH_FAILED,
  OFFENDER_CHECKIN_CANCELLED,
}

/**
 * Repository for V2 offender event Log
 * Separate from V1 offender_event_log for complete decoupling
 */
@Repository
interface OffenderEventLogRepository : JpaRepository<OffenderEventLog, Long> {
  @Query(
    """
    select 
        e.uuid as uuid,
        e.comment as notes,
        e.createdAt as createdAt,
        e.logEntryType as logEntryType,
        e.practitioner as practitioner,
        c.uuid as checkin
    from OffenderEventLog e
    left join OffenderCheckin c on e.checkin = c.id
    where e.checkin is not null and c = :checkin and e.logEntryType in :ofType
    order by e.createdAt desc
  """,
  )
  fun findAllCheckinEvents(checkin: OffenderCheckin, ofType: Set<LogEntryType>): List<IOffenderCheckinLogEntryDto>

  @Query(
    """
          select 
        e.uuid as uuid,
        e.comment as notes,
        e.createdAt as createdAt,
        e.logEntryType as logEntryType,
        e.practitioner as practitioner,
        c.uuid as checkin
    from OffenderEventLog e
    left join OffenderCheckin c on e.checkin = c.id
    where e.uuid = :uuid and e.checkin is not null 
    """,
  )
  fun findCheckinLogByUuid(uuid: UUID): Optional<IOffenderCheckinLogEntryDto>

  fun findByUuid(uuid: UUID): Optional<OffenderEventLog>
}

/**
 * Repository for Feedback
 */
@Repository
interface FeedbackRepository : JpaRepository<Feedback, Long>

/**
 * Repository for Monthly Feedback Stats
 */
@Repository
interface TotalFeedbackMonthlyRepository : JpaRepository<TotalFeedbackMonthly, LocalDate>

@Component
class StatsSummaryRepository(
  private val jdbcTemplate: org.springframework.jdbc.core.JdbcTemplate,
  private val objectMapper: tools.jackson.databind.ObjectMapper,
) {
  /**
   * Counts distinct people and check-ins over the whole period. Schedule modes reflect the
   * current verified population because the offender table stores only the latest mode.
   */
  fun getCheckinActivity(fromMonth: LocalDate, toMonth: LocalDate): Map<String?, CheckinActivityStats> = jdbcTemplate.query(
    """
    WITH activity AS (
      SELECT COALESCE(e.provider_code, prior.provider_code) AS provider_code,
             e.crn, e.checkin_uuid, e.event_type, NULL AS checkin_mode
      FROM event_audit_log_v2 e
      LEFT JOIN LATERAL (
        SELECT p.provider_code
        FROM event_audit_log_v2 p
        WHERE e.provider_code IS NULL AND p.crn = e.crn AND p.provider_code IS NOT NULL
          AND p.occurred_at <= e.occurred_at
        ORDER BY p.occurred_at DESC, p.id DESC
        LIMIT 1
      ) prior ON TRUE
      WHERE e.occurred_at >= (CAST(? AS TIMESTAMP) AT TIME ZONE 'Europe/London')
        AND e.occurred_at < (CAST(? AS TIMESTAMP) AT TIME ZONE 'Europe/London')
        AND e.event_type IN (
          'CHECKIN_CANCELLED', 'OFFENDER_DEACTIVATED', 'OFFENDER_REACTIVATED',
          'OFFENDER_AUTO_DEACTIVATED_CONTACT_SUSPENDED', 'OFFENDER_AUTO_DEACTIVATED_NO_ACTIVE_EVENTS',
          'OFFENDER_AUTO_DEACTIVATED_SELECTED_EVENT_NO_LONGER_ACTIVE', 'OFFENDER_AUTO_DEACTIVATED_INELIGIBLE'
        )
      UNION ALL
      SELECT latest.provider_code, o.crn, NULL, NULL, CAST(o.checkin_mode AS TEXT)
      FROM offender_v2 o
      JOIN LATERAL (
        SELECT e.provider_code
        FROM event_audit_log_v2 e
        WHERE e.crn = o.crn AND e.provider_code IS NOT NULL
        ORDER BY e.occurred_at DESC, e.id DESC
        LIMIT 1
      ) latest ON TRUE
      WHERE o.status = 'VERIFIED'
    )
    SELECT provider_code,
           COUNT(DISTINCT checkin_uuid) FILTER (WHERE event_type = 'CHECKIN_CANCELLED') AS cancelled,
           COUNT(DISTINCT crn) FILTER (WHERE event_type LIKE 'OFFENDER_AUTO_DEACTIVATED_%') AS automatically_stopped,
           COUNT(DISTINCT crn) FILTER (WHERE event_type = 'OFFENDER_DEACTIVATED') AS practitioner_stopped,
           COUNT(DISTINCT crn) FILTER (WHERE event_type = 'OFFENDER_REACTIVATED') AS restarted,
           COUNT(DISTINCT crn) FILTER (WHERE checkin_mode = 'SCHEDULED') AS recurring,
           COUNT(DISTINCT crn) FILTER (WHERE checkin_mode = 'AD_HOC') AS ad_hoc
    FROM activity
    WHERE provider_code <> 'XXX'
    GROUP BY GROUPING SETS ((provider_code), ())
    """,
    { rs, _ ->
      rs.getString("provider_code") to CheckinActivityStats(
        checkinsCancelledByPractitioner = rs.getLong("cancelled"),
        peopleAutomaticallyStopped = rs.getLong("automatically_stopped"),
        peopleStoppedByPractitioner = rs.getLong("practitioner_stopped"),
        peopleRestartedByPractitioner = rs.getLong("restarted"),
        peopleOnRecurringCheckins = rs.getLong("recurring"),
        peopleOnAdHocCheckins = rs.getLong("ad_hoc"),
      )
    },
    fromMonth,
    toMonth,
  ).toMap()

  /**
   * @param fromMonth inclusive
   * @param toMonth exclusive
   */
  fun getFeedbackSummary(fromMonth: LocalDate, toMonth: LocalDate): TotalFeedbackSummary {
    require(fromMonth.isBefore(toMonth))

    return jdbcTemplate.queryForObject(
      "select * from get_total_feedback_summary(?, ?)",
      { rs, _ ->
        TotalFeedbackSummary(
          feedbackTotal = rs.getLong("feedback_total"),
          howEasyCounts = parseJsonMap(rs.getString("how_easy_counts")),
          howEasyPct = parseJsonBigDecimalMap(rs.getString("how_easy_pct")),
          gettingSupportCounts = parseJsonMap(rs.getString("getting_support_counts")),
          gettingSupportPct = parseJsonBigDecimalMap(rs.getString("getting_support_pct")),
          improvementsCounts = parseJsonMap(rs.getString("improvements_counts")),
          improvementsPct = parseJsonBigDecimalMap(rs.getString("improvements_pct")),
          helpsFeelSupportedCounts = parseJsonMap(rs.getString("helps_feel_supported_counts")),
          helpsFeelSupportedPct = parseJsonBigDecimalMap(rs.getString("helps_feel_supported_pct")),
          lessContactNeededCounts = parseJsonMap(rs.getString("less_contact_needed_counts")),
          lessContactNeededPct = parseJsonBigDecimalMap(rs.getString("less_contact_needed_pct")),
        )
      },
      fromMonth,
      toMonth,
    )!!
  }

  /**
   * Guaranteed to always return at least one row.
   *
   * When no stats data is available and `rowType` is `PROVIDER`, a catch-all row is returned with provider code `ALL`.
   *
   * @param fromMonth inclusive
   * @param toMonth exclusive
   */
  fun getSummary(fromMonth: LocalDate, toMonth: LocalDate, rowType: String): List<StatsProviderDto> {
    require(rowType == "ALL" || rowType == "PROVIDER")
    require(fromMonth.isBefore(toMonth))
    return jdbcTemplate.query(
      "select * from get_summary(?, ?, ?)",
      { rs, _ ->
        StatsProviderDto(
          providerCode = rs.getString("provider_code"),
          totalSignedUp = rs.getLong("total_signed_up"),
          totalActiveUsers = rs.getLong("total_active_users"),
          totalInactiveUsers = rs.getLong("total_inactive_users"),
          signedUp = rs.getLong("signed_up"),
          activeUsers = rs.getLong("active_users"),
          inactiveUsers = rs.getLong("inactive_users"),
          completedCheckins = rs.getLong("completed_checkins"),
          notCompletedOnTime = rs.getLong("expired_checkins"),
          avgHoursToComplete = rs.getBigDecimal("avg_hours_to_complete").toDouble(),
          avgCompletedCheckinsPerPerson = rs.getBigDecimal("avg_checkins_completed_per_person").toDouble(),
          pctTotalActiveUsers = rs.getBigDecimal("pct_active_users_total").toDouble(),
          pctTotalInactiveUsers = rs.getBigDecimal("pct_inactive_users_total").toDouble(),
          pctActiveUsers = rs.getBigDecimal("pct_active_users").toDouble(),
          pctInactiveUsers = rs.getBigDecimal("pct_inactive_users").toDouble(),
          pctCompletedCheckins = rs.getBigDecimal("pct_completed_checkins").toDouble(),
          pctExpiredCheckins = rs.getBigDecimal("pct_expired_checkins").toDouble(),
          providerDescription = if (rowType == "ALL") "" else rs.getString("provider_description"),
          pctSignedUpOfTotal = rs.getBigDecimal("pct_signed_up").toDouble(),
          updatedAt = rs.getTimestamp("updated_at").toInstant(),
        )
      },
      fromMonth,
      toMonth,
      rowType,
    )
  }

  /**
   * Median and 90th percentile of time-to-submit, plus the count of "delayed" submissions (start->submit gap
   * exceeding [DELAYED_SUBMISSION_THRESHOLD_HOURS]). Returns one row per provider plus an all row.
   *
   * Cached (on fromMonth/toMonth) to avoid a full event_audit_log_v2 scan on every request - TTL 6h
   */
  @Cacheable("stats.submit-time-distribution")
  fun getSubmitTimeDistribution(
    fromMonth: LocalDate,
    toMonth: LocalDate,
  ): List<SubmitTimeDistributionDto> {
    require(fromMonth.isBefore(toMonth))
    val sql = """
      SELECT
        COALESCE(provider_code, 'ALL') AS provider_code,
        COALESCE(percentile_cont(0.5) WITHIN GROUP (ORDER BY time_to_submit_hours) FILTER (WHERE time_to_submit_hours <= ${DELAYED_SUBMISSION_THRESHOLD_HOURS}), 0) AS median_hours,
        COALESCE(percentile_cont(0.9) WITHIN GROUP (ORDER BY time_to_submit_hours) FILTER (WHERE time_to_submit_hours <= ${DELAYED_SUBMISSION_THRESHOLD_HOURS}), 0) AS p90_hours,
        COUNT(*) FILTER (WHERE time_to_submit_hours > ?) AS delayed_submissions
      FROM event_audit_log_v2
      WHERE event_type = 'CHECKIN_SUBMITTED'
        AND occurred_at >= ?
        AND occurred_at < ?
        AND provider_code <> 'XXX'
        AND provider_code IS NOT NULL
        AND time_to_submit_hours IS NOT NULL
      GROUP BY GROUPING SETS ((), (provider_code))
    """.trimIndent()
    return jdbcTemplate.query(
      sql,
      { rs, _ ->
        SubmitTimeDistributionDto(
          providerCode = rs.getString("provider_code"),
          medianHoursToComplete = rs.getBigDecimal("median_hours").toDouble(),
          p90HoursToComplete = rs.getBigDecimal("p90_hours").toDouble(),
          delayedSubmissions = rs.getLong("delayed_submissions"),
        )
      },
      DELAYED_SUBMISSION_THRESHOLD_HOURS,
      fromMonth,
      toMonth,
    )
  }

  /**
   * Average practitioner task times, keyed by provider code (or "ALL"):
   * - registering a person: setup start -> SETUP_COMPLETED. Setups without a (plausible) start time are ignored
   * - submission -> review started, and review started -> reviewed, from CHECKIN_REVIEWED events
   *
   * A value is null when there is no data for it.
   *
   * Cached (on fromMonth/toMonth) - TTL 6h
   */
  @Cacheable("stats.practitioner-task-times")
  fun getPractitionerTaskTimes(fromMonth: LocalDate, toMonth: LocalDate): Map<String?, PractitionerTaskTimes> {
    require(fromMonth.isBefore(toMonth))

    val registerSql = """
      SELECT COALESCE(provider_code, 'ALL') AS provider_code, GROUPING(provider_code) AS is_total, AVG(hours) AS avg_hours
      FROM (
        SELECT e.provider_code, EXTRACT(EPOCH FROM (e.occurred_at - s.started_at)) / 3600.0 AS hours
        FROM event_audit_log_v2 e
        JOIN offender_v2 o ON o.crn = e.crn
        JOIN LATERAL (
          SELECT started_at FROM offender_setup_v2
          WHERE offender_id = o.id AND created_at <= e.occurred_at
          ORDER BY created_at DESC, id DESC
          LIMIT 1
        ) s ON TRUE
        WHERE e.event_type = 'SETUP_COMPLETED'
          AND e.occurred_at >= (CAST(? AS TIMESTAMP) AT TIME ZONE 'Europe/London')
          AND e.occurred_at < (CAST(? AS TIMESTAMP) AT TIME ZONE 'Europe/London')
          AND e.provider_code <> 'XXX'
          AND e.provider_code IS NOT NULL
      ) setups
      WHERE hours > 0 AND hours <= ?
      GROUP BY GROUPING SETS ((), (provider_code))
    """.trimIndent()
    val registerByProvider = jdbcTemplate.query(
      registerSql,
      { rs, _ -> rs.statsKey() to rs.getBigDecimal("avg_hours")?.toDouble() },
      fromMonth,
      toMonth,
      MAX_REGISTRATION_HOURS,
    ).toMap()

    val reviewSql = """
      SELECT
        COALESCE(provider_code, 'ALL') AS provider_code,
        GROUPING(provider_code) AS is_total,
        AVG(time_to_review_hours) AS avg_submission_to_review,
        AVG(review_duration_hours) AS avg_review_duration
      FROM event_audit_log_v2
      WHERE event_type = 'CHECKIN_REVIEWED'
        AND occurred_at >= (CAST(? AS TIMESTAMP) AT TIME ZONE 'Europe/London')
        AND occurred_at < (CAST(? AS TIMESTAMP) AT TIME ZONE 'Europe/London')
        AND provider_code <> 'XXX'
        AND provider_code IS NOT NULL
      GROUP BY GROUPING SETS ((), (provider_code))
    """.trimIndent()
    val reviewByProvider = jdbcTemplate.query(
      reviewSql,
      { rs, _ ->
        rs.statsKey() to Pair(
          rs.getBigDecimal("avg_submission_to_review")?.toDouble(),
          rs.getBigDecimal("avg_review_duration")?.toDouble(),
        )
      },
      fromMonth,
      toMonth,
    ).toMap()

    return (registerByProvider.keys + reviewByProvider.keys).associateWith { provider ->
      PractitionerTaskTimes(
        avgHoursToRegister = registerByProvider[provider],
        avgHoursFromSubmissionToReview = reviewByProvider[provider]?.first,
        avgHoursToReview = reviewByProvider[provider]?.second,
      )
    }
  }

  /**
   * Completed check-ins by the day they were submitted: day 1 is the due date (when the check-in window opens),
   * then the following two days (the submission window is 72h). Submissions outside days 1-3 should not happen and
   * are ignored, so the three days always make up the whole. Keyed by provider code (null for the total).
   *
   * Cached (on fromMonth/toMonth) - TTL 6h
   */
  @Cacheable("stats.completion-days")
  fun getCompletionDays(fromMonth: LocalDate, toMonth: LocalDate): Map<String?, CompletionDays> {
    require(fromMonth.isBefore(toMonth))
    val sql = """
      SELECT
        COALESCE(provider_code, 'ALL') AS provider_code,
        GROUPING(provider_code) AS is_total,
        COUNT(*) FILTER (WHERE day = 1) AS day1,
        COUNT(*) FILTER (WHERE day = 2) AS day2,
        COUNT(*) FILTER (WHERE day = 3) AS day3,
        COUNT(*) FILTER (WHERE day BETWEEN 1 AND 3) AS total_completed
      FROM (
        SELECT provider_code, ((occurred_at AT TIME ZONE 'Europe/London')::date - checkin_due_date + 1) AS day
        FROM event_audit_log_v2
        WHERE event_type = 'CHECKIN_SUBMITTED'
          AND occurred_at >= (CAST(? AS TIMESTAMP) AT TIME ZONE 'Europe/London')
          AND occurred_at < (CAST(? AS TIMESTAMP) AT TIME ZONE 'Europe/London')
          AND checkin_due_date IS NOT NULL
          AND provider_code <> 'XXX'
          AND provider_code IS NOT NULL
      ) submissions
      GROUP BY GROUPING SETS ((), (provider_code))
    """.trimIndent()
    return jdbcTemplate.query(
      sql,
      { rs, _ ->
        rs.statsKey() to CompletionDays(
          day1 = rs.getLong("day1"),
          day2 = rs.getLong("day2"),
          day3 = rs.getLong("day3"),
          totalCompleted = rs.getLong("total_completed"),
        )
      },
      fromMonth,
      toMonth,
    ).toMap()
  }

  /**
   * Completed check-ins by the device used, as reported by the check-in UI in the survey (`device.deviceType`).
   * Check-ins without a recognised device type count as data missing. Keyed by provider code (null for the total).
   *
   * Cached (on fromMonth/toMonth) - TTL 6h
   */
  @Cacheable("stats.device-use")
  fun getDeviceUse(fromMonth: LocalDate, toMonth: LocalDate): Map<String?, DeviceUse> {
    require(fromMonth.isBefore(toMonth))
    val sql = """
      SELECT
        COALESCE(provider_code, 'ALL') AS provider_code,
        GROUPING(provider_code) AS is_total,
        COUNT(*) FILTER (WHERE device_type = 'Smartphone') AS smartphone,
        COUNT(*) FILTER (WHERE device_type = 'Tablet') AS tablet,
        COUNT(*) FILTER (WHERE device_type = 'Desktop/Laptop') AS desktop_or_laptop,
        COUNT(*) FILTER (WHERE device_type IS NULL OR device_type NOT IN ('Smartphone', 'Tablet', 'Desktop/Laptop')) AS data_missing
      FROM (
        SELECT e.provider_code, c.survey_response -> 'device' ->> 'deviceType' AS device_type
        FROM event_audit_log_v2 e
        JOIN offender_checkin_v2 c ON c.uuid = e.checkin_uuid
        WHERE e.event_type = 'CHECKIN_SUBMITTED'
          AND e.occurred_at >= (CAST(? AS TIMESTAMP) AT TIME ZONE 'Europe/London')
          AND e.occurred_at < (CAST(? AS TIMESTAMP) AT TIME ZONE 'Europe/London')
          AND e.provider_code <> 'XXX'
          AND e.provider_code IS NOT NULL
      ) submissions
      GROUP BY GROUPING SETS ((), (provider_code))
    """.trimIndent()
    return jdbcTemplate.query(
      sql,
      { rs, _ ->
        rs.statsKey() to DeviceUse(
          smartphone = rs.getLong("smartphone"),
          tablet = rs.getLong("tablet"),
          desktopOrLaptop = rs.getLong("desktop_or_laptop"),
          dataMissing = rs.getLong("data_missing"),
        )
      },
      fromMonth,
      toMonth,
    ).toMap()
  }

  /**
   * Risk management figures over the check-ins submitted in the period, keyed by provider code (null for the total).
   *
   * - "items that need attention" follow the flagging used for the practitioner notification: the survey flags
   *   (see [CheckinDto.flaggedResponses], for survey versions with flagging) plus one if the automated ID check
   *   did not match
   * - ID / liveness check failed: the system recorded a result other than a match / live
   * - photo review mismatch: the practitioner's manual ID check disagrees with the automated one, where a manual
   *   match with concern counts as a match and a missing or non-matching automated result as no match
   * - concerning image / unexpected person: manual ID check of match with concern / no match
   *
   * Cached (on fromMonth/toMonth) - TTL 6h
   */
  @Cacheable("stats.risk-management")
  fun getRiskManagement(fromMonth: LocalDate, toMonth: LocalDate): Map<String?, RiskManagementStats> {
    require(fromMonth.isBefore(toMonth))
    val versions = flaggableSurveyVersions.toList()
    val versionPlaceholders = versions.joinToString(", ") { "?" }
    val sql = """
      SELECT
        COALESCE(provider_code, 'ALL') AS provider_code,
        GROUPING(provider_code) AS is_total,
        COUNT(*) AS submitted,
        COUNT(*) FILTER (WHERE risk_feedback IS TRUE) AS help_yes,
        COUNT(*) FILTER (WHERE risk_feedback IS FALSE) AS help_no,
        COUNT(*) FILTER (WHERE risk_feedback IS NULL AND reviewed_at IS NOT NULL) AS help_not_answered,
        COUNT(*) FILTER (WHERE risk_feedback IS NULL AND reviewed_at IS NULL) AS help_data_missing,
        COUNT(*) FILTER (WHERE flags > 0) AS needing_attention,
        COALESCE(SUM(flags), 0) AS items,
        COUNT(*) FILTER (WHERE auto_id_check IS NOT NULL AND auto_id_check <> 'MATCH') AS id_failed,
        COUNT(*) FILTER (WHERE liveness_result IS NOT NULL AND liveness_result <> 'LIVE') AS liveness_failed,
        COUNT(*) FILTER (WHERE manual_id_check IS NOT NULL AND (auto_id_check IS NOT DISTINCT FROM 'MATCH') <> (manual_id_check <> 'NO_MATCH')) AS mismatch,
        COUNT(*) FILTER (WHERE manual_id_check = 'MATCH_WITH_CONCERN') AS concerning,
        COUNT(*) FILTER (WHERE manual_id_check = 'NO_MATCH') AS unexpected
      FROM (
        SELECT e.provider_code, c.risk_feedback, c.reviewed_at, c.auto_id_check, c.liveness_result, c.manual_id_check,
          (CASE WHEN c.auto_id_check IS DISTINCT FROM 'MATCH' THEN 1 ELSE 0 END)
          + (CASE WHEN c.survey_response ->> 'version' IN ($versionPlaceholders) THEN
              (CASE WHEN c.survey_response ->> 'mentalHealth' IN ('NOT_GREAT', 'STRUGGLING') THEN 1 ELSE 0 END)
              + (CASE WHEN COALESCE(jsonb_typeof(c.survey_response -> 'assistance'), 'null') <> 'null'
                       AND c.survey_response -> 'assistance' <> '["NO_HELP"]'::jsonb THEN 1 ELSE 0 END)
              + (CASE WHEN c.survey_response ->> 'callback' = 'YES' THEN 1 ELSE 0 END)
            ELSE 0 END) AS flags
        FROM event_audit_log_v2 e
        JOIN offender_checkin_v2 c ON c.uuid = e.checkin_uuid
        WHERE e.event_type = 'CHECKIN_SUBMITTED'
          AND e.occurred_at >= (CAST(? AS TIMESTAMP) AT TIME ZONE 'Europe/London')
          AND e.occurred_at < (CAST(? AS TIMESTAMP) AT TIME ZONE 'Europe/London')
          AND e.provider_code <> 'XXX'
          AND e.provider_code IS NOT NULL
      ) submissions
      GROUP BY GROUPING SETS ((), (provider_code))
    """.trimIndent()
    return jdbcTemplate.query(
      sql,
      { rs, _ ->
        rs.statsKey() to RiskManagementStats(
          submitted = rs.getLong("submitted"),
          helpYes = rs.getLong("help_yes"),
          helpNo = rs.getLong("help_no"),
          helpNotAnswered = rs.getLong("help_not_answered"),
          helpDataMissing = rs.getLong("help_data_missing"),
          checkinsNeedingAttention = rs.getLong("needing_attention"),
          itemsNeedingAttention = rs.getLong("items"),
          idCheckFailed = rs.getLong("id_failed"),
          livenessCheckFailed = rs.getLong("liveness_failed"),
          photoReviewMismatch = rs.getLong("mismatch"),
          concerningImage = rs.getLong("concerning"),
          unexpectedPerson = rs.getLong("unexpected"),
        )
      },
      *versions.toTypedArray(),
      fromMonth,
      toMonth,
    ).toMap()
  }

  /**
   * People currently on recurring check-ins by interval, keyed by provider code (null for the total).
   * A snapshot of the verified population, as the offender table stores only the latest schedule, so it takes
   * no month range. Provider is the one on the person's latest audit event.
   */
  fun getScheduling(): Map<String?, SchedulingStats> {
    val sql = """
      SELECT
        COALESCE(provider_code, 'ALL') AS provider_code,
        GROUPING(provider_code) AS is_total,
        COUNT(*) FILTER (WHERE checkin_interval = INTERVAL '7 days') AS weekly,
        COUNT(*) FILTER (WHERE checkin_interval = INTERVAL '14 days') AS two_weeks,
        COUNT(*) FILTER (WHERE checkin_interval = INTERVAL '28 days') AS four_weeks,
        COUNT(*) FILTER (WHERE checkin_interval = INTERVAL '56 days') AS eight_weeks
      FROM (
        SELECT latest.provider_code, o.checkin_interval
        FROM offender_v2 o
        JOIN LATERAL (
          SELECT e.provider_code
          FROM event_audit_log_v2 e
          WHERE e.crn = o.crn AND e.provider_code IS NOT NULL
          ORDER BY e.occurred_at DESC, e.id DESC
          LIMIT 1
        ) latest ON TRUE
        WHERE o.status = 'VERIFIED' AND o.checkin_mode = 'SCHEDULED' AND latest.provider_code <> 'XXX'
      ) people
      GROUP BY GROUPING SETS ((), (provider_code))
    """.trimIndent()
    return jdbcTemplate.query(
      sql,
      { rs, _ ->
        rs.statsKey() to SchedulingStats(
          weekly = rs.getLong("weekly"),
          everyTwoWeeks = rs.getLong("two_weeks"),
          everyFourWeeks = rs.getLong("four_weeks"),
          everyEightWeeks = rs.getLong("eight_weeks"),
        )
      },
    ).toMap()
  }

  /**
   * Check-ins created in the period that have a link status, by status, keyed by provider code (null for the total).
   * Provider is the one on the person's latest audit event.
   *
   * Cached (on fromMonth/toMonth) - TTL 6h
   */
  @Cacheable("stats.link-status")
  fun getLinkStatus(fromMonth: LocalDate, toMonth: LocalDate): Map<String?, LinkStats> {
    require(fromMonth.isBefore(toMonth))
    val sql = """
      SELECT
        COALESCE(provider_code, 'ALL') AS provider_code,
        GROUPING(provider_code) AS is_total,
        COUNT(*) AS total,
        COUNT(*) FILTER (WHERE link_status = 'SENT') AS delivered,
        COUNT(*) FILTER (WHERE link_status = 'FAILED') AS failed,
        COUNT(*) FILTER (WHERE link_status = 'SENDING') AS sending
      FROM (
        SELECT latest.provider_code, CAST(c.link_status AS TEXT) AS link_status
        FROM offender_checkin_v2 c
        JOIN offender_v2 o ON o.id = c.offender_id
        JOIN LATERAL (
          SELECT e.provider_code
          FROM event_audit_log_v2 e
          WHERE e.crn = o.crn AND e.provider_code IS NOT NULL
          ORDER BY e.occurred_at DESC, e.id DESC
          LIMIT 1
        ) latest ON TRUE
        WHERE c.link_status IS NOT NULL
          AND c.created_at >= (CAST(? AS TIMESTAMP) AT TIME ZONE 'Europe/London')
          AND c.created_at < (CAST(? AS TIMESTAMP) AT TIME ZONE 'Europe/London')
          AND latest.provider_code <> 'XXX'
      ) checkins
      GROUP BY GROUPING SETS ((), (provider_code))
    """.trimIndent()
    return jdbcTemplate.query(
      sql,
      { rs, _ ->
        rs.statsKey() to LinkStats(
          total = rs.getLong("total"),
          delivered = rs.getLong("delivered"),
          failed = rs.getLong("failed"),
          sending = rs.getLong("sending"),
        )
      },
      fromMonth,
      toMonth,
    ).toMap()
  }

  /**
   * Check-ins submitted in the period by the customisable questions assigned to them, keyed by provider code
   * (null for the total). The fixed default questions are not additional. A question written by the practitioner
   * (author is not SYSTEM) is "write your own", a SYSTEM template is "fill in the blank".
   *
   * Cached (on fromMonth/toMonth) - TTL 6h
   */
  @Cacheable("stats.additional-questions")
  fun getAdditionalQuestions(fromMonth: LocalDate, toMonth: LocalDate): Map<String?, AdditionalQuestionStats> {
    require(fromMonth.isBefore(toMonth))
    val sql = """
      SELECT
        COALESCE(provider_code, 'ALL') AS provider_code,
        GROUPING(provider_code) AS is_total,
        COUNT(*) AS total,
        COUNT(*) FILTER (WHERE own + blank = 0) AS without_questions,
        COUNT(*) FILTER (WHERE own + blank = 1) AS one_question,
        COUNT(*) FILTER (WHERE own + blank = 2) AS two_questions,
        COUNT(*) FILTER (WHERE own + blank = 3) AS three_questions,
        COUNT(*) FILTER (WHERE own > 0 AND blank = 0) AS only_own,
        COUNT(*) FILTER (WHERE own > 0 AND blank > 0) AS own_and_blank,
        COUNT(*) FILTER (WHERE own = 0 AND blank > 0) AS only_blank
      FROM (
        SELECT e.provider_code, q.own, q.blank
        FROM event_audit_log_v2 e
        JOIN offender_checkin_v2 c ON c.uuid = e.checkin_uuid
        CROSS JOIN LATERAL (
          SELECT COUNT(*) FILTER (WHERE qu.author <> 'SYSTEM') AS own,
                 COUNT(*) FILTER (WHERE qu.author = 'SYSTEM') AS blank
          FROM question_list_assignment a
          JOIN question_list_item i ON i.question_list_id = a.question_list_id
          JOIN question qu ON qu.id = i.question_id
          WHERE a.checkin_id = c.id AND qu.policy = 'CUSTOMISABLE'
        ) q
        WHERE e.event_type = 'CHECKIN_SUBMITTED'
          AND e.occurred_at >= (CAST(? AS TIMESTAMP) AT TIME ZONE 'Europe/London')
          AND e.occurred_at < (CAST(? AS TIMESTAMP) AT TIME ZONE 'Europe/London')
          AND e.provider_code <> 'XXX'
          AND e.provider_code IS NOT NULL
      ) submissions
      GROUP BY GROUPING SETS ((), (provider_code))
    """.trimIndent()
    return jdbcTemplate.query(
      sql,
      { rs, _ ->
        rs.statsKey() to AdditionalQuestionStats(
          total = rs.getLong("total"),
          withoutQuestions = rs.getLong("without_questions"),
          withOneQuestion = rs.getLong("one_question"),
          withTwoQuestions = rs.getLong("two_questions"),
          withThreeQuestions = rs.getLong("three_questions"),
          onlyWriteYourOwn = rs.getLong("only_own"),
          writeYourOwnAndFillInTheBlank = rs.getLong("own_and_blank"),
          onlyFillInTheBlank = rs.getLong("only_blank"),
        )
      },
      fromMonth,
      toMonth,
    ).toMap()
  }

  private companion object {
    /** Setups that take longer than this between starting and completing are ignored for the registration time, as they were most likely abandoned and resumed. */
    const val MAX_REGISTRATION_HOURS = 24

    /** Key of a GROUPING SETS ((), (provider_code)) row: null for the total, otherwise the provider code. */
    private fun ResultSet.statsKey(): String? = if (getInt("is_total") == 1) null else getString("provider_code")

    /**
     * Submissions whose start->submit gap exceeds this many hours are counted as delayed (the offender starting check-in,
     * validated their identity then submitted much later), and should not contribute to the average time to complete a check-in.
     */
    const val DELAYED_SUBMISSION_THRESHOLD_HOURS = 12
  }

  private fun <T> parseJson(json: String?, typeReference: TypeReference<T>): T {
    if (json == null || json == "{}" || json == "null") {
      val type = typeReference.type
      val isMap = when (type) {
        is Class<*> -> Map::class.java.isAssignableFrom(type)
        is ParameterizedType -> Map::class.java.isAssignableFrom(type.rawType as Class<*>)
        else -> false
      }

      if (isMap) {
        return emptyMap<String, Any>() as T
      }
      throw IllegalArgumentException("Unsupported type: $type")
    }
    return objectMapper.readValue(json, typeReference)
  }

  private fun parseJsonMap(json: String?): Map<String, Long> = parseJson(json, object : TypeReference<Map<String, Long>>() {})

  private fun parseJsonBigDecimalMap(json: String?): Map<String, BigDecimal> = parseJson(json, object : TypeReference<Map<String, BigDecimal>>() {})
}

@Repository
interface StatsSummaryProviderMonthRepository : JpaRepository<StatsSummaryProviderMonth, StatsSummaryProviderMonthId>

@Repository
interface SetupEventBackfillRepository : JpaRepository<SetupEventBackfill, Long> {
  @Query(
    """
    SELECT b FROM SetupEventBackfill b
    WHERE b.setupRowCreated = false
    ORDER BY b.id
    """,
  )
  fun findPendingSetupRowCreation(pageable: Pageable): List<SetupEventBackfill>

  @Query(
    """
    SELECT b FROM SetupEventBackfill b
    WHERE b.eventSent = false
    ORDER BY b.id
    """,
  )
  fun findPendingEventSend(pageable: Pageable): List<SetupEventBackfill>
}

@Repository
interface MigrationControlRepository : JpaRepository<MigrationControl, Long>

@Repository
interface MigrationCheckinsUuidsRepository : JpaRepository<MigrationEventsToSend, Long>

@Repository
interface CheckinNoteResendRepository : JpaRepository<CheckinNoteResend, Long> {
  @Query(
    """
    SELECT r FROM CheckinNoteResend r
    WHERE r.sentAt IS NULL
    ORDER BY r.id
    """,
  )
  fun findBySentAtIsNull(pageable: Pageable): List<CheckinNoteResend>
}

/** A template fetched by id for validation, with whether it has been retired from the offered list. */
data class QuestionTemplateLookup(val template: QuestionTemplateDto, val retired: Boolean)

/** Hint shown under a bespoke question, the same one the SYSTEM customisable templates carry. */
const val BESPOKE_QUESTION_HINT = "Add as much detail as you feel comfortable with, so we can support you in the best way."

@Repository
class QuestionRepository(
  private val jdbcTemplate: org.springframework.jdbc.core.JdbcTemplate,
  private val objectMapper: tools.jackson.databind.ObjectMapper,
) {
  /**
   * Get questions for a specific list.
   *
   * Note: the result will contain the default questions (if any are defined).
   */
  fun getListItems(listId: Long, language: Language = Language.ENGLISH): List<QuestionListItemDto> = jdbcTemplate.query(
    "select * from get_question_list(?::integer, ?::text_language)",
    { rs, idx -> listItemRowMapper(rs, idx) },
    listId,
    language.dbString,
  )

  fun defaultListItems(language: Language): List<QuestionListItemDto> = jdbcTemplate.query(
    """
        with default_question_list as (
          select id as list_id from question_list where name = 'Default'
        )
        select * from get_question_list((select list_id from default_question_list), ?::text_language)
      """,
    { rs, idx -> listItemRowMapper(rs, idx) },
    language.dbString,
  )

  /**
   * Get a list of available question templates.
   */
  fun getQuestionTemplates(language: Language, author: ExternalUserId = "SYSTEM"): List<QuestionTemplateDto> {
    val result = jdbcTemplate.query(
      "select * from get_question_templates(?::text_language, ?)",
      { rs, idx -> questionTemplateRowMapper(rs, idx) },
      language.dbString,
      author,
    )
    return result
  }

  /**
   * Returns question templates that shouldn't be shown to practitioners as a choice.
   */
  fun getFixedQuestionTemplates(language: Language, author: ExternalUserId = "SYSTEM"): List<QuestionTemplateDto> {
    val result = jdbcTemplate.query(
      "select * from get_question_templates(?::text_language, ?, 'FIXED'::question_policy)",
      { rs, idx -> questionTemplateRowMapper(rs, idx) },
      language.dbString,
      author,
    )
    return result
  }

  /**
   * Looks up templates by id for validating an assignment. Unlike the listings, this includes
   * retired templates (see changeset 83) and says which they are, so the caller can reject them.
   */
  fun getQuestionTemplates(questionIds: List<Long>, language: Language): List<QuestionTemplateLookup> = jdbcTemplate.query(
    "select * from get_question_templates_by_ids(?, ?::text_language)",
    { rs, idx -> QuestionTemplateLookup(toQuestionTemplate(rs, idx), retired = rs.getTimestamp("retired_at") != null) },
    questionIds.toTypedArray(),
    language.dbString,
  )

  /**
   * Stores a bespoke question written by a practitioner as a CUSTOMISABLE question they author,
   * so it never appears among the SYSTEM templates. Both language rows carry the text as written.
   *
   * The question's identity is derived from the author and the text together (see changeset 84),
   * so the same text from two practitioners yields two questions, text matching a SYSTEM template
   * does not collide with it, and re-sending the same text for the same author reuses the row.
   */
  fun defineBespokeQuestion(author: ExternalUserId, text: String): Long {
    val spec = objectMapper.writeValueAsString(mapOf("hint" to BESPOKE_QUESTION_HINT, "placeholders" to emptyList<String>()))
    return requireNotNull(
      jdbcTemplate.queryForObject(
        "select define_bespoke_question(?, ?, ?::jsonb)",
        { rs, _ -> rs.getLong(1) },
        author,
        text,
        spec,
      ),
    )
  }

  /**
   * Updates or creates a question list.
   */
  fun upsertQuestionList(listId: Long?, author: ExternalUserId, questions: List<Map<String, Any>>): Long? = jdbcTemplate.queryForObject(
    "select upsert_custom_question_list(?::bigint, ?::varchar(255), ?)",
    { rs, _ -> rs.getLong(1) },
    listId,
    author,
    objectMapper.writeValueAsString(questions),
  )

  private fun questionTemplateRowMapper(rs: ResultSet, idx: Int): QuestionTemplateDto = toQuestionTemplate(rs, idx)

  private fun listItemRowMapper(rs: ResultSet, idx: Int): QuestionListItemDto = QuestionListItemDto(
    template = toQuestionTemplate(rs, idx),
    params = asMap(rs, "params"),
  )

  private fun toQuestionTemplate(rs: ResultSet, idx: Int): QuestionTemplateDto {
    val template = rs.getString("question_template")
    val responseSpec = asMap(rs, "response_spec")
    val questionId = rs.getLong("question_id")

    // We're going to safely create question examples from the template,
    // We don't want to fail here because:
    // 1. Missing/invalid example should not stop us from returning data
    // 2. We have integration tests for the SYSTEM customisable questions that verify the examples get created
    val questionExamples = responseSpec["placeholders_examples"]?.let {
      if (it is List<*>) it else null
    }
      ?.map { evalExample(questionId, template, it) }
      ?.filter { !it.contains("{{") }

    return QuestionTemplateDto(
      id = questionId,
      policy = QuestionPolicy.fromString(rs.getString("policy")),
      template = template,
      responseFormat = QuestionResponseFormat.fromString(rs.getString("response_format")),
      responseSpec = responseSpec,
      example = rs.getString("example"),
      questionExamples = questionExamples,
    )
  }

  private fun asMap(rs: ResultSet, columnName: String): Map<String, Any> {
    val content = rs.getString(columnName) ?: return emptyMap()
    return objectMapper.readValue(
      content,
      object : TypeReference<Map<String, Any>>() {},
    )
  }

  companion object {
    val LOGGER = logger<QuestionRepository>()

    private fun evalExample(questionId: Long, template: String, replacement: Any?): String {
      try {
        var q = template
        if (replacement is Map<*, *>) {
          replacement.entries.forEach {
            val key = it.key
            val value = it.value
            if (key is String && value is String) {
              q = q.replacePlaceholder(key, value)
            } else {
              LOGGER.warn("evalExamples: Invalid replacement for questionId={}, key={}, value={}", questionId, key, value)
            }
          }
        } else {
          LOGGER.warn("evalExamples: Invalid replacement for questionId={}, replacement={}", questionId, replacement)
        }
        return q
      } catch (e: Exception) {
        // This will be filtered out
        // We also don't want to throw here, it's not a critical failure if an example string is missing
        LOGGER.warn("evalExamples: Failed to eval example for questionId={}, replacement={}: {}", questionId, replacement, e.message)
        return template
      }
    }
  }
}

@Repository
interface QuestionListAssignmentRepository : JpaRepository<QuestionListAssignment, Long> {

  interface AssignmentInfo {
    val questionListId: Long
    val dueDate: LocalDate?
    val explicitAssignment: Boolean
  }

  @Query(
    """
    insert into question_list_assignment (question_list_id, offender_id, checkin_id, updated_at)
    select :listId, :offenderId, :checkinId, now()
    on conflict (offender_id) where checkin_id is null 
    do update set
        question_list_id = :listId,
        updated_at = now()
  """,
    nativeQuery = true,
  )
  @Modifying
  fun createAssignment(offenderId: Long, listId: Long, checkinId: Long? = null): Int

  @Query(
    """
    update question_list_assignment
    set question_list_id = :listId, updated_at = now()
    where checkin_id = :checkinId
    """,
    nativeQuery = true,
  )
  @Modifying
  fun updateCheckinAssignment(checkinId: Long, listId: Long): Int

  /**
   * In case of no explicit assignment, question list id will be set to the default list id.
   */
  @Query(
    """select * from get_upcoming_assignment_info_v2(:offenderId, cast(:today as date), cast(:nextCheckinDate as date), :checkinWindowDays)""",
    nativeQuery = true,
  )
  fun upcomingAssignmentAndDueDate(offenderId: Long, today: LocalDate, nextCheckinDate: LocalDate?, checkinWindowDays: Long): AssignmentInfo

  /**
   * Returns the question list id for the checkin, if any.
   */
  @Query(
    """
    select qla.question_list_id from question_list_assignment qla
    where qla.checkin_id = :checkinId
  """,
    nativeQuery = true,
  )
  fun checkinAssignment(checkinId: Long): Long?

  @Query(
    """
    delete from question_list_assignment where offender_id = :offenderId and checkin_id is null
  """,
    nativeQuery = true,
  )
  @Modifying
  fun deleteUpcomingAssignment(offenderId: Long): Int

  /**
   * ESUP-2128: attaches the offender's pending assignment to [checkinId], as activating it would.
   * Used when an upcoming check-in is cancelled, so its questions don't carry over to the next one.
   */
  @Query(
    """
    update question_list_assignment
    set checkin_id = :checkinId, updated_at = now()
    where offender_id = :offenderId and checkin_id is null
  """,
    nativeQuery = true,
  )
  @Modifying
  fun bindUpcomingAssignment(offenderId: Long, checkinId: Long): Int
}

typealias OutboxItemTypeString = String

@Repository
interface OutboxItemRepository : JpaRepository<OutboxItem, Long> {

  @Query(
    """
      update outbox_items
      set status = 'SENT'::OutboxItemStatus, updated_at = now()
      where type = cast(:type as text)::OutboxItemType and entity_id = :entityId
    """,
    nativeQuery = true,
  )
  @Modifying
  @Transactional(propagation = Propagation.REQUIRES_NEW)
  fun markAsSent(type: OutboxItemTypeString, entityId: Long): Int

  @Query
  fun findByTypeAndEntityId(type: OutboxItemType, entityId: Long): Optional<OutboxItem>

  @Query(
    """
    insert into outbox_items (type, entity_id, created_at, updated_at)
    values (:#{#type.name()}, :entityId, now(), now())
  """,
    nativeQuery = true,
  )
  @Modifying
  fun addOutboxItem(type: OutboxItemType, entityId: Long): Int
}
