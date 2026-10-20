package work.osmosis.care.domain;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface SkipRepository extends JpaRepository<Skip, Long> {

    List<Skip> findBySkippedOnGreaterThanEqual(LocalDate from);

    Optional<Skip> findBySkippedOnAndStepId(LocalDate skippedOn, String stepId);
}
