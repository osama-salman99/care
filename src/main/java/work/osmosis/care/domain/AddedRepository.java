package work.osmosis.care.domain;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface AddedRepository extends JpaRepository<Added, Long> {

    List<Added> findByAddedOnGreaterThanEqual(LocalDate from);

    Optional<Added> findByAddedOnAndStepId(LocalDate addedOn, String stepId);
}
