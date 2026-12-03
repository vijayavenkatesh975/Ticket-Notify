package in.ticketnotify;

import jakarta.persistence.*;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.security.Principal;
import java.time.*;
import java.util.*;
import org.springframework.core.env.Environment;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@Entity
@Table(name = "booking_alerts")
class Alert {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) public Long id;
    Long accountId;
    public long movieId;
    public String movieTitle;
    public String location;
    @Column(length = 2500) public String theatres;
    public LocalDate showDate;
    public LocalTime earliest;
    public LocalTime latest;
    public String language;
    public String screeningFormat;
    @Column(length = 20) public String seatType = "Any";
    public String channels;
    public boolean simulation;
    public boolean active;
    public Instant createdAt;
}

interface Alerts extends JpaRepository<Alert, Long> {
    List<Alert> findByAccountIdOrderByIdDesc(Long accountId, Pageable limit);
    Optional<Alert> findByIdAndAccountId(Long id, Long accountId);
    List<Alert> findByActiveTrueAndShowDateGreaterThanEqualOrderById(LocalDate date);
}

record Showing(String provider, String id, long movieId, String theatre, LocalDate date,
               LocalTime time, String language, String format, Availability availability, String bookingUrl, Set<String> seatTypes) {
    Showing(String provider, String id, long movieId, String theatre, LocalDate date, LocalTime time,
            String language, String format, Availability availability, String bookingUrl) {
        this(provider, id, movieId, theatre, date, time, language, format, availability, bookingUrl, Set.of());
    }

    Showing {
        seatTypes = Set.copyOf(seatTypes);
        if (!Booking.SEAT_TYPES.containsAll(seatTypes) || seatTypes.contains("Any"))
            throw new IllegalArgumentException("Unknown seat type");
    }
}

interface BookingProvider {
    String name();
    String status();
    String homepage();
    List<Showing> check(Alert alert, Instant now);
}

record OfficialProvider(String name, String homepage) implements BookingProvider {
    public String status() { return "UNSUPPORTED"; }
    public List<Showing> check(Alert alert, Instant now) { return List.of(); }
}

final class Simulator implements BookingProvider {
    public String name() { return "Simulator"; }
    public String status() { return "SIMULATED"; }
    public String homepage() { return ""; }

    public List<Showing> check(Alert alert, Instant now) {
        if (!alert.simulation) return List.of();
        long age = Duration.between(alert.createdAt, now).toSeconds();
        Availability availability = age < 15 ? Availability.NOT_OPEN
            : age < 75 ? Availability.OPEN
            : age < 135 ? Availability.FAST_FILLING : Availability.SOLD_OUT;
        LocalTime time = alert.earliest.plusSeconds(
            Duration.between(alert.earliest, alert.latest).toSeconds() / 2);
        return Arrays.stream(alert.theatres.split("\\|")).map(theatre -> new Showing(name(),
            alert.id + "/" + theatre + "/" + alert.showDate + "/" + time, alert.movieId, theatre,
            alert.showDate, time, alert.language.equals("Any") ? "Hindi" : alert.language,
            alert.screeningFormat.equals("Any") ? "2D" : alert.screeningFormat, availability, null,
            alert.seatType.equals("Any") ? Set.of("Standard", "Premium") : Set.of(alert.seatType))).toList();
    }
}

@Service
class Booking {
    static final Set<String> LANGUAGES = Set.of("Any","Hindi","English","Tamil","Telugu","Malayalam",
        "Kannada","Bengali","Marathi","Gujarati","Punjabi","Odia","Assamese");
    static final Set<String> FORMATS = Set.of("Any","2D","3D","IMAX","4DX","Dolby Cinema","Dolby Atmos");
    static final Set<String> SEAT_TYPES = Set.of("Any","Standard","Premium","Recliner","Accessible");
    static final Set<String> CHANNELS = Set.of("EMAIL","TELEGRAM","SMS","PUSH");
    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(Booking.class);
    final List<BookingProvider> providers;
    private final Alerts alerts;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaction;
    private final ShowtimeStore showtimes;
    private final Map<String, String> health = new java.util.concurrent.ConcurrentHashMap<>();

