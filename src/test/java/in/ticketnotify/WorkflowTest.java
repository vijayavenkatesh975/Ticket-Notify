package in.ticketnotify;

import java.time.*;
import java.util.Map;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("demo")
class WorkflowTest {
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate jdbc;
    @Autowired Booking booking;

    @Test void demoSeparatesCurrentAndUpcomingMoviesAndFiltersLanguage() throws Exception {
        mvc.perform(get("/api/catalog/movies").param("mode", "now").param("language", "ml"))
            .andExpect(jsonPath("$.items.length()").value(1))
            .andExpect(jsonPath("$.items[0].title").value("After the Monsoon"));
        mvc.perform(get("/api/catalog/movies").param("mode", "upcoming").param("language", "ta"))
            .andExpect(jsonPath("$.items.length()").value(1))
            .andExpect(jsonPath("$.items[0].title").value("Signal at Dawn"));
        mvc.perform(get("/api/catalog/places").param("kind", "theatre").param("lat", "91").param("lon", "76"))
            .andExpect(jsonPath("$.status").value("UNAVAILABLE"));
    }

    @Test void accountAndSimulationJourney() throws Exception {
        mvc.perform(get("/")).andExpect(status().isOk());
        mvc.perform(get("/index.html")).andExpect(status().isOk())
            .andExpect(content().string(org.hamcrest.Matchers.containsString("<title>TicketNotify")));
        mvc.perform(get("/api/catalog/movies")).andExpect(jsonPath("$.status").value("SIMULATED"));
        mvc.perform(get("/api/catalog/places").param("q","Kochi").param("kind","theatre"))
            .andExpect(jsonPath("$.items.length()").value(2));
        mvc.perform(get("/api/alerts")).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/register").contentType("application/json").content("{}"))
            .andExpect(status().isForbidden());
        MockHttpSession owner = register("owner@example.test");
        MockHttpSession stranger = register("stranger@example.test");
        var payload = Map.of("movieId", -1, "movieTitle", "After the Monsoon", "location", "Kochi, India",
            "theatres", new String[]{"demo-central · Demo Central Cinema", "demo-north · Demo North Screens"},
            "showDate", LocalDate.now(Catalog.INDIA).plusDays(1).toString(), "earliest","10:00","latest","22:00",
            "language","Hindi","screeningFormat","2D","channels",new String[]{});
        var mutable = new java.util.HashMap<String,Object>(payload);
        mutable.put("simulation", true);
        mutable.put("seatType", "Recliner");
        String saved = mvc.perform(post("/api/alerts").session(owner).with(csrf()).contentType("application/json")
            .content(json.writeValueAsString(mutable))).andExpect(status().isCreated()).andReturn()
            .getResponse().getContentAsString();
        long id = json.readTree(saved).path("id").asLong();
        String showtimes = "/api/alerts/" + id + "/showtimes";
        mvc.perform(get(showtimes).session(stranger)).andExpect(status().isNotFound());
        mvc.perform(get(showtimes + "/stream").session(stranger)).andExpect(status().isNotFound());
        booking.poll();
        mvc.perform(get(showtimes).session(owner)).andExpect(status().isOk())
            .andExpect(jsonPath("$.source").value("DEMO"))
            .andExpect(jsonPath("$.shows[0].availability").value("NOT_OPEN"))
            .andExpect(jsonPath("$.shows[0].seatTypes[0]").value("Recliner"));
        var stream = mvc.perform(get(showtimes + "/stream").session(owner))
            .andExpect(request().asyncStarted()).andReturn();
        assertThat(stream.getResponse().getContentAsString()).contains("event:showtimes", "NOT_OPEN");

        mvc.perform(get("/api/admin").session(owner)).andExpect(status().isForbidden());
        mvc.perform(delete("/api/alerts/" + id).session(stranger).with(csrf())).andExpect(status().isNotFound());
        jdbc.update("update booking_alerts set created_at=? where id=?",
            java.sql.Timestamp.from(Instant.now().minusSeconds(60)), id);
        booking.poll();
        booking.poll();
        mvc.perform(get("/api/notifications").session(owner)).andExpect(status().isOk())
            .andExpect(jsonPath("$.length()").value(2))
            .andExpect(jsonPath("$[0].message").value(org.hamcrest.Matchers.startsWith("[SIMULATION]")));
        mvc.perform(get(showtimes).session(owner)).andExpect(jsonPath("$.shows[0].availability").value("OPEN"));
        jdbc.update("update booking_alerts set created_at=? where id=?",
            java.sql.Timestamp.from(Instant.now().minusSeconds(100)), id);
        booking.poll();
        mvc.perform(get(showtimes).session(owner)).andExpect(jsonPath("$.shows[0].availability").value("FAST_FILLING"));
        jdbc.update("update booking_alerts set created_at=? where id=?",
            java.sql.Timestamp.from(Instant.now().minusSeconds(160)), id);
        booking.poll();
        mvc.perform(get(showtimes).session(owner)).andExpect(jsonPath("$.shows[0].availability").value("SOLD_OUT"));
        mvc.perform(get("/api/notifications").session(owner)).andExpect(jsonPath("$.length()").value(2));
        mvc.perform(get("/api/notifications").session(stranger)).andExpect(jsonPath("$.length()").value(0));
        mvc.perform(delete("/api/alerts/" + id).session(owner).with(csrf())).andExpect(status().isNoContent());
        mvc.perform(get("/api/alerts").session(owner)).andExpect(jsonPath("$[0].active").value(false));
    }

