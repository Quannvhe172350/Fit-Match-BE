create table group_classes (
    id bigint not null auto_increment primary key,
    gym_branch_id bigint not null,
    pt_profile_id bigint not null,
    ticket_type_id bigint not null unique,
    class_name varchar(150) not null,
    class_key varchar(150) not null,
    class_date date not null,
    start_time time not null,
    end_time time not null,
    duration_minutes int not null,
    seat_price decimal(12,2) not null,
    capacity int not null,
    state varchar(12) not null,
    created_at datetime(6) not null,
    updated_at datetime(6),
    created_by varchar(255),
    updated_by varchar(255),
    foreign key (gym_branch_id) references gym_branches(id),
    foreign key (pt_profile_id) references pt_profiles(id),
    foreign key (ticket_type_id) references ticket_types(id),
    index idx_group_classes_branch_date (gym_branch_id, class_date),
    index idx_group_classes_pt_date (pt_profile_id, class_date)
);

alter table tickets
    add column group_class_id bigint,
    add foreign key (group_class_id) references group_classes(id),
    add index idx_tickets_group_customer (group_class_id, customer_id, status);

alter table training_sessions
    add column group_class_id bigint,
    add foreign key (group_class_id) references group_classes(id),
    add index idx_sessions_group_status (group_class_id, status),
    modify column occupying_pt_id bigint generated always as (
        case when group_class_id is null and status in ('SCHEDULED', 'DONE') then pt_profile_id else null end
    ) persistent;
