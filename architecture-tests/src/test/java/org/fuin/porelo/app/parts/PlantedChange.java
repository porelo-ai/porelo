package org.fuin.porelo.app.parts;

import java.io.IOException;
import org.fuin.porelo.app.account.AccountContext;
import org.fuin.porelo.app.account.GivenToken;
import org.fuin.porelo.app.identity.IdentityChange;
import org.fuin.porelo.app.identity.IdentityOrganization;
import picocli.CommandLine.Command;

/** A command that changes the organization and has no option for the forge's token. */
@Command(name = "planted")
public final class PlantedChange {

    void change(final AccountContext machine) throws IdentityChange.Refused, IOException {
        IdentityOrganization.required(machine, IdentityOrganization::real, new GivenToken());
    }
}
