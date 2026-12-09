--liquibase formatted sql

--changeset hmpps:105_auto_stop_rule_set-1 splitStatements:false

-- AUTO_STOP: the rules the nightly eligibility sync stops online check ins on, for people already
-- signed up. Narrower than OFFENDER_ELIGIBILITY (setup), which a new sign up must pass in full:
--   1-4 everyone      - no active sentence, suspended (in reset), recalled, final third
--   5   pilot cases   - signed up on or before 1 Oct 2026 (offender_v2.in_pilot): nothing further
--   6-9 everyone else - no tier, not on a supervision package, Tier C with a practitioner who has
--                       never had a pilot case
-- Anything else (no practitioner allocated, which is usually fixed within a day or two, provisional
-- tier, Tier A/B and the practitioner's answers) doesn't stop anyone.
-- Each rule is copied from OFFENDER_ELIGIBILITY, so its messages and NDelius outcome code match.
insert into offender_eligibility_rule
    (rule_set, rule_order, code, question,
     source, data_point, operator, comparison_value, delius_outcome_code,
     applies_when_source, applies_when_data_point, applies_when_operator, applies_when_comparison_value,
     outcome_on_match, message_on_match, outcome_on_no_match, message_on_no_match,
     ineligibility_message, ineligibility_auto_message,
     enabled, comment)
select 'AUTO_STOP', auto_stop.rule_order, r.code, r.question,
       r.source, r.data_point, r.operator, r.comparison_value, r.delius_outcome_code,
       r.applies_when_source, r.applies_when_data_point, r.applies_when_operator, r.applies_when_comparison_value,
       r.outcome_on_match, r.message_on_match, r.outcome_on_no_match, r.message_on_no_match,
       r.ineligibility_message, r.ineligibility_auto_message,
       true, r.comment
from offender_eligibility_rule r
join (values
    (1, 'HAS_ACTIVE_EVENT'),
    (2, 'IS_CONTACT_SUSPENDED'),
    (3, 'IS_RECALLED'),
    (4, 'IN_FINAL_THIRD'),
    (5, 'IS_PILOT_USER'),
    (6, 'IS_TIER_MISSING'),
    (7, 'ON_SUPERVISION_PACKAGE'),
    (8, 'PRACTITIONER_HAS_PILOT_CASE_TIER_C'),
    (9, 'IS_TIER_C')
) as auto_stop(rule_order, code) on auto_stop.code = r.code
where r.rule_set = 'OFFENDER_ELIGIBILITY';

-- With no practitioner allocated there's no practitioner to have had a pilot case, so the Tier C
-- rule would stop them for being unallocated. Only apply it once someone is allocated.
update offender_eligibility_rule
set applies_when_source = 'NDELIUS', applies_when_data_point = 'PRACTITIONER_ASSIGNED',
    applies_when_operator = 'EQUALS', applies_when_comparison_value = 'true'
where rule_set = 'AUTO_STOP' and code = 'IS_TIER_C';

--rollback delete from offender_eligibility_rule where rule_set = 'AUTO_STOP';
