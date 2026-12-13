package org.fuin.porelo.daemon;

import java.util.Map;

/** The request of a method that takes no fields: whatever the call carries is not read. */
record NoRequest() {

    /** The one request every method without fields gets. */
    static final NoRequest NONE = new NoRequest();

    /**
     * The request type of a method that takes no fields.
     *
     * @param method The method's name in the contract.
     * @return Its type, read as {@link #NONE}.
     */
    static TypedMethods.RequestType<NoRequest> type(final String method) {
        return new TypedMethods.RequestType<>(method, NoRequest.class, NoRequest::from);
    }

    /**
     * Reads a call to a method that takes no fields.
     *
     * @param fields What the call carried, which is not read.
     * @return {@link #NONE}.
     */
    @SuppressWarnings("unused")
    static NoRequest from(final Map<String, Object> fields) {
        return NONE;
    }
}
