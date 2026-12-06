package com.ticketrush.partner.infrastructure;

import com.jayway.jsonpath.JsonPath;
import com.ticketrush.AbstractIntegrationTest;
import com.ticketrush.catalog.application.EventService;
import com.ticketrush.catalog.application.VenueService;
import com.ticketrush.catalog.api.CatalogFixtures;
import com.ticketrush.identity.domain.UserRepository;
import com.ticketrush.partner.domain.PartnerEvent;
import com.ticketrush.partner.domain.PartnerEvents;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** The weekly import, against a stubbed Ticketmaster and the real database. Its own context, so other tests' event counts are untouched. */
@TestPropertySource(properties = "ticketrush.ticketmaster.per-city=15")
class TicketmasterImportIntegrationTest extends AbstractIntegrationTest {

	@Autowired
	private EventService events;
	@Autowired
	private VenueService venues;
	@Autowired
	private UserRepository users;
	@Autowired
	private PasswordEncoder encoder;
	@Autowired
	private TransactionTemplate tx;

	private TicketmasterImport importer(PartnerEvents source) {
		return new TicketmasterImport(source, events, venues, users, encoder, jdbc, tx, clock, List.of("Toronto", "Montreal"), 15, 10);
	}

	private PartnerEvent listing(String id, String title, long inDays, String venue, String city, String url, int low, int high) {
		return new PartnerEvent(id, "Ticketmaster", title, clock.instant().plus(Duration.ofDays(inDays)), venue, city,
				"Sports", url, low, high, id.equals("tm-1") ? "https://s1.ticketm.net/dam/habs.jpg" : id.equals("tm-6") ? "https://evil.test/x.jpg" : null);
	}

	/** The tests share one database, so each starts with no imported events left over from another. */
	@BeforeEach
	void removeEarlierImports() {
		clock.advance(Duration.ofDays(400));
		importer((city, from, until, size) -> List.of()).removeFinished();
		clock.reset();
	}

	private int imported() {
		return jdbc.sql("select count(*) from event where external_source = 'Ticketmaster'").query(Integer.class).single();
	}

	@Test
	void importsEachEventOnceKeepsItsLinkAndSurvivesABadOne() throws Exception {
		String longTitle = "Long ".repeat(60);
		List<PartnerEvent> listings = List.of(
				listing("tm-1", "Habs vs Bruins", 10, "Bell Centre", "Montreal", "https://www.ticketmaster.ca/event/1", 3500, 12000),
				new PartnerEvent("tm-2", "Ticketmaster", "Quiet Night", clock.instant().plus(Duration.ofDays(20)), "Small Room", "Toronto",
						"Music", "https://www.ticketweb.ca/event/2", 0, 0),
				listing("tm-3", "Not a seller link", 10, "Elsewhere", "Toronto", "https://evil.test/x", 0, 0),
				listing("tm-4", "Not https", 10, "Elsewhere", "Toronto", "http://www.ticketmaster.ca/e4", 0, 0),
				listing("tm-7", null, 10, "Some Hall", "Toronto", "https://www.ticketmaster.ca/e7", 0, 0),
				listing("tm-5", "Starts right now", 0, "Elsewhere", "Toronto", "https://www.ticketmaster.ca/e5", 0, 0),
				listing("tm-6", longTitle, 30, "Bell Centre", "Montreal", "https://www.ticketmaster.ca/event/6", 0, 0));
		TicketmasterImport run = importer((city, from, until, size) -> listings);

		TicketmasterImport.Result first = run.run();

		// Both cities are asked and return the same list here, so every listing is seen twice; each event is made once.
		assertThat(first.added()).isEqualTo(3);
		assertThat(first.failed()).isEqualTo(2); // the malformed one (no title) is refused each time it is seen, and nothing else stops
		assertThat(imported()).isEqualTo(3);
		int id = jdbc.sql("select id from event where external_id = 'tm-1'").query(Integer.class).single();
		mvc.perform(get("/api/events/" + id)).andExpect(status().isOk())
				.andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.sourceName").value("Ticketmaster"))
				.andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.sourceUrl").value("https://www.ticketmaster.ca/event/1"))
				.andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.totalSeats").value(240))
				.andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.poster.imageUrl").value("https://s1.ticketm.net/dam/habs.jpg"))
				.andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.tiers[?(@.name=='Floor')].faceCents", org.hamcrest.Matchers.contains(12000)))
				.andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.tiers[?(@.name=='Balcony')].faceCents", org.hamcrest.Matchers.contains(3500)));
		int quiet = jdbc.sql("select id from event where external_id = 'tm-2'").query(Integer.class).single();
		String body = mvc.perform(get("/api/events/" + quiet)).andReturn().getResponse().getContentAsString();
		assertThat(JsonPath.<List<Integer>>read(body, "$.tiers[?(@.name=='Floor')].faceCents")).containsExactly(7500); // typical price
		assertThat(jdbc.sql("select poster_image from event where external_id = 'tm-6'").query(String.class).optional()).isEmpty(); // a picture from another host is dropped, the event is kept
		assertThat(jdbc.sql("select length(title) from event where external_id = 'tm-6'").query(Integer.class).single()).isLessThanOrEqualTo(160);
		assertThat(jdbc.sql("select count(*) from venue where name = 'Bell Centre'").query(Integer.class).single()).isEqualTo(1);

		TicketmasterImport.Result again = run.run();

		assertThat(again.added()).isZero();
		assertThat(imported()).isEqualTo(3);
		assertThat(jdbc.sql("select count(*) from venue where name = 'Bell Centre'").query(Integer.class).single()).isEqualTo(1);
	}

