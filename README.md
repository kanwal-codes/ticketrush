# TicketRush

**Flash-sale ticketing that stays correct under a traffic spike.** A waiting room, live seat maps, timed seat holds and idempotent checkout, with no oversold seats and no double charges, backed by tests that create each race on purpose and a published load test.

[![CI](https://github.com/kanwal-codes/ticketrush/actions/workflows/ci.yml/badge.svg)](https://github.com/kanwal-codes/ticketrush/actions/workflows/ci.yml)
[![Security scans](https://github.com/kanwal-codes/ticketrush/actions/workflows/security.yml/badge.svg)](https://github.com/kanwal-codes/ticketrush/actions/workflows/security.yml)
[![Live demo](https://img.shields.io/badge/demo-ticketrush--web.fly.dev-2B2FD9)](https://ticketrush-web.fly.dev)
[![License: MIT](https://img.shields.io/badge/license-MIT-blue.svg)](LICENSE)

[**Live demo**](https://ticketrush-web.fly.dev) · [Design decisions](docs/adr) · [Edge cases](docs/edge-cases.md) · [Load test results](docs/performance.md) · [Deployment](docs/deploy.md)

![The TicketRush home page](docs/img/screens/discover.png)

The live demo runs on demo data, and payments are in Stripe's test mode: no real charge is ever made. [ADR 0009](docs/adr/0009-ready-for-the-public.md) lists what it would still take to open it to the public.

## Contents

- [Why it exists](#why-it-exists)
- [Highlights](#highlights)
- [Architecture](#architecture)
- [Tech stack](#tech-stack)
- [Getting started](#getting-started)
- [Testing](#testing)
- [Screenshots](#screenshots)
- [Load test results](#load-test-results)
- [Documentation](#documentation)
- [License](#license)

## Why it exists

Selling tickets is easy until ten thousand people arrive in the same second. TicketRush is a complete ticketing product built around the problems that only appear under concurrency: two buyers reaching for one seat, a payment that times out, a confirmation that must arrive exactly once. Every guarantee below is settled by a test that causes the race, not by reasoning about it afterwards.

## Highlights

| Guarantee | How it is achieved | Proven by |
|---|---|---|
| **No seat is sold twice** | One conditional `UPDATE … WHERE status = 'AVAILABLE'` per seat. The database's row lock is the only coordination: no distributed lock, no queue to serialize on | 300 guests claim one seat at the same instant and exactly one wins, every run. [ADR 0001](docs/adr/0001-seat-claims.md) |
| **A fair line, not a stampede** | Guests join a queue in Redis. One admission round per second lets a fixed number in, shared across every app instance, so scaling out cannot break the order | 200 guests joining at once get places 1 to 200 with no gaps or repeats; 8 simultaneous rounds admit exactly the cap, in order. [ADR 0002](docs/adr/0002-waiting-room.md) |
| **A card is never charged twice** | Money never moves inside a database transaction. Three independent layers instead: the client's idempotency key, one live order per seat hold, and a key derived from the order at the payment provider | 10 identical requests at once produce one order and one charge. A timeout is resolved later by a reconciler that looks the charge up, never by blind retry. [ADR 0003](docs/adr/0003-checkout-and-payments.md) |
| **A confirmation is never lost or duplicated** | Paying writes an outbox row in the same transaction as the payment. A relay delivers each row to idempotent listeners and retries failures | Killing the relay mid-delivery and restarting it delivers each confirmation exactly once. [ADR 0003](docs/adr/0003-checkout-and-payments.md) |

The demo can also show real listings: a weekly job copies upcoming Ticketmaster events into the catalog as demo bookings, labelled as such and linked to the real page ([how to turn it on](docs/deploy.md#real-events-from-ticketmaster-weekly-import)).

The product around those guarantees is complete: sign-in and account recovery, an event and seat catalog, an organizer console with live sales and a door scanner, ticket QR codes, cancellations with automatic refunds, transactional email, and a plain-words screen for every state the backend can produce. [docs/features.md](docs/features.md) lists each area with the test that backs it, and [docs/edge-cases.md](docs/edge-cases.md) catalogues every declined card, timeout, dropped connection and expired token the app is tested against.

## Architecture

![Architecture: a browser reaches nginx over HTTPS, which proxies /api to the private Spring Boot API, which talks to Postgres and Redis inside the private network and to Stripe, Cloudflare Turnstile and Resend outside it](docs/img/architecture.svg)

The API is a modular Spring Boot application. ArchUnit tests enforce `api → application → domain` layering and forbid cycles between modules, and Flyway owns the schema (Hibernate only validates it). On Fly.io the API has no public address; only nginx is exposed.

## Tech stack

| Layer | Technology |
|---|---|
| Backend | Java 21 (virtual threads), Spring Boot 4, Spring Security with JWT, PostgreSQL 16, Redis 7, Flyway |
| Frontend | React 19, TypeScript (strict), Vite, React Router, TanStack Query, plain CSS, served by nginx. API types are generated from the backend's OpenAPI document |
| Integrations | Stripe (test mode; a mock provider stands in otherwise), Cloudflare Turnstile at sign-up, Resend for email |
| Delivery | Docker images, Fly.io (two apps), GitHub Actions |
| Quality | JUnit 5, Testcontainers, ArchUnit, JaCoCo (coverage gated at 93% lines and 82% branches), Vitest and Testing Library, Playwright and axe, k6 |
| Security | Trivy scans of both images and the repository, a ZAP baseline scan of the running app, CodeQL, and a test that every endpoint's access rules match a single list of who may call it |
| Observability | Prometheus metrics on a separate port and a provisioned Grafana dashboard |

## Getting started

**Prerequisites:** Java 21, Docker, and Node 24 for the web app. Maven is included as a wrapper.

```bash
cp .env.example .env     # then set the passwords and JWT_SECRET (32+ characters)
docker compose up -d     # Postgres on 5433, Redis on 6379

set -a && . ./.env && set +a
cd backend && SPRING_PROFILES_ACTIVE=dev ./mvnw spring-boot:run
```

In a second terminal:

```bash
cd frontend && npm install && npm run dev      # http://localhost:5173, forwards /api to the backend
```

The `dev` profile seeds demo data on first start: an organizer (`organizer@ticketrush.dev`, with the password from `DEMO_ORGANIZER_PASSWORD`), eight venues in three cities, thirteen scripted events in every sale state (a drop hours away, a live queue, open sales), and 43 sample events across five cities. Leave the profile off for an empty database.

- API documentation: <http://localhost:8080/swagger-ui/index.html>
- Quick check: `curl "localhost:8080/api/events?city=montreal"`
- Health and Prometheus metrics are on a separate management port: <http://localhost:8081/actuator/health>
- Postgres uses port 5433 so it does not clash with one already running on 5432.

To run everything in containers instead, with the backend capped at 2 CPUs and 1 GB so measurements mean something:

```bash
docker compose --profile app --profile web up -d --build           # backend and web app: http://localhost:8088
docker compose --profile app --profile monitoring up -d --build    # backend, Prometheus and Grafana (localhost:3000, dashboard "TicketRush")
```

## Testing

```bash
cd backend && ./mvnw verify      # unit, integration (Testcontainers) and architecture tests, plus the coverage gate
cd frontend && npm test          # unit and component tests
cd frontend && npm run e2e       # Playwright against a running stack
```

Integration tests start real Postgres and Redis containers, so Docker must be running. The build writes a JaCoCo report and fails if line coverage drops below 93% or branch coverage below 82%.

The end-to-end suite drives Chromium against the real backend and database. Start the backend with `SPRING_PROFILES_ACTIVE=dev,loadtest` and pass the demo organizer's password as `ORGANIZER_PASSWORD`. It covers the whole purchase (including by keyboard alone), a declined card, an unknown payment outcome, two guests racing for the same seats, refreshing mid-queue, failures made on purpose (a failing server, a missing page, a rate limit, going offline), reduced motion, layout shift, an accessibility scan of every screen, running a whole event as an organizer, and that no screen scrolls sideways on a phone.

## Screenshots

| | |
|---|---|
| ![Home](docs/img/screens/discover.png) | ![Waiting room](docs/img/screens/queue.png) |
| **Home.** The sale people are waiting for, with a countdown on the server's clock | **Waiting room.** An exact place in line that survives a refresh |
| ![Seats](docs/img/screens/seats.png) | ![Checkout](docs/img/screens/checkout.png) |
| **Seat map.** The same totals the order will have | **Checkout.** The final price, and a retry that cannot charge twice |

<p>
<img src="docs/img/screens/tickets.png" alt="Tickets with QR codes" width="49%">
<img src="docs/img/screens/tickets-phone.png" alt="Tickets on a phone" width="22%">
<img src="docs/img/screens/queue-phone.png" alt="The waiting room on a phone" width="22%">
<img src="docs/img/screens/error-offline-phone.png" alt="Offline, with the place in line kept" width="22%">
</p>

### Organizer console

<p>
<img src="docs/img/screens/console-dashboard.png" alt="Sales dashboard" width="49%">
<img src="docs/img/screens/console-new.png" alt="Creating an event with a live poster preview" width="49%">
</p>

The dashboard shows revenue, seats sold and held, the waiting room and the door count, to the cent, refreshed every five seconds. The create form validates against the server's rules, keeps its draft if the sign-in runs out, and previews the poster as you design it. The door scanner works with a keyboard-style reader or typed codes. See [ADR 0007](docs/adr/0007-organizer-console-and-deployment.md).

Posters are generated from each event's data in six styles. When something goes wrong the guest is told what happened, whether their place, seats or money are affected, and what to do next ([ADR 0005](docs/adr/0005-web-app.md), [ADR 0006](docs/adr/0006-motion-and-errors.md)). Screenshots are produced by `npm run screenshots`.

## Load test results

A 1,500-guest drop for 1,000 seats, through the waiting room, seat holds and payment, followed by a database check for broken invariants:

```bash
loadtest/run.sh drop     # k6 in Docker; ends with "0 invariant violations" or fails
```

- Exactly one of 1,000 guests wins a seat they all grab at the same instant, every time.
- No seat sold twice, no tickets without a paid order, and the payment provider's charges match the orders exactly, including abandoned holds, declined cards, provider errors and double-clicked payments.
- Guests are admitted in the order they joined. The default drop completes in about 60 seconds with a hold p95 of 3 ms on one laptop-sized container (2 CPUs, 1 GB), and 2,000 open place-in-line streams each receive an update about every 1.2 seconds (configured: every second).

![Guests are let in in the order they joined](docs/img/drop.svg)

Conditions, full tables, what went wrong along the way and what is not covered are in [docs/performance.md](docs/performance.md); the method is in [ADR 0004](docs/adr/0004-load-testing.md). CI runs the smoke scenario and the same database check on every push.

## Documentation

| | |
|---|---|
| [docs/adr](docs/adr) | Nine decision records, each with the alternatives considered and why they lost, including what a 1,500-guest load test changed |
| [docs/features.md](docs/features.md) | Every feature, area by area, with the test that proves it |
| [docs/edge-cases.md](docs/edge-cases.md) | Every failure the app is tested against, each pointing at its test |
| [docs/performance.md](docs/performance.md) | Load test conditions, results and limits |
| [docs/deploy.md](docs/deploy.md) | How the live demo is deployed on Fly.io |
| [ADR 0009](docs/adr/0009-ready-for-the-public.md) | Security record: what scans of both images, the repository and the running app found, and how it was fixed |

## License

Released under the [MIT License](LICENSE).
