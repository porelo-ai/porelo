package org.fuin.porelo.core.project;

import org.jspecify.annotations.Nullable;

/**
 * The issue tracker a project names under {@code issues}: the adapter instance a task's order is
 * read from at its start, and the tracker's container the issues live in.
 *
 * @param adapter The adapter's name, as its describe gives it.
 * @param address The instance's address: scheme, host and port, ending in {@code /}.
 * @param credential The id of the credential that reads the issues, where a person settled the
 *     choice; {@code null} lets the need choose it. It stays on the host and never enters a task.
 * @param scope The tracker's container of issues: a repository's or a project's address, or a
 *     project key. The project file's check holds it to one line of at most 256 characters; it is
 *     kept for the calls that name a scope (a board, a listing, a new issue) and is not passed to
 *     reading one issue, which its reference names alone. Porelo never parses it.
 */
public record IssuesInstance(
        String adapter, String address, @Nullable String credential, String scope) {}
