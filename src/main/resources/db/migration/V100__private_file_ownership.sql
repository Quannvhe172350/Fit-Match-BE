create table private_file_uploads (
    filename varchar(255) not null,
    owner_id bigint not null,
    content_type varchar(100) not null,
    primary key (filename),
    constraint fk_private_file_owner foreign key (owner_id) references users (id) on delete cascade
) engine = InnoDB;
