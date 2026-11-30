alter table session_pt_cancellations
    modify column leave_request_id bigint null,
    add column former_session_date date null,
    add column cancellation_reason varchar(1000) null,
    add column late_cancellation boolean null,
    add column proposed_date date null,
    add column proposed_slot_start time null,
    add column extension_status varchar(20) null,
    add column extension_reason varchar(1000) null,
    add column extension_requested_at datetime(6) null,
    add column extension_days int null,
    add column extension_decision varchar(1000) null,
    add column extension_reviewed_by varchar(255) null,
    add column extension_reviewed_at datetime(6) null;

update session_pt_cancellations c
    join training_sessions s on s.id = c.training_session_id
    join pt_leave_requests l on l.id = c.leave_request_id
set c.former_session_date = s.session_date,
    c.cancellation_reason = l.reason;

alter table training_sessions
    add column pt_acknowledged_at datetime(6) null,
    add column gym_acknowledged_at datetime(6) null;

alter table session_pt_cancellations add column version bigint not null default 0;
