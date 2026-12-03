# Architecture

The browser loads static HTML, CSS and JavaScript from Spring Boot and calls same-origin JSON endpoints. Spring Security owns session authentication, session rotation, logout, CSRF protection and administrator access. Password hashes use BCrypt. PostgreSQL stores accounts, alerts, channel challenges and notification history. Demo uses the same migration on H2 in PostgreSQL compatibility mode.

```mermaid
flowchart LR
  Browser --> Security[Spring Security and HTTP API]
  Security --> Catalog
  Catalog --> TMDB
  Catalog --> Places[Google Places]
  Security --> DB[(PostgreSQL)]
  Scheduler --> Providers
  Providers --> Matcher
  Matcher --> DB
  DB --> Delivery[Notification delivery]
  Delivery --> Channels[SMTP, Telegram, Twilio and Web Push]
```

## Tables

| Table | Purpose |
| --- | --- |
| accounts | Normalized unique email, password hash, admin flag, verified channel destinations |
| booking_alerts | Account foreign key, film, user-entered locality, theatre identifiers, India-local date and time range, preferences and status |
| notifications | Alert foreign key, provider event fingerprint, channel, booking URL, status, attempts and due time |
| showtime_snapshots | Latest observed provider state for a matched show, keyed by alert and event fingerprint |
| link_challenges | Account and channel key, hashed one-time code, temporary destination, expiration and failed-attempt counter |

The [Flyway migration](../src/main/resources/db/migration/V1__initial.sql) defines constraints and indexes. Account-scoped queries enforce ownership. Public responses exclude password hashes and channel destinations. Short-lived challenges are consumed once under the account row lock. Email and SMS codes are generated with a secure random source, stored as BCrypt hashes, and limited to five incorrect attempts per challenge. Telegram link tokens retain their longer random format.

## Provider contract

An authorized integration implements `BookingProvider` as a Spring bean. It returns normalized `Showing` records with the TMDB movie identifier, compatible theatre identifier, India-local show date and time, language, format, stable provider event ID and validated official HTTPS booking URL. Provide an explicit availability state. FAST_FILLING and SOLD_OUT require supporting upstream signals. Keep stable IDs independent of price or inventory counts. Supply partner authentication, quota handling, health information and operator-approved mapping between provider cinema identifiers and discovery identifiers. Replace the corresponding unsupported entry when enabling the adapter.

The poller compares eligible alerts with provider showings. It filters past and unavailable shows, matches the selected theatre, time range, language and format, and never mixes simulation with live alerts. Database uniqueness prevents repeated event/channel rows. A separate job claims external sends with a lease, applies bounded retries, and surfaces delivery status. An interruption after upstream acceptance can cause redelivery. An upstream acceptance does not prove receipt on the device.

TMDB responses are cached in memory for five minutes and can fall back to cached data for up to one day. Google Places responses are transient. The app persists the selected Place IDs and the user-entered locality. Read [Google Places policies](https://developers.google.com/maps/documentation/places/web-service/policies) and the [TMDB attribution guidance](https://developer.themoviedb.org/docs/faq) before enabling the live discovery services publicly.

## Operator limits

Provider health records the latest check outcome in memory. Inactive or expired alerts remain in the dashboard history. The current app targets a single instance and moderate alert volumes. For larger workloads, use provider-level batching and durable scheduling, and configure retention for accounts and history. Live provider adapter testing requires partner fixtures and a provisioned API environment.

## Showtime snapshots

Flyway V2 adds the snapshot table. Each poll records the latest observed state for a future matching show, including unavailable states, in the same transaction that enqueues a first bookable match. A provider failure leaves the last observation available with its original timestamp. Unobserved inventory stays unavailable.

The showtimes view reads PostgreSQL or the demo database. An authenticated SSE connection sends an initial snapshot and updates when stored observations change. It times out after one minute to recheck authentication and the browser reconnects automatically. Reverse proxies must allow streaming responses and disable buffering for the SSE route. Demo inventory progresses from Not open to Open at 15 seconds, Filling fast at 75 seconds and Sold out at 135 seconds after the alert is created. The next worker check records each change.
The catalogue uses TMDB release metadata for India and supports original-language filters. Browser location is permission-based and rounded before submitting coordinates for theatre discovery. V3 adds alert seat preferences and provider-reported seat types to showtime snapshots. Any seat remains the default for existing alerts. A specific seat preference only triggers when the provider explicitly reports that category. V4 adds the OTP attempt counter.