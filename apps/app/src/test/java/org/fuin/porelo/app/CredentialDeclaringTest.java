package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.*;

import java.util.ArrayList;
import java.util.List;
import org.fuin.porelo.core.credential.Credential;
import org.junit.jupiter.api.Test;

/** Dry runs cannot write a declaration or hide a forge's refusal. */
class CredentialDeclaringTest {
    private final Credential credential =
            new Credential(
                    "example",
                    Credential.Kind.TOKEN,
                    "https://example.test",
                    null,
                    Credential.ANY,
                    Credential.Source.VAULT);
    private final List<String> effects = new ArrayList<>();

    private final class Declarations implements CredentialDeclaring.Declarations {
        private CredentialDeclarations.Outcome outcome = CredentialDeclarations.Outcome.READY;

        @Override
        public CredentialDeclarations.Check wouldDeclare(Credential value) {
            effects.add("preview");
            return check(value);
        }

        @Override
        public void checkPossible(Credential value) {
            effects.add("possible");
        }

        @Override
        public boolean replaces(Credential value) {
            effects.add("existing");
            return true;
        }

        @Override
        public void declare(Credential value) {
            effects.add("write");
        }

        @Override
        public CredentialDeclarations.Check check(Credential value) {
            return new CredentialDeclarations.Check(outcome, value, "porelo vault init", "detail");
        }
    }

    @Test
    void aDryRunReportsARefusedKeyWithoutWritingOrCheckingRealDeclarationRules() throws Exception {
        final var result =
                new CredentialDeclaring(
                                new Declarations(),
                                value -> new CredentialDeclaring.Identity("refused", true))
                        .declare(new CredentialDeclaring.Request(credential, "", true));
        assertThat(result.outcome())
                .as("forge refusal overrides local readiness")
                .isEqualTo("KEY_REFUSED");
        assertThat(result.recorded()).as("preview writes nothing").isFalse();
        assertThat(result.replaced()).as("preview does not claim an update").isFalse();
        assertThat(effects).as("preview uses dry-run rules only").containsExactly("preview");
    }

    @Test
    void aMissingValueIsNotOfferedToAForge() throws Exception {
        final var declarations = new Declarations();
        declarations.outcome = CredentialDeclarations.Outcome.MISSING_VALUE;
        final var result =
                new CredentialDeclaring(
                                declarations,
                                value -> {
                                    throw new AssertionError("offer");
                                })
                        .declare(new CredentialDeclaring.Request(credential, "", true));
        assertThat(result.outcome())
                .as("missing value remains a reported preview outcome")
                .isEqualTo("MISSING_VALUE");
    }

    @Test
    void realDeclarationsCheckRulesThenReportWhetherTheyReplacedTheSameDestination()
            throws Exception {
        final var result =
                new CredentialDeclaring(
                                new Declarations(),
                                value -> {
                                    throw new AssertionError("offer");
                                })
                        .declare(new CredentialDeclaring.Request(credential, "", false));
        assertThat(result.replaced()).as("same destination and purpose was replaced").isTrue();
        assertThat(result.recorded()).as("declaration is stored").isTrue();
        assertThat(result.storeCommand())
                .as("the check's action survives")
                .isEqualTo("porelo vault init");
        assertThat(effects)
                .as("impossible declarations are refused before any write")
                .containsExactly("possible", "existing", "write");
    }
}
