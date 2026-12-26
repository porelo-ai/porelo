package org.fuin.porelo.core.project.file;

import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * The {@code containers} section: the containers a build in a task may start.
 *
 * @param images The images it may start them from ({@code images}), each a full reference, in the
 *     order written; empty when the section names none.
 */
public record Containers(List<String> images) {

    /**
     * Constructor.
     *
     * @param images The images, or {@code null} for none.
     */
    public Containers(final @Nullable List<String> images) {
        this.images = images == null ? List.of() : List.copyOf(images);
    }
}
