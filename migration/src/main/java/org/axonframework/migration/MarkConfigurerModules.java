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
import org.openrewrite.java.tree.JavaType;
import org.openrewrite.java.tree.Statement;
import org.openrewrite.java.tree.TypeTree;
import org.openrewrite.java.tree.TypeUtils;

/**
 * Leaves a {@code // TODO(axon4to5):} marker on classes, anonymous classes, and lambdas implementing Axon Framework 4's
 * {@code ConfigurerModule}.
 * <p>
 * Axon Framework 5 replaces {@code ConfigurerModule} with {@code ConfigurationEnhancer}, whose
 * {@code enhance(ComponentRegistry)} contract differs from {@code configureModule(Configurer)}. The type rename alone
 * leaves the method signature and body uncompilable with no hint about what replaces them. This recipe marks each
 * {@code ConfigurerModule} class declaration and each statement creating an anonymous {@code ConfigurerModule} or a
 * {@code ConfigurerModule} lambda, pointing to the configuration migration path without rewriting the body.
 * <p>
 * Matches both {@code org.axonframework.config.ConfigurerModule} and the post-{@code ChangePackage} FQN
 * {@code org.axonframework.common.configuration.ConfigurerModule} so it works before or after the package move. It
 * runs before the {@code ConfigurerModule} to {@code ConfigurationEnhancer} {@code ChangeType} and never matches
 * already-migrated {@code ConfigurationEnhancer} implementations. The recipe is idempotent.
 *
 * @author Vinayak Gote
 * @since 5.5.0
 */
public class MarkConfigurerModules extends Recipe {

    private static final String CONFIGURER_MODULE_AF4 = "org.axonframework.config.ConfigurerModule";
    private static final String CONFIGURER_MODULE_AF5_INTERMEDIATE =
            "org.axonframework.common.configuration.ConfigurerModule";

    private static final StatementTodoMarker.Todo TODO = new StatementTodoMarker.Todo(
            "TODO(axon4to5): migrate this ConfigurerModule to ConfigurationEnhancer",
            " TODO(axon4to5): migrate this ConfigurerModule to ConfigurationEnhancer: move the body to"
                    + " enhance(ComponentRegistry). See"
                    + " docs/reference-guide/modules/migration/pages/paths/configuration.adoc"
    );

    @Override
    public String getDisplayName() {
        return "Mark ConfigurerModule classes and lambdas for migration to ConfigurationEnhancer";
    }

    @Override
    public String getDescription() {
        return "Leaves a `// TODO(axon4to5):` marker on classes implementing `ConfigurerModule` and on statements "
                + "creating anonymous `ConfigurerModule` instances or `ConfigurerModule` lambdas. The marker states "
                + "that the body moves to `enhance(ComponentRegistry)` and points to the configuration migration "
                + "path. Leaves the body untouched. Idempotent.";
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
                    if (isConfigurerModule(implemented.getType())) {
                        return StatementTodoMarker.mark(visited, TODO);
                    }
                }
                return visited;
            }

            @Override
            public J.Block visitBlock(J.Block block, ExecutionContext ctx) {
                J.Block visited = super.visitBlock(block, ctx);
                return visited.withStatements(ListUtils.map(visited.getStatements(), statement ->
                        needsTodoMarker(statement) ? StatementTodoMarker.mark(statement, TODO) : statement
                ));
            }
        };
    }

    /**
     * Checks whether the given statement creates an anonymous {@code ConfigurerModule} or contains a
     * {@code ConfigurerModule} lambda. Nested blocks are not searched because their statements are marked on their own;
     * class declarations are skipped because {@code visitClassDeclaration} marks them directly.
     */
    private static boolean needsTodoMarker(Statement statement) {
        if (statement instanceof J.ClassDeclaration) {
            return false;
        }
        boolean[] found = {false};
        new JavaIsoVisitor<Integer>() {
            @Override
            public J.Block visitBlock(J.Block nested, Integer p) {
                return nested;
            }

            @Override
            public J.NewClass visitNewClass(J.NewClass newClass, Integer p) {
                if (!found[0]
                        && newClass.getBody() != null
                        && newClass.getClazz() != null
                        && isConfigurerModule(newClass.getClazz().getType())) {
                    found[0] = true;
                }
                return super.visitNewClass(newClass, p);
            }

            @Override
            public J.Lambda visitLambda(J.Lambda lambda, Integer p) {
                if (!found[0] && isConfigurerModule(lambda.getType())) {
                    found[0] = true;
                }
                return super.visitLambda(lambda, p);
            }
        }.visit(statement, 0);
        return found[0];
    }

    private static boolean isConfigurerModule(@Nullable JavaType type) {
        return TypeUtils.isOfClassType(type, CONFIGURER_MODULE_AF4)
                || TypeUtils.isOfClassType(type, CONFIGURER_MODULE_AF5_INTERMEDIATE);
    }
}
