package org.fuin.porelo.vault.oauth;

import java.io.IOException;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import org.fuin.porelo.forge.http.Http;
import org.fuin.porelo.forge.http.Route;
import org.fuin.porelo.forge.http.Sent;

/**
 * How one provider's authorization service is asked, and under which name the trace has the calls.
 *
 * <p>A service's addresses are its own, or a person's, and may hold what nobody should read: a
 * trace names the part of OAuth a call plays instead, and never the address.
 *
 * @param http How the service is reached.
 * @param provider The provider's name.
 */
public record OAuthHttp(Http http, String provider) {

    /** Stands for a service nobody but a person has named. */
    public static final String UNNAMED = "credential";

    /** What a call asks of an authorization service. */
    enum Call {
        TOKEN("POST", "/token"),
        DEVICE_AUTHORIZATION("POST", "/device_authorization"),
        REGISTRATION("POST", "/registration"),
        UNREGISTRATION("DELETE", "/registration"),
        REVOCATION("POST", "/revocation"),
        SERVER("GET", ServiceMetadata.SERVER_SUFFIX),
        RESOURCE("GET", ServiceMetadata.RESOURCE_SUFFIX);

        private final String method;

        private final String template;

        Call(final String method, final String template) {
            this.method = method;
            this.template = template;
        }
    }

    /**
     * Sends a request and reads its whole answer.
     *
     * @param call What it asks.
     * @param request The request, its method the call's.
     * @return The answer, whatever its status.
     * @throws IOException If the service cannot be reached.
     * @throws InterruptedException If interrupted while waiting.
     */
    HttpResponse<String> send(final Call call, final HttpRequest.Builder request)
            throws IOException, InterruptedException {
        try (Sent<String> sent =
                http.send(
                        new Route(provider, call.method, call.template),
                        request,
                        HttpResponse.BodyHandlers.ofString())) {
            return sent.response();
        }
    }
}
