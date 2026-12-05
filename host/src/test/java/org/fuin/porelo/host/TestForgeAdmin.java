package org.fuin.porelo.host;

import java.io.IOException;

/** Supplies request-level forge replies without a socket in a restricted test process. */
public final class TestForgeAdmin {
    private TestForgeAdmin() {}

    /** One HTTP exchange as seen by the request validator. */
    @FunctionalInterface
    public interface Exchange {
        /** Reply without retaining a request's credential. */
        Response request(String method, String path, byte[] authorization, byte[] body)
                throws IOException;
    }

    /** A raw HTTP status and its JSON bytes. */
    public record Response(int status, byte[] body) {}

    /** Wrap the production validation around a supplied exchange. */
    public static LocalForge create(char[] token, Exchange exchange) {
        return create(token, exchange, () -> {});
    }

    /** Observe transport disposal as well as requests. */
    public static LocalForge create(char[] token, Exchange exchange, Runnable close) {
        return new LocalForge(
                new LocalForge.Transport() {
                    @Override
                    public LocalForge.Answer request(
                            String method, String path, byte[] authorization, byte[] body)
                            throws IOException {
                        final Response reply = exchange.request(method, path, authorization, body);
                        return new LocalForge.Answer(reply.status(), reply.body());
                    }

                    @Override
                    public void close() {
                        close.run();
                    }
                },
                token);
    }
}
