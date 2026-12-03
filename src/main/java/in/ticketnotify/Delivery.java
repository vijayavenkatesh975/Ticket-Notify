package in.ticketnotify;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.sql.Timestamp;
import java.time.*;
import java.util.*;
import org.springframework.core.env.Environment;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.HttpStatus;
import nl.martijndwars.webpush.Notification;
import nl.martijndwars.webpush.PushService;

@Service
class Delivery {
    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(Delivery.class);
    final Environment env;
    final ExternalHttp http;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaction;
    private final ObjectProvider<JavaMailSender> mail;
    private final ObjectMapper json;

    Delivery(Environment env, ExternalHttp http, JdbcTemplate jdbc, TransactionTemplate transaction,
             ObjectProvider<JavaMailSender> mail, ObjectMapper json) {
        this.env = env;
        this.http = http;
        this.jdbc = jdbc;
        this.transaction = transaction;
        this.mail = mail;
        this.json = json;
    }

    String setting(String key) { return env.getProperty(key, ""); }

    static String digest(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }

    @Scheduled(fixedDelayString = "${DELIVERY_INTERVAL_MS:5000}")
    void flush() {
        List<Long> due = jdbc.queryForList("""
            select id from notifications where status in ('PENDING','RETRY','SENDING')
            and due_at<=current_timestamp order by id limit 20
            """, Long.class);
        for (long id : due) {
            Map<String, Object> item = transaction.execute(status -> {
                int claimed = jdbc.update("""
                    update notifications set status='SENDING', attempts=attempts+1, due_at=?
                    where id=? and status in ('PENDING','RETRY','SENDING') and due_at<=current_timestamp
                    """, Timestamp.from(Instant.now().plusSeconds(180)), id);
                if (claimed == 0) return null;
                return jdbc.queryForMap("""
                    select n.*, a.active, a.simulation, u.email, u.email_verified, u.phone,
                    u.telegram_chat,u.push_subscription
                    from notifications n join booking_alerts a on a.id=n.alert_id
                    join accounts u on u.id=a.account_id where n.id=?
                    """, id);
            });
            if (item == null) continue;
            int attempts = ((Number) item.get("attempts")).intValue();
            if (!Boolean.TRUE.equals(item.get("active"))) {
                finish(id, attempts, "CANCELLED");
                continue;
            }
            if (attempts > 4) {
                finish(id, attempts, "FAILED");
                continue;
            }
            try {
                String link = (String) item.get("booking_url");
                send((String) item.get("channel"), item, item.get("message")
                    + (link == null ? "" : "\n" + link));
                finish(id, attempts, "DELIVERED");
            } catch (Exception failure) {
                finish(id, attempts, attempts == 4 ? "FAILED" : "RETRY");
                log.warn("Delivery {} attempt {} failed ({})", id, attempts, failure.getClass().getSimpleName());
            }
        }
    }

    private void finish(long id, int attempts, String status) {
        jdbc.update("update notifications set status=?,due_at=? where id=? and attempts=? and status='SENDING'",
            status, Timestamp.from(Instant.now().plusSeconds(30L << Math.min(attempts, 4))), id, attempts);
    }

    private void send(String channel, Map<String, Object> item, String message) throws Exception {
        switch (channel) {
            case "EMAIL" -> {
                if (!Boolean.TRUE.equals(item.get("email_verified"))) throw new IllegalStateException();
                email((String) item.get("email"), message);
            }
            case "TELEGRAM" -> telegram((String) item.get("telegram_chat"), message);
            case "SMS" -> sms((String) item.get("phone"), message);
            case "PUSH" -> {
                JsonNode sub = json.readTree((String) item.get("push_subscription"));
                String endpoint = validateEndpoint(sub.path("endpoint").asText());
                if (Security.getProvider("BC") == null)
                    Security.addProvider(new org.bouncycastle.jce.provider.BouncyCastleProvider());
                PushService push = new PushService(setting("VAPID_PUBLIC_KEY"), setting("VAPID_PRIVATE_KEY"),
                    setting("VAPID_SUBJECT"));
                var response = push.send(new Notification(endpoint, sub.path("keys").path("p256dh").asText(),
                    sub.path("keys").path("auth").asText(), json.writeValueAsString(Map.of("body", message))));
                if (response.getStatusLine().getStatusCode() / 100 != 2) throw new IllegalStateException("Push rejected");
            }
            default -> throw new IllegalArgumentException("Unknown channel");
        }
    }

