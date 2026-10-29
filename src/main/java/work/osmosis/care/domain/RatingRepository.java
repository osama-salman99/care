package work.osmosis.care.domain;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface RatingRepository extends JpaRepository<Rating, Long> {

    List<Rating> findAllByOrderByWeekOfAscQuestionAsc();

    List<Rating> findByWeekOf(LocalDate weekOf);

    Optional<Rating> findByWeekOfAndQuestion(LocalDate weekOf, String question);
}
