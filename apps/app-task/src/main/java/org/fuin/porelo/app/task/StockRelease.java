package org.fuin.porelo.app.task;

import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.base.BadRequest;
import org.fuin.porelo.app.base.RequestFields;

/**
 * The contract's {@code StockRelease}: what the keys a call of {@code KeyStock} has signed may
 * start.
 *
 * @param work The words for the work the person read, or empty.
 * @param repositories The repositories, by their keys in the project file.
 * @param wholeProject Whether the released tasks may also read every repository.
 */
public record StockRelease(String work, List<String> repositories, boolean wholeProject) {

    /** Copies the repositories. */
    public StockRelease {
        repositories = List.copyOf(repositories);
    }

    /**
     * Reads the type's fields.
     *
     * @param fields What the call carried for it.
     * @return The release.
     * @throws BadRequest For a field that is absent or of another type.
     */
    static StockRelease from(final Map<String, Object> fields) {
        return new StockRelease(
                RequestFields.text(fields, "work"),
                RequestFields.strings(fields, "repositories"),
                RequestFields.flag(fields, "wholeProject"));
    }
}
