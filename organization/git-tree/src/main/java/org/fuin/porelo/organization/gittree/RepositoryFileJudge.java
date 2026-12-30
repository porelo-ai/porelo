package org.fuin.porelo.organization.gittree;

import java.io.IOException;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.fuin.porelo.organization.OrganizationQuestions.SigningKey;
import org.fuin.porelo.organization.access.RepositoryVerdict;
import org.fuin.porelo.vault.CardException;
import org.fuin.porelo.vault.PersonCard;
import org.jspecify.annotations.Nullable;

/**
 * Judges repository settings by every change since this machine last took them, or only their
 * newest change on a first read. A signature names responsibility without reading the file's text.
 */
public final class RepositoryFileJudge {

    private RepositoryFileJudge() {}

    /**
     * Judges a file in a repository on this machine, read where it stands; closing leaves it.
     *
     * @param gitDirectory The repository's git directory, a mirror.
     * @param runner How git runs.
     * @param branch Its default branch.
     * @param path The file at the repository's top.
     * @param lastTaken The last change this machine took, or {@code null} for its first read.
     * @param keys The project's signing keys.
     * @return What may be taken, or the first refusal.
     * @throws IOException When the history cannot be read or judged.
     */
    public static RepositoryVerdict judgeStanding(
            final java.nio.file.Path gitDirectory,
            final org.fuin.porelo.core.process.CommandRunner runner,
            final String branch,
            final String path,
            final @Nullable String lastTaken,
            final List<SigningKey> keys)
            throws IOException {
        try (TreeRepository repository = TreeRepository.standing(gitDirectory, runner)) {
            return judge(repository, branch, path, lastTaken, keys);
        } catch (CardException ex) {
            throw new IOException(ex.getMessage(), ex);
        }
    }

    /**
     * Judges a file on the given branch without fetching or reading its content.
     *
     * @param repository The repository's mirror.
     * @param branch Its default branch.
     * @param path The file at the repository's top.
     * @param lastTaken The last change this machine took, or {@code null} for its first read.
     * @param keys The project's signing keys.
     * @return What may be taken, or the first refusal on the first-parent line, oldest first.
     * @throws IOException When a signature's allowed-signers file cannot be written.
     * @throws CardException When the repository's history cannot be read whole.
     */
    static RepositoryVerdict judge(
            final TreeRepository repository,
            final String branch,
            final String path,
            final @Nullable String lastTaken,
            final List<SigningKey> keys)
            throws IOException {
        final String tip = repository.tip(branch);
        if (lastTaken != null && !repository.hasAncestor(tip, lastTaken)) {
            return new RepositoryVerdict(RepositoryVerdict.REWRITTEN, null, "");
        }
        if (repository.object(tip, path).isEmpty()) {
            return new RepositoryVerdict(RepositoryVerdict.ABSENT, null, "");
        }
        final List<Map.Entry<String, String>> line = repository.lineAfter(tip, lastTaken);
        final Set<String> signedAnew = repository.signingAnew(tip, path);
        if (lastTaken == null) {
            for (final Map.Entry<String, String> step : line.reversed()) {
                if (touches(repository, step, path, signedAnew)) {
                    return signed(repository, step.getKey(), keys);
                }
            }
            return new RepositoryVerdict(RepositoryVerdict.ABSENT, null, "");
        }
        RepositoryVerdict verdict = new RepositoryVerdict(RepositoryVerdict.TAKEN, lastTaken, "");
        String accepted = lastTaken;
        final int joined = joinedAt(repository, line, lastTaken);
        for (int each = 0; each < line.size(); each++) {
            final Map.Entry<String, String> step = line.get(each);
            // Where the taken change joins the line through a later parent, the first parent may
            // hold an older file, which nothing on the line shows as a change.
            final boolean another =
                    each == joined && !sameFile(repository, step.getKey(), accepted, path);
            if (!another && !touches(repository, step, path, signedAnew)) {
                continue;
            }
            verdict = signed(repository, step.getKey(), keys);
            if (RepositoryVerdict.UNSIGNED.equals(verdict.state())) {
                // A person who may sign takes on the file as it stands with a signature anew: the
                // changes before it, unsigned ones among them, are what they read and vouched for.
                // Without this, one unsigned change after a take refused the file for good.
                final int vouched = vouchedAfter(repository, line, each, signedAnew, keys);
                if (vouched < 0) {
                    return verdict;
                }
                each = vouched;
                verdict =
                        new RepositoryVerdict(
                                RepositoryVerdict.TAKEN, line.get(vouched).getKey(), "");
            }
            accepted = line.get(each).getKey();
        }
        return verdict;
    }

    /** Whether two commits hold the same plain file; a link or a directory is never the same. */
    private static boolean sameFile(
            final TreeRepository repository,
            final String commit,
            final String accepted,
            final String path) {
        try {
            return repository.object(commit, path).equals(repository.object(accepted, path));
        } catch (CardException ex) {
            // Judged by its signature then, so a later signature anew can still settle it.
            return false;
        }
    }

    /**
     * The index of the first step of the line whose history holds the taken change, through any
     * parent; every later step holds it too.
     */
    private static int joinedAt(
            final TreeRepository repository,
            final List<Map.Entry<String, String>> line,
            final String lastTaken) {
        if (line.isEmpty() || line.getFirst().getValue().equals(lastTaken)) {
            return 0;
        }
        int without = 0;
        int with = line.size() - 1;
        while (without < with) {
            final int middle = (without + with) >>> 1;
            if (repository.hasAncestor(line.get(middle).getKey(), lastTaken)) {
                with = middle;
            } else {
                without = middle + 1;
            }
        }
        return with;
    }

    private static boolean touches(
            final TreeRepository repository,
            final Map.Entry<String, String> step,
            final String path,
            final Set<String> signedAnew) {
        return signedAnew.contains(step.getKey())
                || repository.changed(step.getKey(), step.getValue()).contains(path);
    }

    /**
     * The index of the first signature anew after {@code from} that a person who may sign made, or
     * {@code -1} when none did.
     */
    private static int vouchedAfter(
            final TreeRepository repository,
            final List<Map.Entry<String, String>> line,
            final int from,
            final Set<String> signedAnew,
            final List<SigningKey> keys)
            throws IOException {
        for (int later = from + 1; later < line.size(); later++) {
            final String commit = line.get(later).getKey();
            if (signedAnew.contains(commit)
                    && RepositoryVerdict.TAKEN.equals(signed(repository, commit, keys).state())) {
                return later;
            }
        }
        return -1;
    }

    private static RepositoryVerdict signed(
            final TreeRepository repository, final String commit, final List<SigningKey> keys)
            throws IOException {
        final String signer;
        try {
            signer = repository.signer(commit);
        } catch (CardException ex) {
            return new RepositoryVerdict(RepositoryVerdict.UNSIGNED, commit, "");
        }
        final LocalDate day = OffsetDateTime.parse(repository.dated(commit)).toLocalDate();
        final boolean allowed =
                keys.stream()
                        .anyMatch(
                                row ->
                                        ("admin".equals(row.role())
                                                        || "developer".equals(row.role()))
                                                && row.key().equals(signer)
                                                && row.revokedSince() == null
                                                && !day.isBefore(row.validFrom())
                                                && day.isBefore(row.validUntil()));
        return allowed
                ? new RepositoryVerdict(RepositoryVerdict.TAKEN, commit, "")
                : new RepositoryVerdict(
                        RepositoryVerdict.UNSIGNED, commit, PersonCard.fingerprint(signer));
    }
}