	@Test
	void removesImportedEventsOnceTheyAreDoneWithTheirDemoOrdersAndLeavesEverythingElse() throws Exception {
		String organizer = organizerToken();
		int other = new CatalogFixtures(mvc, organizer).createOnSaleEvent("Done-City", 2, 5);
		List<PartnerEvent> listings = List.of(listing("tm-9", "Finished Show", 3, "Old Hall", "Toronto", "https://www.ticketmaster.ca/event/9", 0, 0));
		TicketmasterImport run = importer((city, from, until, size) -> city.equals("Toronto") ? listings : List.of());
		run.run();
		int event = jdbc.sql("select id from event where external_id = 'tm-9'").query(Integer.class).single();
		Guest guest = createGuests(1).get(0);
		List<Long> seats = CatalogFixtures.seatIds(jdbc, event);
		String hold = mvc.perform(post("/api/events/" + event + "/holds").contentType(MediaType.APPLICATION_JSON)
				.content("{\"seatIds\":[" + seats.get(0) + "," + seats.get(1) + "]}").header("Authorization", bearer(guest.token())))
				.andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
		mvc.perform(post("/api/orders").contentType(MediaType.APPLICATION_JSON).header("Idempotency-Key", "key-" + java.util.UUID.randomUUID())
				.content("{\"holdId\":%d,\"paymentToken\":\"tok_visa\"}".formatted(((Number) JsonPath.read(hold, "$.id")).longValue()))
				.header("Authorization", bearer(guest.token()))).andExpect(status().isCreated());
		assertThat(jdbc.sql("select count(*) from ticket where event_id = :e").param("e", event).query(Integer.class).single()).isEqualTo(2);

		clock.advance(Duration.ofDays(5)); // the show was in 3 days, so it started two days ago
		TicketmasterImport.Result result = importer((city, from, until, size) -> List.of()).run();

		assertThat(result.removed()).isEqualTo(1);
		for (String table : List.of("event", "ticket", "ticket_order", "seat_hold", "event_seat", "event_price")) {
			String column = table.equals("event") ? "id" : "event_id";
			assertThat(jdbc.sql("select count(*) from " + table + " where " + column + " = :e").param("e", event).query(Integer.class).single())
					.as(table).isZero();
		}
		assertThat(jdbc.sql("select count(*) from event where id = :e").param("e", other).query(Integer.class).single()).isEqualTo(1);
		assertThat(jdbc.sql("select count(*) from venue where name = 'Old Hall'").query(Integer.class).single()).isEqualTo(1); // reused next time
	}

	@Test
	void theWeeklyAndFirstRunJobsCallTheSellerOnlyWhenThereIsReasonTo() {
		AtomicInteger calls = new AtomicInteger();
		List<PartnerEvent> none = new ArrayList<>();
		TicketmasterImport run = importer((city, from, until, size) -> {
			calls.incrementAndGet();
			return none;
		});

		run.firstRun(); // nothing imported yet: it runs, asking both cities
		assertThat(calls.get()).isEqualTo(2);

		importer((city, from, until, size) -> List.of(listing("tm-7", "Soon", 5, "Hall Seven", "Toronto", "https://www.ticketmaster.ca/e7", 0, 0))).run();
		calls.set(0);
		run.firstRun(); // something is there: it leaves the weekly schedule alone
		assertThat(calls.get()).isZero();

		run.weekly();
		assertThat(calls.get()).isEqualTo(2);
	}

