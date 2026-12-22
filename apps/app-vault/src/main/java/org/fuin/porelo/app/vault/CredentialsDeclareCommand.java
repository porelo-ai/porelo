package org.fuin.porelo.app.vault;

import java.io.PrintWriter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Callable;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.PoreloFactory;
import org.fuin.porelo.app.model.CredentialDeclarations;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.core.credential.Credential;
import org.fuin.porelo.core.credential.CredentialException;
import org.fuin.porelo.core.credential.CredentialRefusal;
import org.fuin.porelo.vault.VaultException;
import org.jspecify.annotations.Nullable;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Spec;

/**
 * Records a credential: which instance it is for, whose it is, and what it is, bound to its secret.
 *
 * <p>The secret is read on standard input, never from the command line: it would stay in the shell
 * history and in the process list. The instance is asked whose the credential is before anything is
 * written, and the record and the secret are stored in one vault update, so a refused account
 * leaves nothing behind.
 */
@Command(
        name = "declare",
        mixinStandardHelpOptions = true,
        description =
                "Records a credential - its instance, holder and account - and stores its secret"
                        + " from standard input.")
public class CredentialsDeclareCommand implements Callable<Integer>, PoreloFactory.ContextAware {

    private static final int USAGE = 64;
    private static final int REFUSED = 65;
    private static final int FAILED = 70;

    @Option(
            names = "--id",
            paramLabel = "<id>",
            required = true,
            description =
                    "The record's own name, [a-z][a-z0-9-]{0,62}. The same id again replaces its"
                            + " record.")
    private String id;

    @Option(
            names = "--instance",
            paramLabel = "<adapter@address>",
            required = true,
            description =
                    "Where it is used: the adapter and the instance's address, with a path below"
                            + " it for a part, such as forge@https://forge.example/ or"
                            + " forge@https://forge.example/acme/. Porelo's own git is 'git'.")
    private String instance;

    @Option(
            names = "--service",
            paramLabel = "<service[:functions]>",
            description =
                    "Narrow it to one service, and with a comma-separated list to some of its"
                            + " functions. Absent: every service of the instance.")
    private @Nullable String service;

    @Option(
            names = "--holder",
            paramLabel = "<kind[:identity]>",
            required = true,
            description =
                    "Whose it is: PERSON, HOST, ORGANIZATION, TASK:<task id> or"
                            + " PROJECT:<project name>.")
    private String holder;

    @Option(
            names = "--account",
            paramLabel = "<login>",
            description =
                    "The login on the instance it must act as. The instance is asked whose the"
                            + " credential is, and a different login refuses it.")
    private @Nullable String account;

    @Option(
            names = "--kind",
            paramLabel = "<kind>",
            required = true,
            description =
                    "As the adapter spells it: token, ssh-key, basic, header, ... Said rather than"
                            + " guessed.")
    private String kind;

    @Option(
            names = "--parameter",
            paramLabel = "<name=value>",
            description = "A value of the kind that is not secret. Repeatable.")
    private Map<String, String> parameters = new LinkedHashMap<>();

    @Option(
            names = "--source",
            paramLabel = "<source>",
            description =
                    "Where the secret lives: vault (read from standard input and kept encrypted),"
                            + " file, environment or agent. Default: vault.")
    private String source = "vault";

    @Option(
            names = "--location",
            paramLabel = "<location>",
            description =
                    "For file the path, for environment the variable, for agent one SHA256"
                            + " fingerprint or public key line.")
    private @Nullable String location;

    @Option(
            names = "--expires",
            paramLabel = "<instant>",
            description = "When the secret stops working, RFC 3339.")
    private @Nullable String expires;

    @Option(
            names = "--from-file",
            paramLabel = "<path>",
            description =
                    "Read the secret from this file instead of standard input, such as an ssh key"
                            + " that is already here. Only with the vault as the source.")
    private @Nullable String fromFile;

    @Option(
            names = "--json",
            description =
                    "Answer with one JSON object on standard output. A refusal exits non-zero"
                            + " with {\"outcome\",\"detail\"} there. No secret is ever printed.")
    private boolean json;

    @Spec private CommandSpec spec;

    private PoreloContext context = PoreloContext.UNSET;

    @Override
    public void setContext(final PoreloContext context) {
        this.context = context;
    }

    @Override
    public Integer call() {
        final PrintWriter out = spec.commandLine().getOut();
        final PrintWriter err = spec.commandLine().getErr();
        final Credential given;
        try {
            given = given();
        } catch (final CredentialRefusal ex) {
            return refused(out, err, ex.outcome(), String.valueOf(ex.getMessage()), null, null);
        } catch (final CredentialException | IllegalArgumentException ex) {
            err.println("porelo: " + ex.getMessage());
            err.flush();
            return USAGE;
        }
        try {
            final CredentialDeclarations declarations = new CredentialDeclarations(context);
            final Object secret = given.source() == Credential.Source.VAULT ? secret(given) : null;
            final CredentialDeclarations.Stored stored = declarations.store(given, secret, false);
            if (!stored.recorded()) {
                if (!json && !stored.storeCommand().isEmpty()) {
                    err.println("porelo: run first: " + String.join(" ", stored.storeCommand()));
                }
                return refused(out, err, stored.outcome(), stored.detail(), null, null);
            }
            report(out, stored);
            return 0;
        } catch (final CredentialRefusal ex) {
            return refused(
                    out,
                    err,
                    ex.outcome(),
                    String.valueOf(ex.getMessage()),
                    ex.collidesWith(),
                    ex.identity());
        } catch (final VaultException ex) {
            err.println("porelo: " + ex.getMessage());
            err.flush();
            return FAILED;
        } catch (final java.io.IOException ex) {
            err.println("porelo: cannot write the record: " + ex.getMessage());
            err.flush();
            return FAILED;
        }
    }

