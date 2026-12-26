package org.fuin.porelo.vault.oauth;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.fuin.porelo.contracts.base.Json;
import org.jspecify.annotations.Nullable;

/**
 * What every kind of authorization a person grants once has in common, however it was granted:
 * where its refresh token is spent, and where it is revoked.
 *
 * <p>A device code ({@link DeviceGrant}) and an authorization code with PKCE ({@link CodeGrant})
 * differ only in how the person says yes. What comes back is the same refresh token, kept the same
 * way and spent the same way by the broker.
 */
public final class Grants {

    /** The kinds of vault entry a person grants an authorization for. */
    public static final Set<String> KINDS = Set.of(DeviceGrant.KIND, CodeGrant.KIND);

    /**
     * Where a grant is spent and revoked.
     *
     * @param tokenUrl The token endpoint, https.
     * @param clientId The client's id.
     * @param clientSecret The client's secret, or {@code null} for a public client.
     * @param revocationUrl The revocation endpoint (RFC 7009), https, or {@code null} where the
     *     service has none.
     */
    public record Service(
            String tokenUrl,
            String clientId,
            @Nullable String clientSecret,
            @Nullable String revocationUrl) {
        /** Without what it holds, as a line must never carry that. */
        @Override
        public String toString() {
            return "Service[" + printable(tokenUrl) + ", " + clientId + "]";
        }
    }

    private Grants() {}

    /**
     * Returns an address as a line may say it, without a credential written into it.
     *
     * @param url The address.
     * @return It, without what stands before an {@code @} in its authority.
     */
    static String printable(final String url) {
        return url.replaceFirst("://[^/@]*@", "://");
    }

    /**
     * Returns whether a vault entry of this kind is one a person grants an authorization for.
     *
     * @param kind The entry's kind, or {@code null}.
     * @return true for {@link #KINDS}.
     */
    public static boolean isGrant(@Nullable String kind) {
        return kind != null && KINDS.contains(kind);
    }

    /**
     * Reads where a grant is spent and revoked from its entry.
     *
     * @param kind The entry's kind, one of {@link #KINDS}.
     * @param secret The entry's value.
     * @param settings The entry's settings.
     * @return The service.
     * @throws IllegalArgumentException If the kind is not a grant's, a setting is missing, or an
     *     endpoint is not https.
     */
    public static Service service(
            @Nullable String kind, String secret, Map<String, String> settings) {
        if (DeviceGrant.KIND.equals(kind)) {
            final DeviceGrant.Client client = DeviceGrant.Client.of(secret, settings);
            return new Service(
                    client.tokenUrl(),
                    client.clientId(),
                    client.clientSecret(),
                    client.revocationUrl());
        }
        if (CodeGrant.KIND.equals(kind)) {
            final CodeGrant.Client client = CodeGrant.Client.of(secret, settings);
            return new Service(
                    client.tokenUrl(),
                    client.clientId(),
                    client.clientSecret(),
                    client.revocationUrl());
        }
        throw new IllegalArgumentException(
                "'" + kind + "' is not a kind a person grants an authorization for");
    }

    /**
     * Reads a revocation URL setting, which is optional and must be https where given.
     *
     * @param settings The entry's settings.
     * @return The URL, or {@code null}.
     */
    static @Nullable String revocationUrl(Map<String, String> settings) {
        final String revocation = settings.get("revocation_url");
        if (revocation != null && !secure(revocation)) {
            throw new IllegalArgumentException(
                    "the revocation URL must be https, or http on loopback, not '"
                            + shown(revocation)
                            + "'");
        }
        return revocation;
    }

