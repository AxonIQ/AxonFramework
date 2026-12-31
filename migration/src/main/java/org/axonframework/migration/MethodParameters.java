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

import org.openrewrite.SourceFile;
import org.openrewrite.Tree;
import org.openrewrite.java.JavaIsoVisitor;
import org.openrewrite.java.JavaParser;
import org.openrewrite.java.tree.J;
import org.openrewrite.java.tree.JContainer;
import org.openrewrite.java.tree.JRightPadded;
import org.openrewrite.java.tree.JavaType;
import org.openrewrite.java.tree.Space;
import org.openrewrite.java.tree.Statement;
import org.openrewrite.kotlin.KotlinParser;
import org.openrewrite.kotlin.tree.K;
import org.openrewrite.marker.Markers;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Appends a parameter of a given type to a Java or Kotlin method declaration, leaving the existing parameters as they
 * are, replaces one Java parameter by a parameter of another type in its place, or removes one Java parameter.
 * <p>
 * Only the new parameter is parsed, from a stub method importing its type. The existing parameter trees are kept, so
 * they retain their type attribution, their annotations and their layout. Re-printing and re-parsing them instead
 * would detach them from the source file's classpath: later type-based recipes, such as a type rename or a type
 * argument removal, would then skip them, and the imports they need would be removed as unused.
 * <p>
 * The new parameter starts on its own line when the existing parameters are laid out one per line, and follows the
 * last parameter on the same line otherwise.
 * <p>
 * A handler method takes its first parameter as the payload, unless a parameter resolver of a higher priority than the
 * payload resolver claims it. A collaborator resolved from the configuration, or a {@code ProcessingContext}, ranks
 * lower, so as the only parameter of a {@code @DeadlineHandler} it would become the payload, and the handler would no
 * longer match the deadlines it handled before. {@link #appendToHandler(J.MethodDeclaration, boolean, String, String)}
 * guards against that.
 * <p>
 * Internal to the migration recipes that move a collaborator into a method parameter, which share it so they add
 * parameters the same way.
 *
 * @author Mateusz Nowak
 * @since 5.4.0
 */
final class MethodParameters {

    /**
     * The fully qualified name of the deadline message type, which the legacy module keeps in its Axon Framework 4
     * package.
     */
    static final String DEADLINE_MESSAGE_FQN = "org.axonframework.deadline.DeadlineMessage";
    private static final String DEADLINE_HANDLER_FQN = "org.axonframework.deadline.annotation.DeadlineHandler";
    private static final String DEADLINE_MESSAGE_NAME = "deadlineMessage";

    private MethodParameters() {
    }

    /**
     * Appends a parameter of the given type and name to the given handler method, for a type whose parameter resolver
     * ranks below the payload resolver.
     * <p>
     * A {@code @DeadlineHandler} without parameters first gets a {@code DeadlineMessage} parameter, which keeps the new
     * parameter from becoming the payload. The message parameter matches any payload, so the handler keeps matching
     * every deadline it matched without parameters. Any other method gets the parameter as
     * {@link #append(J.MethodDeclaration, boolean, String, String)} adds it. The caller imports
     * {@link #DEADLINE_MESSAGE_FQN} when {@link #needsMessageParameter(J.MethodDeclaration)} held for the method.
     *
     * @param method        the handler method declaration to extend
     * @param kotlin        whether the method is declared in a Kotlin source
     * @param typeFqn       the fully qualified name of the parameter type
     * @param parameterName the name of the new parameter
     * @return the method with the new parameter as its last parameter
     * @throws IllegalStateException if the stub declaring a parameter cannot be parsed
     */
    static J.MethodDeclaration appendToHandler(J.MethodDeclaration method, boolean kotlin, String typeFqn,
                                               String parameterName) {
        if (!needsMessageParameter(method)) {
            return append(method, kotlin, typeFqn, parameterName);
        }
        Set<String> taken = declaredNames(method);
        taken.add(parameterName);
        String messageName = DEADLINE_MESSAGE_NAME;
        for (int suffix = 1; taken.contains(messageName); suffix++) {
            messageName = DEADLINE_MESSAGE_NAME + suffix;
        }
        return append(append(method, kotlin, DEADLINE_MESSAGE_FQN, messageName), kotlin, typeFqn, parameterName);
    }

    /**
     * Returns whether {@link #appendToHandler(J.MethodDeclaration, boolean, String, String)} adds a
     * {@code DeadlineMessage} parameter to the given method, being a {@code @DeadlineHandler} without parameters.
     *
     * @param method the method declaration to inspect
     * @return {@code true} when the method is a {@code @DeadlineHandler} declaring no parameters
     */
    static boolean needsMessageParameter(J.MethodDeclaration method) {
        List<Statement> parameters = method.getParameters();
        return parameters.size() == 1
                && parameters.get(0) instanceof J.Empty
                && method.getLeadingAnnotations().stream().anyMatch(
                annotation -> SagaClasses.isAnnotation(annotation, DEADLINE_HANDLER_FQN, "DeadlineHandler")
        );
    }

    /**
     * Returns the names of the parameters and local variables the given method declares, lambda parameters included.
     *
     * @param method the method declaration to inspect
     * @return the declared names, as a modifiable set
     */
    static Set<String> declaredNames(J.MethodDeclaration method) {
        Set<String> names = new HashSet<>();
        new JavaIsoVisitor<Integer>() {
            @Override
            public J.VariableDeclarations.NamedVariable visitVariable(J.VariableDeclarations.NamedVariable variable,
                                                                      Integer p) {
                names.add(variable.getSimpleName());
                return super.visitVariable(variable, p);
            }
        }.visit(method, 0);
        return names;
    }

    /**
     * Appends a parameter of the given type and name to the given method.
     *
     * @param method         the method declaration to extend
     * @param kotlin         whether the method is declared in a Kotlin source
     * @param typeFqn        the fully qualified name of the parameter type
     * @param parameterName  the name of the new parameter
     * @return the method with the new parameter as its last parameter
     * @throws IllegalStateException if the stub declaring the parameter cannot be parsed
     */
    static J.MethodDeclaration append(J.MethodDeclaration method, boolean kotlin, String typeFqn,
                                      String parameterName) {
        J.VariableDeclarations parameter = kotlin
                ? kotlinParameter(typeFqn, parameterName)
                : javaParameter(typeFqn, parameterName);
        List<JRightPadded<Statement>> existing = method.getPadding().getParameters().getPadding().getElements();
        List<JRightPadded<Statement>> parameters = new ArrayList<>();
        if (existing.size() == 1 && existing.get(0).getElement() instanceof J.Empty) {
            parameters.add(JRightPadded.build((Statement) parameter.withPrefix(Space.EMPTY)));
        } else {
            JRightPadded<Statement> last = existing.get(existing.size() - 1);
            parameters.addAll(existing.subList(0, existing.size() - 1));
            parameters.add(last.withAfter(Space.EMPTY).withMarkers(Markers.EMPTY));
            Space prefix = onePerLine(existing) ? last.getElement().getPrefix() : Space.SINGLE_SPACE;
            // The new last parameter takes over what followed the old one: the space before the closing
            // parenthesis and, in Kotlin, a trailing comma.
            parameters.add(new JRightPadded<>((Statement) parameter.withPrefix(prefix), last.getAfter(),
                                              last.getMarkers()));
        }
        JContainer<Statement> container = method.getPadding().getParameters().getPadding().withElements(parameters);
        return withParameterType(method.getPadding().withParameters(container), parameter);
    }

    /**
     * Replaces the Java parameter of the given name by a parameter of the given type and name, without annotations,
     * keeping its position and layout. A method without a parameter of that name is returned as is.
     *
     * @param method        the method declaration to change
     * @param oldName       the name of the parameter to replace
     * @param typeFqn       the fully qualified name of the new parameter type
     * @param parameterName the name of the new parameter
     * @return the method with the parameter replaced
     * @throws IllegalStateException if the stub declaring the parameter cannot be parsed
     */
    static J.MethodDeclaration replace(J.MethodDeclaration method, String oldName, String typeFqn,
                                       String parameterName) {
        List<JRightPadded<Statement>> existing = method.getPadding().getParameters().getPadding().getElements();
        List<JRightPadded<Statement>> parameters = new ArrayList<>();
        int replaced = -1;
        J.VariableDeclarations parameter = null;
        for (JRightPadded<Statement> padded : existing) {
            if (replaced < 0
                    && padded.getElement() instanceof J.VariableDeclarations variables
                    && variables.getVariables().size() == 1
                    && oldName.equals(variables.getVariables().get(0).getSimpleName())) {
                replaced = parameters.size();
                parameter = javaParameter(typeFqn, parameterName).withPrefix(variables.getPrefix());
                parameters.add(padded.withElement(parameter));
            } else {
                parameters.add(padded);
            }
        }
        if (parameter == null) {
            return method;
        }
        JContainer<Statement> container = method.getPadding().getParameters().getPadding().withElements(parameters);
        J.MethodDeclaration changed = method.getPadding().withParameters(container);
        JavaType.Method methodType = changed.getMethodType();
        if (methodType == null || parameter.getType() == null
                || methodType.getParameterTypes().size() != parameters.size()) {
            return changed;
        }
        List<String> names = new ArrayList<>(methodType.getParameterNames());
        names.set(replaced, parameterName);
        List<JavaType> types = new ArrayList<>(methodType.getParameterTypes());
        types.set(replaced, parameter.getType());
        JavaType.Method updated = methodType.withParameterNames(names).withParameterTypes(types);
        return changed.withMethodType(updated).withName(changed.getName().withType(updated));
    }

    /**
     * Removes the Java parameter of the given name from the given method. The parameter that takes the place of the
     * removed one keeps the layout of the parameter it replaces.
     *
     * @param method the method to remove the parameter from
     * @param name   the name of the parameter to remove
     * @return the method without the parameter, or the given method if it has no parameter of that name
     */
    static J.MethodDeclaration remove(J.MethodDeclaration method, String name) {
        List<JRightPadded<Statement>> existing = method.getPadding().getParameters().getPadding().getElements();
        int removed = -1;
        for (int index = 0; index < existing.size(); index++) {
            if (existing.get(index).getElement() instanceof J.VariableDeclarations variables
                    && variables.getVariables().size() == 1
                    && name.equals(variables.getVariables().get(0).getSimpleName())) {
                removed = index;
                break;
            }
        }
        if (removed < 0) {
            return method;
        }
        List<JRightPadded<Statement>> parameters = new ArrayList<>(existing);
        JRightPadded<Statement> gone = parameters.remove(removed);
        if (parameters.isEmpty()) {
            parameters.add(gone.withElement(new J.Empty(Tree.randomId(), Space.EMPTY, Markers.EMPTY)));
        } else if (removed < parameters.size()) {
            JRightPadded<Statement> successor = parameters.get(removed);
            parameters.set(removed, successor.withElement(
                    successor.getElement().withPrefix(gone.getElement().getPrefix())));
        } else {
            // The removed parameter was the last one: its padding holds the space before the closing parenthesis.
            JRightPadded<Statement> predecessor = parameters.get(removed - 1);
            parameters.set(removed - 1, predecessor.withAfter(gone.getAfter()));
        }
        JContainer<Statement> container = method.getPadding().getParameters().getPadding().withElements(parameters);
        J.MethodDeclaration changed = method.getPadding().withParameters(container);
        JavaType.Method methodType = changed.getMethodType();
        if (methodType == null || methodType.getParameterTypes().size() != existing.size()) {
            return changed;
        }
        List<String> names = new ArrayList<>(methodType.getParameterNames());
        names.remove(removed);
        List<JavaType> types = new ArrayList<>(methodType.getParameterTypes());
        types.remove(removed);
        JavaType.Method updated = methodType.withParameterNames(names).withParameterTypes(types);
        return changed.withMethodType(updated).withName(changed.getName().withType(updated));
    }

    /**
     * Whether every parameter but the first starts on a new line, or the only parameter does.
     */
    private static boolean onePerLine(List<JRightPadded<Statement>> parameters) {
        return parameters.stream()
                         .skip(parameters.size() > 1 ? 1 : 0)
                         .allMatch(parameter -> parameter.getElement().getPrefix().getWhitespace().contains("\n"));
    }

    /**
     * Adds the new parameter to the attributed method type, so later visitors see the extended signature. A method
     * without type attribution, or a parameter whose type could not be resolved, is left as is.
     */
    private static J.MethodDeclaration withParameterType(J.MethodDeclaration method, J.VariableDeclarations parameter) {
        JavaType.Method methodType = method.getMethodType();
        JavaType parameterType = parameter.getType();
        if (methodType == null || parameterType == null) {
            return method;
        }
        List<String> names = new ArrayList<>(methodType.getParameterNames());
        names.add(parameter.getVariables().get(0).getSimpleName());
        List<JavaType> types = new ArrayList<>(methodType.getParameterTypes());
        types.add(parameterType);
        JavaType.Method extended = methodType.withParameterNames(names).withParameterTypes(types);
        return method.withMethodType(extended).withName(method.getName().withType(extended));
    }

    private static J.VariableDeclarations javaParameter(String typeFqn, String parameterName) {
        String snippet = "import " + typeFqn + ";\n\nclass _T {\n    void _f(" + simpleName(typeFqn) + " "
                + parameterName + ") {\n    }\n}\n";
        Stream<SourceFile> parsed = JavaParser.fromJavaVersion()
                                              .classpath(JavaParser.runtimeClasspath())
                                              .build()
                                              .parse(snippet);
        return parsed.filter(J.CompilationUnit.class::isInstance)
                     .map(J.CompilationUnit.class::cast)
                     .flatMap(unit -> unit.getClasses().stream())
                     .flatMap(type -> type.getBody().getStatements().stream())
                     .filter(J.MethodDeclaration.class::isInstance)
                     .map(stub -> ((J.MethodDeclaration) stub).getParameters().get(0))
                     .filter(J.VariableDeclarations.class::isInstance)
                     .map(J.VariableDeclarations.class::cast)
                     .findFirst()
                     .orElseThrow(() -> new IllegalStateException("Unable to declare a parameter: " + snippet));
    }

    private static J.VariableDeclarations kotlinParameter(String typeFqn, String parameterName) {
        String snippet = "package _temp\n\nimport " + typeFqn + "\n\nfun _f(" + parameterName + ": "
                + simpleName(typeFqn) + ") {}\n";
        Stream<SourceFile> parsed = KotlinParser.builder().build().parse(snippet);
        return parsed.filter(K.CompilationUnit.class::isInstance)
                     .map(K.CompilationUnit.class::cast)
                     .flatMap(unit -> unit.getStatements().stream())
                     .filter(J.MethodDeclaration.class::isInstance)
                     .map(stub -> ((J.MethodDeclaration) stub).getParameters().get(0))
                     .filter(J.VariableDeclarations.class::isInstance)
                     .map(J.VariableDeclarations.class::cast)
                     .findFirst()
                     .orElseThrow(() -> new IllegalStateException("Unable to declare a parameter: " + snippet));
    }

    private static String simpleName(String typeFqn) {
        return typeFqn.substring(typeFqn.lastIndexOf('.') + 1);
    }
}
