package org.fuin.porelo.agent.support;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AccessDeniedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.fuin.porelo.agent.support.ConfigJsonFile.State;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** Tests for {@link ConfigJsonFile}, with the cases the adapters' findings held. */
class ConfigJsonFileTest {

    @TempDir Path directory;

    private Path file(final String content) throws IOException {
        return Files.writeString(directory.resolve("settings.json"), content);
    }

    @Test
    void anObjectIsReadWithItsValues() throws IOException {
        final ConfigJsonFile read = ConfigJsonFile.read(file("{\"a\":\"b\",\"n\":1}"));

        assertThat(read.state()).isEqualTo(State.OBJECT);
        assertThat(read.get("a")).isEqualTo("b");
        assertThat(read.get("missing")).isNull();
        assertThat(read.path()).isEqualTo(directory.resolve("settings.json"));
    }

    @Test
    void noFileIsAbsent() {
        final ConfigJsonFile read = ConfigJsonFile.read(directory.resolve("missing.json"));

        assertThat(read.state()).isEqualTo(State.ABSENT);
        assertThat(read.root()).isEmpty();
    }

    @Test
    void aBrokenFileIsBroken() throws IOException {

        // Prevents a file the agent itself fails on from reading as signed out.
        final ConfigJsonFile read = ConfigJsonFile.read(file("{nope"));

        assertThat(read.state()).isEqualTo(State.BROKEN);
        assertThat(read.root()).isEmpty();
    }

    @Test
    void aFileThatHoldsNoObjectIsBroken() throws IOException {

        // Prevents a list reading as nothing there, when the agent refuses it.
        assertThat(ConfigJsonFile.read(file("[]")).state()).isEqualTo(State.BROKEN);
        assertThat(ConfigJsonFile.read(file("\"text\"")).state()).isEqualTo(State.BROKEN);
        assertThat(ConfigJsonFile.read(file("")).state()).isEqualTo(State.BROKEN);
    }

    @Test
    void aFileTheReaderRefusesIsUnreadable() throws IOException {

        // Prevents a sign-in that may be there being passed over. The refusal comes from the
        // reader, so root, which reads through any mode, meets it too.
        final Path file = file("{\"a\":\"b\"}");
        final ConfigJsonFile read =
                ConfigJsonFile.read(
                        path -> {
                            throw new AccessDeniedException(path.toString());
                        },
                        file);

        assertThat(read.state()).isEqualTo(State.UNREADABLE);
        assertThat(read.root()).isEmpty();
    }

    @Test
    void aDirectoryIsUnreadable() throws IOException {

        // Prevents a sign-in that may be there being passed over when the name is no file.
        final Path inner = Files.createDirectory(directory.resolve("settings.json"));

        assertThat(ConfigJsonFile.read(inner).state()).isEqualTo(State.UNREADABLE);
    }

    @Test
    void aByteOrderMarkDoesNotHideTheObject() throws IOException {

        // Prevents a file the agent reads, since it strips the mark, reading here as broken.
        final ConfigJsonFile read = ConfigJsonFile.read(file("﻿{\"a\":\"b\"}"));

        assertThat(read.state()).isEqualTo(State.OBJECT);
        assertThat(read.get("a")).isEqualTo("b");
    }

    @Test
    void theFollowingReaderFollowsALinkAsTheAgentDoes() throws IOException {
        final Path other = Files.writeString(directory.resolve("other.json"), "{\"a\":\"b\"}");
        final Path link = Files.createSymbolicLink(directory.resolve("settings.json"), other);

        assertThat(ConfigJsonFile.read(link).state()).isEqualTo(State.OBJECT);
    }

    @Test
    void theBoundedReaderReadsAFileWithinItsLimit() throws IOException {
        final String content = "{\"a\":\"b\"}";
        final Path file = file(content);

        final ConfigJsonFile read =
                ConfigJsonFile.read(
                        ConfigJsonFile.Reader.bounded(
                                content.getBytes(StandardCharsets.UTF_8).length),
                        file);

        assertThat(read.state()).isEqualTo(State.OBJECT);
    }

    @Test
    void theBoundedReaderFindsNothingWhereNoFileIs() {
        assertThat(
                        ConfigJsonFile.read(
                                        ConfigJsonFile.Reader.bounded(100),
                                        directory.resolve("missing.json"))
                                .state())
                .isEqualTo(State.ABSENT);
    }

    @Test
    void theBoundedReaderCannotReadALink() throws IOException {

        // Prevents a link from making the finder read a file elsewhere that the extractor never
        // takes.
        final Path other = Files.writeString(directory.resolve("other.json"), "{\"a\":\"b\"}");
        final Path link = Files.createSymbolicLink(directory.resolve("settings.json"), other);

        assertThat(ConfigJsonFile.read(ConfigJsonFile.Reader.bounded(100), link).state())
                .isEqualTo(State.UNREADABLE);
    }

    @Test
    void theBoundedReaderCannotReadAnOversizedFile() throws IOException {
        final Path file = file("{\"a\":\"" + "x".repeat(200) + "\"}");

        assertThat(ConfigJsonFile.read(ConfigJsonFile.Reader.bounded(100), file).state())
                .isEqualTo(State.UNREADABLE);
    }

    @Test
    void onlyAFileHoldingAnObjectHasValues() {
        assertThatThrownBy(
                        () ->
                                new ConfigJsonFile(
                                        directory, State.BROKEN, Map.of("a", "secret-marker")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageNotContaining("secret-marker");
    }

    @Test
    @Timeout(value = 20, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void theFollowingReaderRefusesAFifoWithoutWaitingForAWriter() throws Exception {

        // Prevents a named pipe in the agent's directory from holding the finder forever.
        final Path fifo = Fifos.make(directory.resolve("settings.json"));

        assertThat(ConfigJsonFile.read(fifo).state()).isEqualTo(State.UNREADABLE);
    }

    @Test
    @Timeout(value = 20, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void theFollowingReaderRefusesALinkToAFifo() throws Exception {
        final Path fifo = Fifos.make(directory.resolve("pipe"));
        final Path link = Files.createSymbolicLink(directory.resolve("settings.json"), fifo);

        assertThat(ConfigJsonFile.read(link).state()).isEqualTo(State.UNREADABLE);
    }

    @Test
    void theFollowingReaderRefusesAFileOverOneMebibyte() throws IOException {

        // Prevents a huge file from being read whole into memory.
        final Path file = file("{\"a\":\"" + "x".repeat(1024 * 1024) + "\"}");

        assertThat(ConfigJsonFile.read(file).state()).isEqualTo(State.UNREADABLE);
    }

    @Test
    void theValuesCannotBeChangedThroughTheRecord() throws IOException {
        final ConfigJsonFile read = ConfigJsonFile.read(file("{\"a\":\"b\"}"));

        assertThatThrownBy(() -> read.root().clear())
                .isInstanceOf(UnsupportedOperationException.class);
        assertThat(read.get("a")).isEqualTo("b");
    }

    @AfterEach
    void releaseAWaitingReader() throws IOException {
        Fifos.release(directory.resolve("settings.json"));
        Fifos.release(directory.resolve("pipe"));
    }
}
