package org.fuin.porelo.containers;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

/** Forwards that open no port. */
final class FakeForwards implements Forwards {

    final List<String> opened = new CopyOnWriteArrayList<>();

    final List<String> ended = new CopyOnWriteArrayList<>();

    volatile boolean taken;

    private final AtomicInteger next = new AtomicInteger(40_001);

    @Override
    public int open(final String container, final int port, final int wanted) throws IOException {
        if (taken) {
            throw new IOException("the port is taken");
        }
        opened.add(container + ":" + port);
        return wanted == 0 ? next.getAndIncrement() : wanted;
    }

    @Override
    public void end(final String container) {
        ended.add(container);
    }
}
