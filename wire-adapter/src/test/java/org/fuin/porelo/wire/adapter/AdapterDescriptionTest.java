package org.fuin.porelo.wire.adapter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;
import org.fuin.porelo.contracts.base.Contract;
import org.fuin.porelo.contracts.base.Function;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.wire.adapter.AdapterDescription.Service;
import org.fuin.porelo.wire.adapter.AdapterRefused.Reason;
import org.junit.jupiter.api.Test;

/** Tests for {@link AdapterDescription}. */
class AdapterDescriptionTest {

    private static final Contract REVIEW =
            new Contract(
                    "review",
                    "Review",
                    2,
                    0,
                    List.of(
                            new Function("read", true, 0, List.of("PullRequest")),
                            new Function("open", false, 0, List.of("OpenPullRequest"))));

    private static final List<Contract> KNOWN = List.of(REVIEW);

    private static AdapterDescription describing(final Service service) {
        return new AdapterDescription("acme", List.of(service), List.of());
    }

    @Test
    void acceptsAServiceServingItsMandatoryFunctionAndAnOptionalOne() {
        final AdapterDescription description =
                describing(Service.of(REVIEW, List.of("token"), "read", "open"));

        assertThat(description.checked(KNOWN)).isSameAs(description);
        assertThat(description.serves("review", "open")).isTrue();
        assertThat(description.serves("review", "approve")).isFalse();
    }

    @Test
    void refusesAReviewServiceThatLacksRead() {
        // A describe without the mandatory function must not pass, or a call would reach nothing.
        final AdapterDescription description =
                describing(Service.of(REVIEW, List.of("token"), "open"));

        assertThatThrownBy(() -> description.checked(KNOWN))
                .isInstanceOfSatisfying(
                        AdapterRefused.class,
                        refused -> {
                            assertThat(refused.reason()).isEqualTo(Reason.LACKS_FUNCTION);
                            assertThat(refused.getMessage()).contains("acme").contains("read");
                        });
    }

    @Test
    void refusesAReviewServiceOfVersionOne() {
        final AdapterDescription description =
                describing(new Service("review", "Review", 1, List.of("read"), List.of("token")));

        assertThatThrownBy(() -> description.checked(KNOWN))
                .isInstanceOfSatisfying(
                        AdapterRefused.class,
                        refused -> {
                            assertThat(refused.reason()).isEqualTo(Reason.VERSION_UNKNOWN);
                            assertThat(refused.getMessage())
                                    .contains("acme")
                                    .contains("Review 1.0; this Porelo serves Review 2.0");
                        });
    }

    @Test
    void refusesAFunctionTheContractDoesNotKnow() {
        final AdapterDescription description =
                describing(Service.of(REVIEW, List.of("token"), "read", "teleport"));

        assertThatThrownBy(() -> description.checked(KNOWN))
                .isInstanceOfSatisfying(
                        AdapterRefused.class,
                        refused -> {
                            assertThat(refused.reason()).isEqualTo(Reason.FUNCTION_UNKNOWN);
                            assertThat(refused.getMessage()).contains("acme").contains("teleport");
                        });
    }

    @Test
    void refusesACredentialKindTheServiceDoesNotTake() {
        final AdapterDescription description =
                describing(Service.of(REVIEW, List.of("token"), "read"));

        description.requireTakes("review", "token");
        assertThatThrownBy(() -> description.requireTakes("review", "ssh-key"))
                .isInstanceOfSatisfying(
                        AdapterRefused.class,
                        refused -> {
                            assertThat(refused.reason()).isEqualTo(Reason.CREDENTIAL_KIND_REFUSED);
                            assertThat(refused.getMessage()).contains("acme").contains("ssh-key");
                        });
    }

    @Test
    void refusesAnAnswerWithoutAnAdapterName() {
        assertThatThrownBy(() -> AdapterDescription.parse(Map.of("services", List.of()), "acme-x"))
                .isInstanceOfSatisfying(
                        AdapterRefused.class,
                        refused -> {
                            assertThat(refused.reason()).isEqualTo(Reason.DESCRIBE_MALFORMED);
                            assertThat(refused.getMessage()).contains("acme-x");
                        });
    }

