package org.fuin.porelo.ecosystem.api;

import java.util.List;
import org.fuin.porelo.contracts.adapter.ecosystem.AddressOrigin;
import org.fuin.porelo.contracts.adapter.ecosystem.DetectAnswer;
import org.fuin.porelo.contracts.adapter.ecosystem.FindingPart;
import org.fuin.porelo.contracts.adapter.ecosystem.OfferKind;
import org.fuin.porelo.contracts.adapter.ecosystem.OfferedCredentialsAnswer;
import org.fuin.porelo.contracts.adapter.ecosystem.ResolveAnswer;
import org.fuin.porelo.contracts.adapter.ecosystem.SettingsOrigin;

/**
 * Turns the records a plugin works with into the contract's and back. Read from the contract, a
 * record is checked by its own constructor, so what one side may not say the other never takes.
 */
final class EcosystemMapper {

    private EcosystemMapper() {
        throw new UnsupportedOperationException("Utility class");
    }

    static DetectAnswer answer(final Detection own) {
        return new DetectAnswer(
                wireFindings(own.findings()),
                own.unplaced().stream().map(EcosystemMapper::wire).toList(),
                new org.fuin.porelo.contracts.adapter.ecosystem.ProjectKind(
                        own.kind().key(), own.kind().name()),
                wireTools(own.tools()));
    }

    static Detection detection(final DetectAnswer wire) {
        return new Detection(
                new ProjectKind(wire.kind().key(), wire.kind().name()),
                findings(wire.findings()),
                tools(wire.tools()),
                wire.unplaced().stream().map(EcosystemMapper::own).toList());
    }

    static ResolveAnswer answer(final Resolution own) {
        return new ResolveAnswer(wireFindings(own.findings()), wireTools(own.tools()));
    }

    static Resolution resolution(final ResolveAnswer wire) {
        return new Resolution(findings(wire.findings()), tools(wire.tools()));
    }

    static OfferedCredentialsAnswer answer(final Offers own) {
        return new OfferedCredentialsAnswer(
                own.offers().stream().map(EcosystemMapper::wire).toList(),
                own.notOffered().stream().map(EcosystemMapper::wire).toList());
    }

    static Offers offers(final OfferedCredentialsAnswer wire) {
        return new Offers(
                wire.offers().stream().map(EcosystemMapper::own).toList(),
                wire.notOffered().stream().map(EcosystemMapper::own).toList());
    }

    static List<org.fuin.porelo.contracts.adapter.ecosystem.Finding> wireFindings(
            final List<Finding> own) {
        return own.stream().map(EcosystemMapper::wire).toList();
    }

    static List<Finding> findings(
            final List<org.fuin.porelo.contracts.adapter.ecosystem.Finding> wire) {
        return wire.stream().map(EcosystemMapper::own).toList();
    }

    static List<org.fuin.porelo.contracts.adapter.ecosystem.Tool> wireTools(final List<Tool> own) {
        return own.stream().map(EcosystemMapper::wire).toList();
    }

    static List<Tool> tools(final List<org.fuin.porelo.contracts.adapter.ecosystem.Tool> wire) {
        return wire.stream().map(EcosystemMapper::own).toList();
    }

    static org.fuin.porelo.contracts.adapter.ecosystem.Tool wire(final Tool own) {
        return new org.fuin.porelo.contracts.adapter.ecosystem.Tool(
                own.key(),
                own.name(),
                own.version(),
                own.failure(),
                own.asks().stream()
                        .map(
                                each ->
                                        new org.fuin.porelo.contracts.adapter.ecosystem.ToolAsk(
                                                each.value(),
                                                each.file(),
                                                each.line(),
                                                wire(each.origin())))
                        .toList(),
                own.findings());
    }

    static Tool own(final org.fuin.porelo.contracts.adapter.ecosystem.Tool wire) {
        return new Tool(
                wire.key(),
                wire.name(),
                wire.version(),
                wire.failure(),
                wire.asks().stream()
                        .map(
                                each ->
                                        new ToolAsk(
                                                each.value(),
                                                each.file(),
                                                line(each.line()),
                                                own(each.origin())))
                        .toList(),
                wire.findings());
    }

