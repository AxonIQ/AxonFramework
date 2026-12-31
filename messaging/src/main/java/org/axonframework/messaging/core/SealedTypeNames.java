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

package org.axonframework.messaging.core;

import org.axonframework.common.AxonConfigurationException;
import org.axonframework.common.ReflectionUtils;
import org.axonframework.common.annotation.Internal;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static java.util.Objects.requireNonNull;

/**
 * Resolves the names of the concrete subtypes of a sealed type, for the declarative handlers that take one.
 *
 * @author Mateusz Nowak
 * @since 5.5.0
 */
@Internal
public final class SealedTypeNames {

    private SealedTypeNames() {
        // Utility class
    }

    /**
     * Returns the concrete subtypes of the given {@code sealedType} by the name the given {@code messageTypeResolver}
     * resolves for each of them, in the permitted order.
     *
     * @param sealedType          the sealed type to resolve the names of
     * @param messageTypeResolver the resolver naming each subtype
     * @param <S>                 the sealed type
     * @return the concrete subtypes of the {@code sealedType} by their name
     * @throws NullPointerException            when any of the arguments is {@code null}
     * @throws IllegalArgumentException        when {@code sealedType} is not sealed, or permits a subtype that is
     *                                         neither sealed, final nor an enum
     * @throws MessageTypeNotResolvedException when the {@code messageTypeResolver} cannot name one of the subtypes
     * @throws AxonConfigurationException      when two subtypes resolve to the same name
     */
    public static <S> Map<QualifiedName, Class<? extends S>> subtypesByName(Class<S> sealedType,
                                                                            MessageTypeResolver messageTypeResolver) {
        requireNonNull(sealedType, "The sealed type cannot be null.");
        requireNonNull(messageTypeResolver, "The message type resolver cannot be null.");
        List<Class<? extends S>> subtypes = ReflectionUtils.collectConcreteSealedTypes(sealedType);
        if (subtypes.isEmpty()) {
            throw new IllegalArgumentException("The type [" + sealedType.getName() + "] is not a sealed type.");
        }
        Map<QualifiedName, Class<? extends S>> subtypesByName = new LinkedHashMap<>();
        for (Class<? extends S> subtype : subtypes) {
            QualifiedName name = messageTypeResolver.resolveOrThrow(subtype).qualifiedName();
            Class<?> clashing = subtypesByName.put(name, subtype);
            if (clashing != null) {
                throw new AxonConfigurationException(
                        "The subtypes [" + clashing.getName() + "] and [" + subtype.getName() + "] of the sealed type ["
                                + sealedType.getName() + "] both resolve to the name [" + name.fullName() + "]."
                                + " Give each type a distinct name, for example in its annotation."
                );
            }
        }
        return subtypesByName;
    }
}
