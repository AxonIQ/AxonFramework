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
import java.util.function.Consumer;

/**
 * Bridges the binary differences between Jakarta Persistence 3.x and 4.x, so that a single Axon Framework artifact runs
 * on both.
 * <p>
 * The return type of {@link EntityManager#createQuery(String)} changed between Jakarta Persistence 3.x ({@link Query})
 * and 4.x (a subtype of {@link Query}). As the JVM resolves a method call by its exact descriptor, code compiled
 * against one version fails with a {@link NoSuchMethodError} on the other. This class looks the method up by name and
 * parameter types at runtime, which resolves it on either version.
 * <p>
 * The same applies to {@link EntityManager#createNamedQuery(String)}, and to running an {@code UPDATE} or
 * {@code DELETE} statement: {@link Query#executeUpdate()} is deprecated for removal on 4.x.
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
    private static final MethodHandle CREATE_NAMED_QUERY = createNamedQueryHandle();
    private static final MethodHandle EXECUTE_UPDATE = executeUpdateHandle();
    private static final Class<?> STATEMENT_TYPE = statementType();
    private static final MethodHandle STATEMENT_EXECUTE = statementExecuteHandle();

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

    private static MethodHandle createNamedQueryHandle() {
        try {
            return MethodHandles.publicLookup()
                                .unreflect(EntityManager.class.getMethod("createNamedQuery", String.class))
                                .asType(MethodType.methodType(Query.class, EntityManager.class, String.class));
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    private static MethodHandle executeUpdateHandle() {
        try {
            return MethodHandles.publicLookup()
                                .unreflect(Query.class.getMethod("executeUpdate"))
                                .asType(MethodType.methodType(int.class, Query.class));
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    private static MethodHandle statementExecuteHandle() {
        if (STATEMENT_TYPE == null) {
            return null;
        }
        try {
            return MethodHandles.publicLookup()
                                .unreflect(STATEMENT_TYPE.getMethod("execute"))
                                .asType(MethodType.methodType(int.class, Object.class));
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    private static Class<?> statementType() {
        try {
            return Class.forName("jakarta.persistence.Statement", false, Query.class.getClassLoader());
        } catch (ClassNotFoundException e) {
            return null; // Jakarta Persistence 3.x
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

    /**
     * Creates an untyped named {@link Query} through {@link EntityManager#createNamedQuery(String)} in a way that
     * works on Jakarta Persistence 3.x and 4.x.
     *
     * @param entityManager the {@link EntityManager} to create the query with
     * @param name          the name of the named query
     * @return the created {@link Query}
     */
    public static Query createNamedQuery(EntityManager entityManager, String name) {
        Objects.requireNonNull(entityManager, "entityManager");
        Objects.requireNonNull(name, "name");
        try {
            return (Query) CREATE_NAMED_QUERY.invokeExact(entityManager, name);
        } catch (RuntimeException | Error e) {
            throw e;
        } catch (Throwable t) {
            throw new IllegalStateException("Could not create the named query [" + name + "]", t);
        }
    }

    /**
     * Creates and executes a JPQL {@code UPDATE} or {@code DELETE} statement in a way that works on Jakarta
     * Persistence 3.x and 4.x.
     * <p>
     * On Jakarta Persistence 4.x, {@link Query#executeUpdate()} is deprecated for removal in favor of
     * {@code jakarta.persistence.Statement#execute()}, so the statement is run through the latter whenever the created
     * query is a {@code Statement}. On Jakarta Persistence 3.x, {@link Query#executeUpdate()} is used.
     *
     * @param entityManager the {@link EntityManager} to create the statement with
     * @param jpql          the JPQL {@code UPDATE} or {@code DELETE} statement
     * @param parameters    binds the parameters of the statement onto the given {@link Query}
     * @return the number of entities updated or deleted
     */
    public static int executeUpdate(EntityManager entityManager, String jpql, Consumer<Query> parameters) {
        Objects.requireNonNull(parameters, "parameters");
        Query query = createQuery(entityManager, jpql);
        parameters.accept(query);
        try {
            if (STATEMENT_TYPE != null && STATEMENT_TYPE.isInstance(query)) {
                return (int) STATEMENT_EXECUTE.invoke(query);
            }
            return (int) EXECUTE_UPDATE.invokeExact(query);
        } catch (RuntimeException | Error e) {
            throw e;
        } catch (Throwable t) {
            throw new IllegalStateException("Could not execute the statement [" + jpql + "]", t);
        }
    }
}
