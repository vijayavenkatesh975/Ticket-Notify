create table showtime_snapshots (
    alert_id bigint not null references booking_alerts(id),
    event_key varchar(64) not null,
    provider varchar(80) not null,
    theatre varchar(140) not null,
    show_date date not null,
    show_time time not null,
    language varchar(30) not null,
    screening_format varchar(20) not null,
    availability varchar(16) not null check (availability in ('NOT_OPEN','OPEN','FAST_FILLING','SOLD_OUT')),
    updated_at timestamp with time zone not null,
    primary key (alert_id, event_key)
);
