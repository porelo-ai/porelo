package org.fuin.porelo.acceptance.suite;

import org.junit.platform.suite.api.ConfigurationParameter;
import org.junit.platform.suite.api.IncludeEngines;
import org.junit.platform.suite.api.SelectClasspathResource;
import org.junit.platform.suite.api.Suite;

/**
 * Runs the feature files.
 *
 * <p>A JUnit suite so that Maven reports each scenario as a test rather than as a script's standard
 * output - which is the other half of what this module was asked for: an overview of what is
 * tested, without anybody reading a log.
 *
 * <p>Cucumber runs them through {@link LongFeaturesFirst}, which begins with the long ones.
 *
 * <p>Steps come from the kit; this suite adds its fixture cleanup hooks and the steps of a task's
 * runs at a pull request.
 */
@Suite
@IncludeEngines(LongFeaturesFirst.ID)
@SelectClasspathResource("org/fuin/porelo/acceptance")
@ConfigurationParameter(key = "cucumber.glue", value = "org.fuin.porelo.acceptance")
public class AcceptanceIT {}
