--liquibase formatted sql

--changeset hmpps:105_event_audit_practitioner_message-1 splitStatements:false

-- ESUP-2429: keep the practitioner-facing wording for why online check ins were stopped, so the
-- UI can show it. Fits '... because ((name)) ((reason))', e.g. 'has no active sentence'.
alter table event_audit_log_v2 add column practitioner_message text;

-- Backfill stops made by the eligibility sync: their notes name the rule that triggered them
-- ('Eligibility rule <CODE> found the offender ineligible ...'). The other automated stop types
-- have fixed wording, which the API supplies when the column is null.
update event_audit_log_v2 a
set practitioner_message = (
    select r.ineligibility_auto_message
    from offender_eligibility_rule r
    where r.code = substring(a.notes from '^Eligibility rule ([A-Z0-9_]+) found')
      and r.ineligibility_auto_message is not null
    order by r.rule_set = 'PILOT_2026_08' desc
    limit 1
)
where a.event_type = 'OFFENDER_AUTO_DEACTIVATED_INELIGIBLE'
  and a.practitioner_message is null;

--rollback alter table event_audit_log_v2 drop column practitioner_message;
