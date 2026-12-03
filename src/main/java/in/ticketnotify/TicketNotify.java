package in.ticketnotify;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

@EnableScheduling
@SpringBootApplication
public class TicketNotify {
    public static void main(String[] args) {
        SpringApplication.run(TicketNotify.class, args);
    }
}
