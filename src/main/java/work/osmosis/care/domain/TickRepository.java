package work.osmosis.care.domain;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface TickRepository extends JpaRepository<Tick, Long> {

    List<Tick> findByDoneOnGreaterThanEqualOrderByDoneOnAscTickedAtAsc(LocalDate from);


    Optional<Tick> findByDoneOnAndStepId(LocalDate doneOn, String stepId);
}
