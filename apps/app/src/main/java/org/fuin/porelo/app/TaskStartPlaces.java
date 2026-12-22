package org.fuin.porelo.app;

import java.nio.file.Path;
import java.util.Map;
import java.util.function.Supplier;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.gate.RunPlaceCheck;
import org.fuin.porelo.app.model.StartParts;
import org.fuin.porelo.app.task.StartPlaces;
import org.fuin.porelo.gate.review.TaskParts;
import org.jspecify.annotations.Nullable;

/**
 * Reads the parts and place {@code porelo task start} was given and checks them as the daemon's
 * Start does, refusing by the same names: 64 for what was typed, 69 for what is unavailable here.
 */
final class TaskStartPlaces implements StartPlaces {

    private static final String PUSH = "push:";

    /** The options a contract member is typed as, where its name differs. */
    private static final Map<String, String> OPTIONS =
            Map.of("readLanded", "read-landed", "rights", "right");

    @Override
    public StartParts taken(
            final PoreloContext context,
            final Path projectFile,
            final String task,
            final @Nullable String repository,
            final TaskParts.Asked asked,
            final boolean addedCredentials,
            final @Nullable String clearance,
            final @Nullable String place,
            final Supplier<@Nullable String> branch,
            final Supplier<@Nullable TaskParts> recorded) {
        try {
            return RunPlaceCheck.of(context)
                    .taken(
                            projectFile,
                            task,
                            repository,
                            asked,
                            addedCredentials,
                            clearance,
                            place(place),
                            branch,
                            recorded);
        } catch (RunPlaceCheck.Refused refused) {
            final RunPlaceCheck.Refusal refusal = refused.refusal();
            if (RunPlaceCheck.INVALID_PARAMETER.equals(refusal.error())) {
                final String parameter = String.valueOf(refusal.fields().get("parameter"));
                throw new Refused(
                        64,
                        "--" + OPTIONS.getOrDefault(parameter, parameter) + ": " + refusal.said());
            }
            throw new Refused(refusal.typed() ? 64 : 69, refusal.error() + ": " + refusal.said());
        }
    }

    private static RunPlaceCheck.@Nullable Place place(final @Nullable String typed) {
        if (typed == null) {
            return null;
        }
        if ("own".equals(typed)) {
            return new RunPlaceCheck.Place.OwnPullRequest();
        }
        if (typed.startsWith(PUSH)) {
            final String named = typed.substring(PUSH.length());
            final int at = named.lastIndexOf('@');
            if (at < 0) {
                return new RunPlaceCheck.Place.GatePush(null, named);
            }
            final String commit = named.substring(at + 1);
            if (!RunPlaceCheck.Place.GatePush.fullCommit(commit)) {
                throw new Refused(
                        64,
                        "--place push:<name>@<commit> names the commit whole: 40 or 64 lower-case"
                                + " hex digits");
            }
            return new RunPlaceCheck.Place.GatePush(null, named.substring(0, at), commit);
        }
        if (typed.contains("://")) {
            return new RunPlaceCheck.Place.PullRequest(typed);
        }
        throw new Refused(
                64,
                "--place takes a pull request's https address, own, push:<name> or push:<name>@<commit>");
    }
}
