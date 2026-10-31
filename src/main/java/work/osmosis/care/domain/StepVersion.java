package work.osmosis.care.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import java.time.LocalDate;

/**
 * One step of the routine as it stands from a day onward: its title, when, which days and how, as the JSON the
 * page reads. A change made on the page adds a version from that day, so the days before it keep the old one.
 */
@Entity
@Table(name = "step_version", uniqueConstraints = @UniqueConstraint(columnNames = {"step_id", "valid_from"}))
public class StepVersion {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "step_id", nullable = false, length = 60)
    private String stepId;

    @Column(name = "valid_from", nullable = false)
    private LocalDate validFrom;

    @Column(name = "body", nullable = false, columnDefinition = "text")
    private String body;

    protected StepVersion() {
    }

    public StepVersion(String stepId, LocalDate validFrom, String body) {
        this.stepId = stepId;
        this.validFrom = validFrom;
        this.body = body;
    }

    public Long getId() { return id; }
    public String getStepId() { return stepId; }
    public LocalDate getValidFrom() { return validFrom; }
    public String getBody() { return body; }
    public void setBody(String body) { this.body = body; }
}
