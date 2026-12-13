package org.fuin.porelo.app.project;

import java.util.Map;
import org.fuin.porelo.app.base.BadRequest;
import org.fuin.porelo.app.base.RequestFields;
import org.fuin.porelo.app.model.HostKeys;

/**
 * What a call of {@code HostKeys} asks.
 *
 * @param host The host on its port, as every answer names it: {@code host}, or {@code host:port}
 *     off port 22.
 */
public record HostKeysRequest(String host) {

    /**
     * Reads a call.
     *
     * @param fields What the call carried.
     * @return The request.
     * @throws BadRequest For a host that is none, or one ssh-keyscan would read as an option.
     */
    public static HostKeysRequest from(final Map<String, Object> fields) {
        return new HostKeysRequest(hostName(fields));
    }

    /**
     * Reads the host a call names, on its port, as every answer names it.
     *
     * @param fields What the call carried.
     * @return {@code host}, or {@code host:port} off port 22.
     * @throws BadRequest For a value that is no host or starts with a dash.
     */
    static String hostName(final Map<String, Object> fields) {
        try {
            return HostKeys.Address.of(RequestFields.address(fields, "host")).name();
        } catch (final IllegalArgumentException ex) {
            throw new BadRequest("host");
        }
    }
}
