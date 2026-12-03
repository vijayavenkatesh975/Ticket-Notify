package in.ticketnotify;

import jakarta.persistence.*;
import jakarta.servlet.http.*;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.*;
import org.springframework.core.env.Environment;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.http.HttpStatus;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.core.userdetails.*;
import org.springframework.security.crypto.factory.PasswordEncoderFactories;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.header.writers.StaticHeadersWriter;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@Entity
@Table(name = "accounts")
class Account {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) Long id;
    @Column(nullable = false, unique = true, length = 254) String email;
    @Column(nullable = false, length = 100) String passwordHash;
    boolean administrator;
    boolean emailVerified;
    String telegramChat;
    String phone;
    @Column(length = 2500) String pushSubscription;
}

interface AccountRepository extends JpaRepository<Account, Long> {
    Optional<Account> findByEmail(String email);
}

@Configuration
class SecurityConfiguration {
    @Bean PasswordEncoder passwordEncoder() {
        return PasswordEncoderFactories.createDelegatingPasswordEncoder();
    }

    @Bean UserDetailsService users(AccountRepository accounts) {
        return email -> accounts.findByEmail(email.strip().toLowerCase(Locale.ROOT))
            .map(account -> User.withUsername(account.email).password(account.passwordHash)
                .roles(account.administrator ? "ADMIN" : "USER").build())
            .orElseThrow(() -> new UsernameNotFoundException("Invalid credentials"));
    }

    @Bean SecurityFilterChain security(HttpSecurity http) throws Exception {
        return http.authorizeHttpRequests(rules -> rules
                .requestMatchers("/", "/index.html", "/app.js", "/style.css", "/sw.js", "/error",
                    "/api/csrf", "/api/register", "/api/login", "/api/catalog/**", "/api/providers").permitAll()
                .requestMatchers("/api/admin/**").hasRole("ADMIN")
                .anyRequest().authenticated())
            .requestCache(cache -> cache.disable())
            .formLogin(form -> form.loginProcessingUrl("/api/login").usernameParameter("email")
                .successHandler((request, response, auth) -> response.setStatus(204))
                .failureHandler((request, response, exception) -> response.sendError(401)))
            .logout(logout -> logout.logoutUrl("/api/logout")
                .logoutSuccessHandler((request, response, auth) -> response.setStatus(204)))
            .exceptionHandling(errors -> errors.authenticationEntryPoint(
                (request, response, exception) -> response.sendError(401)))
            .headers(headers -> headers.contentSecurityPolicy(csp -> csp.policyDirectives(
                "default-src 'self'; img-src 'self' https://image.tmdb.org; object-src 'none'; frame-ancestors 'none'; base-uri 'none'; form-action 'self'"))
                .addHeaderWriter(new StaticHeadersWriter("Referrer-Policy", "no-referrer")))
            .build();
    }

    @Bean ApplicationRunner provisionAdmin(Environment env, AccountRepository accounts, PasswordEncoder encoder) {
        return args -> {
            String email = env.getProperty("ADMIN_EMAIL", "").strip().toLowerCase(Locale.ROOT);
            String password = env.getProperty("ADMIN_PASSWORD", "");
            if (email.isEmpty() && password.isEmpty()) return;
            if (!email.contains("@") || password.length() < 16 || Accounts.bytes(password) > 72) {
                throw new IllegalStateException("Configure an admin email and a password of 16–72 UTF-8 bytes");
            }
            Account account = accounts.findByEmail(email).orElseGet(Account::new);
            if (account.id != null && !account.administrator)
                throw new IllegalStateException("Admin email belongs to an existing user");
            if (account.id == null) {
                account.email = email;
                account.passwordHash = encoder.encode(password);
                account.administrator = true;
                accounts.save(account);
            }
        };
    }
}

@RestController
class Accounts {
    private final AccountRepository accounts;
    private final PasswordEncoder encoder;

    Accounts(AccountRepository accounts, PasswordEncoder encoder) {
        this.accounts = accounts;
        this.encoder = encoder;
    }

    record Registration(@NotBlank @Email @Size(max = 254) String email,
                        @NotBlank @Size(min = 12, max = 72) String password) {}

    @GetMapping("/api/csrf") CsrfToken csrf(CsrfToken token) { return token; }

    @PostMapping("/api/register") @ResponseStatus(HttpStatus.CREATED)
    void register(@Valid @RequestBody Registration input) {
        if (bytes(input.password()) > 72)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Password exceeds 72 UTF-8 bytes");
        Account account = new Account();
        account.email = input.email().strip().toLowerCase(Locale.ROOT);
        account.passwordHash = encoder.encode(input.password());
        try {
            accounts.saveAndFlush(account);
        } catch (DataIntegrityViolationException duplicate) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Account already exists");
        }
    }

    @GetMapping("/api/me") Map<String, Object> me(java.security.Principal principal) {
        Account account = accounts.findByEmail(principal.getName()).orElseThrow();
        return Map.of("email", account.email, "admin", account.administrator,
            "telegram", account.telegramChat != null, "emailVerified", account.emailVerified,
            "sms", account.phone != null, "push", account.pushSubscription != null);
    }

    static int bytes(String password) {
        return password.getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
    }
}
