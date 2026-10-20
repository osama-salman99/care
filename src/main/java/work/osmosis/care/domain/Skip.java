package work.osmosis.care.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import java.time.LocalDate;

/** One step of the routine, deliberately left out on one day (no product, or not today). Unskipping deletes the row. */
@Entity
@Table(name = "skipped_step", uniqueConstraints = @UniqueConstraint(columnNames = {"skipped_on", "step_id"}))
public class Skip {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "skipped_on", nullable = false)
    private LocalDate skippedOn;

    @Column(name = "step_id", nullable = false, length = 60)
    private String stepId;

    protected Skip() {
    }

    public Skip(LocalDate skippedOn, String stepId) {
        this.skippedOn = skippedOn;
        this.stepId = stepId;
    }

    public Long getId() { return id; }
    public LocalDate getSkippedOn() { return skippedOn; }
    public String getStepId() { return stepId; }
}