    private static org.fuin.porelo.contracts.adapter.ecosystem.Origin wire(
            final Finding.Origin own) {
        return org.fuin.porelo.contracts.adapter.ecosystem.Origin.valueOf(own.name());
    }

    private static Finding.Origin own(
            final org.fuin.porelo.contracts.adapter.ecosystem.Origin wire) {
        return Finding.Origin.valueOf(wire.name());
    }

    static org.fuin.porelo.contracts.adapter.ecosystem.Finding wire(final Finding own) {
        return new org.fuin.porelo.contracts.adapter.ecosystem.Finding(
                FindingPart.valueOf(own.part().name()),
                own.key(),
                own.value(),
                own.file(),
                own.line(),
                wire(own.origin()),
                own.unknown(),
                own.note());
    }

    static Finding own(final org.fuin.porelo.contracts.adapter.ecosystem.Finding wire) {
        return new Finding(
                Finding.Part.valueOf(wire.part().name()),
                wire.key(),
                wire.value(),
                wire.file(),
                line(wire.line()),
                own(wire.origin()),
                wire.unknown(),
                wire.note());
    }

    static org.fuin.porelo.contracts.adapter.ecosystem.Unplaced wire(final Unplaced own) {
        return new org.fuin.porelo.contracts.adapter.ecosystem.Unplaced(
                own.file(), own.line(), own.note(), own.failure());
    }

    static Unplaced own(final org.fuin.porelo.contracts.adapter.ecosystem.Unplaced wire) {
        return new Unplaced(wire.file(), line(wire.line()), wire.note(), wire.failure());
    }

    static org.fuin.porelo.contracts.adapter.ecosystem.Offer wire(final Offer own) {
        return new org.fuin.porelo.contracts.adapter.ecosystem.Offer(
                own.id(),
                own.address(),
                AddressOrigin.valueOf(own.addressFrom().name()),
                OfferKind.valueOf(own.kind().name()),
                own.login(),
                own.header(),
                own.file(),
                own.line(),
                SettingsOrigin.valueOf(own.origin().name()),
                own.typed());
    }

    static Offer own(final org.fuin.porelo.contracts.adapter.ecosystem.Offer wire) {
        return new Offer(
                wire.id(),
                wire.address(),
                Offer.Named.valueOf(wire.addressFrom().name()),
                Offer.Kind.valueOf(wire.kind().name()),
                wire.login(),
                wire.header(),
                wire.file(),
                line(wire.line()),
                Offer.Origin.valueOf(wire.origin().name()),
                wire.typed());
    }

    static org.fuin.porelo.contracts.adapter.ecosystem.NotOffered wire(final NotOffered own) {
        return new org.fuin.porelo.contracts.adapter.ecosystem.NotOffered(
                own.id(),
                own.reason(),
                own.file(),
                own.line(),
                SettingsOrigin.valueOf(own.origin().name()));
    }

    static NotOffered own(final org.fuin.porelo.contracts.adapter.ecosystem.NotOffered wire) {
        return new NotOffered(
                wire.id(),
                wire.reason(),
                wire.file(),
                line(wire.line()),
                Offer.Origin.valueOf(wire.origin().name()));
    }

    static org.fuin.porelo.contracts.adapter.ecosystem.File wire(final File own) {
        return new org.fuin.porelo.contracts.adapter.ecosystem.File(
                own.path(), own.content(), own.ownerOnly());
    }

    static File own(final org.fuin.porelo.contracts.adapter.ecosystem.File wire) {
        return new File(wire.path(), wire.content(), wire.ownerOnly());
    }

    static org.fuin.porelo.contracts.adapter.ecosystem.Repository wire(final Repository own) {
        return new org.fuin.porelo.contracts.adapter.ecosystem.Repository(own.name(), own.url());
    }

    static Repository own(final org.fuin.porelo.contracts.adapter.ecosystem.Repository wire) {
        return new Repository(wire.name(), wire.url());
    }

    /** A line beyond an int is refused, never cut to another line. */
    private static int line(final long line) {
        if (line < Integer.MIN_VALUE || line > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("no int line");
        }
        return (int) line;
    }
}