    static String validateEndpoint(String endpoint) {
        URI uri = URI.create(endpoint);
        if (!"https".equals(uri.getScheme()) || uri.getPort() != -1 || uri.getUserInfo() != null
            || uri.getFragment() != null || uri.getHost() == null || !Set.of("fcm.googleapis.com",
                "updates.push.services.mozilla.com", "web.push.apple.com").contains(uri.getHost()))
            throw new IllegalArgumentException("Unsupported push endpoint");
        return endpoint;
    }

    void email(String recipient, String message) {
        if (setting("SMTP_HOST").isBlank() || setting("SMTP_FROM").isBlank())
            throw new IllegalStateException("SMTP unavailable");
        SimpleMailMessage email = new SimpleMailMessage();
        email.setFrom(setting("SMTP_FROM"));
        email.setTo(Objects.requireNonNull(recipient));
        email.setSubject("TicketNotify");
        email.setText(message);
        mail.getObject().send(email);
    }

    void telegram(String chat, String message) {
        if (setting("TELEGRAM_TOKEN").isBlank() || chat == null) throw new IllegalStateException("Telegram unavailable");
        http.client.post().uri("https://api.telegram.org/bot{token}/sendMessage", setting("TELEGRAM_TOKEN"))
            .contentType(MediaType.APPLICATION_JSON).body(Map.of("chat_id", chat, "text", message))
            .retrieve().toBodilessEntity();
    }

    void sms(String phone, String message) {
        if (setting("TWILIO_SID").isBlank() || setting("TWILIO_FROM").isBlank() || phone == null)
            throw new IllegalStateException("SMS unavailable");
        var body = new org.springframework.util.LinkedMultiValueMap<String, String>();
        body.add("From", setting("TWILIO_FROM"));
        body.add("To", phone);
        body.add("Body", message);
        http.client.post().uri("https://api.twilio.com/2010-04-01/Accounts/{sid}/Messages.json", setting("TWILIO_SID"))
            .headers(headers -> headers.setBasicAuth(setting("TWILIO_SID"), setting("TWILIO_TOKEN")))
            .contentType(MediaType.APPLICATION_FORM_URLENCODED).body(body).retrieve().toBodilessEntity();
    }
}

@RestController
@RequestMapping("/api/links")
class Links {
    private final Delivery delivery;
    private final AlertApi users;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaction;
    private final SecureRandom random = new SecureRandom();
    private final org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder otpEncoder =
        new org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder();

    Links(Delivery delivery, AlertApi users, JdbcTemplate jdbc, TransactionTemplate transaction) {
        this.delivery = delivery;
        this.users = users;
        this.jdbc = jdbc;
        this.transaction = transaction;
    }

    @GetMapping Map<String, String> config() {
        return Map.of("pushKey", delivery.setting("VAPID_PRIVATE_KEY").isBlank() ? "" : delivery.setting("VAPID_PUBLIC_KEY"),
            "telegramBot", delivery.setting("TELEGRAM_BOT"),
            "email", Boolean.toString(!delivery.setting("SMTP_HOST").isBlank()),
            "sms", Boolean.toString(!delivery.setting("TWILIO_SID").isBlank()));
    }

    record Begin(String phone) {}

