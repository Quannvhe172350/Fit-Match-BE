-- Cancelled sessions retain their PT and time for audit, but must not reserve it.
-- The PT row lock + interval validation still protects overlapping start times.
alter table training_sessions
    add column occupying_pt_id bigint generated always as (
        case when status in ('SCHEDULED', 'DONE') then pt_profile_id else null end
    ) persistent,
    drop index uk_session_pt_slot,
    add unique index uk_session_pt_slot (occupying_pt_id, session_date, pt_slot_start);
