package org.fuin.porelo.app.task;

import java.util.ArrayList;
import java.util.List;

/** Keeps what a step says, in order, as the text of each notice. */
final class RecordedNotices implements StartNotices {

    final List<String> lines = new ArrayList<>();

    int flushed;

    @Override
    public void notice(final Notice notice) {
        lines.add(notice.text());
    }

    @Override
    public void ended(final StartResult result) {}

    @Override
    public void flush() {
        flushed++;
    }
}