    /**
     * Returns whether an endpoint may be used: https, or plain http on this machine's loopback
     * only.
     *
     * <p>Decided on 2026-09-30, as for a homeserver: nothing leaves the machine unencrypted, and a
     * stand-in service on the machine can be measured against.
     *
     * @param url The endpoint.
     * @return true for https anywhere, or http to {@code 127.0.0.1}, {@code ::1} or {@code
     *     localhost}.
     */
    public static boolean secure(String url) {
        if (url.startsWith("https://")) {
            try {
                URI.create(url);
                return true;
            } catch (IllegalArgumentException ex) {
                return false;
            }
        }
        if (!url.startsWith("http://")) {
            return false;
        }
        try {
            final String host = URI.create(url).getHost();
            return "127.0.0.1".equals(host)
                    || "[::1]".equals(host)
                    || "::1".equals(host)
                    || "localhost".equals(host);
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }

    /**
     * Says why a service could not be reached, in words: the JDK's connect failures often carry no
     * message, and "could not be reached: null" tells a person nothing.
     *
     * @param failure What the client threw.
     * @return The cause, for a sentence.
     */
    public static String cause(IOException failure) {
        for (Throwable each = failure; each != null; each = each.getCause()) {
            if (each instanceof java.net.http.HttpConnectTimeoutException
                    || each instanceof java.net.http.HttpTimeoutException
                    || each instanceof java.net.SocketTimeoutException) {
                return "timed out";
            }
            if (each instanceof java.nio.channels.UnresolvedAddressException
                    || each instanceof java.net.UnknownHostException) {
                return "no such host";
            }
            if (each instanceof java.net.NoRouteToHostException) {
                return "no route to the host";
            }
            if (each instanceof javax.net.ssl.SSLException) {
                return "its certificate or TLS was refused ("
                        + each.getClass().getSimpleName()
                        + ")";
            }
        }
        for (Throwable each = failure; each != null; each = each.getCause()) {
            if (each instanceof java.net.ConnectException) {
                return "the connection was refused";
            }
        }
        // By its kind and not its words: a parser's words quote what the service sent.
        return failure.getClass().getSimpleName();
    }

    /**
     * Tells the service a grant is finished with, so the refresh token Porelo held stops working
     * there too (RFC 7009).
     *
     * <p>The service answers 200 for a token it no longer knows as well, which is the wanted state:
     * revoking twice is not a failure.
     *
     * @param service Where to revoke it.
     * @param http How the service is reached.
     * @param refreshToken The refresh token in force.
     * @throws TokenPurchase.Refused If the service has no revocation endpoint, refuses, or cannot
     *     be reached.
     */
    public static void revoke(Service service, OAuthHttp http, String refreshToken)
            throws TokenPurchase.Refused {
        revoke(service, http, refreshToken, org.fuin.porelo.wire.LimitFactors.DEFAULT);
    }

    /**
     * Revokes a grant as {@link #revoke(Service, OAuthHttp, String)} does, its request's time limit
     * under the account's factors.
     *
     * @param service Where to revoke it.
     * @param http How the service is reached.
     * @param refreshToken The refresh token in force.
     * @param limits The factors.
     * @throws TokenPurchase.Refused As {@link #revoke(Service, OAuthHttp, String)}.
     */
    public static void revoke(
            Service service,
            OAuthHttp http,
            String refreshToken,
            org.fuin.porelo.wire.LimitFactors limits)
            throws TokenPurchase.Refused {
        final String url = service.revocationUrl();
        if (url == null) {
            throw new TokenPurchase.Refused(
                    "no revocation endpoint is declared for this service; set"
                            + " 'revocation_url' on the entry, or revoke the grant in the service's own settings");
        }
        final Map<String, String> form = new LinkedHashMap<>();
        form.put("token", refreshToken);
        form.put("token_type_hint", "refresh_token");
        form.put("client_id", service.clientId());
        if (service.clientSecret() != null) {
            form.put("client_secret", service.clientSecret());
        }
        final HttpResponse<String> answer =
                send(http, OAuthHttp.Call.REVOCATION, url, form, limits);
        if (answer.statusCode() / 100 != 2) {
            throw new TokenPurchase.Refused(
                    "the service at "
                            + host(url)
                            + " refused to revoke the grant ("
                            + answer.statusCode()
                            + ", "
                            + error(answer.body())
                            + ")");
        }
    }

    /**
     * Posts a form, as every OAuth endpoint takes one.
     *
     * @param http How the service is reached.
     * @param call Which of its endpoints is asked.
     * @param url Where.
     * @param form What.
     * @param limits The factors its time limit follows.
     * @return The answer, whatever its status.
     * @throws TokenPurchase.Refused If the service cannot be reached.
     */
    static HttpResponse<String> send(
            OAuthHttp http,
            OAuthHttp.Call call,
            String url,
            Map<String, String> form,
            org.fuin.porelo.wire.LimitFactors limits)
            throws TokenPurchase.Refused {
        final String body =
                form.entrySet().stream()
                        .map(
                                each ->
                                        URLEncoder.encode(each.getKey(), StandardCharsets.UTF_8)
                                                + "="
                                                + URLEncoder.encode(
                                                        each.getValue(), StandardCharsets.UTF_8))
                        .collect(Collectors.joining("&"));
        try {
            return http.send(
                    call,
                    HttpRequest.newBuilder(URI.create(url))
                            .timeout(requestLimit(limits))
                            .header("Content-Type", "application/x-www-form-urlencoded")
                            .header("Accept", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString(body)));
        } catch (IOException ex) {
            throw new TokenPurchase.Refused(
                    "the service at " + host(url) + " could not be reached: " + cause(ex), ex);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new TokenPurchase.Refused("interrupted while asking " + host(url), ex);
        }
    }

    /**
     * Returns an address as a line may say it: a query, a fragment or a user's name and password in
     * it may carry a secret, and the rest says all a person needs.
     *
     * @param url The address, read or not.
     * @return It without those.
     */
    /** How long one form posted to an OAuth endpoint may take. */
    static final Duration REQUEST = Duration.ofSeconds(30);

    /**
     * Returns how long one form posted to an OAuth endpoint may take.
     *
     * @param limits The factors.
     * @return {@link #REQUEST} under {@code services}.
     */
    static Duration requestLimit(final org.fuin.porelo.wire.LimitFactors limits) {
        return limits.services(REQUEST);
    }

    static String shown(final String url) {
        final String whole = url.split("[?#]", 2)[0];
        final int scheme = whole.indexOf("://");
        final int at = whole.indexOf('@', scheme < 0 ? 0 : scheme);
        final int path = whole.indexOf('/', scheme < 0 ? 0 : scheme + 3);
        return scheme >= 0 && at >= 0 && (path < 0 || at < path)
                ? whole.substring(0, scheme + 3) + whole.substring(at + 1)
                : whole;
    }

    /**
     * The codes OAuth defines for a callback, registering a client, revoking a token and a bearer
     * token (RFC 6749, 7591, 7009, 6750).
     */
    private static final java.util.Set<String> OTHER_ERRORS =
            java.util.Set.of(
                    "invalid_redirect_uri",
                    "invalid_client_metadata",
                    "invalid_software_statement",
                    "unapproved_software_statement",
                    "unsupported_token_type",
                    "unsupported_response_type",
                    "invalid_token",
                    "insufficient_scope");

    /**
     * Returns the error code an answer names, never its body whole, since an error answer may echo
     * what was sent.
     *
     * @param body The answer's body.
     * @return What may be repeated of it, or "no error named".
     */
    static String error(String body) {
        try {
            if (Json.parse(body) instanceof Map<?, ?> document && document.get("error") != null) {
                return named(document.get("error"));
            }
        } catch (RuntimeException ex) {
            // Not JSON; the status says enough.
        }
        return "no error named";
    }

    /**
     * Returns what may be repeated of an answer's error: a code OAuth defines. The field is the
     * server's text like any other, and a server that put what it was sent into it would hand a
     * client secret to a line.
     *
     * @param error The answer's error field.
     * @return The code, or words that say it was another.
     */
    static String named(Object error) {
        return error instanceof String code
                        && (TokenPurchase.OAUTH_ERRORS.contains(code)
                                || OTHER_ERRORS.contains(code))
                ? code
                : "an error code OAuth does not define";
    }

    static String host(String url) {
        return String.valueOf(URI.create(url).getHost());
    }
}
