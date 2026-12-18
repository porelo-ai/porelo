package org.fuin.porelo.app.task;

import org.jspecify.annotations.Nullable;

/**
 * Where a start makes a checkout.
 *
 * @param folder An existing folder, or {@code null} for the account's place for checkouts.
 * @param name The checkout's directory in it, which names its repository too.
 */
public record NewCheckout(@Nullable String folder, String name) {}