	@Test
	void asksForEachSliceOfTheWindowSoEventsAreSpreadOverTheWholeTwoMonths() {
		List<Instant[]> windows = new ArrayList<>();
		new TicketmasterImport((city, from, until, size) -> {
			if (city.equals("Toronto")) {
				windows.add(new Instant[] { from, until });
			}
			return List.of();
		}, events, venues, users, encoder, jdbc, tx, clock, List.of("Toronto"), 15, 60).run();

		assertThat(windows).hasSize(6);
		assertThat(windows.get(0)[0]).isCloseTo(clock.instant().plus(Duration.ofDays(1)), org.assertj.core.api.Assertions.within(5, java.time.temporal.ChronoUnit.SECONDS));
		assertThat(windows.get(5)[1]).isCloseTo(clock.instant().plus(Duration.ofDays(60)), org.assertj.core.api.Assertions.within(5, java.time.temporal.ChronoUnit.SECONDS));
		for (int i = 1; i < windows.size(); i++) {
			assertThat(windows.get(i)[0]).isEqualTo(windows.get(i - 1)[1]); // no gaps, no overlap
		}
	}

	@Test
	void onlyHttpsLinksToASellersOwnPagesAreKept() {
		assertThat(TicketmasterImport.trusted("https://www.ticketmaster.ca/event/1")).isTrue();
		assertThat(TicketmasterImport.trusted("https://www.ticketweb.ca/event/1")).isTrue();
		assertThat(TicketmasterImport.trusted("https://www.universe.com/events/x")).isTrue();
		assertThat(TicketmasterImport.trusted("http://www.ticketmaster.ca/event/1")).isFalse();
		assertThat(TicketmasterImport.trusted("https://tickets.ticketmaster.ca/x")).isTrue(); // a subdomain
		assertThat(TicketmasterImport.trusted("https://evil.test/ticketmaster")).isFalse();
		assertThat(TicketmasterImport.trusted("https://ticketmaster.evil.test/x")).isFalse();
		assertThat(TicketmasterImport.trusted("https://nottickettmaster.ca/x")).isFalse();
		assertThat(TicketmasterImport.trusted("https://evilticketmaster.ca/x")).isFalse(); // not a subdomain, only a longer name
		assertThat(TicketmasterImport.trusted("not a url")).isFalse();
		assertThat(TicketmasterImport.trusted("https://www.ticketmaster.ca/" + "x".repeat(500))).isFalse();
	}

	@Test
	void onlyHttpsPicturesFromTheSellersOwnHostsAreKept() {
		assertThat(TicketmasterImport.trustedImage("https://s1.ticketm.net/dam/c/61c/x.jpg")).isTrue();
		assertThat(TicketmasterImport.trustedImage("https://i.ticketweb.com/i/00/13/x.jpg?v=5")).isTrue();
		assertThat(TicketmasterImport.trustedImage("http://s1.ticketm.net/x.jpg")).isFalse();
		assertThat(TicketmasterImport.trustedImage("https://evil.test/ticketm.net/x.jpg")).isFalse();
		assertThat(TicketmasterImport.trustedImage("https://ticketm.net.evil.test/x.jpg")).isFalse();
	}

	@Test
	void pricesUseTheListedRangeWhenThereIsOne() {
		PartnerEvent ranged = listing("p", "p", 5, "v", "c", "https://www.ticketmaster.ca/p", 3000, 9000);
		PartnerEvent flat = listing("p", "p", 5, "v", "c", "https://www.ticketmaster.ca/p", 11000, 11000);
		PartnerEvent unlisted = listing("p", "p", 5, "v", "c", "https://www.ticketmaster.ca/p", 0, 0);
		assertThat(TicketmasterImport.prices(ranged)).containsExactly(9000, 3000);
		assertThat(TicketmasterImport.prices(flat)).containsExactly(11000, 6600); // one price: the balcony is cheaper
		assertThat(TicketmasterImport.prices(unlisted)).containsExactly(9500, 5500); // Sports
	}

}
