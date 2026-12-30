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

import org.jspecify.annotations.Nullable;
import org.openrewrite.ExecutionContext;
import org.openrewrite.Recipe;
import org.openrewrite.TreeVisitor;
import org.openrewrite.internal.ListUtils;
import org.openrewrite.java.JavaIsoVisitor;
import org.openrewrite.java.tree.J;
import org.openrewrite.java.tree.Statement;
import org.openrewrite.java.tree.TypeTree;
import org.openrewrite.java.tree.TypeUtils;

/**
 * Leaves a {@code // TODO(axon4to5):} marker on Axon Framework 4 Quartz event job data binders, whose contract changed
 * in the Axoniq Framework legacy module.
 * <p>
 * The legacy {@code EventJobDataBinder} writes an Axon Framework 5 {@code EventMessage} with
 * {@code toJobData(EventMessage)} and reads a {@code ScheduledEvent} with {@code fromJobData(JobDataMap)}, where Axon
 * Framework 4 took and returned an {@code Object}. How a custom binder maps its job data onto the new types depends on
 * the binder, so the recipe marks a class implementing {@code EventJobDataBinder}, or a statement creating an anonymous
 * one, reminding to keep the job data keys it writes, so the jobs Axon Framework 4 stored still load. It also marks a statement creating the built-in
 * {@code QuartzEventScheduler.DirectEventJobDataBinder}, which takes a {@code Converter} in place of the
 * {@code Serializer} it took, and no longer defaults to XStream. The recipe is idempotent.
 *
 * @author Jakob Hatzl
 * @since 5.5.0
 */
public class MarkQuartzEventJobDataBinders extends Recipe {

    private static final String EVENT_JOB_DATA_BINDER_FQN =
            "org.axonframework.eventhandling.scheduling.quartz.EventJobDataBinder";
    private static final String DIRECT_EVENT_JOB_DATA_BINDER_FQN =
            "org.axonframework.eventhandling.scheduling.quartz.QuartzEventScheduler$DirectEventJobDataBinder";

    private static final StatementTodoMarker.Todo BINDER_TODO = new StatementTodoMarker.Todo(
            "TODO(axon4to5): port this EventJobDataBinder to the Axoniq Framework 5 contract",
            " TODO(axon4to5): port this EventJobDataBinder to the Axoniq Framework 5 contract: toJobData(EventMessage)"
                    + " and ScheduledEvent fromJobData(JobDataMap) replace toJobData(Object) and Object"
                    + " fromJobData(JobDataMap). Keep the job data keys it writes, so the jobs Axon Framework 4 stored"
                    + " still load."
    );
    private static final StatementTodoMarker.Todo DIRECT_BINDER_TODO = new StatementTodoMarker.Todo(
            "TODO(axon4to5): pass a Converter to this DirectEventJobDataBinder",
            " TODO(axon4to5): pass a Converter to this DirectEventJobDataBinder, in place of the Serializer, that"
                    + " reads the jobs already stored. Axon Framework 4 defaulted it to an XStreamSerializer; pass an"
                    + " XStreamConverter allowing your payload types for those."
    );

    @Override
    public String getDisplayName() {
        return "Mark Quartz event job data binders";
    }

    @Override
    public String getDescription() {
        return "Leaves a `// TODO(axon4to5):` marker on a class implementing the Quartz `EventJobDataBinder`, or a "
                + "statement creating an anonymous one, whose "
                + "contract changed to `toJobData(EventMessage)` and `ScheduledEvent fromJobData(JobDataMap)`, and on "
                + "statements creating a `QuartzEventScheduler.DirectEventJobDataBinder`, which takes a `Converter` "
                + "in place of a `Serializer`. Idempotent.";
    }

    @Override
    public TreeVisitor<?, ExecutionContext> getVisitor() {
        return new JavaIsoVisitor<ExecutionContext>() {
            @Override
            public J.ClassDeclaration visitClassDeclaration(J.ClassDeclaration classDecl, ExecutionContext ctx) {
                J.ClassDeclaration visited = super.visitClassDeclaration(classDecl, ctx);
                if (visited.getImplements() == null) {
                    return visited;
                }
                for (TypeTree implemented : visited.getImplements()) {
                    if (TypeUtils.isOfClassType(implemented.getType(), EVENT_JOB_DATA_BINDER_FQN)) {
                        return StatementTodoMarker.mark(visited, BINDER_TODO);
                    }
                }
                return visited;
            }

            @Override
            public J.Block visitBlock(J.Block block, ExecutionContext ctx) {
                J.Block visited = super.visitBlock(block, ctx);
                return visited.withStatements(ListUtils.map(visited.getStatements(), statement -> {
                    StatementTodoMarker.Todo todo = binderCreatedBy(statement);
                    return todo == null ? statement : StatementTodoMarker.mark(statement, todo);
                }));
            }
        };
    }

    /**
     * Returns the marker for the binder the given statement creates: a {@code DirectEventJobDataBinder}, or an
     * anonymous {@code EventJobDataBinder}, which no class declaration marks. Returns {@code null} when it creates
     * neither. Nested blocks are not searched, as their statements are marked on their own; a class declaration is a
     * statement too, but holds its own blocks.
     */
    private static StatementTodoMarker.@Nullable Todo binderCreatedBy(Statement statement) {
        StatementTodoMarker.Todo[] found = {null};
        new JavaIsoVisitor<Integer>() {
            @Override
            public J.Block visitBlock(J.Block nested, Integer p) {
                return nested;
            }

            @Override
            public J.NewClass visitNewClass(J.NewClass newClass, Integer p) {
                if (newClass.getClazz() != null && found[0] == null) {
                    if (TypeUtils.isOfClassType(newClass.getClazz().getType(), DIRECT_EVENT_JOB_DATA_BINDER_FQN)) {
                        found[0] = DIRECT_BINDER_TODO;
                    } else if (newClass.getBody() != null
                            && TypeUtils.isOfClassType(newClass.getClazz().getType(), EVENT_JOB_DATA_BINDER_FQN)) {
                        found[0] = BINDER_TODO;
                    }
                }
                return super.visitNewClass(newClass, p);
            }
        }.visit(statement, 0);
        return found[0];
    }
}
