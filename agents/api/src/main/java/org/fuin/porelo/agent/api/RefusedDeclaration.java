package org.fuin.porelo.agent.api;

import java.nio.file.Path;

/**
 * A declaration on disk that is refused because its address holds user information, by name and
 * file only.
 *
 * @param name The name it declares, {@code ""} when it declares none.
 * @param file The file.
 * @param packaged Whether a package installed it, rather than the person.
 */
public record RefusedDeclaration(String name, Path file, boolean packaged) {}
