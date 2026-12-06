package org.fuin.porelo.app.task;

import java.io.PrintWriter;
import java.io.Writer;

/**
 * A writer for the parts of a start that still print their own text: whatever is written becomes a
 * {@link Notice.Kind#PRINTED} notice of its stream at once, as written, so text on the output and
 * text on the error stream keep the order they were written in, and a flush asks the notices to
 * show what they took.
 */
final class NoticeWriter extends PrintWriter {

    private NoticeWriter(final Writer text) {
        super(text);
    }

    /**
     * A print writer whose text becomes notices.
     *
     * @param notices Where the notices go.
     * @param stream The stream they are of.
     * @return The writer.
     */
    static NoticeWriter of(final StartNotices notices, final Notice.Stream stream) {
        return new NoticeWriter(new Text(notices, stream));
    }

    /** Hands each write on as a notice. */
    private static final class Text extends Writer {

        private final StartNotices notices;

        private final Notice.Stream stream;

        Text(final StartNotices notices, final Notice.Stream stream) {
            this.notices = notices;
            this.stream = stream;
        }

        /** {@inheritDoc} */
        @Override
        public void write(final char[] chars, final int offset, final int length) {
            if (length > 0) {
                notices.notice(Notice.printed(stream, new String(chars, offset, length)));
            }
        }

        /** {@inheritDoc} */
        @Override
        public void flush() {
            notices.flush();
        }

        /** {@inheritDoc} */
        @Override
        public void close() {
            flush();
        }
    }
}
