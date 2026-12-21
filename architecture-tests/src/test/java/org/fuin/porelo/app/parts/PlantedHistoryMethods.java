package org.fuin.porelo.app.parts;

/**
 * A method class planted as one of a task's history that uses one of its reports; read only by
 * {@code FunctionClassesTest}.
 */
public final class PlantedHistoryMethods {

    private PlantedHistoryMethods() {}

    /**
     * Answers through the reports' class, which a history's class may not reach.
     *
     * @return What the reports' class answers.
     */
    public static String answer() {
        return PlantedReportsMethods.answer();
    }
}
