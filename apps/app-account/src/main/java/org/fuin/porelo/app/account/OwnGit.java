package org.fuin.porelo.app.account;

import org.jspecify.annotations.Nullable;

/**
 * What the person's own git says of them, read where no repository adds to it.
 *
 * @param name Their name, or "".
 * @param email Their address, or "".
 * @param signingKey The public half of the ssh key it signs with, or {@code null} when it signs
 *     with none this can name.
 */
public record OwnGit(String name, String email, @Nullable String signingKey) {}
