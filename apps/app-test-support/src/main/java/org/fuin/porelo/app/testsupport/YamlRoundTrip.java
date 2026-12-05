package org.fuin.porelo.app.testsupport;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.StringReader;
import java.io.StringWriter;
import java.util.ArrayList;
import java.util.List;
import org.fuin.porelo.app.organization.TolerantComposer;
import org.yaml.snakeyaml.DumperOptions;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.comments.CommentType;
import org.yaml.snakeyaml.events.CommentEvent;
import org.yaml.snakeyaml.events.Event;
import org.yaml.snakeyaml.nodes.Node;

/**
 * Asserts that a YAML text survives the tolerant composer and a serialization: its values alike,
 * and every whole-line and inline comment in order.
 */
public final class YamlRoundTrip {

    private YamlRoundTrip() {}

    /**
     * Composes the text, serializes it again and asserts that nothing was lost.
     *
     * @param text A YAML document.
     */
    public static void assertKept(final String text) {
        final Node node = TolerantComposer.compose(text);
        if (node == null) {
            throw new AssertionError("the composer made no document of the text");
        }
        final DumperOptions output = new DumperOptions();
        output.setProcessComments(true);
        final StringWriter written = new StringWriter();
        new Yaml(output).serialize(node, written);
        assertThat(new Yaml().<Object>load(written.toString()))
                .as("serialization preserves YAML values")
                .isEqualTo(new Yaml().load(text));
        assertThat(comments(written.toString()))
                .as("every whole-line and inline comment survives in order")
                .containsExactlyElementsOf(comments(text));
    }

    private static List<String> comments(final String text) {
        final LoaderOptions options = new LoaderOptions();
        options.setProcessComments(true);
        final List<String> comments = new ArrayList<>();
        for (Event event : new Yaml(options).parse(new StringReader(text))) {
            if (event instanceof CommentEvent comment
                    && comment.getCommentType() != CommentType.BLANK_LINE) {
                comments.add(comment.getValue());
            }
        }
        return comments;
    }
}
