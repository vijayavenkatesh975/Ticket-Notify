# TicketNotify

TicketNotify is a movie booking alert app for India. Choose a film, location, theatres and show preferences, then follow an official provider link to book when authorized availability is available.

| Capability | Source and status |
| --- | --- |
| Now Showing, Opening Soon, Trending and search | TMDB with a server-side read token. Now Showing is an India-wide movie listing. A cinema-level adapter is required to confirm local showtimes. |
| City and theatre search | Google Places Text Search when configured. Search by place name or use the browser location button. |
| BookMyShow, District, TicketNew and PVR INOX | Official booking links. Live availability adapters are unsupported until authorized feeds are provisioned. |
| Booking simulation | Explicitly enabled, expiring showtimes, synthetic booking events and duplicate prevention. |
| Notifications | In-app history, SMTP email, Telegram, Twilio SMS and Web Push. External channels require operator credentials and user linking. |

## Run the demo

Install Java 21 and Maven 3.9, then run:

```sh
mvn clean verify
java -jar target/ticketnotify-1.0.0.jar --spring.profiles.active=demo --server.address=127.0.0.1
```

Open [the localhost app](http://localhost:8080). Now Showing and Opening Soon list distinct fictional releases until a TMDB token is configured. Set `TMDB_TOKEN` and `PLACES_API_KEY` in the Java process environment to enable real film metadata and theatre discovery, including in the demo profile. Demo booking availability remains explicitly labeled. Choose a fictional film, register with a test address, search for a location, select one or more demo theatres, and choose tomorrow’s date. Save the simulated alert and open **My alerts → Showtimes**. The four demo statuses progress automatically from Not open to Open, Filling fast and Sold out. Each theatre yields one in-app notification after opening. Refresh My alerts to retrieve the latest notification history. The demo uses an in-memory H2 database and resets on restart.

## Run with PostgreSQL

Copy `.env.example` to `.env`, set a strong `DATABASE_PASSWORD` and run `docker compose up --build -d`. The sample publishes the app on loopback port 8080 and persists PostgreSQL data in a named volume. Flyway applies migrations at startup, and Hibernate validates its mappings. Inspect startup with `docker compose logs app`.

For deployment, terminate TLS at a trusted reverse proxy and set `SECURE_COOKIES=true`. Keep the app bound behind the proxy and overwrite forwarded headers there. Apply request rate limits to authentication, registration, place discovery and channel linking before exposing the app publicly. Restrict operator keys, protect database backups, and keep a single app replica while Telegram uses long-lived bot polling and account sessions are instance-local.

To create an administrator on first startup, set `ADMIN_EMAIL` and `ADMIN_PASSWORD` to a unique address and a password of at least 16 characters. Remove the bootstrap password after creation. The admin view is available on the same homepage after sign-in.

## Services

| Configuration | Purpose |
| --- | --- |
| `TMDB_TOKEN` | TMDB API read access token. Use a suitable license for your deployment, and provide the required TMDB branding. |
| `PLACES_API_KEY` | Restricted Google Places API (New) key with billing enabled. Before public launch, configure the required Places attribution and publish your operator terms and privacy policy. |
| `SMTP_HOST`, `SMTP_PORT`, `SMTP_USER`, `SMTP_PASSWORD`, `SMTP_FROM` | SMTP submission with required STARTTLS. Users prove ownership by entering a six-digit code. |
| `TELEGRAM_TOKEN`, `TELEGRAM_BOT` | Dedicated bot token and username without the @ sign. Remove any existing webhook before polling. Users link with a one-time bot deep link. |
| `TWILIO_SID`, `TWILIO_TOKEN`, `TWILIO_FROM` | Programmable Messaging credentials and sender configured for Indian recipients. Confirm delivery and sender requirements for your use case with Twilio. |
| `VAPID_PUBLIC_KEY`, `VAPID_PRIVATE_KEY`, `VAPID_SUBJECT` | Base64url VAPID key pair and a mailto or HTTPS contact. Push depends on browser support, permission and a secure origin. |
| `TICKETNOTIFY_SIMULATION` | Enable simulation with PostgreSQL by setting this to true. The demo profile always enables it. |

[Architecture and database schema](docs/architecture.md) · [HTTP API](docs/api.md) · [Verification](docs/verification.md)

## Screenshots

Captured with the fictional demo catalog.

[Desktop discovery](docs/screenshots/discovery-desktop.png) · [Mobile discovery](docs/screenshots/discovery-mobile.png)
