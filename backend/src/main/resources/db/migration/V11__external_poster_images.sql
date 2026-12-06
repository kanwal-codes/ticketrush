-- Imported events show the seller's own picture. The address is kept as given (https only) and is deleted with the event;
-- nothing is downloaded or stored here. Designed posters served by the web app keep working as before.
alter table event alter column poster_image type varchar(500);
alter table event drop constraint ck_event_poster_image;
alter table event add constraint ck_event_poster_image
    check (poster_image is null
        or poster_image ~ '^/posters/[a-z0-9-]+\.webp$'
        or poster_image ~ '^https://[A-Za-z0-9.-]+/[^[:space:]"<>]+$');
