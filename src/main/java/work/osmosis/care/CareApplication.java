package work.osmosis.care;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * care.example.test — taking care of yourself: the daily routine for health, teeth, hair and skin.
 *
 * <p>The whole routine (steps, products, phases, the check-in, the weather tip) lives in the database and is
 * changed on the page; {@code routine.json} only fills an empty one. The database also keeps what was done on
 * which day and the weekly check-ins. Care also reaches out: pushes to the phone on the days that
 * differ, gloves on a cold day, and a product running low goes straight onto Cart's list.
 */
@SpringBootApplication
@EnableScheduling
public class CareApplication {
    public static void main(String[] args) {
        SpringApplication.run(CareApplication.class, args);
    }
}
