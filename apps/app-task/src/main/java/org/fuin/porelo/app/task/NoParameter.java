package org.fuin.porelo.app.task;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Marks a component of a request record that is no parameter of its method: Porelo sets it, or the
 * record's reading derives it, and no caller names it in a call.
 *
 * <p>The comparison of the request records with the contract leaves such a component out; every
 * other component is a parameter.
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.RECORD_COMPONENT)
public @interface NoParameter {}