    Booking(Alerts alerts, JdbcTemplate jdbc, TransactionTemplate transaction, Environment env,
            List<BookingProvider> integrations, ShowtimeStore showtimes) {
        this.alerts = alerts;
        this.jdbc = jdbc;
        this.transaction = transaction;
        this.showtimes = showtimes;
        List<BookingProvider> configured = new ArrayList<>(integrations);
        configured.addAll(List.of(
            new OfficialProvider("BookMyShow", "https://in.bookmyshow.com/"),
            new OfficialProvider("District", "https://www.district.in/movies"),
            new OfficialProvider("TicketNew", "https://www.ticketnew.com/"),
            new OfficialProvider("PVR INOX", "https://www.pvrcinemas.com/")));
        if (env.getProperty("ticketnotify.simulation", Boolean.class, false)) configured.add(new Simulator());
        providers = List.copyOf(configured);
    }

    static boolean matches(Alert alert, Showing show, Instant now) {
        return show.availability().bookable() && fits(alert, show, now)
            && (alert.seatType.equals("Any") || show.seatTypes().contains(alert.seatType));
    }

    private static boolean fits(Alert alert, Showing show, Instant now) {
        return alert.simulation == show.provider().equals("Simulator")
            && alert.movieId == show.movieId() && alert.showDate.equals(show.date())
            && Arrays.asList(alert.theatres.split("\\|")).contains(show.theatre())
            && !show.time().isBefore(alert.earliest) && !show.time().isAfter(alert.latest)
            && (alert.language.equals("Any") || alert.language.equals(show.language()))
            && (alert.screeningFormat.equals("Any") || alert.screeningFormat.equals(show.format()))
            && show.date().atTime(show.time()).atZone(Catalog.INDIA).toInstant().isAfter(now);
    }

    @Scheduled(fixedDelayString = "${POLL_INTERVAL_MS:30000}")
    void poll() {
        Instant now = Instant.now();
        for (Alert alert : alerts.findByActiveTrueAndShowDateGreaterThanEqualOrderById(LocalDate.now(Catalog.INDIA))) {
            for (BookingProvider provider : providers) {
                if (provider.status().equals("UNSUPPORTED") || alert.simulation != (provider instanceof Simulator))
                    continue;
                try {
                    for (Showing show : provider.check(alert, now))
                        if (fits(alert, show, now)) recordShowing(alert, show, now);
                    health.put(provider.name(), "OK " + Instant.now());
                } catch (RuntimeException failure) {
                    health.put(provider.name(), "ERROR " + Instant.now());
                    log.warn("Booking check failed for provider {} ({})", provider.name(), failure.getClass().getSimpleName());
                }
            }
        }
    }

    private void recordShowing(Alert alert, Showing show, Instant now) {
        String key = Delivery.digest(show.provider() + "/" + show.id());
        String message = (alert.simulation ? "[SIMULATION] " : "") + alert.movieTitle + " · "
            + show.date() + " " + show.time() + " IST · " + show.language() + " · " + show.format()
            + " · " + show.theatre();
        Set<String> channels = new LinkedHashSet<>(List.of("IN_APP"));
        if (!alert.channels.isBlank()) channels.addAll(List.of(alert.channels.split(",")));
        transaction.executeWithoutResult(status -> {
            Boolean active = jdbc.queryForObject("select active from booking_alerts where id=? for update",
                Boolean.class, alert.id);
            if (!Boolean.TRUE.equals(active)) return;
            showtimes.record(alert.id, key, show, now);
            if (!show.availability().bookable()
                || !alert.seatType.equals("Any") && !show.seatTypes().contains(alert.seatType)) return;
            for (String channel : channels) {
                if (jdbc.queryForObject("select count(*) from notifications where alert_id=? and event_key=? and channel=?",
                    Integer.class, alert.id, key, channel) != 0) continue;
                jdbc.update("""
                    insert into notifications(alert_id,event_key,channel,message,booking_url,status,attempts,due_at,created_at)
                    values (?,?,?,?,?,?,0,?,?)
                    """, alert.id, key, channel, message, show.bookingUrl(),
                    channel.equals("IN_APP") ? "DELIVERED" : "PENDING",
                    java.sql.Timestamp.from(now), java.sql.Timestamp.from(now));
            }
        });
    }

    List<Map<String, String>> statuses(boolean admin) {
        return providers.stream().map(provider -> Map.of("name", provider.name(), "status", provider.status(),
            "url", provider.homepage(), "health", admin ? health.getOrDefault(provider.name(),
                provider.status().equals("UNSUPPORTED") ? "No authorized feed configured" : "Awaiting a check") : "")).toList();
    }
}

