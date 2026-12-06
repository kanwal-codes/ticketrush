package com.ticketrush.partner.infrastructure;

import com.ticketrush.catalog.application.EventService;
import com.ticketrush.catalog.application.EventService.NewEvent;
import com.ticketrush.catalog.application.EventService.Poster;
import com.ticketrush.catalog.application.EventService.PriceSpec;
import com.ticketrush.catalog.application.VenueService;
import com.ticketrush.catalog.application.VenueService.SectionSpec;
import com.ticketrush.catalog.application.VenueService.VenueView;
import com.ticketrush.catalog.domain.PosterStyle;
import com.ticketrush.identity.domain.Role;
import com.ticketrush.identity.domain.User;
import com.ticketrush.identity.domain.UserRepository;
import com.ticketrush.partner.domain.PartnerEvent;
import com.ticketrush.partner.domain.PartnerEvents;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.support.TransactionTemplate;

import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Once a week, copies upcoming Ticketmaster events into the catalog as ordinary events, and removes the ones that have
 * finished. What guests can do with them is the normal flow with the mock payment provider: a demo booking, never a
 * real ticket. Each event keeps the link to its real page.
 *
 * <p>Imported events are published, and a published event cannot be edited, so an event that changes at Ticketmaster
 * is not updated here; it is removed after its date and the next import brings the current version.
 */
public class TicketmasterImport {

	private static final Logger log = LoggerFactory.getLogger(TicketmasterImport.class);
	/** An address that can never receive mail, so a password reset for this account goes nowhere. */
	static final String OWNER_EMAIL = "ticketmaster-import@ticketrush.invalid";
	/** Whole domains whose pages may be linked: the host must be one of these or a subdomain of one. */
	private static final List<String> LINK_DOMAINS = List.of("ticketmaster.ca", "ticketmaster.com", "ticketweb.ca",
			"ticketweb.com", "universe.com", "livenation.com");
	/** Hosts the seller's pictures come from. They are also the only ones the web app's security policy lets load. */
	private static final List<String> IMAGE_DOMAINS = List.of("ticketm.net", "ticketmaster.com", "ticketweb.com");
	/** Face value in cents for the floor and the balcony when the listing gives no price. */
	private static final Map<String, int[]> PRICES = Map.of("Music", new int[] { 7500, 4800 }, "Sports", new int[] { 9500, 5500 },
			"Arts & Theatre", new int[] { 8500, 5200 }, "Film", new int[] { 2200, 1600 });
	private static final int[] OTHER_PRICES = { 4500, 3000 };

	private final PartnerEvents source;
	private final EventService events;
	private final VenueService venues;
	private final UserRepository users;
	private final PasswordEncoder encoder;
	private final JdbcClient jdbc;
	private final TransactionTemplate tx;
	private final Clock clock;
	private final List<String> cities;
	private final int perCity;
	private static final int SLICE_DAYS = 10;

	private final int daysAhead;
	private final AtomicBoolean running = new AtomicBoolean();

	TicketmasterImport(PartnerEvents source, EventService events, VenueService venues, UserRepository users,
			PasswordEncoder encoder, JdbcClient jdbc, TransactionTemplate tx, Clock clock, List<String> cities, int perCity,
			int daysAhead) {
		this.source = source;
		this.events = events;
		this.venues = venues;
		this.users = users;
		this.encoder = encoder;
		this.jdbc = jdbc;
		this.tx = tx;
		this.clock = clock;
		this.cities = cities;
		this.perCity = perCity;
		this.daysAhead = daysAhead;
	}

	/** What one run did. */
	public record Result(int added, int skipped, int failed, int removed) {
	}

	/** Every Monday at 06:00 UTC by default. */
	@Scheduled(cron = "${ticketrush.ticketmaster.cron:0 0 6 * * MON}", zone = "UTC")
	void weekly() {
		run();
	}

	/** A fresh database, or a deploy that landed on the schedule, should not wait a week for its first events. */
	@Scheduled(initialDelayString = "${ticketrush.ticketmaster.first-run-delay:PT2M}", fixedDelay = Long.MAX_VALUE)
	void firstRun() {
		if (jdbc.sql("select count(*) from event where external_source = :s").param("s", TicketmasterEvents.SOURCE)
				.query(Integer.class).single() == 0) {
			run();
		}
	}

	public Result run() {
		if (!running.compareAndSet(false, true)) {
			return new Result(0, 0, 0, 0);
		}
		try {
			long owner = owner();
			int removed = removeFinished();
			Map<String, VenueView> known = new HashMap<>();
			for (VenueView v : venues.ownedBy(owner)) {
				known.put(key(v.name(), v.city()), v);
			}
			Instant now = clock.instant();
			int added = 0;
			int skipped = 0;
			int failed = 0;
			// Ticketmaster lists the soonest first, so one request would only reach a few days out. Asking per slice of the
			// window keeps events bookable all week and for weeks ahead.
			int slices = Math.max(1, (daysAhead + SLICE_DAYS - 1) / SLICE_DAYS);
			int perSlice = Math.max(1, (perCity + slices - 1) / slices);
			for (String city : cities) {
				for (int i = 0; i < slices; i++) {
					Instant from = now.plus(Math.max(1, i * SLICE_DAYS), ChronoUnit.DAYS);
					Instant until = now.plus(Math.min(daysAhead, (i + 1) * SLICE_DAYS), ChronoUnit.DAYS);
					for (PartnerEvent e : source.upcoming(city, from, until, perSlice)) {
						try {
							if (importOne(owner, e, known)) {
								added++;
							}
							else {
								skipped++;
							}
						}
						catch (RuntimeException ex) {
							failed++;
							log.warn("Ticketmaster event {} was not imported: {} {}", e.id(), ex.getClass().getSimpleName(), ex.getMessage());
						}
					}
				}
			}
			log.info("Ticketmaster import: {} added, {} already there or not usable, {} failed, {} finished events removed",
					added, skipped, failed, removed);
			return new Result(added, skipped, failed, removed);
		}
		finally {
			running.set(false);
		}
	}