    @Test
    void refusesAnAnswerWhoseServicesAreNotAList() {
        assertThatThrownBy(
                        () ->
                                AdapterDescription.parse(
                                        Map.of("adapter", "acme", "services", "review"), "acme"))
                .isInstanceOfSatisfying(
                        AdapterRefused.class,
                        refused ->
                                assertThat(refused.reason()).isEqualTo(Reason.DESCRIBE_MALFORMED));
    }

    @Test
    void readsBackWhatItWroteAsAMap() {
        final AdapterDescription description =
                new AdapterDescription(
                        "acme",
                        List.of(Service.of(REVIEW, List.of("token"), "read", "open")),
                        List.of("https://git.acme.example/"));

        final AdapterDescription read = AdapterDescription.parse(description.asMap(), "acme");

        assertThat(read).isEqualTo(description);
        assertThat(read.gitAddresses()).containsExactly("https://git.acme.example/");
    }

    private static Map<String, Object> answer(
            final String adapter, final Map<String, Object> service) {
        return Map.of("adapter", adapter, "services", List.of(service));
    }

    private static Map<String, Object> service(
            final Object name, final Object contract, final Object version) {
        final Map<String, Object> service = new java.util.LinkedHashMap<>();
        service.put("name", name);
        service.put("contract", contract);
        service.put("version", version);
        service.put("functions", List.of("read"));
        service.put("credentialKinds", List.of("token"));
        return service;
    }

    private static void malformed(final Map<String, Object> answer, final String... mentions) {
        assertThatThrownBy(() -> AdapterDescription.parse(answer, "/bin/acme"))
                .isInstanceOfSatisfying(
                        AdapterRefused.class,
                        refused -> {
                            assertThat(refused.reason()).isEqualTo(Reason.DESCRIBE_MALFORMED);
                            for (final String mention : mentions) {
                                assertThat(refused.getMessage()).contains(mention);
                            }
                            assertThat(refused.getMessage())
                                    .as("never the bad text")
                                    .doesNotContain("\u001b")
                                    .hasSizeLessThan(400);
                        });
    }

    @Test
    void refusesAnAdapterNameWithAnEscapeSequenceWithoutEchoingIt() {
        malformed(answer("acme\u001b[2J", service("review", "Review", "2.0")));
    }

    @Test
    void refusesA60KiBCredentialKindWithoutEchoingIt() {
        final Map<String, Object> service = service("review", "Review", "2.0");
        service.put("credentialKinds", List.of("k".repeat(60 * 1024)));
        malformed(answer("acme", service), "acme");
    }

    @Test
    void refusesAServiceContractOrFunctionThatIsNoName() {
        malformed(answer("acme", service("re view", "Review", "2.0")), "acme");
        malformed(answer("acme", service("review", "Review\n", "2.0")), "acme");
        final Map<String, Object> function = service("review", "Review", "2.0");
        function.put("functions", List.of("read\u001b[1m"));
        malformed(answer("acme", function), "acme");
    }

    @Test
    void refusesAGitAddressOverTheBoundOrWithWhitespaceOrAControlCharacter() {
        for (final String address :
                List.of(
                        "https://git.acme.example/" + "x".repeat(300) + "/",
                        "https://git acme.example/",
                        "https://git.acme.example/\u001b/")) {
            final Map<String, Object> answer = new java.util.LinkedHashMap<>();
            answer.put("adapter", "acme");
            answer.put("services", List.of(service("review", "Review", "2.0")));
            answer.put("git", Map.of("addresses", List.of(address)));
            malformed(answer, "acme");
        }
    }

    @Test
    void refusesAVersionThatIsNoMajorAndMinor() {
        for (final Object version :
                new Object[] {
                    2.5, 3_000_000_000L, -2, "2", "2.x", "02.0", "2.0.0", "9999999999.0", "", null
                }) {
            malformed(
                    answer("acme", service("review", "Review", version)),
                    "acme",
                    "review",
                    "without a version that is a major and a minor");
        }
    }

    /** What an adapter that gives its version as a whole number printed, member for member. */
    private static final String RECORDED =
            """
            {"adapter":"one","services":[{"name":"agent","contract":"Agent","version":7,\
            "functions":["definition","build-command","extract-credential","find",\
            "container-setup","format-log","ended","tool-events","image-layer","headless",\
            "read-usage"],"credentialKinds":["api-key","oauth"]}]}""";

    private static Contract agent(final int major, final int minor) {
        return new Contract(
                "agent",
                "Agent",
                major,
                minor,
                List.of(new Function("definition", true, 0, List.of("Definition"))));
    }

