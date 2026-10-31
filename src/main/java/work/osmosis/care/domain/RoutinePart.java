package work.osmosis.care.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/**
 * One part of the routine other than the steps, as the JSON the page reads: the list of products, of phases, of
 * times of day and so on, or a single item such as the weather tip. Changed on the page, so no deploy is needed.
 */
@Entity
@Table(name = "routine_part")
public class RoutinePart {

    @Id
    @Column(length = 40)
    private String name;

    @Column(name = "body", nullable = false, columnDefinition = "text")
    private String body;

    protected RoutinePart() {
    }

    public RoutinePart(String name, String body) {
        this.name = name;
        this.body = body;
    }

    public String getName() { return name; }
    public String getBody() { return body; }
    public void setBody(String body) { this.body = body; }
}