    private Credential given() {
        final Credential.Source chosen;
        try {
            chosen = Credential.Source.valueOf(source.strip().toUpperCase(Locale.ROOT));
        } catch (final IllegalArgumentException ex) {
            throw new CredentialException("--source is vault, file, environment or agent");
        }
        if (chosen == Credential.Source.AGENT
                && location != null
                && !location.isBlank()
                && !location.startsWith("SHA256:")
                && !location.startsWith("ssh-")
                && !location.startsWith("ecdsa-")
                && !location.startsWith("sk-")) {
            // The value is not repeated: a mistyped location may be a secret.
            throw new CredentialRefusal(
                    "KEY_REFUSED",
                    "--location for an agent key is a SHA256 fingerprint or a public key line");
        }
        if (chosen == Credential.Source.ENVIRONMENT
                && (location == null || !location.matches("[A-Za-z_][A-Za-z0-9_]*"))) {
            throw new CredentialException(
                    "--location for an environment source is the name of a variable");
        }
        if (fromFile != null && chosen != Credential.Source.VAULT) {
            throw new CredentialException("--from-file goes only with --source vault");
        }
        Credential.Scope scope = null;
        if (service != null) {
            final int colon = service.indexOf(':');
            scope =
                    colon < 0
                            ? new Credential.Scope(service, List.of())
                            : new Credential.Scope(
                                    service.substring(0, colon),
                                    List.of(service.substring(colon + 1).split(",")));
        }
        return new Credential(
                id,
                Credential.Instance.parse(instance),
                scope,
                Credential.Holder.parse(holder),
                account == null ? null : new Credential.Account(null, account),
                kind,
                parameters,
                Map.of(),
                chosen,
                location,
                expires,
                false);
    }

    /** Reads the secret, a private key checked by reading it back first. */
    private @Nullable String secret(final Credential credential) throws java.io.IOException {
        if (fromFile != null) {
            if (fromFile.endsWith(".pub")) {
                throw new CredentialRefusal(
                        "KEY_REFUSED", fromFile + " is a public key; name its private half");
            }
            final String content;
            try {
                content = java.nio.file.Files.readString(java.nio.file.Path.of(fromFile));
            } catch (java.io.IOException | RuntimeException ex) {
                throw new VaultException("cannot read the file named by --from-file: " + fromFile);
            }
            return checked(credential, VaultPutting.fileValue(content, credential.kind()));
        }
        final java.io.Console console = System.console();
        if (context.input().terminal() && (console == null || !console.isTerminal())) {
            throw new VaultException(
                    "no console can hide the secret; pipe it on standard input to porelo"
                            + " credentials declare");
        }
        final String value =
                VaultPutCommand.valueFrom(
                        credential.id(),
                        context.input().terminal() && console != null
                                ? VaultPutCommand.Typing.of(console)
                                : null,
                        context.input().stream(),
                        credential.kind(),
                        context.runner());
        return value.isEmpty() ? null : checked(credential, value);
    }

    private @Nullable String checked(final Credential credential, final String value) {
        if (!"ssh-key".equals(credential.kind())) {
            return value.isEmpty() ? null : value;
        }
        return VaultPutting.checkedKey(
                        VaultPutting.converted(context.runner(), value, read -> {}),
                        credential.id())
                .value();
    }

    private void report(final PrintWriter out, final CredentialDeclarations.Stored stored) {
        final Credential record = stored.record();
        if (json) {
            final Map<String, Object> said = new LinkedHashMap<>();
            said.put("id", record.id());
            said.put("stored", true);
            said.put("replaced", stored.replaced());
            said.put("confirmed", record.confirmed());
            if (record.account() != null) {
                said.put("account", record.account().asMap());
            }
            out.println(Json.write(said));
            out.flush();
            return;
        }
        out.println(
                (stored.replaced() ? "replaced   " : "declared   ")
                        + CredentialLine.of(record)
                        + "  "
                        + CredentialLine.confirmation(record));
        if (!record.confirmed()) {
            out.println(
                    "           the instance did not say whose it is, so the account is as named");
        }
        if (!record.protectedHere()) {
            out.println(
                    "           this machine does not protect it - it is as safe as what holds it");
        }
        out.flush();
    }

    private int refused(
            final PrintWriter out,
            final PrintWriter err,
            final String outcome,
            final String detail,
            final @Nullable String collidesWith,
            final @Nullable String identity) {
        if (json) {
            final Map<String, Object> said = new LinkedHashMap<>();
            said.put("outcome", outcome);
            said.put("detail", detail);
            if (collidesWith != null) {
                said.put("collidesWith", collidesWith);
            }
            if (identity != null) {
                said.put("identity", identity);
            }
            out.println(Json.write(said));
            out.flush();
        } else {
            err.println("porelo: " + outcome + ": " + detail);
            err.flush();
        }
        return REFUSED;
    }
}
