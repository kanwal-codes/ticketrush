package com.ticketrush.partner.domain;

import java.time.Instant;

/**
 * An event listed by another ticket seller. {@code url} is its real page; {@code lowCents} and {@code highCents} are its
 * advertised price range, or 0 when the seller does not say. {@code imageUrl} is the seller's own picture of it, or null.
 */
public record PartnerEvent(String id, String source, String title, Instant startsAt, String venueName, String city,
		String category, String url, int lowCents, int highCents, String imageUrl) {

	public PartnerEvent(String id, String source, String title, Instant startsAt, String venueName, String city,
			String category, String url, int lowCents, int highCents) {
		this(id, source, title, startsAt, venueName, city, category, url, lowCents, highCents, null);
	}

}
