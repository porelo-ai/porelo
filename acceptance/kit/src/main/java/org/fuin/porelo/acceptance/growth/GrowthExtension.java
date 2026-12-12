package org.fuin.porelo.acceptance.growth;

import java.nio.file.Path;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.junit.jupiter.api.extension.ParameterContext;
import org.junit.jupiter.api.extension.ParameterResolver;

/**
 * Gives a test a {@link Growth} named after it, whose recordings and table go to {@code
 * target/growth}, or to the directory the system property {@code porelo.growth.dir} names.
 *
 * <pre>{@code
 * @ExtendWith(GrowthExtension.class)
 * class ListGrowthTest {
 *     @Test
 *     void aListCostsInProportionToItsItems(Growth growth) throws Exception {
 *         growth.unit("item").sizes(1000, 2000, 4000).check(size -> list(size)::read);
 *     }
 * }
 * }</pre>
 */
public final class GrowthExtension implements ParameterResolver {

    /** The system property that names where recordings are kept. */
    public static final String DIRECTORY = "porelo.growth.dir";

    @Override
    public boolean supportsParameter(
            final ParameterContext parameter, final ExtensionContext context) {
        return parameter.getParameter().getType() == Growth.class;
    }

    @Override
    public Object resolveParameter(
            final ParameterContext parameter, final ExtensionContext context) {
        final String name =
                context.getRequiredTestClass().getSimpleName()
                        + "."
                        + context.getRequiredTestMethod().getName();
        final String directory = System.getProperty(DIRECTORY);
        return new Growth(
                name,
                directory == null || directory.isBlank()
                        ? Path.of("target", "growth")
                        : Path.of(directory),
                System.out);
    }
}