@RestController
class AlertApi {
    private final AccountRepository accounts;
    private final Alerts alerts;
    private final Booking booking;
    private final JdbcTemplate jdbc;

    AlertApi(AccountRepository accounts, Alerts alerts, Booking booking, JdbcTemplate jdbc) {
        this.accounts = accounts;
        this.alerts = alerts;
        this.booking = booking;
        this.jdbc = jdbc;
    }

    record Create(long movieId, @NotBlank @Size(max=200) String movieTitle,
                  @NotBlank @Size(max=180) String location,
                  @NotEmpty @Size(max=10) List<@NotBlank @Size(max=140) @Pattern(regexp="[^|]+") String> theatres,
                  @NotNull LocalDate showDate, @NotNull LocalTime earliest, @NotNull LocalTime latest,
                  @NotBlank String language, @NotBlank String screeningFormat,
                  @NotNull @Size(max=4) Set<@NotBlank String> channels, boolean simulation,
                  @Size(max=20) String seatType) {}

    @GetMapping("/api/providers") List<Map<String, String>> providers() { return booking.statuses(false); }
    @GetMapping("/api/admin") Map<String, Object> admin() {
        return Map.of("providers", booking.statuses(true), "accounts", accounts.count(), "alerts", alerts.count(),
            "delivery", jdbc.queryForList("select status, count(*) as total from notifications group by status"));
    }
    @GetMapping("/api/alerts") List<Alert> alerts(Principal user) {
        return alerts.findByAccountIdOrderByIdDesc(account(user).id, Pageable.ofSize(100));
    }
    @GetMapping("/api/notifications") List<Map<String, Object>> history(Principal user) {
        return jdbc.queryForList("""
            select n.id,n.message,n.channel,n.status,n.created_at,n.booking_url
            from notifications n join booking_alerts a on a.id=n.alert_id
            where a.account_id=? order by n.id desc limit 100
            """, account(user).id);
    }

    @PostMapping("/api/alerts") @ResponseStatus(HttpStatus.CREATED)
    Alert create(Principal user, @Valid @RequestBody Create input) {
        LocalDate today = LocalDate.now(Catalog.INDIA);
        if (input.movieId == 0 || input.showDate.isBefore(today) || input.showDate.isAfter(today.plusDays(365))
            || input.earliest.isAfter(input.latest) || !Booking.LANGUAGES.contains(input.language)
            || !Booking.FORMATS.contains(input.screeningFormat) || !Booking.CHANNELS.containsAll(input.channels)
            || input.simulation && booking.providers.stream().noneMatch(Simulator.class::isInstance)
            || !input.simulation && input.movieId < 0
            || input.seatType != null && !Booking.SEAT_TYPES.contains(input.seatType))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid alert preferences");
        Account account = account(user);
        if (input.channels.contains("EMAIL") && !account.emailVerified
            || input.channels.contains("TELEGRAM") && account.telegramChat == null
            || input.channels.contains("SMS") && account.phone == null
            || input.channels.contains("PUSH") && account.pushSubscription == null)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Link selected channels first");
        Alert alert = new Alert();
        alert.accountId = account.id;
        alert.movieId = input.movieId;
        alert.movieTitle = input.movieTitle.strip();
        alert.location = input.location.strip();
        alert.theatres = String.join("|", new LinkedHashSet<>(input.theatres));
        alert.showDate = input.showDate;
        alert.earliest = input.earliest;
        alert.latest = input.latest;
        alert.language = input.language;
        alert.screeningFormat = input.screeningFormat;
        if (input.seatType != null) alert.seatType = input.seatType;
        alert.channels = String.join(",", input.channels);
        alert.simulation = input.simulation;
        alert.active = true;
        alert.createdAt = Instant.now();
        return alerts.save(alert);
    }

    @DeleteMapping("/api/alerts/{id}") @ResponseStatus(HttpStatus.NO_CONTENT)
    void deactivate(Principal user, @PathVariable long id) {
        if (jdbc.update("update booking_alerts set active=false where id=? and account_id=?", id, account(user).id) == 0)
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
    }

    Account account(Principal user) { return accounts.findByEmail(user.getName()).orElseThrow(); }
}