    @Test
    void refusesARecordedDescribeInTheOlderFormNamingTheContractAndBothVersions() {
        // Harm: an adapter not yet updated is called broken, or is started and called in a protocol
        // it does not speak, instead of being named as the older one it is.
        final AdapterDescription older =
                AdapterDescription.parse((Map<?, ?>) Json.parse(RECORDED), "/bin/one");

        assertThatThrownBy(() -> older.checked(List.of(agent(8, 0))))
                .isInstanceOfSatisfying(
                        AdapterRefused.class,
                        refused -> {
                            assertThat(refused.reason()).isEqualTo(Reason.VERSION_UNKNOWN);
                            assertThat(refused.getMessage())
                                    .isEqualTo(
                                            "The adapter one describes its agent service as Agent"
                                                    + " 7.0 in the older form, its version a whole"
                                                    + " number; this Porelo serves Agent 8.0");
                        });
        assertThat(older.checkedFor("review", List.of(agent(8, 0))))
                .as("no fault of another service")
                .isSameAs(older);
    }

    @Test
    void refusesTheOlderFormEvenWhereItsNumbersAreTheOnesServed() {
        final Map<String, Object> service = service("review", "Review", 2L);
        service.put("minor", 1L);
        final AdapterDescription older = AdapterDescription.parse(answer("acme", service), "acme");

        assertThatThrownBy(() -> older.checked(List.of(RANGED)))
                .isInstanceOfSatisfying(
                        AdapterRefused.class,
                        refused -> {
                            assertThat(refused.reason()).isEqualTo(Reason.VERSION_UNKNOWN);
                            assertThat(refused.getMessage())
                                    .contains("Review 2.1 in the older form")
                                    .endsWith("this Porelo serves Review 2.0 to 2.2");
                        });
    }

    @Test
    void refusesAServiceWithoutANameOrWithoutAContractNamingTheMissingMember() {
        malformed(answer("acme", service(null, "Review", "2.0")), "acme", "without a name");
        malformed(answer("acme", service("review", null, "2.0")), "acme", "without a contract");
    }

    private static final Service LEDGER =
            new Service("ledger", "Ledger", 7, List.of("tally"), List.of("token"));

    @Test
    void aServiceNoKnownContractHoldsIsCheckedForItsShapeAlone() {
        // Whatever contract, version or function an unknown service names, Porelo does not judge
        // it.
        final AdapterDescription description =
                new AdapterDescription(
                        "acme",
                        List.of(
                                Service.of(REVIEW, List.of("token"), "read"),
                                new Service(
                                        "ledger",
                                        "Anything",
                                        42,
                                        List.of("no-such"),
                                        List.of("token"))),
                        List.of());

        assertThat(description.checked(KNOWN)).isSameAs(description);
        assertThat(description.checkedFor("review", KNOWN)).isSameAs(description);
        assertThat(description.checkedFor("ledger", KNOWN)).isSameAs(description);
    }

    @Test
    void aKnownServiceAtAWrongVersionIsStillRefusedBesideAnUnknownOne() {
        final AdapterDescription description =
                new AdapterDescription(
                        "acme",
                        List.of(
                                LEDGER,
                                new Service(
                                        "review", "Review", 1, List.of("read"), List.of("token"))),
                        List.of());

        assertThatThrownBy(() -> description.checked(KNOWN))
                .isInstanceOfSatisfying(
                        AdapterRefused.class,
                        refused -> assertThat(refused.reason()).isEqualTo(Reason.VERSION_UNKNOWN));
        assertThatThrownBy(() -> description.checkedFor("review", KNOWN))
                .isInstanceOf(AdapterRefused.class);
        assertThat(description.checkedFor("ledger", KNOWN))
                .as("another service being wrong is no fault of the one asked for")
                .isSameAs(description);
    }

    @Test
    void anExtraContractThatTheCallerAddsHoldsItsServiceToItsContract() {
        final Contract ledger =
                new Contract(
                        "ledger",
                        "Ledger",
                        1,
                        0,
                        List.of(new Function("tally", true, 0, List.of("Tally"))));
        final List<Contract> both = List.of(REVIEW, ledger);

        assertThatThrownBy(() -> describing(LEDGER).checked(both))
                .isInstanceOfSatisfying(
                        AdapterRefused.class,
                        refused -> assertThat(refused.reason()).isEqualTo(Reason.VERSION_UNKNOWN));
        describing(new Service("ledger", "Ledger", 1, List.of("tally"), List.of("token")))
                .checked(both);
    }

