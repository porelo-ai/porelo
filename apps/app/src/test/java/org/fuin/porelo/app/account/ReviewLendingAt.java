package org.fuin.porelo.app.account;

import java.nio.file.Path;
import org.fuin.porelo.build.api.Lending;
import org.fuin.porelo.core.feature.FeatureLocks;
import org.fuin.porelo.wire.RootOwnedFile;

/** The review check on a test's own files, for tests of other packages: the seam stays sealed. */
public final class ReviewLendingAt {

    private ReviewLendingAt() {}

    /** Returns the check on these files. */
    public static Lending files(
            final Path forgeConf,
            final FeatureLocks locks,
            final RootOwnedFile.Attributes attributes) {
        return HostForgeReviewLending.forReview(forgeConf, locks, attributes);
    }
}
