package org.fuin.porelo.app.project;

import java.util.Map;
import org.fuin.porelo.app.base.RequestFields;

/**
 * What a call of {@code CheckProjectFile} asks.
 *
 * @param text The draft of a project file.
 */
public record CheckProjectFileRequest(String text) {

    /**
     * Reads a call.
     *
     * @param fields What the call carried.
     * @return The request.
     */
    public static CheckProjectFileRequest from(final Map<String, Object> fields) {
        return new CheckProjectFileRequest(RequestFields.text(fields, "text"));
    }
}
