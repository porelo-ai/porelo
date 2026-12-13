package org.fuin.porelo.app.base;

/**
 * A request that cannot be read: one of its fields is wrong, and this names which.
 *
 * <p>Thrown by a request record's reading, before the method it is for acts. The daemon answers it
 * with {@code org.varlink.service.InvalidParameter} naming the field, so a caller learns which of
 * its fields to change and nothing else.
 */
public final class BadRequest extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /** The field, by the name the contract gives it; for a nested field the outer one. */
    private final String field;

    /**
     * Names the field that is wrong.
     *
     * @param field The field, by the name the contract gives it.
     */
    public BadRequest(final String field) {
        super("the request's field '" + field + "' cannot be read");
        this.field = field;
    }

    /**
     * Returns the field that is wrong.
     *
     * @return Its name, as the contract gives it.
     */
    public String field() {
        return field;
    }
}
