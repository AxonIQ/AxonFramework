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

package org.axonframework.eventsourcing.eventstore.fixture;

import org.axonframework.eventsourcing.annotation.EventTag;

/**
 * Provides events of a type that is not accessible outside of this package, to validate that their tags can be resolved
 * from another package.
 */
public final class NonPublicEvents {

    private NonPublicEvents() {
        // Utility class
    }

    /**
     * Returns an event of a package-private type with a tagged field named {@code id} and a public getter of it.
     *
     * @return an event of a package-private type with a tagged field and a public getter
     */
    public static Object withTaggedFieldAndPublicGetter() {
        return new PackagePrivateEvent();
    }

    static class PackagePrivateEvent {

        @EventTag
        private final String id = "fieldValue";

        public String getId() {
            return "getterValue";
        }
    }
}
