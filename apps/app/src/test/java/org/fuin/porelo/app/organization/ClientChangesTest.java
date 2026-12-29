package org.fuin.porelo.app.organization;

import java.util.List;
import org.assertj.core.api.SoftAssertions;
import org.fuin.porelo.app.PoreloCli;
import org.fuin.porelo.client.PoreloClient;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Scenarios sharing the same command fixture. */
@Tag("slow")
class ClientChangesTest extends ClientChangesSupport {

    @ParameterizedTest
    @ValueSource(
            strings = {
                "org --refresh --json",
                "org owner add alice --json; org owner remove alice --json",
                "org owner add alice --id ID --json; org owner add alice --id ID --json",
                "org admin add alice --json; org admin remove alice --json",
                "org person replace alice --card {dir}/alice.card --json",
                "org person revoke alice --json",
                "org person proposals --json",
                "org join --json",
                "org owner add alice --json; org leave --json",
                "org project add shop --admin michael --json; org project admin shop alice --json;"
                        + " org project remove shop --json",
                "org host add wharf6 --admin michael --json;"
                        + " org host change wharf6 --address 192.0.2.7 --ssh-port 22 --host-key"
                        + " {hank} --json; org host admin add wharf6 alice --json;"
                        + " org host admin remove wharf6 alice --json;"
                        + " org host-card wharf6 --json; org host remove wharf6 --json",
                "project create-repository demo --json;"
                        + " project sign demo --json; project sign demo --yes"
                        + " --base {revision} --json;"
                        + " project verify --repository {dir}/repositories/acme/demo.git --signers"
                        + " {dir}/signers --json; org host add wharf6 --admin michael --json;"
                        + " org host carry wharf6 demo --json; org host uncarry wharf6 demo --json",
                "project member add demo alice --role developer --json;"
                        + " project member role demo alice admin --json;"
                        + " project member lock demo alice --json;"
                        + " project member unlock demo alice --json;"
                        + " project member remove demo alice --json",
                "org signers --state {dir}/fetched.json --project demo --json",
                "org host add wharf6 --admin michael --json; org fetch --host wharf6 --settings"
                        + " {dir}/host.yml --ssh-key {dir}/host.pub --known-hosts"
                        + " {dir}/known-hosts --pin {dir}/pin --json",
                "org add-read-key --settings {dir}/host.yml --key {dir}/host.pub --json < token;"
                        + " org remove-read-key --settings {dir}/host.yml --key {dir}/host.pub"
                        + " --json < token",
                "org create https://forge.example.org/other/organization.git --check --json",
                "org create https://forge.example.org/fresh/organization.git --replace"
                        + " --forge-adapter stub-forge --json",
                "setup --organization https://forge.example.org/acme/organization.git --replace"
                        + " --forge-adapter stub-forge --json",
                "credentials trust-host wharf6 --json; credentials trust-host wharf6 --fingerprint"
                        + " {pin} --json",
                "task certify fix --host michael@wharf6 --project demo",
                "identity keys --json",
                "identity renew --json",
                "identity rotate --key {dir}/bob.pub --json",
                "identity revoke --lost --key {dir}/bob.pub --dry-run --json",
                "project open demo --json",
                "project init {dir}/registry --json"
            })
    void aChangeIsMadeTheSame(final String sequence) throws Exception {
        final List<String> calls = calls(sequence);

        final List<String> porelo = after(PoreloCli.class, calls);
        final List<String> client = after(PoreloClient.class, calls);

        final SoftAssertions both = new SoftAssertions();
        for (int i = 0; i < calls.size(); i++) {
            both.assertThat(porelo.get(3 * i))
                    .as("%s%s%s", porelo.get(3 * i + 1), porelo.get(3 * i + 2), adapterSaid())
                    .endsWith(" = 0");
        }
        both.assertThat(client).isEqualTo(porelo);
        both.assertAll();
    }
}