    @Test
    void aServiceMayNameNoCredentialKindAndPorelosLendsItNone() {
        final AdapterDescription description =
                new AdapterDescription(
                        "acme",
                        List.of(new Service("ledger", "Ledger", 1, List.of("tally"), List.of())),
                        List.of());

        assertThat(description.checked(KNOWN)).isSameAs(description);
        assertThatThrownBy(() -> description.requireTakes("ledger", "token"))
                .isInstanceOfSatisfying(
                        AdapterRefused.class,
                        refused ->
                                assertThat(refused.reason())
                                        .isEqualTo(Reason.CREDENTIAL_KIND_REFUSED));
    }

    @Test
    void refusesAFunctionOrACredentialKindNamedTwiceInOneServiceNamingIt() {
        assertThatThrownBy(
                        () ->
                                describing(
                                                new Service(
                                                        "ledger",
                                                        "Ledger",
                                                        1,
                                                        List.of("tally", "tally"),
                                                        List.of("token")))
                                        .checked(KNOWN))
                .isInstanceOfSatisfying(
                        AdapterRefused.class,
                        refused -> {
                            assertThat(refused.reason()).isEqualTo(Reason.DESCRIBE_MALFORMED);
                            assertThat(refused.getMessage()).contains("tally").contains("twice");
                        });
        assertThatThrownBy(
                        () ->
                                describing(
                                                new Service(
                                                        "ledger",
                                                        "Ledger",
                                                        1,
                                                        List.of("tally"),
                                                        List.of("token", "token")))
                                        .checked(KNOWN))
                .isInstanceOfSatisfying(
                        AdapterRefused.class,
                        refused ->
                                assertThat(refused.getMessage())
                                        .contains("token")
                                        .contains("twice"));
    }

    @Test
    void refusesAServiceBuiltWithANameThatIsNoNameWithoutAParseBeforeIt() {
        assertThatThrownBy(
                        () ->
                                describing(
                                                new Service(
                                                        "led ger",
                                                        "Ledger",
                                                        1,
                                                        List.of("tally"),
                                                        List.of("token")))
                                        .checked(KNOWN))
                .isInstanceOfSatisfying(
                        AdapterRefused.class,
                        refused ->
                                assertThat(refused.reason()).isEqualTo(Reason.DESCRIBE_MALFORMED));
    }

    /** A contract at major 2, minor 2, whose minor 2 added the optional function "fork". */
    private static final Contract RANGED =
            new Contract(
                    "review",
                    "Review",
                    2,
                    2,
                    List.of(
                            new Function("read", true, 0, List.of("PullRequest")),
                            new Function("open", false, 0, List.of("OpenPullRequest")),
                            new Function("fork", false, 2, List.of("Fork"))));

    private static Service ranged(final int minor, final String... functions) {
        return new Service("review", "Review", 2, minor, List.of(functions), List.of("token"));
    }

    @Test
    void acceptsAnAdapterOneMinorOlderAndOneAtTheSameMinor() {
        final AdapterDescription older = describing(ranged(1, "read", "open"));
        final AdapterDescription same = describing(ranged(2, "read", "open", "fork"));

        assertThat(older.checked(List.of(RANGED))).isSameAs(older);
        assertThat(same.checked(List.of(RANGED))).isSameAs(same);
        assertThat(older.serves("review", "fork")).isFalse();
    }

    @Test
    void refusesAnAdapterOneMinorNewerNamingItsVersionAndTheVersionsServed() {
        final AdapterDescription newer = describing(ranged(3, "read"));

        assertThatThrownBy(() -> newer.checked(List.of(RANGED)))
                .isInstanceOfSatisfying(
                        AdapterRefused.class,
                        refused -> {
                            assertThat(refused.reason()).isEqualTo(Reason.TOO_NEW);
                            assertThat(refused.reason().wire()).isEqualTo("AdapterTooNew");
                            assertThat(refused.getMessage())
                                    .isEqualTo(
                                            "The adapter acme describes Review 2.3; this Porelo"
                                                    + " serves Review 2.0 to 2.2");
                        });
    }

