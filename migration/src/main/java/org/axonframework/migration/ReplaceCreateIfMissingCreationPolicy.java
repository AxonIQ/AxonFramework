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
import org.openrewrite.java.JavaIsoVisitor;
import org.openrewrite.java.tree.Expression;
import org.openrewrite.java.tree.J;
import org.openrewrite.java.tree.JavaType;
import org.openrewrite.java.tree.TypeUtils;

import java.util.Collections;
import java.util.List;

/**
 * Replaces the Axon Framework 4 {@code @CreationPolicy(AggregateCreationPolicy.CREATE_IF_MISSING)} with the Axon
 * Framework 5 {@code @CreateIfMissing} marker, which gives the annotated instance command handler the same
 * create-if-missing behaviour. Other creation policies are left for the recipe that removes {@code @CreationPolicy}.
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

    @Override
    public String getDisplayName() {
        return "Replace `@CreationPolicy(CREATE_IF_MISSING)` with `@CreateIfMissing`";
    }

    @Override
    public String getDescription() {
        return "Replaces the Axon Framework 4 `@CreationPolicy(AggregateCreationPolicy.CREATE_IF_MISSING)` on an "
                + "aggregate command handler with the Axon Framework 5 `@CreateIfMissing` annotation.";
    }

    @Override
    public TreeVisitor<?, ExecutionContext> getVisitor() {
        return new JavaIsoVisitor<>() {
            @Override
            public J.Annotation visitAnnotation(J.Annotation annotation, ExecutionContext ctx) {
                J.Annotation a = super.visitAnnotation(annotation, ctx);
                if (!TypeUtils.isOfClassType(a.getType(), CREATION_POLICY) || !isCreateIfMissing(a.getArguments())) {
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

    private static boolean isCreateIfMissing(List<Expression> arguments) {
        if (arguments == null || arguments.size() != 1) {
            return false;
        }
        Expression value = arguments.getFirst() instanceof J.Assignment assignment
                ? assignment.getAssignment()
                : arguments.getFirst();
        return switch (value) {
            case J.FieldAccess fieldAccess -> CREATE_IF_MISSING_POLICY.equals(fieldAccess.getSimpleName());
            case J.Identifier identifier -> CREATE_IF_MISSING_POLICY.equals(identifier.getSimpleName());
            default -> false;
        };
    }
}
