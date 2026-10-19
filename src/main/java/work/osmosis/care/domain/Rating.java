package work.osmosis.care.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import java.time.LocalDate;

/** One answer of the weekly check-in: how bad one problem was in the week starting on a Monday. */
@Entity
@Table(uniqueConstraints = @UniqueConstraint(columnNames = {"week_of", "question"}))
public class Rating {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "week_of", nullable = false)
    private LocalDate weekOf;

    @Column(nullable = false, length = 60)
    private String question;

    @Column(nullable = false)
    private int score;

    protected Rating() {
    }

    public Rating(LocalDate weekOf, String question, int score) {
        this.weekOf = weekOf;
        this.question = question;
        this.score = score;
    }

    public Long getId() { return id; }
    public LocalDate getWeekOf() { return weekOf; }
    public String getQuestion() { return question; }
    public int getScore() { return score; }
    public void setScore(int score) { this.score = score; }
}
