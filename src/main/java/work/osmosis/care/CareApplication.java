package work.osmosis.care;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * care.example.test — taking care of yourself: the daily routine for scalp, hair, skin and the rest.
 *
 * <p>The routine itself (steps, products, notes) lives in {@code routine.json}. The database keeps what was
 * done on which day and the weekly check-ins. Care also reaches out: pushes to the phone on the days that
 * differ, gloves on a cold day, and a product running low goes straight onto Cart's list.
 */
@SpringBootApplication
@EnableScheduling
public class CareApplication {
    public static void main(String[] args) {
        SpringApplication.run(CareApplication.class, args);
    }
}
