--liquibase formatted sql

--changeset hmpps:104_active_sentence_and_tier_eligibility_messages-1 splitStatements:false

-- Dashboard wording only (ineligibility_message); the notification fragments are unchanged.
update offender_eligibility_rule
set ineligibility_message = '{{offender}} is not eligible for online check ins because they do not have an active sentence.'
where rule_set in ('OFFENDER_ELIGIBILITY', 'PILOT_2026_08') and code = 'HAS_ACTIVE_EVENT';

update offender_eligibility_rule
set ineligibility_message = '{{offender}} is not eligible for online check ins because they have not yet been assigned a Tier.'
where rule_set = 'OFFENDER_ELIGIBILITY' and code = 'IS_TIER_MISSING';

--rollback:
--rollback update offender_eligibility_rule
--rollback set ineligibility_message = 'No active sentence.'
--rollback where rule_set in ('OFFENDER_ELIGIBILITY', 'PILOT_2026_08') and code = 'HAS_ACTIVE_EVENT';
--rollback update offender_eligibility_rule
--rollback set ineligibility_message = '{{offender}} is not eligible for online check ins because they have not been assigned a tier yet.'
--rollback where rule_set = 'OFFENDER_ELIGIBILITY' and code = 'IS_TIER_MISSING';
