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

package org.axonframework.extension.kotlin.common.fixture;

/**
 * A Java class with a public field typed as a type variable, for Kotlin subclasses that bind the type variable to a
 * value class.
 *
 * @param <T> the type of the identifier
 */
public class JavaGenericBase<T> {

    /**
     * The identifier, held boxed since its type is erased.
     */
    public final T id;

    /**
     * Constructs a base with the given {@code id}.
     *
     * @param id the identifier
     */
    public JavaGenericBase(T id) {
        this.id = id;
    }
}