    @PostMapping("/{channel}/start")
    Map<String, String> start(Principal principal, @PathVariable String channel,
                              @RequestBody(required=false) Begin input) {
        Account account = users.account(principal);
        String destination = switch (channel) {
            case "EMAIL" -> account.email;
            case "SMS" -> {
                if (input == null || input.phone == null || !input.phone.matches("\\+91[6-9][0-9]{9}"))
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Enter an Indian mobile number");
                yield input.phone;
            }
            case "TELEGRAM" -> {
                if (!delivery.setting("TELEGRAM_BOT").matches("[A-Za-z0-9_]{5,32}")
                    || delivery.setting("TELEGRAM_TOKEN").isBlank()) throw unavailable();
                yield "";
            }
            default -> throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        };
        boolean telegram = channel.equals("TELEGRAM");
        String code = telegram ? HexFormat.of().formatHex(random.generateSeed(24))
            : String.format(Locale.ROOT, "%06d", random.nextInt(1_000_000));
        String hash = telegram ? Delivery.digest(code) : otpEncoder.encode(code);
        transaction.executeWithoutResult(status -> {
            jdbc.queryForObject("select id from accounts where id=? for update", Long.class, account.id);
            if (jdbc.queryForObject("""
                select count(*) from link_challenges where account_id=? and channel=? and expires_at>?
                """, Integer.class, account.id, channel, Timestamp.from(Instant.now().plusSeconds(540))) > 0)
                throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Try again in a minute");
            jdbc.update("delete from link_challenges where account_id=? and channel=?", account.id, channel);
            jdbc.update("""
                insert into link_challenges(account_id,channel,code_hash,destination,expires_at) values (?,?,?,?,?)
                """, account.id, channel, hash, destination, Timestamp.from(Instant.now().plusSeconds(600)));
        });
        try {
            switch (channel) {
                case "EMAIL" -> delivery.email(destination, "Your TicketNotify verification code is " + code);
                case "SMS" -> delivery.sms(destination, "TicketNotify verification code: " + code);
                default -> { return Map.of("url", "https://t.me/" + delivery.setting("TELEGRAM_BOT") + "?start=" + code); }
            }
        } catch (RuntimeException failure) {
            jdbc.update("delete from link_challenges where code_hash=?", hash);
            throw unavailable();
        }
        return Map.of("message", "Verification code sent.");
    }

    record Code(String code) {}

    @PostMapping("/{channel}/confirm") @ResponseStatus(HttpStatus.NO_CONTENT)
    void confirm(Principal principal, @PathVariable String channel, @RequestBody Code input) {
        if (!Set.of("EMAIL", "SMS").contains(channel) || input.code == null || !input.code.matches("[0-9]{6}|[a-f0-9]{12}"))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid verification code");
        long account = users.account(principal).id;
        boolean confirmed = input.code.length() == 6 ? consumeOtp(channel, input.code, account)
            : consume(channel, input.code, account, null);
        if (!confirmed)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid or expired code");
    }

    private boolean consumeOtp(String channel, String code, long account) {
        return Boolean.TRUE.equals(transaction.execute(status -> {
            jdbc.queryForObject("select id from accounts where id=? for update", Long.class, account);
            var rows = jdbc.queryForList("""
                select code_hash,destination,attempts from link_challenges
                where account_id=? and channel=? and expires_at>current_timestamp
                """, account, channel);
            if (rows.isEmpty()) return false;
            var challenge = rows.getFirst();
            String hash = (String) challenge.get("code_hash");
            if (((Number) challenge.get("attempts")).intValue() >= 5 || !hash.startsWith("$2")) return false;
            if (!otpEncoder.matches(code, hash)) {
                jdbc.update("update link_challenges set attempts=attempts+1 where account_id=? and channel=?",
                    account, channel);
                return false;
            }
            jdbc.update("delete from link_challenges where account_id=? and channel=?", account, channel);
            if (channel.equals("EMAIL")) jdbc.update("update accounts set email_verified=true where id=?", account);
            else jdbc.update("update accounts set phone=? where id=?", challenge.get("destination"), account);
            return true;
        }));
    }

