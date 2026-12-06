package com.ticketrush.partner.infrastructure;

import com.ticketrush.partner.domain.PartnerEvent;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class TicketmasterEventsTest {

	private static final String BODY = """
			{"_embedded":{"events":[{"id":"e1","name":"Habs vs Bruins","url":"https://www.ticketmaster.ca/e1","unknownField":1,
			 "dates":{"start":{"dateTime":"2027-01-06T00:00:00Z"}},
			 "classifications":[{"segment":{"name":"Sports"}}],
			 "priceRanges":[{"min":35.5,"max":120.0}],
			 "images":[{"url":"https://s1.ticketm.net/small.jpg","width":305},{"url":"https://s1.ticketm.net/big.jpg","width":1024},
			  {"url":"https://s1.ticketm.net/huge.jpg","width":2048}],
			 "_embedded":{"venues":[{"name":"Bell Centre","city":{"name":"Montreal"}}]}},
			 {"id":"e2","name":"Bare","url":"https://www.ticketweb.ca/e2","dates":{"start":{"dateTime":"2027-02-01T20:00:00Z"}},
			  "_embedded":{"venues":[{"name":"Small Room"}]}},
			 {"id":"e3","name":"Date to be announced","url":"https://www.ticketmaster.ca/e3",
			  "_embedded":{"venues":[{"name":"Somewhere"}]}},
			 {"id":"e4","name":"No venue","url":"https://www.ticketmaster.ca/e4","dates":{"start":{"dateTime":"2027-03-01T20:00:00Z"}}}]}}""";

	private final RestClient.Builder builder = RestClient.builder().baseUrl("https://tm.test");
	private final MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
	private final TicketmasterEvents events = new TicketmasterEvents(builder.build(), "k3y");
	private final Instant from = Instant.parse("2026-12-07T00:00:00Z");
	private final Instant until = Instant.parse("2027-02-05T00:00:00Z");

	@Test
	void asksForACityAndADateRangeAndMapsWhatComesBack() {
		server.expect(requestTo(containsString("apikey=k3y"))).andExpect(requestTo(containsString("city=Montreal")))
				.andExpect(requestTo(containsString("startDateTime=2026-12-07T00:00:00Z")))
				.andExpect(requestTo(containsString("endDateTime=2027-02-05T00:00:00Z")))
				.andRespond(withSuccess(BODY, MediaType.APPLICATION_JSON));

		List<PartnerEvent> found = events.upcoming("Montreal", from, until, 12);

		assertThat(found).hasSize(2); // the undated event and the one without a venue are left out
		assertThat(found.get(0)).isEqualTo(new PartnerEvent("e1", "Ticketmaster", "Habs vs Bruins",
				Instant.parse("2027-01-06T00:00:00Z"), "Bell Centre", "Montreal", "Sports", "https://www.ticketmaster.ca/e1", 3550, 12000,
				"https://s1.ticketm.net/big.jpg")); // the widest picture that is not huge
		assertThat(found.get(1)).extracting(PartnerEvent::city, PartnerEvent::category, PartnerEvent::lowCents, PartnerEvent::highCents)
				.containsExactly("", "Event", 0, 0);
	}

	@Test
	void aFailureShowsNothingInsteadOfThrowing() {
		server.expect(requestTo(containsString("city=Toronto"))).andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS));

		assertThat(events.upcoming("Toronto", from, until, 5)).isEmpty();
		server.verify();
	}

	@Test
	void anAnswerWithNoEventsIsEmpty() {
		server.expect(requestTo(containsString("city=Nowhere"))).andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));

		assertThat(events.upcoming("Nowhere", from, until, 5)).isEmpty();
	}

}
