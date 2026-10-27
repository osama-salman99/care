package work.osmosis.care.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import java.time.LocalDate;

/** One step of the routine put on a day it does not usually fall on. Taking it off deletes the row. */
@Entity
@Table(name = "added_step", uniqueConstraints = @UniqueConstraint(columnNames = {"added_on", "step_id"}))
public class Added {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "added_on", nullable = false)
    private LocalDate addedOn;

    @Column(name = "step_id", nullable = false, length = 60)
    private String stepId;

    protected Added() {
    }

    public Added(LocalDate addedOn, String stepId) {
        this.addedOn = addedOn;
        this.stepId = stepId;
    }

    public Long getId() { return id; }
    public LocalDate getAddedOn() { return addedOn; }
    public String getStepId() { return stepId; }
}
