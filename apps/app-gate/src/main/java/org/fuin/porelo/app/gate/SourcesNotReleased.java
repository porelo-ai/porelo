package org.fuin.porelo.app.gate;

import java.util.List;
import org.fuin.porelo.app.model.SourceReleases;
import org.fuin.porelo.gate.GateException;

/**
 * Some of a task's source repositories did not get the approved work, so the approval stays
 * pending; those that got it keep it.
 */
public final class SourcesNotReleased extends GateException {

    private static final long serialVersionUID = 1L;

    private final transient List<SourceReleases.Push> sources;

    SourcesNotReleased(final String name, final List<SourceReleases.Push> sources) {
        super(
                "'"
                        + name
                        + "' is not approved: "
                        + sources.stream().filter(push -> !push.complete()).count()
                        + " of "
                        + sources.size()
                        + " sources did not get its work; approve it again once that is put right, and"
                        + " a source that has it already keeps it");
        this.sources = List.copyOf(sources);
    }

    /**
     * Returns what each source got.
     *
     * @return One entry for each source, by directory.
     */
    public List<SourceReleases.Push> sources() {
        return sources;
    }
}
