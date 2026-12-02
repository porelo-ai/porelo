package org.fuin.porelo.packagecheck;

import java.util.List;

/** Mirrors for tests; the checks read the real ones from the repository's lists. */
final class Lists {

    static final String AZURE = "http://azure.test/ubuntu/";
    static final String ARCHIVE = "http://archive.test/ubuntu/";
    static final String KERNEL = "http://kernel.test/ubuntu/";

    static final String DEBIAN = "http://first.test/debian/";
    static final String SECURITY = "http://first.test/debian-security/";

    static final Mirrors SAMPLE =
            new Mirrors(
                    List.of(AZURE, ARCHIVE, KERNEL),
                    List.of("http://first.test/debian/", "http://second.test/debian/"),
                    List.of(
                            "http://first.test/debian-security/",
                            "http://second.test/debian-security/"));

    private Lists() {
        throw new UnsupportedOperationException("Utility class");
    }
}
