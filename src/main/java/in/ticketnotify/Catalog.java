package in.ticketnotify;

import com.fasterxml.jackson.databind.JsonNode;
import java.net.http.HttpClient;
import java.time.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.core.env.Environment;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.bind.annotation.*;

@RestController
class Catalog {
    static final ZoneId INDIA = ZoneId.of("Asia/Kolkata");
    private final Environment env;
    private final RestClient http;
    private final Map<String, CacheEntry> movies = new ConcurrentHashMap<>();
    record Response<T>(String status, String message, List<T> items) {}
    record Movie(long id, String title, String overview, String image, String backdrop,
                 String date, String language, double score) {}
    record Place(String id, String name, String address) {}
    record CacheEntry(Instant time, List<Movie> movies) {}

    Catalog(Environment env, ExternalHttp external) {
        this.env = env;
        this.http = external.client;
    }

    boolean demo() { return env.getProperty("ticketnotify.simulation", Boolean.class, false); }

    @GetMapping("/api/catalog/movies")
    Response<Movie> discover(@RequestParam(defaultValue = "trending") String mode,
                             @RequestParam(defaultValue = "") String q) {
        q = q.strip();
        if (q.length() > 100 || !Set.of("trending", "upcoming", "recent").contains(mode))
            return new Response<>("UNAVAILABLE", "Invalid movie filters.", List.of());
        String token = env.getProperty("TMDB_TOKEN", "");
        if (token.isBlank()) {
            if (!demo()) return new Response<>("UNAVAILABLE", "Movie discovery requires a TMDB connection.", List.of());
            String query = q.toLowerCase(Locale.ROOT);
            return new Response<>("SIMULATED", "Fictional film metadata for trying the alert workflow.",
                demoMovies().stream().filter(movie -> movie.title.toLowerCase(Locale.ROOT).contains(query)).toList());
        }
        String key = mode + "\n" + q.toLowerCase(Locale.ROOT);
        CacheEntry cached = movies.get(key);
        Instant now = Instant.now();
        if (cached != null && cached.time.plusSeconds(300).isAfter(now))
            return new Response<>("CACHED", "TMDB metadata cached for five minutes.", cached.movies);
        try {
            LocalDate today = LocalDate.now(INDIA);
            String query = q;
            JsonNode data = http.get().uri("https://api.themoviedb.org", builder -> {
                if (!query.isBlank()) return builder.path("/3/search/movie").queryParam("query", "{query}")
                    .queryParam("region", "IN").queryParam("include_adult", false).build(query);
                if (mode.equals("trending")) return builder.path("/3/trending/movie/week").build();
                boolean upcoming = mode.equals("upcoming");
                return builder.path("/3/discover/movie").queryParam("region", "IN")
                    .queryParam("with_release_type", "2|3").queryParam("include_adult", false)
                    .queryParam("release_date.gte", upcoming ? today.plusDays(1) : today.minusDays(30))
                    .queryParam("release_date.lte", upcoming ? today.plusDays(120) : today)
                    .queryParam("sort_by", upcoming ? "primary_release_date.asc" : "popularity.desc").build();
            }).headers(headers -> headers.setBearerAuth(token)).retrieve().body(JsonNode.class);
            List<Movie> result = new ArrayList<>();
            for (JsonNode movie : data.path("results")) {
                if (movie.path("adult").asBoolean() || movie.path("id").asLong() <= 0) continue;
                result.add(new Movie(movie.path("id").asLong(), movie.path("title").asText(),
                    movie.path("overview").asText(), image(movie, "poster_path", "w500"),
                    image(movie, "backdrop_path", "w1280"), movie.path("release_date").asText(),
                    movie.path("original_language").asText(), movie.path("vote_average").asDouble()));
            }
            synchronized (movies) {
                if (movies.size() >= 256) movies.clear();
                movies.put(key, new CacheEntry(now, List.copyOf(result)));
            }
            return new Response<>("LIVE", "TMDB movie metadata. Search and trending may include international films.", result);
        } catch (RuntimeException unavailable) {
            if (cached != null && cached.time.plusSeconds(86400).isAfter(now))
                return new Response<>("CACHED", "TMDB unavailable. Showing previously fetched metadata.", cached.movies);
            return new Response<>("UNAVAILABLE", "TMDB is temporarily unavailable.", List.of());
        }
    }

    @GetMapping("/api/catalog/places")
    Response<Place> places(@RequestParam(defaultValue = "") String q,
                           @RequestParam(defaultValue = "city") String kind) {
        if (q.strip().length() < 2 || q.length() > 150 || !Set.of("city", "theatre").contains(kind))
            return new Response<>("UNAVAILABLE", "Enter a city, state or locality to search.", List.of());
        String key = env.getProperty("PLACES_API_KEY", "");
        boolean theatres = kind.equals("theatre");
        if (key.isBlank()) {
            if (!demo()) return new Response<>("UNAVAILABLE", "Location discovery requires Google Places.", List.of());
            return new Response<>("SIMULATED", "Fictional discovery results for the simulator.",
                theatres ? List.of(new Place("demo-central", "Demo Central Cinema", q),
                    new Place("demo-north", "Demo North Screens", q))
                    : List.of(new Place("demo-location", q.strip() + ", India", "Simulation")));
        }
        try {
            Map<String, Object> body = theatres
                ? Map.of("textQuery", "movie theatres in " + q + ", India", "regionCode", "IN",
                    "includedType", "movie_theater", "strictTypeFiltering", true, "pageSize", 20)
                : Map.of("textQuery", q + ", India", "regionCode", "IN",
                    "includedType", "locality", "strictTypeFiltering", true, "pageSize", 12);
            JsonNode data = http.post().uri("https://places.googleapis.com/v1/places:searchText")
                .header("X-Goog-Api-Key", key)
                .header("X-Goog-FieldMask", "places.id,places.displayName,places.formattedAddress")
                .body(body).retrieve().body(JsonNode.class);
            List<Place> result = new ArrayList<>();
            for (JsonNode place : data.path("places")) {
                String address = place.path("formattedAddress").asText();
                if (address.endsWith("India")) result.add(new Place(place.path("id").asText(),
                    place.path("displayName").path("text").asText(), address));
            }
            return new Response<>("LIVE", "Location data from Google Maps.", result);
        } catch (RuntimeException unavailable) {
            return new Response<>("UNAVAILABLE", "Google Places is temporarily unavailable.", List.of());
        }
    }

    private static String image(JsonNode movie, String field, String size) {
        String path = movie.path(field).asText("");
        return path.matches("/[a-zA-Z0-9]+\\.(jpg|png|webp)") ? "https://image.tmdb.org/t/p/" + size + path : "";
    }

    private static List<Movie> demoMovies() {
        return List.of(
            new Movie(-1, "After the Monsoon", "A photographer returns to the coast and follows a trail of letters left behind by a stranger.", "", "", "", "ml", 0),
            new Movie(-2, "The Midnight Local", "Two passengers race across Mumbai on the last train of the night.", "", "", "", "hi", 0),
            new Movie(-3, "Signal at Dawn", "A radio engineer hears a transmission from an abandoned hill station.", "", "", "", "ta", 0),
            new Movie(-4, "A Map of the Stars", "A schoolteacher and her students build an observatory from salvaged parts.", "", "", "", "te", 0));
    }
}

@Service
class ExternalHttp {
    final RestClient client;

    ExternalHttp() {
        var factory = new JdkClientHttpRequestFactory(HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(4)).build());
        factory.setReadTimeout(Duration.ofSeconds(7));
        client = RestClient.builder().requestFactory(factory).build();
    }
}
