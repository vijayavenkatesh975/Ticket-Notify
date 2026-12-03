alter table booking_alerts add column seat_type varchar(20) not null default 'Any';
alter table showtime_snapshots add column seat_types varchar(100) not null default '';
