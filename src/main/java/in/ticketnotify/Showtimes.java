package in.ticketnotify;

import jakarta.servlet.http.HttpSession;
import java.io.IOException;
import java.security.Principal;
import java.sql.Timestamp;
import java.time.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

enum Availability {
    NOT_OPEN, OPEN, FAST_FILLING, SOLD_OUT;

    boolean bookable() { return this == OPEN || this == FAST_FILLING; }
}

@Service
class ShowtimeStore {
    record Card(String id, String provider, String theatre, LocalDate date, LocalTime time,
                String language, String format, Availability availability, List<String> seatTypes, Instant updatedAt) {}
    record Snapshot(String source, long staleAfterSeconds, List<Card> shows) {}

    private final JdbcTemplate jdbc;

    private final long staleAfterSeconds;

    ShowtimeStore(JdbcTemplate jdbc, @org.springframework.beans.factory.annotation.Value("${POLL_INTERVAL_MS:30000}") long intervalMillis) {
        this.jdbc = jdbc;
        staleAfterSeconds = Math.max(30, intervalMillis / 1000 * 3);
    }

    // The caller holds the alert row lock for the duration of this write.
    void record(long alertId, String key, Showing show, Instant checkedAt) {
        Timestamp updated = Timestamp.from(checkedAt);
        String seats = String.join(",", new TreeSet<>(show.seatTypes()));
        int changed = jdbc.update("""
            update showtime_snapshots set provider=?, theatre=?, show_date=?, show_time=?,
                language=?, screening_format=?, availability=?, seat_types=?, updated_at=?
            where alert_id=? and event_key=? and updated_at<=?
            """, show.provider(), show.theatre(), show.date(), show.time(), show.language(),
            show.format(), show.availability().name(), seats, updated, alertId, key, updated);
        if (changed == 0 && jdbc.queryForObject("""
            select count(*) from showtime_snapshots where alert_id=? and event_key=?
            """, Integer.class, alertId, key) == 0) {
            jdbc.update("""
                insert into showtime_snapshots(alert_id,event_key,provider,theatre,show_date,show_time,
                    language,screening_format,availability,seat_types,updated_at) values (?,?,?,?,?,?,?,?,?,?,?)
                """, alertId, key, show.provider(), show.theatre(), show.date(), show.time(), show.language(),
                show.format(), show.availability().name(), seats, updated);
        }
    }

    Snapshot read(Alert alert) {
        var now = ZonedDateTime.now(Catalog.INDIA);
        List<Card> cards = jdbc.query("""
            select * from showtime_snapshots where alert_id=? and
                (show_date>? or (show_date=? and show_time>?))
            order by show_date,show_time,theatre,event_key limit 200
            """, (row, index) -> new Card(row.getString("event_key"), row.getString("provider"),
                row.getString("theatre"), row.getObject("show_date", LocalDate.class),
                row.getObject("show_time", LocalTime.class), row.getString("language"),
                row.getString("screening_format"), Availability.valueOf(row.getString("availability")),
                row.getString("seat_types").isBlank() ? List.of() : List.of(row.getString("seat_types").split(",")),
                row.getTimestamp("updated_at").toInstant()),
            alert.id, now.toLocalDate(), now.toLocalDate(), now.toLocalTime());
        return new Snapshot(alert.simulation ? "DEMO" : cards.isEmpty() ? "UNAVAILABLE" : "LIVE", staleAfterSeconds, cards);
    }
}

@RestController
@RequestMapping("/api/alerts/{id}/showtimes")
class ShowtimeApi {
    private static final int MAX_STREAMS = 100;
    private final AlertApi users;
    private final Alerts alerts;
    private final ShowtimeStore store;
    private final Map<SseEmitter, Stream> streams = new ConcurrentHashMap<>();

    private static final class Stream {
        final Alert alert;
        final HttpSession session;
        ShowtimeStore.Snapshot last;

        Stream(Alert alert, HttpSession session) {
            this.alert = alert;
            this.session = session;
        }
    }

    ShowtimeApi(AlertApi users, Alerts alerts, ShowtimeStore store) {
        this.users = users;
        this.alerts = alerts;
        this.store = store;
    }

    @GetMapping
    ShowtimeStore.Snapshot snapshot(Principal user, @PathVariable long id) {
        return store.read(owned(user, id));
    }

    @GetMapping(value = "/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    SseEmitter stream(Principal user, @PathVariable long id, HttpSession session,
                      jakarta.servlet.http.HttpServletResponse response) throws IOException {
        Alert alert = owned(user, id);
        var initial = store.read(alert);
        response.setHeader("X-Accel-Buffering", "no");
        var emitter = new SseEmitter(60_000L);
        var subscription = new Stream(alert, session);
        subscription.last = initial;
        emitter.onCompletion(() -> streams.remove(emitter));
        emitter.onTimeout(() -> streams.remove(emitter));
        emitter.onError(error -> streams.remove(emitter));
        emitter.send(SseEmitter.event().name("showtimes").data(initial));
        synchronized (streams) {
            if (streams.size() >= MAX_STREAMS)
                throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Showtime stream capacity reached");
            streams.put(emitter, subscription);
        }
        return emitter;
    }

    @Scheduled(fixedDelay = 4000)
    void updates() {
        Map<Long, ShowtimeStore.Snapshot> snapshots = new HashMap<>();
        streams.forEach((emitter, stream) -> {
            try {
                stream.session.getCreationTime(); // Invalidated sessions throw on access.
                var snapshot = snapshots.computeIfAbsent(stream.alert.id, ignored -> store.read(stream.alert));
                if (snapshot.equals(stream.last)) emitter.send(SseEmitter.event().comment("connected"));
                else {
                    emitter.send(SseEmitter.event().name("showtimes").data(snapshot));
                    stream.last = snapshot;
                }
            } catch (IOException | IllegalStateException disconnected) {
                streams.remove(emitter);
                emitter.complete();
            }
        });
    }

    private Alert owned(Principal user, long id) {
        return alerts.findByIdAndAccountId(id, users.account(user).id)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }
}
