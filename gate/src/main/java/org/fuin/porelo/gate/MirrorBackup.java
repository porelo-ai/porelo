package org.fuin.porelo.gate;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandRunner;
import org.fuin.porelo.wire.Directories;

/** Backs up the mirror as a bundle, verifies one and restores one. */
final class MirrorBackup {

    private final MirrorAccess access;

    private final CommandRunner runner;

    private final Path mirror;

    private final MirrorRepository repository;

    MirrorBackup(MirrorAccess access, MirrorRepository repository) {
        this.access = access;
        this.runner = access.runner();
        this.mirror = access.mirror();
        this.repository = repository;
    }

    /** Writes a bundle holding everything in the mirror, including the pending pushes. */
    void backup(Path bundle) {
        try {
            Directories.create(bundle.toAbsolutePath().getParent());
        } catch (java.io.IOException ex) {
            throw new GateException("Cannot create " + bundle.getParent(), ex);
        }
        if (access.gitIn("for-each-ref").standardOutput().isBlank()) {
            // git refuses to bundle an empty repository, and an operator who asked for a backup
            // should be told that rather than shown a git error about a bad revision.
            throw new GateException("The mirror has no refs yet, so there is nothing to back up");
        }
        access.gitIn("bundle", "create", bundle.toString(), "--all");
    }

    /** Tells whether a bundle is intact. */
    boolean verifyBackup(Path bundle) {
        // git refuses to verify a bundle without a repository to verify it against - it has to
        // check whether the bundle's prerequisites are present. So this needs a git directory, and
        // restore() creates an empty one before calling it.
        if (!Files.isDirectory(mirror.resolve("objects"))) {
            throw new GateException(
                    "Cannot verify "
                            + bundle
                            + " without a repository: git needs one to check the bundle's prerequisites");
        }
        return runner.run(
                        Command.of(
                                List.of(
                                        "git",
                                        "--git-dir",
                                        mirror.toString(),
                                        "bundle",
                                        "verify",
                                        bundle.toString())))
                .successful();
    }

    /** Restores a mirror from a bundle. */
    void restore(Path bundle) {
        if (!Files.isRegularFile(bundle)) {
            throw new GateException("No bundle at " + bundle);
        }
        if (Files.isDirectory(mirror.resolve("objects"))) {
            throw new GateException(
                    "A mirror already exists at "
                            + mirror
                            + ". Move it aside first: restoring over it would discard whatever has been"
                            + " pushed since the backup");
        }
        // Made beside it, then moved in whole: a restore that fails or is cut off midway leaves no
        // mirror that holds nothing, which every later start would take as the project's.
        final Path sibling = repository.sibling();
        try {
            try {
                Directories.create(sibling);
            } catch (java.io.IOException ex) {
                throw new GateException("Cannot create " + sibling, ex);
            }
            new MirrorBackup(access.withMirror(sibling), repository.restoringAt(sibling))
                    .restoreHere(bundle);
            try {
                Files.move(sibling, mirror, java.nio.file.StandardCopyOption.ATOMIC_MOVE);
            } catch (java.io.IOException ex) {
                throw new GateException(
                        Files.isDirectory(mirror.resolve("objects"))
                                ? "A mirror appeared at "
                                        + mirror
                                        + " while the bundle was restored"
                                : "Cannot put the restored mirror in place at " + mirror,
                        ex);
            }
        } finally {
            if (Files.exists(sibling)) {
                repository.restoringAt(sibling).deleteMirror();
            }
        }
    }

    /** Restores the bundle where this gate points, which nothing serves from yet. */
    private void restoreHere(Path bundle) {
        // The empty repository has to exist before the bundle can be verified: git checks the
        // bundle's prerequisites against an object store, and refuses outright without one.
        access.git("init", "--bare", mirror.toString());
        if (!verifyBackup(bundle)) {
            throw new GateException(bundle + " is not a usable git bundle");
        }
        // Not 'clone --bare': that takes refs/heads/* and silently drops everything else, including
        // every pending push - which is exactly the work an operator restoring a backup is least
        // able to reconstruct. Fetching refs/*:refs/* takes all of it.
        access.gitIn("fetch", bundle.toString(), "refs/*:refs/*");
        // A task's branch in the bundle is no more a task's to see than one fetched.
        repository.dropApprovedBranches();
        restoreHead(bundle);
        repository.headOnABranch();
        access.gitIn("config", "http.receivepack", "true");
        access.gitIn("config", "receive.denyCurrentBranch", "ignore");
    }

    /** A restored default must name a branch tasks can actually start from. */
    private void restoreHead(Path bundle) {
        final Map<String, String> heads = new TreeMap<>();
        for (final String line :
                access.gitIn("bundle", "list-heads", bundle.toString())
                        .standardOutput()
                        .lines()
                        .toList()) {
            final int space = line.indexOf(' ');
            if (space > 0) {
                heads.put(line.substring(space + 1), line.substring(0, space));
            }
        }
        final String head = heads.get("HEAD");
        final List<String> branches =
                heads.entrySet().stream()
                        .filter(entry -> entry.getKey().startsWith("refs/heads/"))
                        .filter(entry -> !repository.taskBranch(entry.getKey()))
                        .filter(entry -> head == null || head.equals(entry.getValue()))
                        .map(Map.Entry::getKey)
                        .toList();
        if (branches.isEmpty() || (head == null && branches.size() != 1)) {
            return;
        }
        final String current = access.gitIn("symbolic-ref", "HEAD").standardOutput().strip();
        String ref = branches.getFirst();
        if (branches.contains(current)) {
            ref = current;
        } else if (branches.contains("refs/heads/main")) {
            ref = "refs/heads/main";
        }
        try {
            access.gitIn("check-ref-format", ref);
            access.gitIn("rev-parse", "--verify", "--quiet", ref + "^{commit}");
            access.gitIn("symbolic-ref", "HEAD", ref);
        } catch (GateException ex) {
            // An unusable default must not undo the restoration of the bundle's refs.
        }
    }
}
