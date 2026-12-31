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

package org.axonframework.common;

import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.Serializable;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Test class validating {@link TypeReflectionUtils}.
 *
 * @author Mateusz Nowak
 */
class TypeReflectionUtilsTest {

    @Nested
    class MayNarrowErasure {

        @ParameterizedTest
        @ValueSource(strings = {
                "plain", "raw", "unbounded", "unboundedOnABoundedType", "declaredBound", "methodVariable",
                "methodVariableWithUnboundedArgument"
        })
        void isFalseWhenEverySubtypeFits(String methodName) {
            assertThat(mayNarrow(methodName)).isFalse();
        }

        @ParameterizedTest
        @ValueSource(strings = {
                "argument", "narrowerBound", "lowerBound", "genericBound", "classVariable",
                "methodVariableWithArgument", "methodVariableWithSeveralBounds"
        })
        void isTrueWhenASubtypeMayNotFit(String methodName) {
            assertThat(mayNarrow(methodName)).isTrue();
        }

        @Test
        void rejectsMissingArguments() {
            Method method = Parameters.class.getDeclaredMethods()[0];

            assertThatThrownBy(() -> TypeReflectionUtils.mayNarrowErasure(null, String.class))
                    .isInstanceOf(NullPointerException.class)
                    .hasMessageContaining("executable");
            assertThatThrownBy(() -> TypeReflectionUtils.mayNarrowErasure(method, null))
                    .isInstanceOf(NullPointerException.class)
                    .hasMessageContaining("parameter type");
        }

        private static boolean mayNarrow(String methodName) {
            Method method = Arrays.stream(Parameters.class.getDeclaredMethods())
                                  .filter(candidate -> candidate.getName().equals(methodName))
                                  .findFirst()
                                  .orElseThrow();
            return TypeReflectionUtils.mayNarrowErasure(method, method.getGenericParameterTypes()[0]);
        }
    }

    interface Bounded<T extends Number> {

    }

    interface GenericallyBounded<T extends Comparable<String>> {

    }

    @SuppressWarnings({"unused", "rawtypes"})
    abstract static class Parameters<C extends List<?>> {

        abstract void plain(String parameter);

        abstract void raw(List parameter);

        abstract void unbounded(List<?> parameter);

        abstract void unboundedOnABoundedType(Bounded<?> parameter);

        abstract void declaredBound(Bounded<? extends Number> parameter);

        abstract <E extends Number> void methodVariable(E parameter);

        abstract <E extends List<?>> void methodVariableWithUnboundedArgument(E parameter);

        abstract void argument(List<String> parameter);

        abstract void narrowerBound(Bounded<? extends Integer> parameter);

        abstract void lowerBound(List<? super Integer> parameter);

        abstract void genericBound(GenericallyBounded<? extends Comparable<String>> parameter);

        abstract void classVariable(C parameter);

        abstract <E extends List<String>> void methodVariableWithArgument(E parameter);

        abstract <E extends Number & Serializable> void methodVariableWithSeveralBounds(E parameter);
    }
}
