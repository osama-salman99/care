package work.osmosis.care.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import java.time.Instant;
import java.time.LocalDate;

/** One step of the routine, done on one day. Unticking it deletes the row. */
@Entity
@Table(uniqueConstraints = @UniqueConstraint(columnNames = {"done_on", "step_id"}))
public class Tick {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    // "day" and "value" are words H2 treats specially, so the columns carry plain names of their own.
    @Column(name = "done_on", nullable = false)
    private LocalDate doneOn;

    @Column(name = "step_id", nullable = false, length = 60)
    private String stepId;

    @Column(name = "ticked_at", nullable = false)
    private Instant tickedAt;

    protected Tick() {
    }

    public Tick(LocalDate doneOn, String stepId, Instant tickedAt) {
        this.doneOn = doneOn;
        this.stepId = stepId;
        this.tickedAt = tickedAt;
    }

    public Long getId() { return id; }
    public LocalDate getDoneOn() { return doneOn; }
    public String getStepId() { return stepId; }
    public Instant getTickedAt() { return tickedAt; }
}
