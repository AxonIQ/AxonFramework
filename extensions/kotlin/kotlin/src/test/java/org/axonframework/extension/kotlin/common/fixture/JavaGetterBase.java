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
 * A Java class with a public getter named like a property that Kotlin subclasses inherit from a generic interface,
 * without being related to it.
 */
public class JavaGetterBase {

    /**
     * Returns a value unrelated to the identifier of Kotlin subclasses.
     *
     * @return a value unrelated to the identifier of Kotlin subclasses
     */
    public String getId() {
        return "java";
    }
}
