package com.ticketrush.partner.infrastructure;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.ticketrush.partner.domain.PartnerEvent;
import com.ticketrush.partner.domain.PartnerEvents;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

import java.net.http.HttpClient;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.List;

/**
 * Ticketmaster's Discovery API. The free key is limited to 5,000 calls a day and this makes a handful a week. A failure
 * is logged and answered as "no events", never thrown, so one bad week cannot break the app.
 */
class TicketmasterEvents implements PartnerEvents {

	static final String SOURCE = "Ticketmaster";
	private static final Logger log = LoggerFactory.getLogger(TicketmasterEvents.class);
	private static final Duration TIMEOUT = Duration.ofSeconds(10);
	private static final DateTimeFormatter WHEN = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss'Z'")
			.withZone(java.time.ZoneOffset.UTC);

	private final RestClient client;
	private final String apiKey;

	TicketmasterEvents(String apiKey, String url) {
		this(client(url), apiKey);
	}

	private static RestClient client(String url) {
		JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(HttpClient.newBuilder().connectTimeout(TIMEOUT).build());
		factory.setReadTimeout(TIMEOUT);
		return RestClient.builder().baseUrl(url).requestFactory(factory).build();
	}

	TicketmasterEvents(RestClient client, String apiKey) {
		this.client = client;
		this.apiKey = apiKey;
	}

	@Override
	public List<PartnerEvent> upcoming(String city, Instant from, Instant until, int size) {
		try {
			Response response = client.get().uri(b -> b.path("/events.json").queryParam("apikey", apiKey)
					.queryParam("city", city).queryParam("countryCode", "CA").queryParam("size", size)
					.queryParam("sort", "date,asc").queryParam("startDateTime", WHEN.format(from))
					.queryParam("endDateTime", WHEN.format(until)).build()).retrieve().body(Response.class);
			if (response == null || response.embedded() == null || response.embedded().events() == null) {
				return List.of();
			}
			return response.embedded().events().stream()
					.filter(e -> e.id() != null && e.name() != null && e.url() != null && when(e) != null && venue(e) != null)
					.map(TicketmasterEvents::map).toList();
		}
		catch (RuntimeException e) {
			// The message can contain the request URL, which carries the key, so only the type is logged.
			log.warn("Ticketmaster search failed: {}", e.getClass().getSimpleName());
			return List.of();
		}
	}

	/** Events whose date is still to be announced have none, and are left out. */
	private static Instant when(Event e) {
		return e.dates() == null || e.dates().start() == null || e.dates().start().dateTime() == null ? null
				: Instant.parse(e.dates().start().dateTime());
	}

	private static Venue venue(Event e) {
		return e.embedded() == null || e.embedded().venues() == null || e.embedded().venues().isEmpty()
				|| e.embedded().venues().get(0).name() == null ? null : e.embedded().venues().get(0);
	}

	static PartnerEvent map(Event e) {
		Venue venue = venue(e);
		String category = e.classifications() == null || e.classifications().isEmpty()
				|| e.classifications().get(0).segment() == null || e.classifications().get(0).segment().name() == null ? "Event"
				: e.classifications().get(0).segment().name();
		PriceRange range = e.priceRanges() == null || e.priceRanges().isEmpty() ? null : e.priceRanges().get(0);
		int low = range == null || range.min() == null ? 0 : cents(range.min());
		int high = range == null || range.max() == null ? 0 : cents(range.max());
		return new PartnerEvent(e.id(), SOURCE, e.name(), when(e), venue.name(),
				venue.city() == null || venue.city().name() == null ? "" : venue.city().name(), category, e.url(), low, high, image(e));
	}

	/** The widest picture up to 1,100 px: sharp enough for a poster, without the multi-megabyte originals. */
	private static String image(Event e) {
		return e.images() == null ? null : e.images().stream().filter(i -> i.url() != null && i.width() != null && i.width() <= 1100)
				.max(java.util.Comparator.comparingInt(Image::width)).map(Image::url).orElse(null);
	}

	private static int cents(double dollars) {
		return (int) Math.round(Math.min(dollars, 100_000) * 100);
	}

	@JsonIgnoreProperties(ignoreUnknown = true)
	record Response(@JsonProperty("_embedded") Events embedded) {
	}

	@JsonIgnoreProperties(ignoreUnknown = true)
	record Events(List<Event> events) {
	}

	@JsonIgnoreProperties(ignoreUnknown = true)
	record Event(String id, String name, String url, Dates dates, List<Classification> classifications,
			List<PriceRange> priceRanges, List<Image> images, @JsonProperty("_embedded") EventLinks embedded) {
	}

	@JsonIgnoreProperties(ignoreUnknown = true)
	record Image(String url, Integer width) {
	}

	@JsonIgnoreProperties(ignoreUnknown = true)
	record Dates(Start start) {
	}

	@JsonIgnoreProperties(ignoreUnknown = true)
	record Start(String dateTime) {
	}

	@JsonIgnoreProperties(ignoreUnknown = true)
	record Classification(Segment segment) {
	}

	@JsonIgnoreProperties(ignoreUnknown = true)
	record Segment(String name) {
	}

	@JsonIgnoreProperties(ignoreUnknown = true)
	record PriceRange(Double min, Double max) {
	}

	@JsonIgnoreProperties(ignoreUnknown = true)
	record EventLinks(List<Venue> venues) {
	}

	@JsonIgnoreProperties(ignoreUnknown = true)
	record Venue(String name, City city) {
	}

	@JsonIgnoreProperties(ignoreUnknown = true)
	record City(String name) {
	}

}