    boolean consume(String channel, String code, Long account, String chat) {
        return Boolean.TRUE.equals(transaction.execute(status -> {
            var rows = jdbc.queryForList("""
                select account_id,destination from link_challenges
                where code_hash=? and channel=? and expires_at>current_timestamp
                """, Delivery.digest(code), channel);
            if (rows.isEmpty()) return false;
            long id = ((Number) rows.getFirst().get("account_id")).longValue();
            if (account != null && id != account) return false;
            jdbc.queryForObject("select id from accounts where id=? for update", Long.class, id);
            if (jdbc.update("delete from link_challenges where code_hash=?", Delivery.digest(code)) != 1) return false;
            switch (channel) {
                case "EMAIL" -> jdbc.update("update accounts set email_verified=true where id=?", id);
                case "SMS" -> jdbc.update("update accounts set phone=? where id=?", rows.getFirst().get("destination"), id);
                case "TELEGRAM" -> jdbc.update("update accounts set telegram_chat=? where id=?", chat, id);
                default -> throw new IllegalArgumentException();
            }
            return true;
        }));
    }

    @PutMapping("/push") @ResponseStatus(HttpStatus.NO_CONTENT)
    void push(Principal principal, @RequestBody JsonNode sub) {
        String endpoint = sub.path("endpoint").asText();
        String key = sub.path("keys").path("p256dh").asText();
        String auth = sub.path("keys").path("auth").asText();
        if (config().get("pushKey").isBlank() || endpoint.length() > 1500
            || !key.matches("[A-Za-z0-9_-]{87}") || !auth.matches("[A-Za-z0-9_-]{22}"))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid push subscription");
        try { Delivery.validateEndpoint(endpoint); }
        catch (IllegalArgumentException invalid) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unsupported browser push endpoint");
        }
        String stored = new ObjectMapper().createObjectNode().put("endpoint", endpoint)
            .set("keys", new ObjectMapper().createObjectNode().put("p256dh", key).put("auth", auth)).toString();
        jdbc.update("update accounts set push_subscription=? where id=?", stored, users.account(principal).id);
    }

    @DeleteMapping("/{channel}") @ResponseStatus(HttpStatus.NO_CONTENT)
    void unlink(Principal principal, @PathVariable String channel) {
        String assignment = switch (channel) {
            case "EMAIL" -> "email_verified=false";
            case "TELEGRAM" -> "telegram_chat=null";
            case "SMS" -> "phone=null";
            case "PUSH" -> "push_subscription=null";
            default -> throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        };
        long id = users.account(principal).id;
        transaction.executeWithoutResult(status -> {
            jdbc.update("update accounts set " + assignment + " where id=?", id);
            jdbc.update("delete from link_challenges where account_id=? and channel=?", id, channel);
        });
    }

    private static ResponseStatusException unavailable() {
        return new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Delivery channel unavailable");
    }
}

@Service
class TelegramLinkPoller {
    private final Delivery delivery;
    private final Links links;
    private long offset;

    TelegramLinkPoller(Delivery delivery, Links links) {
        this.delivery = delivery;
        this.links = links;
    }

    @Scheduled(fixedDelayString = "${TELEGRAM_INTERVAL_MS:10000}")
    void poll() {
        String token = delivery.setting("TELEGRAM_TOKEN");
        if (token.isBlank()) return;
        try {
            JsonNode updates = delivery.http.client.get()
                .uri("https://api.telegram.org/bot{token}/getUpdates?offset={offset}", token, offset)
                .retrieve().body(JsonNode.class);
            for (JsonNode update : updates.path("result")) {
                JsonNode message = update.path("message");
                String text = message.path("text").asText();
                if (message.path("chat").path("type").asText().equals("private")
                    && text.matches("/start [a-f0-9]{48}")) {
                    String chat = message.path("chat").path("id").asText();
                    if (links.consume("TELEGRAM", text.substring(7), null, chat))
                        delivery.telegram(chat, "Your TicketNotify account is linked.");
                }
                offset = Math.max(offset, update.path("update_id").asLong() + 1);
            }
        } catch (RuntimeException failure) {
            org.slf4j.LoggerFactory.getLogger(TelegramLinkPoller.class)
                .warn("Telegram polling failed ({})", failure.getClass().getSimpleName());
        }
    }
}
