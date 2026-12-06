package com.ticketrush.partner.domain;

import java.time.Instant;
import java.util.List;

/** Upcoming events from another ticket seller. Empty when it cannot be reached. */
public interface PartnerEvents {

	/** The next {@code size} events in a city that start between the two instants, soonest first. */
	List<PartnerEvent> upcoming(String city, Instant from, Instant until, int size);

}
