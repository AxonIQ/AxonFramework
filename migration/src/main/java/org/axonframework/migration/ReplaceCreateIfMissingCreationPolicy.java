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

import org.openrewrite.ExecutionContext;
import org.openrewrite.Recipe;
import org.openrewrite.Tree;
import org.openrewrite.TreeVisitor;
import org.openrewrite.internal.ListUtils;
import org.openrewrite.java.JavaIsoVisitor;
import org.openrewrite.java.tree.Expression;
import org.openrewrite.java.tree.J;
import org.openrewrite.java.tree.JavaType;
import org.openrewrite.java.tree.Space;
import org.openrewrite.java.tree.TextComment;
import org.openrewrite.java.tree.TypeUtils;
import org.openrewrite.marker.Markers;

import java.util.Collections;
import java.util.List;

/**
 * Replaces the Axon Framework 4 {@code @CreationPolicy(AggregateCreationPolicy.CREATE_IF_MISSING)} with the Axon
 * Framework 5 {@code @CreateIfMissing} marker, which gives the annotated instance command handler the same
 * create-if-missing behaviour.
 * <p>
 * A handler with {@code @CreationPolicy(AggregateCreationPolicy.ALWAYS)} gets a {@code TODO(axon4to5)} comment: once
 * the recipe that removes {@code @CreationPolicy} has run, the instance handler needs an existing entity, so it has to
 * become a {@code static} command handler to create one. Other creation policies are left for that recipe.
 * <p>
 * Runs after the {@code modelling.command} to {@code modelling.entity} package move, so it matches the annotation
 * under its moved name.
 *
 * @author Mateusz Nowak
 * @since 5.5.0
 */
public class ReplaceCreateIfMissingCreationPolicy extends Recipe {

    private static final String CREATION_POLICY = "org.axonframework.modelling.entity.CreationPolicy";
    private static final String AGGREGATE_CREATION_POLICY = "org.axonframework.modelling.entity.AggregateCreationPolicy";
    private static final String CREATE_IF_MISSING = "org.axonframework.modelling.annotation.CreateIfMissing";
    private static final String CREATE_IF_MISSING_POLICY = "CREATE_IF_MISSING";
    private static final String ALWAYS_POLICY = "ALWAYS";
    private static final String TODO_MARKER = "TODO(axon4to5)";
    private static final String ALWAYS_TODO =
            " " + TODO_MARKER + ": @CreationPolicy(ALWAYS) is gone. This handler now needs an existing entity,"
                    + " like NEVER. Make it a static @CommandHandler to create the entity, see the migration guide,"
                    + " 'Removal of @CreationPolicy'.";

    @Override
    public String getDisplayName() {
        return "Replace `@CreationPolicy(CREATE_IF_MISSING)` with `@CreateIfMissing`";
    }

    @Override
    public String getDescription() {
        return "Replaces the Axon Framework 4 `@CreationPolicy(AggregateCreationPolicy.CREATE_IF_MISSING)` on an "
                + "aggregate command handler with the Axon Framework 5 `@CreateIfMissing` annotation, and marks a "
                + "handler with `@CreationPolicy(AggregateCreationPolicy.ALWAYS)` with a TODO to make it static.";
    }

    @Override
    public TreeVisitor<?, ExecutionContext> getVisitor() {
        return new JavaIsoVisitor<>() {
            @Override
            public J.MethodDeclaration visitMethodDeclaration(J.MethodDeclaration method, ExecutionContext ctx) {
                J.MethodDeclaration md = super.visitMethodDeclaration(method, ctx);
                boolean always = md.getLeadingAnnotations().stream().anyMatch(
                        a -> TypeUtils.isOfClassType(a.getType(), CREATION_POLICY)
                                && isPolicy(a.getArguments(), ALWAYS_POLICY)
                );
                boolean flagged = md.getPrefix().getComments().stream().anyMatch(
                        c -> c instanceof TextComment tc && tc.getText().contains(TODO_MARKER)
                );
                if (!always || flagged) {
                    return md;
                }
                Space prefix = md.getPrefix();
                String leading = prefix.getWhitespace();
                String indent = leading.contains("\n") ? leading.substring(leading.lastIndexOf('\n') + 1) : "";
                TextComment todo = new TextComment(false, ALWAYS_TODO, "\n" + indent, Markers.EMPTY);
                return md.withPrefix(prefix.withComments(ListUtils.concat(prefix.getComments(), todo)));
            }

            @Override
            public J.Annotation visitAnnotation(J.Annotation annotation, ExecutionContext ctx) {
                J.Annotation a = super.visitAnnotation(annotation, ctx);
                if (!TypeUtils.isOfClassType(a.getType(), CREATION_POLICY)
                        || !isPolicy(a.getArguments(), CREATE_IF_MISSING_POLICY)) {
                    return a;
                }
                maybeAddImport(CREATE_IF_MISSING);
                maybeRemoveImport(CREATION_POLICY);
                maybeRemoveImport(AGGREGATE_CREATION_POLICY);
                maybeRemoveImport(AGGREGATE_CREATION_POLICY + "." + CREATE_IF_MISSING_POLICY);
                J.Identifier createIfMissing = new J.Identifier(
                        Tree.randomId(), a.getAnnotationType().getPrefix(), a.getAnnotationType().getMarkers(),
                        Collections.emptyList(), "CreateIfMissing", JavaType.ShallowClass.build(CREATE_IF_MISSING),
                        null
                );
                return a.withAnnotationType(createIfMissing).withArguments(null);
            }
        };
    }

    private static boolean isPolicy(List<Expression> arguments, String policy) {
        if (arguments == null || arguments.size() != 1) {
            return false;
        }
        Expression value = arguments.getFirst() instanceof J.Assignment assignment
                ? assignment.getAssignment()
                : arguments.getFirst();
        return switch (value) {
            case J.FieldAccess fieldAccess -> policy.equals(fieldAccess.getSimpleName());
            case J.Identifier identifier -> policy.equals(identifier.getSimpleName());
            default -> false;
        };
    }
}
