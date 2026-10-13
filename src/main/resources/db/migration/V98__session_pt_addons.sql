create table session_pt_addons (
    id bigint not null auto_increment primary key,
    session_id bigint not null,
    pt_profile_id bigint not null,
    session_date date not null,
    slot_start time not null,
    slot_end time not null,
    amount decimal(14,2) not null,
    refunded_amount decimal(14,2) not null default 0,
    status varchar(30) not null,
    hold_expires_at datetime(6) not null,
    idempotency_key varchar(80) not null,
    version bigint not null default 0,
    created_at datetime(6) not null, updated_at datetime(6),
    created_by varchar(255), updated_by varchar(255),
    active_session_id bigint generated always as (
        case when status in ('PENDING_PAYMENT','APPLIED') then session_id else null end
    ) persistent,
    constraint fk_pt_addon_session foreign key(session_id) references training_sessions(id),
    constraint fk_pt_addon_pt foreign key(pt_profile_id) references pt_profiles(id),
    unique key uk_pt_addon_request(session_id,idempotency_key),
    unique key uk_pt_addon_active(active_session_id),
    index idx_pt_addon_hold(pt_profile_id,session_date,status,hold_expires_at)
);
alter table training_sessions add column pt_addon_paid boolean not null default false;
alter table payment_orders
    modify column ticket_id bigint null,
    add column pt_addon_id bigint null,
    add unique key uk_order_pt_addon(pt_addon_id),
    add constraint fk_order_pt_addon foreign key(pt_addon_id) references session_pt_addons(id),
    add constraint ck_order_target check ((ticket_id is not null and pt_addon_id is null)
        or (ticket_id is null and pt_addon_id is not null));