    @Test
    void refusesAnotherMajorAsAVersionPoreloDoesNotSpeakWhateverItsMinor() {
        final AdapterDescription other =
                describing(new Service("review", "Review", 3, 0, List.of("read"), List.of()));

        assertThatThrownBy(() -> other.checked(List.of(RANGED)))
                .isInstanceOfSatisfying(
                        AdapterRefused.class,
                        refused -> {
                            assertThat(refused.reason()).isEqualTo(Reason.VERSION_UNKNOWN);
                            assertThat(refused.getMessage())
                                    .isEqualTo(
                                            "The adapter acme describes its review service as"
                                                    + " Review 3.0; this Porelo serves Review 2.0"
                                                    + " to 2.2");
                        });
    }

    @Test
    void aContractAtMinorZeroNamesItsOneVersionInATooNewRefusal() {
        final AdapterDescription newer =
                describing(new Service("review", "Review", 2, 1, List.of("read"), List.of()));

        assertThatThrownBy(() -> newer.checked(KNOWN))
                .isInstanceOfSatisfying(
                        AdapterRefused.class,
                        refused ->
                                assertThat(refused.getMessage())
                                        .endsWith(
                                                "describes Review 2.1; this Porelo serves Review 2.0"));
    }

    @Test
    void refusesAFunctionNewerThanTheMinorTheServiceDescribesNamingTheMinor() {
        final AdapterDescription early = describing(ranged(1, "read", "fork"));

        assertThatThrownBy(() -> early.checked(List.of(RANGED)))
                .isInstanceOfSatisfying(
                        AdapterRefused.class,
                        refused -> {
                            assertThat(refused.reason()).isEqualTo(Reason.FUNCTION_UNKNOWN);
                            assertThat(refused.getMessage())
                                    .contains("fork")
                                    .contains("minor 2")
                                    .contains("2.1");
                        });
    }

    @Test
    void writesAndReadsBackAVersionAsOneText() {
        for (final int minor : List.of(0, 2)) {
            final AdapterDescription description = describing(ranged(minor, "read"));

            final Map<String, Object> written = description.asMap();
            final AdapterDescription read = AdapterDescription.parse(written, "acme");

            assertThat(((Map<?, ?>) ((List<?>) written.get("services")).getFirst()))
                    .isEqualTo(
                            Map.of(
                                    "name",
                                    "review",
                                    "contract",
                                    "Review",
                                    "version",
                                    "2." + minor,
                                    "functions",
                                    List.of("read"),
                                    "credentialKinds",
                                    List.of("token")));
            assertThat(read).isEqualTo(description);
        }
    }

    @Test
    void refusesAnOlderFormsMinorThatIsNoWholeNumberOrIsNegative() {
        for (final Object minor : List.of("1", -1, 1.5, true)) {
            final Map<String, Object> service =
                    Map.of(
                            "name",
                            "review",
                            "contract",
                            "Review",
                            "version",
                            2,
                            "minor",
                            minor,
                            "functions",
                            List.of("read"),
                            "credentialKinds",
                            List.of("token"));
            assertThatThrownBy(
                            () ->
                                    AdapterDescription.parse(
                                            Map.of("adapter", "acme", "services", List.of(service)),
                                            "acme"))
                    .as("minor %s", minor)
                    .isInstanceOfSatisfying(
                            AdapterRefused.class,
                            refused -> {
                                assertThat(refused.reason()).isEqualTo(Reason.DESCRIBE_MALFORMED);
                                assertThat(refused.getMessage()).contains("minor");
                            });
        }
    }

    @Test
    void takesTheMinorOfTheContractInServiceOf() {
        assertThat(Service.of(RANGED, List.of("token"), "read").minor()).isEqualTo(2);
        assertThat(Service.of(REVIEW, List.of("token"), "read").minor()).isZero();
    }

    @Test
    void requiresOfACallThatTheDescribeNamesAFunctionCoveringIt() {
        final AdapterDescription description = describing(ranged(2, "read"));

        description.requireCall(RANGED, "PullRequest");
        assertThat(description.serves(RANGED, "Fork")).isFalse();
        assertThatThrownBy(() -> description.requireCall(RANGED, "Fork"))
                .isInstanceOfSatisfying(
                        FunctionNotSupported.class,
                        refused -> assertThat(refused.function()).isEqualTo("fork"));
        assertThatThrownBy(() -> description.requireCall(RANGED, "Merge"))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
