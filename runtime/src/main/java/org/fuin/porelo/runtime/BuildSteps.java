package org.fuin.porelo.runtime;

import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.fuin.porelo.runtime.container.ImageCache;
import org.fuin.porelo.runtime.container.ImagePart;
import org.fuin.porelo.runtime.container.ImageProgress;
import org.jspecify.annotations.Nullable;

/**
 * Tells the parts of an image from what {@code podman build} prints: {@code STEP n/m: ...} before
 * each step, and {@code --> Using cache <id>} after one it did not run.
 *
 * <p>The base image's part begins before podman does, with the loading of the images the build
 * needs, and says of them alone whether they were there: podman never says it of FROM.
 *
 * <p>What a step itself prints stands between those lines and may look like them, so a line counts
 * as a step only when its number follows the last one's and its total is the build's. Nothing of a
 * line is handed on but its part.
 */
final class BuildSteps {

    /** With several stages, podman puts the stage before the step. */
    private static final Pattern STEP =
            Pattern.compile("(\\[\\d{1,6}/\\d{1,6}\\] )?STEP (\\d{1,6})/(\\d{1,6}): ");

    private static final Pattern CACHED = Pattern.compile("--> Using cache [0-9a-f]{64}");

    private final List<ImagePart> parts;

    private final ImageProgress progress;

    /** Whether the build has another number of steps than Porelo wrote. */
    private boolean unknown;

    private boolean staged;

    private int total;

    /** The number of the step that runs, or 0 before the first. */
    private int number;

    private boolean fromCache;

    private @Nullable ImagePart open;

    private int cached;

    private int made;

    private boolean over;

    /**
     * Creates it for one build.
     *
     * @param parts The part of each step, in order, as Porelo wrote them.
     * @param progress Told the parts.
     */
    BuildSteps(final List<ImagePart> parts, final ImageProgress progress) {
        this.parts = List.copyOf(parts);
        this.progress = progress;
    }

    /** Begins the base image's part: the images the build needs are looked for and loaded. */
    synchronized void loading() {
        open = ImagePart.BASE;
        progress.partBegan(ImagePart.BASE);
    }

    /**
     * Takes that one image the build needs was looked for.
     *
     * @param there Whether it was on this machine already.
     */
    synchronized void image(final boolean there) {
        if (there) {
            cached++;
        } else {
            made++;
        }
    }

    /**
     * Tells whether a line may say something of a step.
     *
     * @param line What podman, or a step, printed.
     * @return Whether {@link #line} is to be given it.
     */
    static boolean tells(final String line) {
        return STEP.matcher(line).lookingAt() || CACHED.matcher(line).matches();
    }

    /**
     * Takes the next line that {@link #tells} something.
     *
     * @param line The line.
     */
    synchronized void line(final String line) {
        if (over) {
            return;
        }
        final Matcher step = STEP.matcher(line);
        if (!step.lookingAt()) {
            fromCache = true;
            return;
        }
        final boolean stage = step.group(1) != null;
        final int which = Integer.parseInt(step.group(2));
        final int of = Integer.parseInt(step.group(3));
        if (number == 0) {
            staged = stage;
            unknown = stage || of != parts.size();
        }
        final boolean begins = which == 1 && (number == 0 || staged);
        if (stage != staged || !begins && (which != number + 1 || of != total)) {
            return;
        }
        settle();
        number = which;
        total = of;
        final ImagePart part = unknown ? ImagePart.OTHER : parts.get(which - 1);
        if (part != open) {
            end(null);
            open = part;
            progress.partBegan(part);
        }
    }

    /**
     * Ends the part that is open, with the build; no line is taken any more.
     *
     * @param failure What ended the build, or {@code null} when it went well.
     */
    synchronized void ended(final @Nullable Throwable failure) {
        if (over) {
            return;
        }
        over = true;
        settle();
        end(failure);
    }

    /** Counts the step that ran until now; of FROM only the loading before it tells. */
    private void settle() {
        if (number > 1) {
            if (fromCache) {
                cached++;
            } else {
                made++;
            }
        }
        fromCache = false;
    }

    private void end(final @Nullable Throwable failure) {
        if (open == null) {
            return;
        }
        final ImageCache cache;
        if (cached + made == 0) {
            cache = null;
        } else if (made == 0) {
            cache = ImageCache.ALL;
        } else {
            cache = cached == 0 ? ImageCache.NONE : ImageCache.SOME;
        }
        open = null;
        cached = 0;
        made = 0;
        progress.partEnded(cache, failure);
    }
}
