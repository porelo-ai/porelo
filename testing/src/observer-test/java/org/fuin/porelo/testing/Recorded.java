package org.fuin.porelo.testing;

import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import org.fuin.porelo.forge.http.Before;
import org.fuin.porelo.forge.http.Http;
import org.fuin.porelo.forge.http.HttpObserver;
import org.fuin.porelo.forge.http.Observed;
import org.fuin.porelo.forge.http.Route;
import org.fuin.porelo.vault.oauth.OAuthHttp;

/** An observer that keeps everything it is told, and gives every request one trace. */
public final class Recorded implements HttpObserver {

    /** The gateway's own trace, as this observer gives it. */
    public static final String PARENT = "00-" + "a".repeat(32) + "-" + "b".repeat(16) + "-01";

    /** The name the authorization service of {@link #service} has. */
    public static final String PROVIDER = "provider-a";

    private final List<Request> requests = new CopyOnWriteArrayList<>();

    /** One request and all that was told of it, in order. */
    public static final class Request implements Observed {

        private final Route route;

        private final String host;

        private final int port;

        private final List<String> told = new CopyOnWriteArrayList<>();

        private Request(final Route route, final String host, final int port) {
            this.route = route;
            this.host = host;
            this.port = port;
        }

        public Route route() {
            return route;
        }

        public String host() {
            return host;
        }

        public int port() {
            return port;
        }

        public List<String> told() {
            return told;
        }

        public boolean closed() {
            return told.contains("close");
        }

        @Override
        public Map<String, String> headers() {
            return Map.of("traceparent", PARENT);
        }

        @Override
        public void before(final Before before) {
            told.add("before");
        }

        @Override
        public void sent(final long bytes) {
            told.add("sent " + bytes);
        }

        @Override
        public void answered(final int status, final HttpHeaders headers) {
            told.add("answered " + status);
        }

        @Override
        public void ended(final long bytes) {
            told.add("ended " + bytes);
        }

        @Override
        public void failed(final String errorType) {
            told.add("failed " + errorType);
        }

        @Override
        public void detail(final String key, final String value) {
            told.add("detail " + key + " " + value);
        }

        @Override
        public void detail(final String key, final long value) {
            told.add("detail " + key + " " + value);
        }

        @Override
        public void close() {
            told.add("close");
        }

        @Override
        public String toString() {
            return route + " " + host + ":" + port + " " + told;
        }
    }

    @Override
    public Observed begin(final Route route, final String host, final int port) {
        final Request request = new Request(route, host, port);
        requests.add(request);
        return request;
    }

    public List<Request> requests() {
        return requests;
    }

    public List<Route> routes() {
        return requests.stream().map(Request::route).toList();
    }

    /** An authorization service whose calls this observer is told of. */
    public OAuthHttp service() {
        return new OAuthHttp(new Http(HttpClient.newHttpClient(), this), PROVIDER);
    }

    /** An authorization service in a test that looks at no observer. */
    public static OAuthHttp unobserved() {
        return new OAuthHttp(new Http(HttpClient.newHttpClient(), HttpObserver.NONE), PROVIDER);
    }
}
