package uk.gov.justice.digital.hmpps.esupervisionapi.v2.notifications

import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Service
import uk.gov.justice.digital.hmpps.esupervisionapi.config.AppConfig
import uk.gov.justice.digital.hmpps.esupervisionapi.config.Feature
import uk.gov.justice.digital.hmpps.esupervisionapi.notifications.NotificationType
import uk.gov.justice.digital.hmpps.esupervisionapi.utils.today
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.CheckinAnnotatedEvent
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.CheckinCancelledEvent
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.CheckinCreatedEvent
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.CheckinDto
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.CheckinReviewedEvent
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.CheckinSubmittedEvent
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.ContactDetails
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.DomainEventService
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.EventDetailResponse
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.EventDetailService
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.GenericNotification
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.INdiliusApiClient
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.Offender
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.OffenderCheckin
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.OffenderDeactivatedEvent
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.OffenderReactivatedEvent
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.OffenderSetupDto
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.audit.EventAuditService
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.checkin.CheckinLinkService
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.checkin.activeEventNumber
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.domain.AutomatedIdVerificationResult
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.domain.CheckinInterval
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.domain.CheckinMode
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.finalCheckinDate
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.infrastructure.events.AdditionalInformation
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.infrastructure.events.DomainEventType
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.infrastructure.security.PiiSanitizer
import uk.gov.justice.digital.hmpps.esupervisionapi.v2.jobs.QuestionsReminderInfo
import java.time.Clock
import java.time.Duration
import java.time.LocalDate
import java.time.Period
import java.time.format.DateTimeFormatter
import java.util.UUID

// TODO: finalise the offender template
private const val AD_HOC_FREQUENCY_TEXT = "time the practitioner schedules it."
private const val AD_HOC_SCHEDULE_CHANGE_FREQUENCY_TEXT = "when your probation officer chooses to send one"

/**
 * We don't want the cause here because we 1) log it here, 2) need to sanitize any PII
 */
class NotificationFailureException(message: String) : RuntimeException(message)

/**
 * V2 Notification Orchestrator Service Orchestrates notification sending by coordinating between:
 * - NotificationPersistenceService for building and persisting notifications
 * - NotifyGatewayService for GOV.UK Notify API calls
 * - DomainEventService for publishing domain events
 * - EventAuditService for audit logging
 */
