package org.fuin.porelo.app.task;

import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.Deque;
import org.jspecify.annotations.Nullable;

/** The paths of a task's files as text: how one is asked with, and how any is shown. */
public final class TaskPathText {

    /** Stands where a character is not shown. */
    private static final char REPLACED = '\uFFFD';

    private TaskPathText() {}

    /**
     * Returns a path as it is asked with.
     *
     * @param path What somebody names.
     * @return It without {@code .}, {@code ..} and a slash at its end, or {@code null} when it is
     *     not absolute, holds a control character or is no whole text: no file is chosen by one.
     */
    public static @Nullable String asked(final String path) {
        if (!path.startsWith("/")
                || !shown(path).equals(path)
                || !StandardCharsets.UTF_8.newEncoder().canEncode(path)) {
            return null;
        }
        final Deque<String> parts = new ArrayDeque<>();
        for (final String part : path.split("/")) {
            if (part.equals("..")) {
                parts.pollLast();
            } else if (!part.isEmpty() && !part.equals(".")) {
                parts.addLast(part);
            }
        }
        return "/" + String.join("/", parts);
    }

    /**
     * Returns the folder above one.
     *
     * @param path A path as {@link #asked} gave it.
     * @return The folder, or {@code null} for the root.
     */
    public static @Nullable String parent(final String path) {
        if (path.equals("/")) {
            return null;
        }
        final int last = path.lastIndexOf('/');
        return last == 0 ? "/" : path.substring(0, last);
    }

    /**
     * Returns a text of a task's as it can be shown: a control character moves a terminal.
     *
     * @param text The text.
     * @return It, each control character replaced.
     */
    public static String shown(final String text) {
        final StringBuilder shown = new StringBuilder(text.length());
        text.chars()
                .forEach(
                        each ->
                                shown.append(
                                        Character.isISOControl(each) ? REPLACED : (char) each));
        return shown.toString();
    }
}
