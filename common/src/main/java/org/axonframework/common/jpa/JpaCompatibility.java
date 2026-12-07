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

package org.axonframework.common.jpa;

import jakarta.persistence.EntityManager;
import jakarta.persistence.Query;
import org.axonframework.common.annotation.Internal;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.Objects;

/**
 * Bridges the binary differences between Jakarta Persistence 3.x and 4.x, so that a single Axon Framework artifact runs
 * on both.
 * <p>
 * The return type of {@link EntityManager#createQuery(String)} changed between Jakarta Persistence 3.x ({@link Query})
 * and 4.x (a subtype of {@link Query}). As the JVM resolves a method call by its exact descriptor, code compiled
 * against one version fails with a {@link NoSuchMethodError} on the other. This class looks the method up by name and
 * parameter types at runtime, which resolves it on either version.
 * <p>
 * Other differences are avoided in the calling code by using overloads that exist, unchanged, in both versions:
 * {@link jakarta.persistence.EntityManagerFactory#createEntityManager(java.util.Map)},
 * {@link EntityManager#find(Class, Object, jakarta.persistence.LockModeType, java.util.Map)} and
 * {@link EntityManager#createQuery(String, Class)}.
 * <p>
 * This class is internal, as it only exists for as long as Axon Framework supports both Jakarta Persistence versions.
 *
 * @author Steven van Beelen
 * @since 5.5.0
 */
@Internal
public final class JpaCompatibility {

    private static final MethodHandle CREATE_QUERY = createQueryHandle();

    private JpaCompatibility() {
        // Utility class
    }

    private static MethodHandle createQueryHandle() {
        try {
            return MethodHandles.publicLookup()
                                .unreflect(EntityManager.class.getMethod("createQuery", String.class))
                                .asType(MethodType.methodType(Query.class, EntityManager.class, String.class));
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    /**
     * Creates an untyped JPQL {@link Query}, typically used for {@code UPDATE} and {@code DELETE} statements, through
     * {@link EntityManager#createQuery(String)} in a way that works on Jakarta Persistence 3.x and 4.x.
     *
     * @param entityManager the {@link EntityManager} to create the query with
     * @param jpql          the JPQL statement
     * @return the created {@link Query}
     */
    public static Query createQuery(EntityManager entityManager, String jpql) {
        Objects.requireNonNull(entityManager, "entityManager");
        Objects.requireNonNull(jpql, "jpql");
        try {
            return (Query) CREATE_QUERY.invokeExact(entityManager, jpql);
        } catch (RuntimeException | Error e) {
            throw e;
        } catch (Throwable t) {
            throw new IllegalStateException("Could not create the query [" + jpql + "]", t);
        }
    }
}
