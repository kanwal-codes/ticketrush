package com.ticketrush.partner.infrastructure;

import com.ticketrush.catalog.application.EventService;
import com.ticketrush.catalog.application.VenueService;
import com.ticketrush.identity.domain.UserRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.util.Arrays;

/** The weekly Ticketmaster import. It exists only when a key is set, so development, tests and CI never call out. */
@Configuration
@ConditionalOnExpression("!'${ticketrush.ticketmaster.api-key:}'.isBlank()")
class PartnerConfig {

	@Bean
	TicketmasterImport ticketmasterImport(@Value("${ticketrush.ticketmaster.api-key}") String apiKey,
			@Value("${ticketrush.ticketmaster.api-url:https://app.ticketmaster.com/discovery/v2}") String url,
			@Value("${ticketrush.ticketmaster.cities:Toronto,Montreal,Vancouver}") String cities,
			@Value("${ticketrush.ticketmaster.per-city:15}") int perCity,
			@Value("${ticketrush.ticketmaster.days-ahead:60}") int daysAhead, EventService events, VenueService venues,
			UserRepository users, PasswordEncoder encoder, JdbcClient jdbc, TransactionTemplate tx, Clock clock) {
		return new TicketmasterImport(new TicketmasterEvents(apiKey.strip(), url), events, venues, users, encoder, jdbc, tx, clock,
				Arrays.stream(cities.split(",")).map(String::strip).filter(c -> !c.isEmpty()).toList(), perCity, daysAhead);
	}

}
