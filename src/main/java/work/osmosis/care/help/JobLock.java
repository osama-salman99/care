package work.osmosis.care.help;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.springframework.stereotype.Component;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;

/**
 * Keeps a timed job from running in both copies at once while a deploy overlaps them. The lock is
 * PostgreSQL's and lasts until the caller's transaction ends, so a copy that gets it next also sees
 * what the first one wrote ("already sent"). The in-memory database of the tests has no such locks;
 * there it always says yes.
 */
@Component
public class JobLock {

    @PersistenceContext
    private EntityManager em;
    private final boolean postgres;

    public JobLock(DataSource data) throws SQLException {
        try (Connection c = data.getConnection()) {
            postgres = "PostgreSQL".equals(c.getMetaData().getDatabaseProductName());
        }
    }

    /** True when this copy may run {@code job} now. Call inside the job's transaction. */
    public boolean take(String job) {
        if (!postgres) {
            return true;
        }
        Object got = em.createNativeQuery("select pg_try_advisory_xact_lock(hashtext(:job))")
                .setParameter("job", "care/" + job).getSingleResult();
        return Boolean.TRUE.equals(got);
    }
}
