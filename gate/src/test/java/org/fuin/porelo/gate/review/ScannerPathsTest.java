package org.fuin.porelo.gate.review;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import org.junit.jupiter.api.Test;

class ScannerPathsTest {
    @Test
    void mappingNeverOpensAReportSelectedFile() {
        final var importer =
                new com.tngtech.archunit.core.importer.ClassFileImporter()
                        .importClasses(ScannerPaths.class, ScannerImportJournal.class);
        assertThat(importer.get(ScannerImportJournal.class).getAccessesFromSelf())
                .anyMatch(
                        access ->
                                access.getTargetOwner().isEquivalentTo(java.nio.file.Files.class));
        assertThat(importer.get(ScannerPaths.class).getAccessesFromSelf())
                .noneMatch(
                        access ->
                                access.getTargetOwner().isEquivalentTo(java.nio.file.Files.class)
                                        || access.getTargetOwner()
                                                .isEquivalentTo(java.nio.channels.FileChannel.class)
                                        || access.getTargetOwner()
                                                .isEquivalentTo(java.io.FileInputStream.class));
    }

    @Test
    void onlyTheVerifiedRootMapsAbsolutePaths() {
        final Path root = Path.of("/verified/repository");
        assertThat(ScannerPaths.relative("file:///verified/repository/src/A.java", root))
                .contains("src/A.java");
        assertThat(ScannerPaths.relative("/verified/repository/src/A.java", root))
                .contains("src/A.java");
        assertThat(ScannerPaths.relative("/verified/repository-other/A.java", root)).isEmpty();
    }

    @Test
    void uriAndTraversalVariantsCannotEscapeTheRoot() {
        for (final String path :
                new String[] {
                    "../A",
                    "%2e%2e/A",
                    "a%2Fb",
                    "a%5Cb",
                    "a\\b",
                    "file://host/a",
                    "https://host/a",
                    "a?x",
                    "a#x",
                    "%FF",
                    "C:/a",
                    "//host/a"
                }) {
            assertThat(ScannerPaths.relative(path, Path.of("/verified/repository")))
                    .as("%s", path)
                    .isEmpty();
        }
    }
}
