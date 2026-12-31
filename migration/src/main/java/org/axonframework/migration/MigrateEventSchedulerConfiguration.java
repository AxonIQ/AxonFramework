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

package org.axonframework.migration;

import org.openrewrite.Cursor;
import org.openrewrite.ExecutionContext;
import org.openrewrite.Recipe;
import org.openrewrite.TreeVisitor;
import org.openrewrite.java.JavaParser;
import org.openrewrite.java.JavaTemplate;
import org.openrewrite.java.JavaVisitor;
import org.openrewrite.java.tree.J;
import org.openrewrite.java.tree.JavaType;
import org.openrewrite.java.tree.TypeUtils;

/**
 * Replaces the Axon Framework 4 {@code Configuration#eventScheduler()} lookup with
 * {@code configuration.getComponent(EventScheduler.class)}.
 * <p>
 * Axon Framework 4's {@code eventScheduler()} was a shortcut for {@code getComponent(EventScheduler.class)}. Axon
 * Framework 5's {@code Configuration} has no such shortcut, as the event scheduler moved to the Axoniq Framework legacy
 * module, but it answers the same component lookup, which compiles against both versions. Which component answers is
 * unchanged: as on Axon Framework 4, no event scheduler is registered by default, and the Spring Boot
 * auto-configuration of the legacy module registers the Axon Server, JobRunr or db-scheduler event scheduler Axon
 * Framework 4 Spring Boot did. The recipe is idempotent.
 *
 * @author Jakob Hatzl
 * @since 5.5.0
 */
public class MigrateEventSchedulerConfiguration extends Recipe {

    private static final String CONFIGURATION_FQN = "org.axonframework.config.Configuration";
    private static final String EVENT_SCHEDULER_FQN = "org.axonframework.eventhandling.scheduling.EventScheduler";
    private static final String EVENT_SCHEDULER_METHOD = "eventScheduler";

    @Override
    public String getDisplayName() {
        return "Migrate legacy event scheduler configuration";
    }

    @Override
    public String getDescription() {
        return "Replaces `configuration.eventScheduler()` on an Axon Framework 4 `Configuration` with "
                + "`configuration.getComponent(EventScheduler.class)`, which Axon Framework 5's `Configuration` "
                + "answers too. Idempotent.";
    }

    @Override
    public TreeVisitor<?, ExecutionContext> getVisitor() {
        return new JavaVisitor<ExecutionContext>() {
            @Override
            public J visitMethodInvocation(J.MethodInvocation method, ExecutionContext ctx) {
                J visited = super.visitMethodInvocation(method, ctx);
                if (!(visited instanceof J.MethodInvocation invocation) || !isEventSchedulerLookup(invocation)) {
                    return visited;
                }
                maybeAddImport(EVENT_SCHEDULER_FQN, null, false);
                return JavaTemplate.builder("#{any(" + CONFIGURATION_FQN + ")}.getComponent(EventScheduler.class)")
                                   .imports(EVENT_SCHEDULER_FQN)
                                   .javaParser(JavaParser.fromJavaVersion()
                                                         .classpath(JavaParser.runtimeClasspath()))
                                   .build()
                                   .apply(new Cursor(getCursor().getParentOrThrow(), invocation),
                                          invocation.getCoordinates().replace(),
                                          invocation.getSelect());
            }
        };
    }

    /**
     * Matches {@code configuration.eventScheduler()} on an Axon Framework 4 {@code Configuration}. The name alone is
     * too common, a Spring {@code @Bean} method for one, so the call has to resolve.
     */
    private static boolean isEventSchedulerLookup(J.MethodInvocation invocation) {
        JavaType.Method methodType = invocation.getMethodType();
        return EVENT_SCHEDULER_METHOD.equals(invocation.getSimpleName())
                && invocation.getSelect() != null
                && methodType != null
                && methodType.getParameterTypes().isEmpty()
                && TypeUtils.isAssignableTo(CONFIGURATION_FQN, methodType.getDeclaringType());
    }
}
