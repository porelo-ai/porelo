package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** A version check must read the entire IDL, including fields hidden in containers. */
class VarlinkContractTest {

    @Test
    void readsEverySupportedFormWithoutDependingOnComments() {
        final String idl =
                """
                # A misleading method Hidden() -> () is not a declaration.
                interface org.fuin.porelo.Example1
                type Row (id: int, state: (open, closed), child: ?(name: string))
                method Read(rows: []Row, labels: ?[string]string, flags: []?bool)
                    -> (value: object, number: float, tree: [string][](child: ?Row))
                error Failed(message: string)
                """;
        final VarlinkContract parsed = VarlinkContract.read(idl);
        assertThat(parsed.name()).as("the interface is read").isEqualTo("org.fuin.porelo.Example1");
        assertThat(parsed.methods())
                .as("a method in a comment cannot become a real method")
                .containsOnlyKeys("Read");
        assertThat(parsed.types()).as("named types are read").containsOnlyKeys("Row");
        assertThat(parsed.errors())
                .as("errors are part of the wire contract")
                .containsOnlyKeys("Failed");
        assertThat(parsed)
                .as("formatting and comments do not alter the parsed contract")
                .isEqualTo(
                        VarlinkContract.read(
                                idl.replaceAll("#[^\\n]*", "").replaceAll("\\s+", " ")));
    }

    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            value = {
                "stream Read() -> () | stream",
                "method Read() => () | =",
                "method Read(data: [int]string) -> () | int",
                "method Read(data: Missing) -> () | Missing",
                "method Read(data: string) -> (value: string | end",
                "method Read(data: string data: int) -> () | data",
                "method Read() -> () junk | junk",
                "method Read() -> (); | ;",
                "method Read() -> () method Read() -> () | Read",
                "type Row (id: string, id: int) | id",
                "type State (open, open) | open",
                "type string (foo: int) | string",
                "type Row string | string",
                "type Row MissingAlias type MissingAlias Row | MissingAlias",
                "method read() -> () | read",
                "method Read(open, closed) -> () | fields",
                "error Failed(open, closed) | fields",
                "type Row (id: ??string) | ?"
            })
    void refusesAnUnknownOrMalformedFormNamingIt(String declaration, String form) {
        assertThatThrownBy(
                        () ->
                                VarlinkContract.read(
                                        "interface org.fuin.porelo.Example1\n" + declaration))
                .as("no unfamiliar or malformed syntax may pass unread: %s", declaration)
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining(form);
    }
}
