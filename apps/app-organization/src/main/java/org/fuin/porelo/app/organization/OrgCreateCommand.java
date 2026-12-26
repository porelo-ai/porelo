package org.fuin.porelo.app.organization;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.account.AccountContext;
import org.fuin.porelo.app.account.GivenToken;
import org.fuin.porelo.app.account.OrganizationForge;
import org.fuin.porelo.organization.ForgeAddress;
import org.fuin.porelo.organization.OrganizationQuestions.Refused;
import org.fuin.porelo.organization.OrganizationWrites;
import org.jspecify.annotations.Nullable;
import picocli.CommandLine.Command;
import picocli.CommandLine.Mixin;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;

/** Fills an organization's empty repository and makes this machine's person its first owner. */
@Command(
        name = "create",
        mixinStandardHelpOptions = true,
        exitCodeOnInvalidInput = 64,
        description =
                "Fills an organization's empty repository, made on the forge first, and makes you"
                        + " its first owner.")
public class OrgCreateCommand extends OrgReading {

    /** Opens the changes at an address; replaced by a test, which has no agent or forge. */
    @FunctionalInterface
    interface Founder {
        OrgWriting.Session open(AccountContext machine, OrganizationForge organization)
                throws IOException;
    }

    @Parameters(paramLabel = "ADDRESS", description = "The organization's empty repository.")
    private String address = "";

    @Option(names = "--id", description = "Names the change: asked again, the same answer.")
    private @Nullable String id;

    @Option(names = "--replace", description = "Replaces the organization this machine has.")
    private boolean replace;

    @Option(
            names = "--forge-adapter",
            paramLabel = "NAME",
            description =
                    "Names the installed adapter of the organization's forge, where several fit its"
                            + " address.")
    private @Nullable String forgeAdapter;

    @Option(
            names = "--check",
            description =
                    "Says what founding here needs and how each need stands, changing nothing.")
    private boolean check;

    @Mixin final GivenToken given = new GivenToken();

    /** Without a token offered, a computer that has no vault to keep one in is told so. */
    Founder founder =
            (machine, organization) ->
                    given.named()
                            ? OrgWriting.at(machine, organization, opener, given)
                            : OrgWriting.at(machine, organization);

    OrgCreateCheck.Asker asker = OrgCreateCheck::real;

    @Override
    Map<String, @Nullable Object> answer(final AccountContext machine) throws IOException {
        final String settable = OrgAccess.settable(address);
        given.check(!check, "founding, not with --check");
        // Whoever owns the organization is asked with a token, read once as the forge is opened.
        machine.openIfShut(
                true,
                false,
                new java.io.PrintWriter(System.err, true, java.nio.charset.StandardCharsets.UTF_8));
        if (check && id != null) {
            throw new Refused(Refused.USAGE, "--check changes nothing, so it has no --id", null);
        }
        if (check) {
            return OrgCreateCheck.answer(machine, settable, replace, forgeAdapter, asker);
        }
        final OrganizationWrites.Written written =
                OrgCreating.of(machine, founder, given)
                        .create(new OrgCreating.Request(settable, id, replace, forgeAdapter));
        final Map<String, @Nullable Object> answer = new LinkedHashMap<>();
        answer.put("revision", written.revision());
        answer.put("id", written.id());
        answer.put("again", written.again());
        answer.put("of", "organization");
        answer.put("address", ForgeAddress.withoutUserinfo(settable));
        // A machine follows an organization by an ssh key of its own, and https offers it no way.
        answer.put("followable", !settable.startsWith("https://"));
        return answer;
    }

    @Override
    void text(final Map<String, @Nullable Object> answer) {
        if (answer.get("needs") instanceof List<?> needs) {
            OrgCreateCheck.lines(needs).forEach(this::line);
            return;
        }
        line("Filled at " + answer.get("revision") + ", under the id " + answer.get("id"));
        line(
                "Your key must stay on the forge until a card is handed on, so keep a second owner"
                        + " or a backup key.");
        if (Boolean.FALSE.equals(answer.get("followable"))) {
            line(
                    "A machine follows an organization by an ssh key of its own, so none can follow"
                            + " this https address. To move it, on this machine: porelo setup"
                            + " --organization <its ssh address> --replace");
        }
    }
}
