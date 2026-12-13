/**
 * Feature locks: a part of the installation held against its removal by a shared {@code flock} on
 * its lock file under {@code /run/porelo-features}, with a record beside it saying who holds it and
 * why. The contract is {@code doc/feature-locks.md}.
 */
@NullMarked
package org.fuin.porelo.core.feature;

import org.jspecify.annotations.NullMarked;