@Service
class NotificationOrchestratorService(
  private val notificationPersistence: NotificationPersistenceService,
  private val notifyGateway: NotifyGatewayService,
  private val domainEventService: DomainEventService,
  private val eventAuditService: EventAuditService,
  private val eventDetailService: EventDetailService,
  private val ndiliusApiClient: INdiliusApiClient,
  private val appConfig: AppConfig,
  private val clock: Clock,
  @param:Value("\${app.scheduling.checkin-notification.window:72h}") private val checkinWindow: Duration,
  private val checkinLinkService: CheckinLinkService,
) {
  private val checkinWindowPeriod = Period.ofDays(checkinWindow.toDays().toInt())

  /** Send notifications for setup completed event */
  fun sendSetupCompletedNotifications(
    offender: Offender,
    contactDetails: ContactDetails? = null,
    setup: OffenderSetupDto,
  ) {
    domainEventService.publishDomainEvent(
      eventType = DomainEventType.V2_SETUP_COMPLETED,
      uuid = offender.uuid,
      crn = offender.crn,
      description = "Practitioner completed setup for offender ${offender.crn}",
      additionalInformation = AdditionalInformation(
        eventNumber = contactDetails?.let { activeEventNumber(offender, it, appConfig.esup2305DeliusEventSelection) },
        setupId = setup.setupId,
      ),
    )

    eventAuditService.recordSetupCompleted(offender, contactDetails, setup)

    if (contactDetails != null) {
      try {
        val personalisation =
          if (offender.mode == CheckinMode.SCHEDULED) {
            mapOf(
              "name" to "${contactDetails.name.forename} ${contactDetails.name.surname}",
              "date" to (offender.firstCheckin?.format(DATE_FORMATTER) ?: "some day in the future"),
              "frequency" to frequencyText(offender.mode, offender.checkinInterval?.let { CheckinInterval.fromDuration(it) }),
            )
          } else {
            mapOf(
              "name" to "${contactDetails.name.forename} ${contactDetails.name.surname}",
            )
          }

        val notificationsWithRecipients =
          notificationPersistence.buildOffenderNotifications(
            offenderId = offender.id,
            crn = offender.crn,
            contactPreference = offender.contactPreference,
            contactDetails = contactDetails,
            notificationType = if (offender.mode == CheckinMode.SCHEDULED) NotificationType.RegistrationConfirmation else NotificationType.RegistrationConfirmationAdHoc,
          )

        processAndSendNotifications(notificationsWithRecipients, personalisation)
      } catch (e: Exception) {
        val sanitized = PiiSanitizer.sanitizeException(e, offender.crn, offender.uuid)
        LOGGER.warn(
          "Failed to send setup completed notifications for offender {}: {}",
          offender.crn,
          sanitized,
        )
      }
    } else {
      LOGGER.warn(
        "Recording audit without contact details for offender {}: contact details not found",
        offender.crn,
      )
    }
  }

  /** Send notifications for reactivation completed event */
  fun sendReactivationCompletedNotifications(
    event: OffenderReactivatedEvent,
  ) {
    val offender = event.offender
    domainEventService.publishDomainEvent(
      eventType = DomainEventType.V2_SETUP_COMPLETED,
      uuid = offender.uuid,
      crn = offender.crn,
      description = "Practitioner reactivated online check-ins for offender ${offender.crn}",
      additionalInformation = AdditionalInformation(
        eventNumber = event.currentEvent,
        setupId = event.setup.setupId,
      ),
    )

    if (offender.personalDetails != null) {
      val details = offender.personalDetails
      try {
        val name = "${details.name.forename} ${details.name.surname}"
        val personalisation =
          if (offender.mode == CheckinMode.AD_HOC) {
            mapOf("name" to name)
          } else {
            mapOf(
              "name" to name,
              "date" to (offender.firstCheckin?.format(DATE_FORMATTER) ?: "some day in the future"),
              "frequency" to frequencyText(offender.mode, offender.checkinInterval),
            )
          }

        val notificationsWithRecipients =
          notificationPersistence.buildOffenderNotifications(
            offenderId = event.offenderId,
            crn = offender.crn,
            contactPreference = offender.contactPreference,
            contactDetails = details,
            notificationType = if (offender.mode == CheckinMode.AD_HOC) NotificationType.OffenderCheckinsRestartedAdHoc else NotificationType.OffenderCheckinsRestarted,
          )

        processAndSendNotifications(notificationsWithRecipients, personalisation)
      } catch (e: Exception) {
        val sanitized = PiiSanitizer.sanitizeException(e, offender.crn, offender.uuid)
        LOGGER.warn(
          "Failed to send reactivation setup completed notifications for offender {}: {}",
          offender.crn,
          sanitized,
        )
      }
    } else {
      LOGGER.warn(
        "Recording audit without contact details for offender {}: contact details not found",
        offender.crn,
      )
    }
  }

  /** Send notifications for deactivation completed event */
  fun sendDeactivationCompletedNotifications(
    event: OffenderDeactivatedEvent,
  ) {
    val offender = event.offender
    val details = event.offender.personalDetails

    domainEventService.publishDomainEvent(
      eventType = DomainEventType.V2_SETUP_REMOVED,
      uuid = offender.uuid,
      crn = offender.crn,
      description = "Online check-ins stopped for offender ${offender.crn}",
      additionalInformation = AdditionalInformation(
        eventNumber = event.activeEventNumber,
        setupId = event.setup?.setupId,
        outcomeCode = event.deliusOutcomeCode ?: event.auditEventType.deliusOutcomeCode,
      ),
    )

    if (details != null) {
      try {
        val personalisation =
          mutableMapOf(
            "name" to "${details.name.forename} ${details.name.surname}",
            "practitionerName" to (details.practitioner?.name?.forename ?: "Practitioner"),
          )
        if (event.auditEventType.automated) {
          personalisation["reason"] = event.practitionerMessageFragment ?: event.reason ?: "eligibility rules"
          personalisation["popDashboardUrl"] = appConfig.contactsUrl(offender.crn).toString()
        }

        val notificationsWithRecipients = mutableListOf<NotificationWithRecipient>()
        notificationsWithRecipients.addAll(
          notificationPersistence.buildOffenderNotifications(
            offenderId = event.offenderId,
            crn = offender.crn,
            contactPreference = offender.contactPreference,
            contactDetails = details,
            notificationType = if (event.auditEventType.automated) {
              NotificationType.OffenderCheckinsStoppedAuto
            } else {
              NotificationType.OffenderCheckinsStopped
            },
          ),
        )

        if (event.auditEventType.automated) {
          notificationsWithRecipients.addAll(
            notificationPersistence.buildPractitionerNotifications(
              offenderId = event.offenderId,
              crn = offender.crn,
              contactDetails = details.practitioner,
              checkin = null,
              notificationType = NotificationType.PractitionerCheckinsStoppedAuto,
              practitionerId = offender.practitionerId,
            ),
          )
        }

        processAndSendNotifications(notificationsWithRecipients, personalisation)
      } catch (e: Exception) {
        val sanitized = PiiSanitizer.sanitizeException(e, offender.crn, offender.uuid)
        LOGGER.warn(
          "Failed to send deactivation completed notifications for offender {}: {}",
          offender.crn,
          sanitized,
        )
      }
    } else {
      LOGGER.warn(
        "Recording audit without contact details for offender {}: contact details not found",
        offender.crn,
      )
    }
  }

  /** Send notifications for checkin created event */
  fun sendCheckinCreatedNotifications(event: CheckinCreatedEvent) {
    // NOTE: there's a bit of confusion about what happens when we don't have the offender's contact details.
    // In principle, we shouldn't get here in the first place (e.g., the service level code returns a 422 error
    // to the client). But let's say checkin was created, and we somehow got here. We will publish domain event
    // to reflect what happened in the database and possibly resolve any issues after investigating
    val checkin = event.checkin
    val activeEventNumber = if (checkin.personalDetails == null) {
      event.currentEvent
    } else {
      activeEventNumber(event, checkin.personalDetails, appConfig.esup2305DeliusEventSelection)
    }
    if (activeEventNumber == null) {
      LOGGER.warn("Skipping checkin created notifications for checkin {}, CRN={}: no active events found", checkin.uuid, checkin.crn)
      inviteFailed(event, CheckinLinkService.NO_ACTIVE_EVENT)
      return
    }

    event.copy(currentEvent = activeEventNumber).publish(domainEventService)

    if (event.checkin.personalDetails == null) {
      LOGGER.warn("Skipping checkin created notifications for checkin {}, CRN={}: personal details not found", checkin.uuid, checkin.crn)
      inviteFailed(event, CheckinLinkService.NO_CONTACT_DETAILS)
      return
    }

    try {
      val finalCheckinDate = finalCheckinDate(checkin.dueDate, checkinWindowPeriod)
      val contactDetails = checkin.personalDetails
      val personalisation =
        mapOf(
          "firstName" to contactDetails.name.forename,
          "lastName" to contactDetails.name.surname,
          "date" to finalCheckinDate.format(DATE_FORMATTER),
          "url" to appConfig.checkinSubmitUrlV2(checkin.uuid).toString(),
        )

      // we only notify the offender by sending them a checkin invite
      val notificationsWithRecipients =
        notificationPersistence.buildOffenderNotifications(
          offenderId = event.offenderId,
          crn = checkin.crn,
          contactPreference = event.offenderContactPreference,
          contactDetails = contactDetails,
          notificationType = NotificationType.OffenderCheckinInvite,
        )
      if (notificationsWithRecipients.isEmpty()) {
        val reason = if (notificationPersistence.offenderChannelEnabled(event.offenderContactPreference)) CheckinLinkService.NO_ADDRESS else CheckinLinkService.CHANNEL_DISABLED
        inviteFailed(event, reason)
        return
      }

      val outcome = processAndSendNotifications(notificationsWithRecipients, personalisation)
      when {
        outcome.sent.isNotEmpty() -> checkinLinkService.linkSent(event.checkinId, outcome.sent.first().channel)
        // Notify may have sent it: keep the check-in open rather than cancel a link they may have
        outcome.maybeSent.isNotEmpty() -> checkinLinkService.linkMaybeSent(event.checkinId)
        else -> inviteFailed(event, CheckinLinkService.NOTIFY_FAILED)
      }
    } catch (e: Exception) {
      val sanitized = PiiSanitizer.sanitizeException(e, checkin.crn)
      LOGGER.warn(
        "Failed to send checkin created notifications for checkin {}: {}",
        checkin.uuid,
        sanitized,
      )
      throw NotificationFailureException("Failed to send checkin created notification. Checkin uuid=${checkin.uuid}")
    }
  }

  /**
   * ESUP-2223: the check-in invite couldn't be sent. If that cancelled the check-in (feature on),
   * tell the practitioner, who can arrange another.
   */
  private fun inviteFailed(event: CheckinCreatedEvent, reason: String) {
    if (!checkinLinkService.linkFailed(event.checkinId, reason)) return
    val details = event.checkin.personalDetails ?: return
    val practitioner = details.practitioner ?: return
    try {
      val personalisation = mapOf(
        "practitionerName" to "${practitioner.name.forename} ${practitioner.name.surname}",
        "name" to "${details.name.forename} ${details.name.surname}",
        "popDashboardUrl" to appConfig.contactsUrl(event.checkin.crn).toString(),
      )
      val notifications = notificationPersistence.buildPractitionerNotifications(
        offenderId = event.offenderId,
        crn = event.checkin.crn,
        contactDetails = practitioner,
        checkin = event.checkin,
        notificationType = NotificationType.PractitionerInviteIssueGeneric,
        practitionerId = event.practitionerId,
      )
      processAndSendNotifications(notifications, personalisation)
    } catch (e: Exception) {
      LOGGER.warn("Failed to tell the practitioner the invite for checkin {} was not sent: {}", event.checkin.uuid, PiiSanitizer.sanitizeException(e, event.checkin.crn))
    }
  }

  fun sendAdHocCheckinScheduledNotification(offender: Offender, contactDetails: ContactDetails, scheduledDate: LocalDate) {
    try {
      val personalisation = mapOf(
        "name" to "${contactDetails.name.forename} ${contactDetails.name.surname}",
        "date" to scheduledDate.format(DATE_FORMATTER),
      )
      val notifications = notificationPersistence.buildOffenderNotifications(
        offenderId = offender.id,
        crn = offender.crn,
        contactPreference = offender.contactPreference,
        contactDetails = contactDetails,
        notificationType = NotificationType.OffenderAdHocCheckinScheduled,
      )
      processAndSendNotifications(notifications, personalisation)
    } catch (e: Exception) {
      val sanitized = PiiSanitizer.sanitizeException(e, offender.crn, offender.uuid)
      LOGGER.warn("Failed to send ad hoc check-in scheduling notification for offender {}: {}", offender.crn, sanitized)
    }
  }

  /** Notify the POP when their next check-in date or recurring frequency changes. */
  fun sendCheckinScheduleChangedNotification(offender: Offender, frequencyChanged: Boolean) {
    val contactDetails = try {
      ndiliusApiClient.getContactDetailsStrict(offender.crn)
    } catch (e: Exception) {
      LOGGER.warn(
        "Failed to fetch contact details to send check-in schedule change notification for offender {}: {}",
        offender.crn,
        PiiSanitizer.sanitizeException(e, offender.crn, offender.uuid),
      )
      return
    }

    if (contactDetails == null) {
      LOGGER.warn("Skipping check-in schedule change notification for offender {}: contact details not found", offender.crn)
      return
    }

    val adHocFrequencyChange = frequencyChanged && offender.mode == CheckinMode.AD_HOC
    val nextCheckinDate = offender.firstCheckin
    if (nextCheckinDate == null && !adHocFrequencyChange) {
      LOGGER.warn("Skipping check-in schedule change notification for offender {}: next check-in date is not set", offender.crn)
      return
    }

    try {
      val notificationType = if (frequencyChanged) {
        if (adHocFrequencyChange) {
          NotificationType.OffenderCheckinsFrequencyChangedAdHoc
        } else {
          NotificationType.OffenderCheckinsFrequencyChanged
        }
      } else {
        NotificationType.OffenderCheckinDateChanged
      }
      val personalisation = buildMap {
        put("name", "${contactDetails.name.forename} ${contactDetails.name.surname}")
        if (!adHocFrequencyChange) {
          nextCheckinDate?.let { put("date", it.format(DATE_FORMATTER)) }
        }
        if (frequencyChanged) {
          put(
            "frequency",
            if (adHocFrequencyChange) {
              AD_HOC_SCHEDULE_CHANGE_FREQUENCY_TEXT
            } else {
              scheduleChangeFrequencyText(
                requireNotNull(offender.checkinInterval) { "interval must be present for scheduled checkins" }
                  .let { CheckinInterval.fromDuration(it) },
              )
            },
          )
        }
      }
      val notifications = notificationPersistence.buildOffenderNotifications(
        offenderId = offender.id,
        crn = offender.crn,
        contactPreference = offender.contactPreference,
        contactDetails = contactDetails,
        notificationType = notificationType,
      )
      processAndSendNotifications(notifications, personalisation)
    } catch (e: Exception) {
      LOGGER.warn(
        "Failed to send check-in schedule change notification for offender {}: {}",
        offender.crn,
        PiiSanitizer.sanitizeException(e, offender.crn, offender.uuid),
      )
    }
  }

  /** Send reminder notifications for checkin */
  fun sendReminderCheckinNotifications(
    checkin: OffenderCheckin,
    contactDetails: ContactDetails,
  ) {
    try {
      val personalisation =
        mapOf(
          "firstName" to contactDetails.name.forename,
          "lastName" to contactDetails.name.surname,
          "url" to appConfig.checkinSubmitUrlV2(checkin.uuid).toString(),
        )

      val notificationsWithRecipients =
        notificationPersistence.buildOffenderNotifications(
          offenderId = checkin.offender.id,
          crn = checkin.offender.crn,
          contactPreference = checkin.offender.contactPreference,
          contactDetails = contactDetails,
          notificationType = NotificationType.OffenderCheckinReminder,
        )

      processAndSendNotifications(notificationsWithRecipients, personalisation)
    } catch (e: Exception) {
      val sanitized = PiiSanitizer.sanitizeException(e, checkin.offender.crn, checkin.offender.uuid)
      LOGGER.warn(
        "Failed to send checkin REMINDER notifications for checkin {}: {}",
        checkin.uuid,
        sanitized,
      )
    }
  }

  /** Send notifications for checkin submitted event */
  fun sendCheckinSubmittedNotifications(event: CheckinSubmittedEvent) {
    val checkin = event.checkin
    val eventNumber = if (checkin.personalDetails == null) {
      event.currentEvent
    } else {
      activeEventNumber(event, checkin.personalDetails, appConfig.esup2305DeliusEventSelection)
    }
    if (!checkinEventsRelayed()) event.copy(currentEvent = eventNumber).publish(domainEventService)

    if (event.checkin.personalDetails == null) {
      LOGGER.debug("Skipping checkin submitted notifications for checkin {}: personal details not found", event.checkin.uuid)
      return
    }

    try {
      val flaggedResponses = checkin.flaggedResponses
      // Calculate flags (survey flags + 1 if auto ID check failed/missing)
      val surveyFlags = flaggedResponses.size
      val autoIdFailed = checkin.autoIdCheck == null ||
        checkin.autoIdCheck != AutomatedIdVerificationResult.MATCH
      val totalFlags = surveyFlags + if (autoIdFailed) 1 else 0
      // If "callback" is flagged, show the text within notify by sending 'yes'.
      val contactRequestFlag = if (flaggedResponses.contains("callback")) "yes" else "no"
      // Include all params needed by both offender and practitioner templates
      val personalisation = checkinSubmittedPersonalisationDetails(event.checkin.personalDetails, checkin, totalFlags, contactRequestFlag)

      val notificationsWithRecipients = mutableListOf<NotificationWithRecipient>()
      notificationsWithRecipients.addAll(
        notificationPersistence.buildOffenderNotifications(
          offenderId = event.offenderId,
          crn = event.checkin.crn,
          contactPreference = event.offenderContactPreference,
          contactDetails = event.checkin.personalDetails,
          notificationType = NotificationType.OffenderCheckinSubmitted,
        ),
      )
      notificationsWithRecipients.addAll(
        notificationPersistence.buildPractitionerNotifications(
          offenderId = event.offenderId,
          crn = checkin.crn,
          contactDetails = event.checkin.personalDetails.practitioner,
          checkin = checkin,
          notificationType = NotificationType.PractitionerCheckinSubmitted,
          practitionerId = event.practitionerId,
        ),
      )

      processAndSendNotifications(notificationsWithRecipients, personalisation)
    } catch (e: Exception) {
      val sanitized = PiiSanitizer.sanitizeException(e, checkin.crn, checkin.uuid)
      LOGGER.error(
        "Failed to send checkin submitted notifications for checkin {}: {}",
        checkin.uuid,
        sanitized,
      )
    }
  }

  fun checkinSubmittedPersonalisationDetails(
    details: ContactDetails,
    checkin: CheckinDto,
    totalFlags: Int,
    contactRequestFlag: String,
  ): Map<String, String> {
    require(contactRequestFlag == "yes" || contactRequestFlag == "no")

    val personalisation =
      mapOf(
        "name" to "${details.name.forename} ${details.name.surname}",
        "practitionerName" to (details.practitioner?.name?.forename ?: "Practitioner"),
        "number" to totalFlags.toString(),
        "contactRequestFlag" to contactRequestFlag,
        "dashboardSubmissionUrl" to appConfig.checkinReviewUrlV2(checkin.uuid, checkin.crn).toString(),
        "feedbackUrl" to appConfig.feedbackUrl().toString(),
      )
    return personalisation
  }

  /** Send notifications for checkin reviewed event */
  fun sendCheckinReviewedNotifications(event: CheckinReviewedEvent) {
    if (!checkinEventsRelayed()) event.publish(domainEventService)
  }

  /** Send notifications for checkin expired event */
  fun sendCheckinExpiredNotifications(
    checkin: OffenderCheckin,
    details: ContactDetails,
  ) {
    val personalisation = checkinExpiredPersonalisationDetails(details, checkin)

    val notificationsWithRecipients =
      notificationPersistence.buildPractitionerNotifications(
        offenderId = checkin.offender.id,
        crn = checkin.offender.crn,
        contactDetails = details.practitioner,
        checkin = checkin.dto(details, checkinWindow = checkinWindowPeriod, clock = clock),
        notificationType = NotificationType.PractitionerCheckinMissed,
        practitionerId = checkin.offender.practitionerId,
      )

    processAndSendNotifications(notificationsWithRecipients, personalisation)

    if (!checkinEventsRelayed()) {
      val eventNumber = checkin.offender.currentEvent
        ?: activeEventNumber(checkin.offender, details, appConfig.esup2305DeliusEventSelection)
      domainEventService.publishDomainEvent(
        eventType = DomainEventType.V2_CHECKIN_EXPIRED,
        uuid = checkin.uuid,
        crn = checkin.offender.crn,
        description = "Check-in expired for ${checkin.offender.crn} (due date was ${checkin.dueDate})",
        additionalInformation = AdditionalInformation(eventNumber = eventNumber),
      )
    }
  }

  private fun checkinExpiredPersonalisationDetails(
    details: ContactDetails,
    checkin: OffenderCheckin,
  ): Map<String, String> = mapOf(
    "practitionerName" to (details.practitioner?.name?.forename ?: checkin.offender.practitionerId),
    "name" to "${details.name.forename} ${details.name.surname}",
    "popDashboardUrl" to appConfig.checkinReviewUrlV2(checkin.uuid, checkin.offender.crn).toString(),
  )

  /** Send notifications for checkin updated event */
  fun sendCheckinUpdatedNotifications(event: CheckinAnnotatedEvent) {
    if (!checkinEventsRelayed()) event.publish(domainEventService)
  }

  /**
   * Tell the offender their upcoming or open check-in was cancelled. NDelius hears through the check-in's
   * events (see CheckinPersistenceService.checkinCancellation), not from here.
   */
  fun sendCheckinCancelledNotifications(event: CheckinCancelledEvent) {
    val checkin = event.checkin
    val contactDetails = checkin.personalDetails
    if (contactDetails == null) {
      LOGGER.warn("Skipping checkin cancelled notification for checkin {}, CRN={}: personal details not found", checkin.uuid, checkin.crn)
      return
    }
    try {
      val personalisation = mapOf(
        "name" to contactDetails.name.forename,
        "date" to checkin.dueDate.format(DATE_FORMATTER),
      )
      val notifications = notificationPersistence.buildOffenderNotifications(
        offenderId = event.offenderId,
        crn = checkin.crn,
        contactPreference = event.offenderContactPreference,
        contactDetails = contactDetails,
        notificationType = if (event.inviteSent) NotificationType.OffenderCheckinCancelled else NotificationType.OffenderCheckinCancelledBeforeInvite,
      )
      processAndSendNotifications(notifications, personalisation)
    } catch (e: Exception) {
      val sanitized = PiiSanitizer.sanitizeException(e, checkin.crn)
      LOGGER.warn("Failed to send checkin cancelled notification for checkin {}: {}", checkin.uuid, sanitized)
    }
  }

  /**
   * ESUP-2223: with the feature on, check-in events for NDelius are recorded with the change and
   * published in order by CheckinDeliusEventRelayJob instead of here.
   */
  private fun checkinEventsRelayed() = appConfig.enabledFeatures.contains(Feature.ESUP_2223)

  /** Send reminder for practitioner to add custom questions */
  fun sendPractitionerCustomQuestionsReminder(info: QuestionsReminderInfo) {
    LOGGER.info("Sending reminder to practitioner about custom questions: crn={}, practitioner={}", info.contactDetails.crn, info.practitionerId)
    val deadline = info.expectedCheckinDate.minusDays(1)

    val personalisation = mapOf(
      "offenderName" to "${info.contactDetails.name.forename}",
      "expectedCheckinDate" to info.expectedCheckinDate.format(QUESTIONS_REMINDER_FORMATTER),
      "questionsDeadline" to if (clock.today() == deadline) "today" else "on ${deadline.format(QUESTIONS_REMINDER_FORMATTER)}",
      "practitionerName" to (info.contactDetails.practitioner?.name?.forename ?: info.practitionerId),
      "dashboardUrl" to appConfig.addQuestionsUrl(info.offenderUuid, info.contactDetails.crn).toString(),
    )
    val notificationsWithRecipients = notificationPersistence.buildPractitionerNotifications(
      offenderId = null,
      crn = null,
      info.contactDetails.practitioner,
      null,
      NotificationType.PractitionerCustomQuestionsReminder,
      info.practitionerId,
    )

    processAndSendNotifications(notificationsWithRecipients, personalisation)
  }

  /** Get event detail for a given URL */
  fun getEventDetail(detailUrl: String): EventDetailResponse? = eventDetailService.getEventDetail(detailUrl)

  /**
   * @property sent the notifications GOV.UK Notify accepted
   * @property maybeSent those it failed in a way that leaves unknown whether it sent them
   */
  private data class SendOutcome(val sent: List<GenericNotification>, val maybeSent: List<GenericNotification>)

  private fun processAndSendNotifications(
    notificationsWithRecipients: List<NotificationWithRecipient>,
    personalisation: Map<String, String>,
  ): SendOutcome {
    if (notificationsWithRecipients.isEmpty()) return SendOutcome(emptyList(), emptyList())

    notificationPersistence.saveNotifications(notificationsWithRecipients.map { it.notification })
    val sent = mutableListOf<GenericNotification>()
    val maybeSent = mutableListOf<GenericNotification>()

    notificationsWithRecipients.forEach { wrapper ->
      val notification = wrapper.notification
      val recipient = wrapper.recipient

      try {
        val notifyId =
          notifyGateway.send(
            channel = notification.channel,
            templateId = notification.templateId!!,
            recipient = recipient,
            personalisation = personalisation,
            reference = notification.reference,
          )
        sent.add(notification)

        LOGGER.info(
          "Sent {} notification to {} for offender {}, notificationId={}",
          notification.channel,
          notification.recipientType,
          wrapper.offender?.crn ?: "unknown",
          notifyId,
        )

        recordNotificationStatus(wrapper, success = true, notifyId = notifyId)
      } catch (e: Exception) {
        if (NOTIFY_OUTCOME_UNKNOWN.test(e)) maybeSent.add(notification)
        val sanitized = PiiSanitizer.sanitizeException(e, wrapper.offender?.crn, null)
        LOGGER.warn(
          "Failed to send {} to {}: {}",
          notification.channel,
          notification.recipientType,
          sanitized,
        )

        recordNotificationStatus(
          wrapper,
          success = false,
          notifyId = UUID.randomUUID(),
          error = PiiSanitizer.sanitizeMessage(e.message ?: "Unknown error", wrapper.offender?.crn, null),
        )
      }
    }
    return SendOutcome(sent, maybeSent)
  }

  /**
   * The outcome is what Notify did, so failing to record it doesn't change it: a sent notification
   * isn't recorded as failed, and a rejected invite still fails its check-in's link.
   */
  private fun recordNotificationStatus(wrapper: NotificationWithRecipient, success: Boolean, notifyId: UUID, error: String? = null) {
    try {
      notificationPersistence.updateSingleNotificationStatus(wrapper.notification, success, notifyId, error)
    } catch (e: Exception) {
      LOGGER.error(
        "Failed to record {} {} notification as {}: {}",
        wrapper.notification.channel,
        wrapper.notification.recipientType,
        if (success) "sent" else "failed",
        PiiSanitizer.sanitizeException(e, wrapper.offender?.crn, null),
      )
    }
  }

  companion object {
    private val LOGGER = LoggerFactory.getLogger(NotificationOrchestratorService::class.java)
    private val NOTIFY_OUTCOME_UNKNOWN = NotifyOutcomeUnknown()

    // Match V1 date format: "Monday 15 January 2025"
    private val DATE_FORMATTER = DateTimeFormatter.ofPattern("EEEE d LLLL yyyy")

    private val QUESTIONS_REMINDER_FORMATTER = DateTimeFormatter.ofPattern("d LLLL yyyy")

    /** Format checkin frequency - matches V1 RegistrationConfirmationMessage */
    private fun formatCheckinFrequency(interval: CheckinInterval): String = when (interval) {
      CheckinInterval.WEEKLY -> "week"
      CheckinInterval.TWO_WEEKS -> "two weeks"
      CheckinInterval.FOUR_WEEKS -> "four weeks"
      CheckinInterval.EIGHT_WEEKS -> "eight weeks"
    }

    private fun frequencyText(mode: CheckinMode, interval: CheckinInterval?): String = when (mode) {
      CheckinMode.SCHEDULED -> {
        requireNotNull(interval) { "interval must be present for scheduled checkins" }
        formatCheckinFrequency(interval)
      }
      CheckinMode.AD_HOC -> AD_HOC_FREQUENCY_TEXT
    }

    private fun scheduleChangeFrequencyText(interval: CheckinInterval): String = when (interval) {
      CheckinInterval.WEEKLY -> "every week"
      CheckinInterval.TWO_WEEKS -> "every 2 weeks"
      CheckinInterval.FOUR_WEEKS -> "every 4 weeks"
      CheckinInterval.EIGHT_WEEKS -> "every 8 weeks"
    }
  }
}

