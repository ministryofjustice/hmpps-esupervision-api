--liquibase formatted sql

--changeset hmpps:105_drop_legacy_eligibility_message_columns-1

alter table offender_eligibility_rule
    drop column message_on_match,
    drop column message_on_no_match;

-- Rollback restores the nullable columns, not their discarded values.
--rollback alter table offender_eligibility_rule add column message_on_match text, add column message_on_no_match text;
