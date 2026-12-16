package org.fuin.porelo.core.project;

import org.yaml.snakeyaml.Yaml;

/** A project record that parses YAML itself: CoreLayersTest must refuse it. */
public final class PlantedYamlUse {

    private PlantedYamlUse() {}

    /**
     * Names the YAML parser.
     *
     * @return The parser's class.
     */
    public static Class<?> parser() {
        return Yaml.class;
    }
}