fun CheckinCreatedEvent.publish(domainEventService: DomainEventService) {
  domainEventService.publishDomainEvent(
    eventType = DomainEventType.V2_CHECKIN_CREATED,
    uuid = checkin.uuid,
    crn = checkin.crn,
    description = "Check-in created for ${checkin.crn} with due date ${checkin.dueDate}",
    additionalInformation = AdditionalInformation(eventNumber = currentEvent),
  )
}

fun CheckinSubmittedEvent.publish(domainEventService: DomainEventService) {
  domainEventService.publishDomainEvent(
    eventType = DomainEventType.V2_CHECKIN_SUBMITTED,
    uuid = checkin.uuid,
    crn = checkin.crn,
    description = "Check-in submitted for ${checkin.crn}",
    additionalInformation = AdditionalInformation(eventNumber = currentEvent),
  )
}

fun CheckinReviewedEvent.publish(domainEventService: DomainEventService) {
  domainEventService.publishDomainEvent(
    eventType = DomainEventType.V2_CHECKIN_REVIEWED,
    uuid = checkin.uuid,
    crn = checkin.crn,
    description = "Check-in reviewed for ${checkin.crn} by ${checkin.reviewedBy}",
  )
}

fun CheckinAnnotatedEvent.publish(domainEventService: DomainEventService) {
  domainEventService.publishDomainEvent(
    eventType = DomainEventType.V2_CHECKIN_ANNOTATED,
    uuid = annotation.second,
    crn = checkin.crn,
    description = "Check-in updated for ${checkin.crn}",
  )
}
