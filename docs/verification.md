# Verification report

## Build and database

The Maven build compiled with Java 21. The three JUnit checks passed on Microsoft OpenJDK 21.0.13.1 with both H2 and PostgreSQL 17.6, with zero failures, errors or skips in each run. Flyway applied V1 to an empty PostgreSQL database and Hibernate validated the entity mappings. The executable Spring Boot JAR was packaged and started locally. Both JavaScript entry points passed Node syntax checks.

The integration suite covered registration and login, anonymous access restrictions, CSRF, administrator access restrictions, account ownership, multi-theatre simulation, matching boundaries, duplicate suppression, notification history isolation and alert cancellation. Push destination validation was also checked.

## Browser verification

Headless Chrome exercised movie search, registration and sign-in, location lookup, selection of two theatres, date, language and format selection, alert creation, both simulated notifications, cancellation and logout. At 390 CSS pixels, the discovery page rendered without horizontal overflow. See the [desktop](screenshots/discovery-desktop.png) and [mobile](screenshots/discovery-mobile.png) screenshots.

## Bug fixed during verification

The initial homepage returned HTTP 401 in embedded Tomcat because Spring Security blocked the welcome page forward to `/index.html`. The public resource rule and regression assertion were added. The corrected packaged app returned HTTP 200 at the root.

## External services

The public booking pages for BookMyShow, District and TicketNew were reachable during research. The PVR INOX link could not be loaded by the verification tool. Public web pages do not establish authorized machine access to availability. Provider inventory access remains unsupported. The simulator uses explicitly labeled fictional data and never generates an official booking link.

The TMDB, Google Places, Telegram, SMTP, Twilio and Web Push implementations require operator configuration. This environment had no service credentials, so live catalog requests, channel linking with those providers and real message delivery remain unverified. See the [service setup table](../README.md#services).

## Security and deployment

The tests exercised CSRF, authentication, authorization, account isolation and the push destination restrictions. The implementation uses hashed passwords, session cookies, a Content Security Policy, expiring one-time linking challenges and a delivery claim lease. The deployment instructions cover TLS, proxy rate limits and secret handling. Dependency vulnerability scanning and penetration testing were outside the verification performed.

Docker and GitHub Actions configuration are included. The PostgreSQL test used a local PostgreSQL process. The Docker image and hosted deployment require a Docker or CI environment.

## Showtime snapshots and live updates

Java 21 verification covered Flyway V2, all four persisted demo states, SSE snapshot authentication, freshness metadata and one notification per theatre. Chrome verified both theatre cards moving from Not open to Open over SSE without a page reload. The in-app notifications remained available after closing the showtimes view.

## Catalogue, cinema discovery and seat preferences

Five Java 21 tests passed, including catalogue categories and language filtering, seat matching, six-digit OTP attempt limits and one-time use. Chrome verified Now Showing, Opening Soon, browser geolocation, typed cinema search, cinema carryover into the alert form, time slots, seat preferences, showtime cards and mobile width. The browser run used the demo catalogue and demo cinemas. The credential-backed paths require TMDB and Google Places access for live verification.