    @Test void numericEmailCodeHasAnAttemptLimitAndCanBeUsedOnce() throws Exception {
        String email = "otp@example.test";
        MockHttpSession session = register(email);
        long id = jdbc.queryForObject("select id from accounts where email=?", Long.class, email);
        String hash = new org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder().encode("041827");
        jdbc.update("""
            insert into link_challenges(account_id,channel,code_hash,destination,expires_at)
            values (?, 'EMAIL', ?, ?, ?)
            """, id, hash, email, java.sql.Timestamp.from(Instant.now().plusSeconds(600)));
        for (int attempt = 0; attempt < 5; attempt++)
            confirmEmail(session, "000000", 400);
        confirmEmail(session, "041827", 400);
        jdbc.update("update link_challenges set attempts=0 where account_id=?", id);
        confirmEmail(session, "041827", 204);
        confirmEmail(session, "041827", 400);
        mvc.perform(get("/api/me").session(session)).andExpect(jsonPath("$.emailVerified").value(true));
    }

    private void confirmEmail(MockHttpSession session, String code, int expected) throws Exception {
        mvc.perform(post("/api/links/EMAIL/confirm").session(session).with(csrf())
            .contentType("application/json").content(json.writeValueAsString(Map.of("code",code))))
            .andExpect(status().is(expected));
    }

    @Test void onlyApprovedPushDestinationsAreAccepted() {
        assertThat(Delivery.validateEndpoint("https://fcm.googleapis.com/fcm/send/example")).startsWith("https://");
        assertThatIllegalArgumentException().isThrownBy(() -> Delivery.validateEndpoint("https://fcm.googleapis.com@localhost/x"));
        assertThatIllegalArgumentException().isThrownBy(() -> Delivery.validateEndpoint("https://fcm.googleapis.com:8443/x"));
    }

    @Test void simulatorUsesInclusiveTimeWindowAndRequiresFutureShow() {
        Alert alert = new Alert();
        alert.movieId = -1;
        alert.simulation = true;
        alert.showDate = LocalDate.of(2030, 1, 1);
        alert.theatres = "a|b";
        alert.earliest = LocalTime.of(12, 0);
        alert.latest = LocalTime.of(14, 0);
        alert.language = "Hindi";
        alert.screeningFormat = "2D";
        Showing match = new Showing("Simulator", "1", -1, "b", alert.showDate, alert.latest, "Hindi", "2D", Availability.OPEN, null);
        Instant show = alert.showDate.atTime(alert.latest).atZone(Catalog.INDIA).toInstant();
        assertThat(Booking.matches(alert, match, show.minusSeconds(1))).isTrue();
        assertThat(Booking.matches(alert, match, show)).isFalse();
        Showing wrongLanguage = new Showing("Simulator", "1", -1, "b", alert.showDate, alert.latest, "Tamil", "2D", Availability.OPEN, null);
        assertThat(Booking.matches(alert, wrongLanguage, show.minusSeconds(1))).isFalse();
        alert.seatType = "Recliner";
        assertThat(Booking.matches(alert, match, show.minusSeconds(1))).isFalse();
        var recliner = new Showing("Simulator", "1", -1, "b", alert.showDate, alert.latest,
            "Hindi", "2D", Availability.OPEN, null, java.util.Set.of("Recliner"));
        assertThat(Booking.matches(alert, recliner, show.minusSeconds(1))).isTrue();
    }

    private MockHttpSession register(String email) throws Exception {
        String password = "an-example-password-123";
        mvc.perform(post("/api/register").with(csrf()).contentType("application/json")
            .content(json.writeValueAsString(Map.of("email",email,"password",password))))
            .andExpect(status().isCreated());
        return (MockHttpSession) mvc.perform(post("/api/login").with(csrf())
            .param("email",email).param("password",password)).andExpect(status().isNoContent())
            .andReturn().getRequest().getSession(false);
    }
}
