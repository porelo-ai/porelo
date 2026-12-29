package org.fuin.porelo.app.organization;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.fuin.porelo.app.PoreloCli;
import org.fuin.porelo.client.PoreloClient;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Scenarios sharing the same command fixture. */
@Tag("slow")
class ClientChangesRefusalsTest extends ClientChangesSupport {

    @ParameterizedTest
    @ValueSource(
            strings = {
                "org owner add alice --json; org admin add alice --base {base} --json",
                "org join --withdraw --json",
                "org person accept alice --json",
                "org person decline alice --json",
                "org host refresh wharf6 --json",
                "project address demo https://forge.example.org/acme/moved.git --json",
                "project repository change demo app --review optional --json",
                "project repository remove demo app --json",
                "project sign-repository-file demo app --yes --json",
                "project repository add demo app --upstream"
                        + " https://forge.example.org/up/app.git --json",
                "project review demo required --json",
                "identity propose --json",
                "identity create --login michael --name Michael --key {dir}/bob.pub --json",
                "identity backup-key --organization --out {dir}/backup --json"
            })
    void aChangeThatIsRefusedIsRefusedTheSame(final String sequence) throws Exception {
        final List<String> calls = calls(sequence);

        final List<String> porelo = after(PoreloCli.class, calls);

        assertThat(porelo.get(3 * (calls.size() - 1))).as("%s", porelo).doesNotEndWith(" = 0");
        assertThat(after(PoreloClient.class, calls)).isEqualTo(porelo);
    }
}
