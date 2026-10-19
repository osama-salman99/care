package work.osmosis.care.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;

/** A remembered fact about this service itself, by name. */
@Entity
public class Setting {

    @Id
    @Column(length = 100)
    private String name;

    // "value" is a reserved word in H2: a column of that name silently stops the table being made.
    @Column(name = "setting_value", length = 1000)
    private String value;

    protected Setting() {
    }

    public Setting(String name, String value) {
        this.name = name;
        this.value = value;
    }

    public String getName() { return name; }
    public String getValue() { return value; }
}
