package org.fuin.porelo.app.messaging;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import org.fuin.porelo.contracts.base.Fault;
import org.fuin.porelo.contracts.base.Reading;

/** Names what could not be read in a document of a transport or a filter, never its value. */
final class AnswerMembers {

    private AnswerMembers() {}

    /**
     * Returns the member a document could not be read for.
     *
     * @param reading A reading that gave no value.
     * @return Its place in the document, such as {@code credentials[0].lent}.
     */
    static String unread(final Reading<?> reading) {
        return reading.faults().getFirst().place();
    }

    /**
     * Says which member of a document is of a wrong type, where a missing one has words of its own.
     *
     * @param reading A reading.
     * @return {@code its <member> cannot be read}, or empty when none is of a wrong type.
     */
    static Optional<String> wrongType(final Reading<?> reading) {
        return reading.faults().stream()
                .filter(fault -> fault.kind() != Fault.Kind.MISSING)
                .findFirst()
                .map(fault -> "its " + fault.place() + " cannot be read");
    }

    /**
     * Returns a document with only the members named, for one that is judged before the rest.
     *
     * @param said The whole document.
     * @param members The members' names.
     * @return Those of them the document holds.
     */
    static Map<String, Object> only(final Map<?, ?> said, final String... members) {
        final Map<String, Object> kept = new LinkedHashMap<>();
        for (final String member : members) {
            final Object value = said.get(member);
            if (value != null) {
                kept.put(member, value);
            }
        }
        return kept;
    }

    /**
     * Says that a transport's answer cannot be taken for one of its members.
     *
     * @param scheme The transport.
     * @param verb The verb it answered.
     * @param reading A reading that gave no value.
     * @return The words, with the member's name alone.
     */
    static String wrong(final String scheme, final String verb, final Reading<?> reading) {
        return "the "
                + scheme
                + " transport's "
                + verb
                + " answer gives "
                + unread(reading)
                + " a value of a wrong type";
    }
}
