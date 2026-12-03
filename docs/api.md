# HTTP API

JSON uses camelCase on application records. History and delivery summary rows use database column names. Dates are ISO 8601 and showtimes use Asia/Kolkata. For writes, fetch `GET /api/csrf` and send its token in the returned header. Keep session cookies with each request and fetch a fresh token after login or logout.

| Method and path | Access | Request / response |
| --- | --- | --- |
| GET /api/csrf | Public | CSRF header name and token |
| POST /api/register | Public | JSON email and password, 201 |
| POST /api/login | Public | Form email and password, 204 on success |
| POST /api/logout | Account | 204 |
| GET /api/me | Account | Email, role and channel verification flags |
| GET /api/catalog/movies | Public | Optional mode of now, upcoming, trending or recent, search q, and a two-letter original language code. Returns source status, message and films. |
| GET /api/catalog/places | Public | q and kind of city or theatre. Theatre searches also accept lat and lon for nearby cinemas. Results may include an official map link. |
| GET /api/providers | Public | Provider names, source status and official URLs |
| GET /api/alerts | Account | Up to 100 most recent alerts |
| POST /api/alerts | Account | Preferences below, 201 |
| DELETE /api/alerts/{id} | Account | Stop an owned alert, 204 |
| GET /api/alerts/{id}/showtimes | Alert owner | Database snapshot of future matches, source and freshness threshold |
| GET /api/alerts/{id}/showtimes/stream | Alert owner | SSE initial snapshot and subsequent showtimes events |
| GET /api/notifications | Account | Up to 100 most recent notifications |
| GET /api/links | Account | Available channels and public subscription details |
| POST /api/links/{channel}/start | Account | EMAIL, SMS or TELEGRAM. Supply phone for SMS. |
| POST /api/links/{channel}/confirm | Account | EMAIL or SMS with a six-digit JSON code, 204 |
| PUT /api/links/push | Account | Browser PushSubscription JSON, 204 |
| DELETE /api/links/{channel} | Account | Unlink EMAIL, SMS, TELEGRAM or PUSH, 204 |
| GET /api/admin | Admin | Aggregate counts and provider health |

```json
{
  "movieId": -1,
  "movieTitle": "After the Monsoon",
  "location": "Kochi, Kerala",
  "theatres": ["demo-central", "demo-north"],
  "showDate": "2026-12-04",
  "earliest": "10:00",
  "latest": "22:00",
  "language": "Any",
  "screeningFormat": "2D",
  "seatType": "Any",
  "channels": [],
  "simulation": true
}
```

Use a future show date when trying the example. Up to ten theatres are accepted per alert. In-app history is implicit. Choose external channels only after linking them. Catalog envelopes identify LIVE, CACHED, SIMULATED and UNAVAILABLE results. Provider entries can additionally be UNSUPPORTED.
