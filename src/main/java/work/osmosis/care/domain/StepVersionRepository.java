package work.osmosis.care.domain;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface StepVersionRepository extends JpaRepository<StepVersion, Long> {

    /** Every version, the oldest first: the first version of each step also sets the routine's order. */
    List<StepVersion> findAllByOrderByIdAsc();

    Optional<StepVersion> findByStepIdAndValidFrom(String stepId, LocalDate validFrom);
}
