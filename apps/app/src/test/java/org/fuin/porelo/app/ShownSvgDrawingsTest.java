package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamReader;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The SVGs people make for charts, icons and diagrams keep every element and attribute when
 * cleaned: measured on this repository's own drawings, made by hand and by agents.
 */
@Tag("documents")
class ShownSvgDrawingsTest {

    /** Every element with its attributes, namespace declarations left out, in document order. */
    private static List<String> tree(final byte[] svg) throws Exception {
        final XMLInputFactory factory = XMLInputFactory.newDefaultFactory();
        factory.setProperty(XMLInputFactory.SUPPORT_DTD, false);
        final XMLStreamReader reader = factory.createXMLStreamReader(new ByteArrayInputStream(svg));
        final List<String> tree = new ArrayList<>();
        while (reader.hasNext()) {
            if (reader.next() == XMLStreamConstants.START_ELEMENT) {
                final StringBuilder element = new StringBuilder(reader.getLocalName());
                for (int index = 0; index < reader.getAttributeCount(); index++) {
                    element.append(' ')
                            .append(reader.getAttributeName(index))
                            .append('=')
                            .append(reader.getAttributeValue(index));
                }
                tree.add(element.toString());
            }
        }
        reader.close();
        return tree;
    }

    @Test
    void everyDrawingOfTheDocumentsKeepsItsElementsAndAttributes() throws Exception {
        final List<Path> drawings;
        try (Stream<Path> files = Files.list(Path.of("../../doc/images"))) {
            drawings = files.filter(file -> file.toString().endsWith(".svg")).sorted().toList();
        }
        assertThat(drawings).as("the drawings measured").hasSizeGreaterThanOrEqualTo(8);
        for (final Path drawing : drawings) {
            final byte[] bytes = Files.readAllBytes(drawing);
            final ShownSvg.Outcome outcome = ShownSvg.clean(bytes, bytes.length * 8L);
            assertThat(outcome).as("%s cleaned", drawing).isInstanceOf(ShownSvg.Cleaned.class);
            final ShownSvg.Cleaned cleaned = (ShownSvg.Cleaned) outcome;
            assertThat(tree(cleaned.bytes()))
                    .as("%s keeps every element and attribute", drawing)
                    .isEqualTo(tree(bytes));
            assertThat(cleaned.width()).as("%s has its width", drawing).isNotNull();
            assertThat(ShownSvg.isClean(cleaned.bytes(), cleaned.read()))
                    .as("%s as the store takes it", drawing)
                    .isTrue();
        }
    }
}
