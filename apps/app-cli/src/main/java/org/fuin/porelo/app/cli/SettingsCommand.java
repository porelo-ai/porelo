package org.fuin.porelo.app.cli;

import java.io.IOException;
import java.io.PrintWriter;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.Callable;
import org.fuin.porelo.app.account.AccountConfig;
import org.fuin.porelo.app.account.AccountContext;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.contracts.daemon.machine.AccountSettingsAnswer;
import org.fuin.porelo.core.config.XdgPaths;
import org.jspecify.annotations.Nullable;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Spec;

/**
 * Prints the account's settings, for a program that has no daemon to ask. The file is read at each
 * call, and one that does not read answers no value, so nobody takes a default for a setting that
 * is broken.
 */
@Command(
        name = "settings",
        mixinStandardHelpOptions = true,
        exitCodeOnInvalidInput = 64,
        description =
                "Prints the account's settings, as porelod answers them. Exit 0, 74 config.yml"
                        + " wrong or unreadable.")
public class SettingsCommand implements Callable<Integer>, AccountContext.Aware {

    /** {@code config.yml} is there but does not read. */
    static final int UNREADABLE = 74;

    @Option(names = "--json", required = true, description = "Prints them as one JSON object.")
    private boolean json;

    @Spec private CommandSpec spec;

    private @Nullable AccountContext context;

    @Override
    public void setContext(final AccountContext context) {
        this.context = context;
    }

    @Override
    public Integer call() {
        final XdgPaths xdg =
                Objects.requireNonNull(context, "picocli's factory sets the context").paths().xdg();
        final PrintWriter out = spec.commandLine().getOut();
        try {
            out.println(
                    Json.write(
                            answer(
                                            AccountConfig.read(
                                                    xdg.config().resolve(AccountConfig.FILE)),
                                            xdg)
                                    .toDocument()));
            out.flush();
            return 0;
        } catch (final IOException ex) {
            return refuse("config.yml cannot be read: " + ex);
        } catch (final IllegalArgumentException ex) {
            return refuse(String.valueOf(ex.getMessage()));
        }
    }

    /**
     * Returns the settings as the daemon and this command answer them.
     *
     * @param account The account's settings.
     * @param xdg The account's folders.
     * @return The answer.
     */
    public static AccountSettingsAnswer answer(final AccountConfig account, final XdgPaths xdg) {
        return AccountSettingsAnswer.builder()
                .certificateDays(account.certificateDays())
                .cardDays(account.cardDays())
                .renewNoticeDays(account.renewNoticeDays())
                .askedAboutDays(account.askedAboutDays())
                .keptDays(account.keptDays())
                .checkouts(account.checkoutsFolder(xdg.home()).toString())
                .build();
    }

    private int refuse(final String words) {
        final Map<String, @Nullable Object> answer = new LinkedHashMap<>();
        answer.put("reason", "settings-unreadable");
        answer.put("words", words);
        final PrintWriter out = spec.commandLine().getOut();
        out.println(Json.write(answer));
        out.flush();
        final PrintWriter err = spec.commandLine().getErr();
        err.println("porelo: " + words);
        err.flush();
        return UNREADABLE;
    }
}
