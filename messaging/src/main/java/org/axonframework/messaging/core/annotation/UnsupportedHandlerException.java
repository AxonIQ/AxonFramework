/*
 * Copyright (c) 2010-2026. Axon Framework
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *    http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.axonframework.messaging.core.annotation;

import org.axonframework.common.AxonConfigurationException;
import org.jspecify.annotations.Nullable;

import java.lang.reflect.Executable;
import java.lang.reflect.Member;
import java.lang.reflect.Parameter;

/**
 * Thrown when an {@link MessageHandler} annotated method was found that does not conform to the rules that apply to
 * those methods.
 *
 * @author Allard Buijze
 * @since 2.0.0
 */
public class UnsupportedHandlerException extends AxonConfigurationException {

    private final Member violatingMethod;

    /**
     * Initialize the exception with a {@code message} and the {@code violatingMethod}.
     *
     * @param message         a descriptive message of the violation
     * @param violatingMethod the method that violates the rules of annotated Event Handlers
     */
    public UnsupportedHandlerException(String message, Member violatingMethod) {
        super(message);
        this.violatingMethod = violatingMethod;
    }

    /**
     * Initialize the exception for a parameter of the {@code handler} that cannot be resolved. The message names the
     * parameter if the class that declares the {@code handler} was compiled with the {@code -parameters} flag of
     * {@code javac}. Otherwise, it gives the position of the parameter as an ordinal, like "the 2nd parameter".
     *
     * @param handler        the handler method or constructor that declares the parameter
     * @param parameterIndex the zero-based index of the parameter that cannot be resolved
     * @param reason         why the parameter cannot be resolved, appended to the message, or {@code null}
     */
    public UnsupportedHandlerException(Executable handler, int parameterIndex, @Nullable String reason) {
        this("Unable to resolve " + describeParameter(handler.getParameters()[parameterIndex], parameterIndex)
                     + " in handler " + handler.toGenericString() + "."
                     + (reason == null ? "" : " " + reason),
             handler);
    }

    private static String describeParameter(Parameter parameter, int parameterIndex) {
        String type = parameter.getType().getSimpleName();
        return parameter.isNamePresent()
                ? "parameter " + parameter.getName() + " (" + type + ")"
                : "the " + ordinal(parameterIndex + 1) + " parameter (" + type + ")";
    }

    /**
     * Returns the English ordinal of the given {@code number}, like {@code 1st}, {@code 2nd} or {@code 11th}.
     *
     * @param number the positive number to write as an ordinal
     * @return the English ordinal of the given {@code number}
     */
    static String ordinal(int number) {
        int lastTwoDigits = number % 100;
        if (lastTwoDigits >= 11 && lastTwoDigits <= 13) {
            return number + "th";
        }
        return switch (number % 10) {
            case 1 -> number + "st";
            case 2 -> number + "nd";
            case 3 -> number + "rd";
            default -> number + "th";
        };
    }

    /**
     * A reference to the method that violated the event handler rules.
     *
     * @return the method that violated the event handler rules
     */
    public Member getViolatingMethod() {
        return violatingMethod;
    }
}
