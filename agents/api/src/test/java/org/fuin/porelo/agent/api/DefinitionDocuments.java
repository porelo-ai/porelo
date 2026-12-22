package org.fuin.porelo.agent.api;

import java.util.LinkedHashMap;
import java.util.Map;
import org.fuin.porelo.contracts.adapter.agent.Definition;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.contracts.base.Reading;

/** A definition as the document that crosses the socket, for the tests of what crosses it. */
final class DefinitionDocuments {

    private DefinitionDocuments() {
        throw new UnsupportedOperationException("Utility class");
    }

    static Map<String, Object> write(final AgentDefinition definition) {
        final Map<String, Object> document = new LinkedHashMap<>();
        ((Map<?, ?>) Json.parseExact(Json.write(AgentRecords.definition(definition).toDocument())))
                .forEach((member, value) -> document.put(String.valueOf(member), value));
        return document;
    }

    static AgentDefinition read(final Map<?, ?> document) {
        final Reading<Definition> read = Definition.read(document);
        if (!read.faults().isEmpty()) {
            throw AgentRecords.refused(read.faults());
        }
        return AgentRecords.definition(read.orThrow());
    }
}
