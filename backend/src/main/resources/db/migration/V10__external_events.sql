-- Events pulled in from an outside listing (Ticketmaster): which listing, its id there, and the link to the real page.
-- The unique index is what keeps a weekly import, or two app instances importing at once, from creating an event twice.
alter table event add column external_source varchar(30);
alter table event add column external_id varchar(80);
alter table event add column source_url varchar(500);
alter table event add constraint ck_event_source_url check (source_url is null or source_url ~ '^https://');
create unique index uq_event_external on event (external_source, external_id) where external_source is not null;
