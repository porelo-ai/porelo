package org.fuin.porelo.app.task;

import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.base.BadRequest;
import org.fuin.porelo.core.project.Parameters;
import org.fuin.porelo.gate.review.TaskParts;
import org.jspecify.annotations.Nullable;

/**
 * What a {@code Start} and a {@code CanStart} both ask, read alike: the task, its place and its
 * parts, so the check and the start name and refuse them the same way.
 */
public sealed interface StartAsks permits StartRequest, CanStartRequest {

    /**
     * Returns the task the call names.
     *
     * @return Its name, "" when the call named none or sent no string.
     */
    String named();

    /**
     * Returns the project the call names.
     *
     * @return Its name, "" when the call named none or sent no string.
     */
    String projectNamed();

    /**
     * Returns the repository the call names.
     *
     * @return Its key or full name, "" when the call named none or sent no string.
     */
    String repositoryNamed();

    /**
     * Returns the repositories a new checkout is made of.
     *
     * @return Them in the call's order, empty when the call sent none.
     */
    List<ChosenSource> chosenSources();

    /**
     * Returns where the new checkout is made.
     *
     * @return It, or {@code null} when the call sent none.
     */
    @Nullable NewCheckout newCheckout();

    /**
     * Returns whether the task reads every repository of its project.
     *
     * @return Whether the call sent {@code allRepositories} true.
     */
    boolean everyRepository();

    /**
     * Returns the parts the call names.
     *
     * @return Each member named or absent, with its choice of workspace.
     * @throws BadRequest Naming {@code role}, {@code reads} or {@code writeAs}, which the contract
     *     no longer has, or landed work a launch cannot read.
     */
    TaskParts.Asked parts();

    /**
     * Returns the landed work the task starts on.
     *
     * @return It, or {@code null} when the call named none.
     * @throws BadRequest Naming {@code fromLanded} for a task's name or a commit that is none.
     */
    @Nullable LandedBase fromLandedAsked();

    /**
     * Returns the open pull request the task goes on in.
     *
     * @return Its address, or {@code null} when the call named none.
     * @throws BadRequest Naming {@code goesOnIn} for an address that is no pull request's.
     */
    @Nullable String goesOnInAsked();

    /**
     * Returns the place the call names.
     *
     * @return It, or {@code null} when the call named none.
     * @throws BadRequest Naming {@code place} for one that sets none or several of its fields.
     */
    @Nullable StartPlace placeAsked();

    /**
     * Returns whether the call names credentials.
     *
     * @return Whether it sent a map of at least one.
     */
    boolean carriesCredentials();

    /**
     * Returns the clearance the call asks for.
     *
     * @return It, or {@code null} when it sent none.
     */
    @Nullable String clearanceAsked();

    /**
     * Returns the values the call hands in, as the project reads them.
     *
     * @return Each value with its origin; empty when the call names none.
     */
    Map<String, Parameters.Given> values();

    /**
     * Returns the branch the call names.
     *
     * @return It, or {@code null} when it sent none or an empty one.
     */
    @Nullable String branchAsked();
}
