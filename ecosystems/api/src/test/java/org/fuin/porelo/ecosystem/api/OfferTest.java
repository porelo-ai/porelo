package org.fuin.porelo.ecosystem.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** An offer names a basic credential's login or a header credential's header, never a secret. */
class OfferTest {

    private static final String ADDRESS = "https://nexus.corp.example/repository/maven/";

    private static Offer basic(final String login, final String header) {
        return new Offer(
                "corp",
                ADDRESS,
                Offer.Named.YOURS,
                Offer.Kind.BASIC,
                login,
                header,
                ".m2/settings.xml",
                7,
                Offer.Origin.YOURS,
                false);
    }

    private static Offer header(final String login, final String header) {
        return new Offer(
                "jfrog",
                ADDRESS,
                Offer.Named.YOURS,
                Offer.Kind.HEADER,
                login,
                header,
                ".m2/settings.xml",
                9,
                Offer.Origin.YOURS,
                true);
    }

    @Test
    void aBasicOfferNamesItsLoginAndNoHeaderAndAHeaderOfferItsHeaderAndNoLogin() {
        final Offer basic = basic("builder", "");
        final Offer header = header("", "X-JFrog-Art-Api");

        assertThat(read(EcosystemMapper.wire(basic).toDocument()))
                .as("every field crosses the wire")
                .isEqualTo(basic);
        assertThat(read(EcosystemMapper.wire(header).toDocument())).isEqualTo(header);
        assertThat(EcosystemMapper.wire(basic).toDocument().keySet())
                .as("no field could carry the secret, and none says whose it is")
                .containsExactly(
                        "id",
                        "address",
                        "addressFrom",
                        "kind",
                        "login",
                        "header",
                        "file",
                        "line",
                        "origin",
                        "typed");
        assertThat(EcosystemMapper.wire(basic).toDocument())
                .containsEntry("kind", "basic")
                .containsEntry("origin", "YOURS")
                .containsEntry("addressFrom", "YOURS");
        final Offer fromCheckout =
                new Offer(
                        "corp",
                        ADDRESS,
                        Offer.Named.CHECKOUT,
                        Offer.Kind.BASIC,
                        "builder",
                        "",
                        "pom.xml",
                        12,
                        Offer.Origin.YOURS,
                        false);
        assertThat(read(EcosystemMapper.wire(fromCheckout).toDocument()).addressFrom())
                .as(
                        "whose files name the address crosses the wire, apart from whose settings hold"
                                + " the credential")
                .isEqualTo(Offer.Named.CHECKOUT);
    }

    @Test
    void anOfferThatContradictsItsKindOrItsPlaceIsRefused() {
        assertThatThrownBy(() -> basic("", ""))
                .as("a basic offer without a login")
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> basic("builder", "X-A"))
                .as("a basic offer with a header")
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> header("", ""))
                .as("a header offer without a header")
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> header("me", "X-A"))
                .as("a header offer with a login")
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> header("", "bad header"))
                .as("a header name no request can carry")
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(
                        () ->
                                new Offer(
                                        "corp",
                                        ADDRESS,
                                        Offer.Named.YOURS,
                                        Offer.Kind.BASIC,
                                        "b",
                                        "",
                                        "../settings.xml",
                                        1,
                                        Offer.Origin.YOURS,
                                        false))
                .as("a file outside the home")
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(
                        () ->
                                new Offer(
                                        "corp",
                                        ADDRESS,
                                        Offer.Named.YOURS,
                                        Offer.Kind.BASIC,
                                        "b",
                                        "",
                                        "/etc/settings.xml",
                                        1,
                                        Offer.Origin.YOURS,
                                        false))
                .as("only the machine's own settings may lie outside the home")
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(
                        new Offer(
                                "corp",
                                ADDRESS,
                                Offer.Named.YOURS,
                                Offer.Kind.BASIC,
                                "b",
                                "",
                                "/etc/maven/settings.xml",
                                3,
                                Offer.Origin.MACHINE,
                                false))
                .as("the machine's file may be absolute")
                .isNotNull();
    }

    @Test
    void aMissingOrMistypedFieldOrAKindOfNoNameIsNeverReadAsEmptyOrFalse() {
        final Map<String, Object> whole =
                new LinkedHashMap<>(EcosystemMapper.wire(basic("builder", "")).toDocument());
        for (final String field : whole.keySet()) {
            final Map<String, Object> without = new LinkedHashMap<>(whole);
            without.remove(field);
            assertThatThrownBy(() -> read(without))
                    .as("%s is required", field)
                    .isInstanceOf(IllegalArgumentException.class);
        }
        final Map<String, Object> typed = new LinkedHashMap<>(whole);
        typed.put("typed", "false");
        assertThatThrownBy(() -> read(typed))
                .as("typed is a bool")
                .isInstanceOf(IllegalArgumentException.class);
        final Map<String, Object> bearer = new LinkedHashMap<>(whole);
        bearer.put("kind", "bearer");
        assertThatThrownBy(() -> read(bearer))
                .as("no bearer: a tool's settings offer basic or header")
                .isInstanceOf(IllegalArgumentException.class);
        final Map<String, Object> holder = new LinkedHashMap<>(whole);
        holder.put("holder", "ORGANIZATION");
        assertThat(read(holder))
                .as("a field of an older contract is left aside, never read")
                .isEqualTo(basic("builder", ""));
    }

    @Test
    void aCredentialNotOfferedSaysWhyAndWhereAndHoldsNothingElse() {
        final NotOffered left =
                new NotOffered(
                        "old", "it names no login", ".m2/settings.xml", 12, Offer.Origin.YOURS);

        assertThat(
                        EcosystemMapper.own(
                                WireDocuments.read(
                                        org.fuin.porelo.contracts.adapter.ecosystem.NotOffered.read(
                                                EcosystemMapper.wire(left).toDocument()))))
                .isEqualTo(left);
        assertThat(EcosystemMapper.wire(left).toDocument().keySet())
                .containsExactly("id", "reason", "file", "line", "origin");
        assertThatThrownBy(
                        () ->
                                new NotOffered(
                                        "old", " ", ".m2/settings.xml", 12, Offer.Origin.YOURS))
                .as("never left out without a reason")
                .isInstanceOf(IllegalArgumentException.class);
    }

    private static Offer read(final Map<String, ?> document) {
        return EcosystemMapper.own(
                WireDocuments.read(
                        org.fuin.porelo.contracts.adapter.ecosystem.Offer.read(document)));
    }
}
