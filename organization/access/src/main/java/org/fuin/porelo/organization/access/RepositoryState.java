package org.fuin.porelo.organization.access;

/** What a repository holds, for the founding of an organization or a project's. */
public enum RepositoryState {
    /** It is there and holds nothing: a founding can fill it. */
    EMPTY,
    /** It holds something. */
    HOLDS,
    /** It is not there, or may not be seen. */
    NOT_THERE
}