	private boolean importOne(long owner, PartnerEvent e, Map<String, VenueView> known) {
		// Ticketmaster also returns runs that began earlier; they cannot go on sale before they start, so they are left out.
		if (!trusted(e.url()) || e.city().isBlank() || e.venueName().isBlank() || e.title().isBlank() || e.startsAt().isBefore(clock.instant().plus(1, ChronoUnit.DAYS))) {
			return false;
		}
		boolean exists = jdbc.sql("select count(*) from event where external_source = :s and external_id = :i")
				.param("s", e.source()).param("i", e.id()).query(Integer.class).single() > 0;
		if (exists) {
			return false;
		}
		VenueView venue = known.computeIfAbsent(key(e.venueName(), e.city()), k -> venues.create(owner, cut(e.venueName(), 120),
				cut(e.city(), 80), List.of(new SectionSpec("Floor", 8, 20), new SectionSpec("Balcony", 4, 20))));
		int[] prices = prices(e);
		Instant onSale = clock.instant().truncatedTo(ChronoUnit.MINUTES);
		PosterStyle[] styles = PosterStyle.values();
		String title = cut(e.title(), 160);
		events.createImported(owner, new NewEvent(title, cut(e.venueName(), 120),
				title + " at " + e.venueName() + ", " + e.city() + ". Every seat is reserved. This is a demo booking: no real ticket is issued.",
				venue.id(), e.startsAt(), e.startsAt().minus(1, ChronoUnit.HOURS), onSale.minus(10, ChronoUnit.MINUTES), onSale,
				new Poster(styles[Math.floorMod(e.id().hashCode(), styles.length)], "#222222", "#FFFFFF", "#111111",
						e.imageUrl() != null && trustedImage(e.imageUrl()) ? e.imageUrl() : null),
				List.of(new PriceSpec(venue.sections().get(0).id(), prices[0]), new PriceSpec(venue.sections().get(1).id(), prices[1])),
				false), e.source(), e.id(), e.url());
		return true;
	}

	/** The real price range when the listing has one, otherwise a typical price for the kind of event. */
	static int[] prices(PartnerEvent e) {
		if (e.highCents() > 0) {
			int floor = Math.max(500, e.highCents());
			int balcony = e.lowCents() > 0 && e.lowCents() < floor ? Math.max(500, e.lowCents()) : Math.max(500, floor * 6 / 10);
			return new int[] { floor, balcony };
		}
		return PRICES.getOrDefault(e.category(), OTHER_PRICES);
	}

	/** A picture is kept only if it is https, short, and on the seller's own image hosts. */
	static boolean trustedImage(String url) {
		return onHost(url, IMAGE_DOMAINS);
	}

	/** Only a link to a ticket seller's own page is kept, over https, so a listing cannot point guests anywhere else. */
	static boolean trusted(String url) {
		return onHost(url, LINK_DOMAINS);
	}

	private static boolean onHost(String url, List<String> domains) {
		try {
			URI uri = URI.create(url);
			String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
			return "https".equals(uri.getScheme()) && url.length() <= 500 && domains.stream().anyMatch(d -> host.equals(d) || host.endsWith("." + d));
		}
		catch (IllegalArgumentException e) {
			return false;
		}
	}

	private static String key(String name, String city) {
		return name.strip().toLowerCase(Locale.ROOT) + "|" + city.strip().toLowerCase(Locale.ROOT);
	}

	private static String cut(String text, int max) {
		String t = text.strip();
		return t.length() <= max ? t : t.substring(0, max).strip();
	}

	/** The account the imported events belong to. It cannot sign in: its password is random and thrown away. */
	private long owner() {
		return users.findByEmailIgnoreCase(OWNER_EMAIL).map(User::getId).orElseGet(() -> users.saveAndFlush(
				new User(OWNER_EMAIL, encoder.encode(UUID.randomUUID().toString()), "Ticketmaster import", Role.ORGANIZER, true)).getId());
	}

	/**
	 * Deletes imported events that started more than a day ago, with everything that belongs to them: demo orders,
	 * tickets, holds and seats. Only events that came from an import are touched.
	 */
	int removeFinished() {
		Instant cutoff = clock.instant().minus(Duration.ofDays(1));
		List<Long> done = jdbc.sql("select id from event where external_source = :s and starts_at < :t")
				.param("s", TicketmasterEvents.SOURCE).param("t", java.sql.Timestamp.from(cutoff)).query(Long.class).list();
		for (long id : done) {
			tx.executeWithoutResult(status -> {
				String orders = "(select id from ticket_order where event_id = :e)";
				for (String sql : List.of("delete from scan_attempt where event_id = :e",
						"delete from sent_email where order_id in " + orders,
						"delete from idempotency_key where order_id in " + orders,
						"delete from outbox_event where aggregate_id in " + orders,
						"delete from ticket where event_id = :e", "delete from ticket_order where event_id = :e",
						"delete from event_seat where event_id = :e", "delete from seat_hold where event_id = :e",
						"delete from event_price where event_id = :e", "delete from event where id = :e")) {
					jdbc.sql(sql).param("e", id).update();
				}
			});
		}
		return done.size();
	}

}
