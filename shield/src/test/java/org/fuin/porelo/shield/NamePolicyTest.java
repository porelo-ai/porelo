package org.fuin.porelo.shield;

import static org.assertj.core.api.Assertions.assertThat;
import static org.fuin.porelo.shield.NamePolicy.Answer.HOST_SERVICE;
import static org.fuin.porelo.shield.NamePolicy.Answer.REACHED;
import static org.fuin.porelo.shield.NamePolicy.Answer.REFUSED;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Harm where it is wrong: a task reaches a host nobody allowed, or one that was taken back. */
class NamePolicyTest {

    private final List<String> granted = new ArrayList<>();

    private final List<String> withdrawn = new ArrayList<>();

    private final NamePolicy policy =
            new NamePolicy(
                    List.of("Example.org", "deep.example.net"),
                    List.of("bad.example.org", "secret.example.com"),
                    List.of("db.example.org", "x.bad.example.org"),
                    () -> new NamePolicy.Changes(granted, withdrawn));

    @Test
    void anAllowedNameStandsForWhatIsUnderItAndForNothingBeside() {
        assertThat(policy.of("example.org")).isEqualTo(REACHED);
        assertThat(policy.of("CDN.Example.ORG.")).as("case and last dot").isEqualTo(REACHED);
        assertThat(policy.of("notexample.org")).isEqualTo(REFUSED);
        assertThat(policy.of("example.org.example.com")).isEqualTo(REFUSED);
        assertThat(policy.of("example.net")).as("the parent").isEqualTo(REFUSED);
        assertThat(policy.of("")).isEqualTo(REFUSED);
        assertThat(policy.of(".")).isEqualTo(REFUSED);
    }

    @Test
    void aRefusedNameIsRefusedWhateverAllowsIt() {
        granted.add("secret.example.com");
        granted.add("a.bad.example.org");

        assertThat(policy.of("bad.example.org")).as("under an allowed one").isEqualTo(REFUSED);
        assertThat(policy.of("a.bad.example.org")).as("granted itself").isEqualTo(REFUSED);
        assertThat(policy.of("secret.example.com")).isEqualTo(REFUSED);
        assertThat(policy.of("x.bad.example.org")).as("a host service").isEqualTo(REFUSED);
    }

    @Test
    void aHostServiceStandsForItsOwnNameAlone() {
        assertThat(policy.of("db.example.org")).isEqualTo(HOST_SERVICE);
        assertThat(policy.of("a.db.example.org")).as("under an allowed one").isEqualTo(REACHED);
    }

    @Test
    void aGrantAndItsWithdrawalCountAtTheNextDecision() {
        assertThat(policy.of("example.com")).isEqualTo(REFUSED);

        granted.add("example.com");
        assertThat(policy.of("a.example.com")).isEqualTo(REACHED);

        withdrawn.add("Example.com");
        assertThat(policy.of("a.example.com"))
                .as("written down before its grant is taken out")
                .isEqualTo(REFUSED);

        granted.clear();
        assertThat(policy.of("example.com")).isEqualTo(REFUSED);
    }

    @Test
    void aWithdrawalTakesOutTheEntryOfItsNameAlone() {
        withdrawn.addAll(List.of("example.org", "example.net"));
        granted.add("api.example.org");

        assertThat(policy.of("example.org")).as("given at the start").isEqualTo(REFUSED);
        assertThat(policy.of("api.example.org")).as("granted on its own").isEqualTo(REACHED);
        assertThat(policy.of("deep.example.net")).as("given on its own").isEqualTo(REACHED);
    }
}
