package org.fuin.porelo.client;

import java.io.IOException;
import java.util.Objects;
import java.util.concurrent.Callable;
import org.fuin.porelo.app.account.AccountContext;
import org.fuin.porelo.app.organization.OrgSetup;
import org.jspecify.annotations.Nullable;
import picocli.CommandLine.Command;
import picocli.CommandLine.Mixin;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.ParameterException;
import picocli.CommandLine.Spec;

/** Names the account's organization; the machine itself is set up by {@code porelo}. */
@Command(
        name = "setup",
        mixinStandardHelpOptions = true,
        description = "Names the organization this account belongs to.")
class ClientSetupCommand implements Callable<Integer>, AccountContext.Aware {

    @Mixin private final OrgSetup organization = new OrgSetup();

    @Spec private CommandSpec spec;

    private @Nullable AccountContext context;

    @Override
    public void setContext(final AccountContext context) {
        this.context = context;
    }

    @Override
    public Integer call() throws IOException {
        if (!organization.named()) {
            throw new ParameterException(
                    spec.commandLine(), "Missing required option: '--organization'");
        }
        return organization.run(
                Objects.requireNonNull(context, "the factory sets the context"), spec);
    }
}
