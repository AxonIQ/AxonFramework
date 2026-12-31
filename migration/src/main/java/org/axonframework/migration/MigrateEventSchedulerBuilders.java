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
import org.openrewrite.Cursor;
import org.openrewrite.ExecutionContext;
import org.openrewrite.Recipe;
import org.openrewrite.Tree;
import org.openrewrite.TreeVisitor;
import org.openrewrite.internal.ListUtils;
import org.openrewrite.java.JavaIsoVisitor;
import org.openrewrite.java.JavaParser;
import org.openrewrite.java.JavaTemplate;
import org.openrewrite.java.JavaVisitor;
import org.openrewrite.java.tree.Expression;
import org.openrewrite.java.tree.J;
import org.openrewrite.java.tree.JRightPadded;
import org.openrewrite.java.tree.JavaType;
import org.openrewrite.java.tree.Space;
import org.openrewrite.java.tree.Statement;
import org.openrewrite.marker.Markers;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.axonframework.migration.MigrateDeadlineManagerBuilders.chainedMethodNames;
import static org.axonframework.migration.MigrateDeadlineManagerBuilders.configurationDeclaredBefore;
import static org.axonframework.migration.MigrateDeadlineManagerBuilders.configurationVariable;
import static org.axonframework.migration.MigrateDeadlineManagerBuilders.converterSucceeding;
import static org.axonframework.migration.MigrateDeadlineManagerBuilders.identifierCount;
import static org.axonframework.migration.MigrateDeadlineManagerBuilders.isDefaultJacksonSerializer;
import static org.axonframework.migration.MigrateDeadlineManagerBuilders.isSpringBean;
import static org.axonframework.migration.MigrateDeadlineManagerBuilders.isUnitOfWorkFactoryType;
import static org.axonframework.migration.MigrateDeadlineManagerBuilders.mark;
import static org.axonframework.migration.MigrateDeadlineManagerBuilders.noteRemovedArgument;
import static org.axonframework.migration.MigrateDeadlineManagerBuilders.parameterReference;
import static org.axonframework.migration.MigrateDeadlineManagerBuilders.removeUnusedParameters;
import static org.axonframework.migration.MigrateDeadlineManagerBuilders.resolvedName;
import static org.axonframework.migration.MigrateDeadlineManagerBuilders.serializerParameter;
import static org.axonframework.migration.MigrateDeadlineManagerBuilders.unitOfWorkFactoryCall;
import static org.axonframework.migration.MigrateDeadlineManagerBuilders.unusedName;

/**
 * Migrates the builder calls of the Axon Framework 4 event schedulers to the builders of the Axoniq Framework legacy
 * module.
 * <p>
 * The legacy {@code SimpleEventScheduler}, {@code QuartzEventScheduler}, {@code JobRunrEventScheduler},
 * {@code DbSchedulerEventScheduler} and {@code AxonServerEventScheduler} keep their Axon Framework 4 packages and
 * builders, with these differences:
 * <ul>
 *     <li>{@code eventBus(..)} became {@code eventSink(..)}; an Axon Framework 5 {@code EventBus} or
 *     {@code EventStore} is an {@code EventSink}, so the recipe renames the call;</li>
 *     <li>{@code transactionManager(..)} is removed, as a fired event is published in a unit of work from the
 *     required {@code unitOfWorkFactory(..)}, which provides the transaction. The Axon Server scheduler, which fires
 *     events in Axon Server, takes neither;</li>
 *     <li>{@code serializer(..)}, and {@code eventSerializer(..)} of the Axon Server scheduler, became the required
 *     {@code converter(..)}. Axon Framework 4 defaulted the Quartz and Axon Server schedulers to an
 *     {@code XStreamSerializer}; Axon Framework 5 has no default.</li>
 * </ul>
 * The recipe renames {@code eventBus(..)}, removes {@code transactionManager(..)}, and replaces the serializer call
 * with {@code converter(..)} when the serializer is a default {@code JacksonSerializer}, whose stored events a
 * default {@code JacksonConverter} reads. A serializer that a Spring {@code @Bean} method receives as a parameter used
 * for nothing else becomes the converter Axon Framework 5 Spring Boot provides in its place, as in
 * {@link MigrateDeadlineManagerBuilders}, and that statement keeps a marker to check the converter against the events
 * already scheduled.
 * <p>
 * It inserts {@code unitOfWorkFactory(..)} right after {@code builder()} in a Java builder chain when a factory is in
 * reach: {@code configuration.getComponent(UnitOfWorkFactory.class)} on an Axon Framework 4 {@code Configuration}
 * lambda parameter, method parameter or preceding local, or, in a Spring {@code @Bean} method, a
 * {@code UnitOfWorkFactory} parameter it adds to the method.
 * <p>
 * Which {@code UnitOfWorkFactory} to use elsewhere, and which converter reads what any other serializer stored, cannot
 * be inferred at the call site, so the recipe leaves a {@code // TODO(axon4to5):} marker on the statement that builds
 * the scheduler for those. A Quartz builder with a {@code jobDataBinder(..)} needs no converter, as the binder reads
 * the job data. Builder calls of other components with the same method names are left alone. The recipe is
 * idempotent: a statement that already carries a marker is not marked again.
 *
 * @author Jakob Hatzl
 * @since 5.5.0
 */
public class MigrateEventSchedulerBuilders extends Recipe {

    /**
     * An Axon Framework 4 event scheduler with a builder.
     *
     * @param fullyQualifiedName      the scheduler's class
     * @param serializerMethod        the builder method taking the serializer, {@code null} when it has none
     * @param needsUnitOfWorkFactory  whether the legacy builder requires {@code unitOfWorkFactory(..)}
     * @param defaultedToXStream      whether Axon Framework 4 used an {@code XStreamSerializer} when no serializer
     *                                was set
     */
    private record Scheduler(String fullyQualifiedName,
                             @Nullable String serializerMethod,
                             boolean needsUnitOfWorkFactory,
                             boolean defaultedToXStream) {

        String simpleName() {
            return fullyQualifiedName.substring(fullyQualifiedName.lastIndexOf('.') + 1);
        }
    }

    private static final String SCHEDULING_PACKAGE = "org.axonframework.eventhandling.scheduling";
    private static final Scheduler QUARTZ =
            new Scheduler(SCHEDULING_PACKAGE + ".quartz.QuartzEventScheduler", "serializer", true, true);
    private static final List<Scheduler> SCHEDULERS = List.of(
            new Scheduler(SCHEDULING_PACKAGE + ".java.SimpleEventScheduler", null, true, false),
            QUARTZ,
            new Scheduler(SCHEDULING_PACKAGE + ".jobrunr.JobRunrEventScheduler", "serializer", true, false),
            new Scheduler(SCHEDULING_PACKAGE + ".dbscheduler.DbSchedulerEventScheduler", "serializer", true, false),
            new Scheduler("org.axonframework.axonserver.connector.event.axon.AxonServerEventScheduler",
                          "eventSerializer", false, true)
    );
    private static final Set<String> SERIALIZER_METHODS = Set.of("serializer", "eventSerializer");

    private static final String EVENT_BUS_METHOD = "eventBus";
    private static final String EVENT_SINK_METHOD = "eventSink";
    private static final String TRANSACTION_MANAGER_METHOD = "transactionManager";
    private static final String TRANSACTION_MANAGER_FQN = "org.axonframework.common.transaction.TransactionManager";
    private static final String CONVERTER_METHOD = "converter";
    private static final String JOB_DATA_BINDER_METHOD = "jobDataBinder";
    private static final String UNIT_OF_WORK_FACTORY_METHOD = "unitOfWorkFactory";
    private static final String UNIT_OF_WORK_FACTORY_PARAMETER_KEY = "unitOfWorkFactoryParameter";
    private static final String CONVERTER_PARAMETERS_KEY = "converterParameters";

    private static final String CONFIGURATION_FQN = "org.axonframework.config.Configuration";
    private static final String UNIT_OF_WORK_FACTORY_FQN =
            "org.axonframework.messaging.core.unitofwork.UnitOfWorkFactory";
    private static final String SERIALIZER_FQN = "org.axonframework.serialization.Serializer";
    private static final String QUALIFIER_FQN = "org.springframework.beans.factory.annotation.Qualifier";
    private static final String JACKSON_SERIALIZER_FQN = "org.axonframework.serialization.json.JacksonSerializer";
    private static final String JACKSON_CONVERTER_FQN = "org.axonframework.conversion.jackson.JacksonConverter";

    private static final String UNIT_OF_WORK_FACTORY_MARKER = "TODO(axon4to5): add unitOfWorkFactory(";
    private static final String UNIT_OF_WORK_FACTORY_TODO = " " + UNIT_OF_WORK_FACTORY_MARKER
            + "..) to this event scheduler builder, for example configuration.getComponent(UnitOfWorkFactory.class)"
            + " or the UnitOfWorkFactory Spring bean. The legacy event schedulers require it in place of"
            + " transactionManager(..): a fired event is published in a unit of work, and transaction, of that"
            + " factory.";
    private static final String SERIALIZER_MARKER = "TODO(axon4to5): replace the serializer with converter(";
    private static final String SERIALIZER_TODO = " " + SERIALIZER_MARKER
            + "..), passing the Converter matching the Axon Framework 4 serializer, so the events already scheduled"
            + " stay readable: general serializer -> GeneralConverter, message serializer -> MessageConverter, event"
            + " serializer -> EventConverter, a JacksonSerializer with a customized ObjectMapper -> a JacksonConverter"
            + " configured the same way, XStreamSerializer -> XStreamConverter allowing your payload types.";
    private static final String STORED_EVENTS_MARKER =
            "TODO(axon4to5): check that this converter reads the events already scheduled";
    private static final String STORED_EVENTS_TODO = " " + STORED_EVENTS_MARKER
            + ". They were written by the Axon Framework 4 serializer this parameter received; configure the"
            + " converter to match that serializer, so pending events stay readable.";
    private static final String CONVERTER_MARKER = "TODO(axon4to5): add converter(";
    private static final String XSTREAM_CONVERTER_TODO = " " + CONVERTER_MARKER
            + "..) to this event scheduler builder. Axon Framework 4 defaulted this event scheduler to an"
            + " XStreamSerializer; pass an XStreamConverter allowing your payload types to read the events it"
            + " scheduled.";
    private static final String CONVERTER_TODO = " " + CONVERTER_MARKER
            + "..) to this event scheduler builder, passing the Converter that reads the events already scheduled.";

    @Override
    public String getDisplayName() {
        return "Migrate legacy event scheduler builders";
    }

    @Override
    public String getDescription() {
        return "Renames `eventBus(..)` to `eventSink(..)` and removes `transactionManager(..)` on the builders of "
                + "the Axon Framework 4 event schedulers, dropping a Spring `@Bean` method parameter that only fed "
                + "`transactionManager(..)`. Replaces `serializer(..)` or `eventSerializer(..)` with "
                + "`converter(new JacksonConverter())` for a default `JacksonSerializer`, and with `converter(..)` "
                + "on the matching `EventConverter`, `MessageConverter` or `GeneralConverter` parameter for a Spring "
                + "`@Bean` method parameter, marking that statement to check the converter against the events "
                + "already scheduled. Adds the required `unitOfWorkFactory(..)`, looked up on an Axon Framework 4 "
                + "`Configuration` in scope or, in a Spring `@Bean` method, taken from a `UnitOfWorkFactory` "
                + "parameter it adds. Leaves a `// TODO(axon4to5):` marker for a `unitOfWorkFactory(..)` with "
                + "neither in reach, and for a `converter(..)` it cannot infer. Idempotent.";
    }

    @Override
    public TreeVisitor<?, ExecutionContext> getVisitor() {
        return new JavaVisitor<ExecutionContext>() {
            /**
             * The converter(..) calls that replaced a serializer call, whose statements get a marker.
             */
            private final Set<UUID> convertedSerializerCalls = new HashSet<>();

            @Override
            public J visitMethodDeclaration(J.MethodDeclaration method, ExecutionContext ctx) {
                J visited = super.visitMethodDeclaration(method, ctx);
                if (!(visited instanceof J.MethodDeclaration declaration)) {
                    return visited;
                }
                Map<String, String[]> converters = getCursor().pollMessage(CONVERTER_PARAMETERS_KEY);
                if (converters != null) {
                    for (Map.Entry<String, String[]> converter : converters.entrySet()) {
                        declaration = MethodParameters.replace(declaration, converter.getKey(),
                                                               converter.getValue()[0], converter.getValue()[1]);
                    }
                }
                String parameter = getCursor().pollMessage(UNIT_OF_WORK_FACTORY_PARAMETER_KEY);
                if (parameter != null) {
                    maybeAddImport(UNIT_OF_WORK_FACTORY_FQN, null, false);
                    declaration = MethodParameters.append(declaration, false, UNIT_OF_WORK_FACTORY_FQN, parameter);
                }
                return removeUnusedParameters(getCursor(), declaration);
            }

            @Override
            public @Nullable J visitMethodInvocation(J.MethodInvocation method, ExecutionContext ctx) {
                J visited = super.visitMethodInvocation(method, ctx);
                if (!(visited instanceof J.MethodInvocation invocation)) {
                    return visited;
                }
                J migrated = migrateCall(invocation);
                if (migrated instanceof J.MethodInvocation chain && isChainTop(method)) {
                    return addUnitOfWorkFactory(chain);
                }
                return migrated;
            }

            private @Nullable J migrateCall(J.MethodInvocation invocation) {
                String name = invocation.getSimpleName();
                if (!EVENT_BUS_METHOD.equals(name)
                        && !TRANSACTION_MANAGER_METHOD.equals(name)
                        && !SERIALIZER_METHODS.contains(name)) {
                    return invocation;
                }
                Scheduler scheduler = schedulerOf(invocation);
                if (scheduler == null) {
                    return invocation;
                }
                if (EVENT_BUS_METHOD.equals(name)) {
                    return scheduler.needsUnitOfWorkFactory()
                            ? invocation.withName(invocation.getName().withSimpleName(EVENT_SINK_METHOD))
                            : invocation;
                }
                if (TRANSACTION_MANAGER_METHOD.equals(name)) {
                    return removeCall(invocation);
                }
                return name.equals(scheduler.serializerMethod()) ? migrateSerializer(invocation) : invocation;
            }

            @Override
            public J visitBlock(J.Block block, ExecutionContext ctx) {
                J.Block visited = (J.Block) super.visitBlock(block, ctx);
                return visited.withStatements(ListUtils.map(
                        visited.getStatements(), statement -> markBuilders(statement, convertedSerializerCalls)));
            }

            private @Nullable J removeCall(J.MethodInvocation invocation) {
                maybeRemoveImport(TRANSACTION_MANAGER_FQN);
                noteRemovedArgument(getCursor(), invocation);
                if (getCursor().getParentTreeCursor().getValue() instanceof J.Block) {
                    // A call on a builder held in a variable is a statement of its own.
                    return null;
                }
                Expression select = invocation.getSelect();
                return select == null ? invocation : select.withPrefix(invocation.getPrefix());
            }

            private J.MethodInvocation migrateSerializer(J.MethodInvocation invocation) {
                if (invocation.getArguments().size() != 1) {
                    return invocation;
                }
                Expression serializer = invocation.getArguments().getFirst();
                if (!isDefaultJacksonSerializer(serializer)) {
                    return serializer instanceof J.Identifier parameter
                            ? convertBeanParameter(invocation, parameter)
                            : invocation;
                }
                Expression converter = JavaTemplate.builder("new JacksonConverter()")
                                                   .imports(JACKSON_CONVERTER_FQN)
                                                   .javaParser(JavaParser.fromJavaVersion()
                                                                         .classpath(JavaParser.runtimeClasspath()))
                                                   .build()
                                                   .apply(new Cursor(getCursor(), serializer),
                                                          serializer.getCoordinates().replace());
                maybeAddImport(JACKSON_CONVERTER_FQN, null, false);
                maybeRemoveImport(JACKSON_SERIALIZER_FQN);
                return invocation.withName(invocation.getName().withSimpleName(CONVERTER_METHOD))
                                 .withArguments(List.of(converter.withPrefix(serializer.getPrefix())));
            }

            /**
             * Replaces the serializer call on a Spring {@code @Bean} method parameter used for nothing else with
             * {@code converter(..)} on the parameter of the converter that succeeds the qualified serializer, asking
             * {@link #visitMethodDeclaration} to retype the parameter. Any other serializer is left to the marker.
             */
            private J.MethodInvocation convertBeanParameter(J.MethodInvocation invocation, J.Identifier argument) {
                J.MethodDeclaration declaration = getCursor().firstEnclosing(J.MethodDeclaration.class);
                if (declaration == null
                        || getCursor().firstEnclosing(J.CompilationUnit.class) == null
                        || !isSpringBean(declaration)
                        || identifierCount(declaration, argument.getSimpleName()) != 2) {
                    return invocation;
                }
                J.VariableDeclarations parameter = serializerParameter(declaration, argument.getSimpleName());
                String[] converter = parameter == null ? null : converterSucceeding(parameter);
                if (converter == null) {
                    return invocation;
                }
                Cursor methodCursor = getCursor().dropParentUntil(J.MethodDeclaration.class::isInstance);
                Map<String, String[]> converters =
                        methodCursor.computeMessageIfAbsent(CONVERTER_PARAMETERS_KEY, key -> new HashMap<>());
                // Two serializer parameters may map to the same converter type: the second must not take the name
                // the first was given.
                Set<String> assigned = new HashSet<>();
                converters.values().forEach(assignment -> assigned.add(assignment[1]));
                String[] replacement = converters.computeIfAbsent(
                        argument.getSimpleName(),
                        name -> new String[]{converter[0], unusedName(declaration, converter[1], assigned)}
                );
                maybeAddImport(replacement[0], null, false);
                maybeRemoveImport(SERIALIZER_FQN);
                maybeRemoveImport(QUALIFIER_FQN);
                J.Identifier reference = new J.Identifier(Tree.randomId(), argument.getPrefix(), Markers.EMPTY,
                                                          List.of(), replacement[1],
                                                          JavaType.ShallowClass.build(replacement[0]), null);
                J.MethodInvocation converted =
                        invocation.withName(invocation.getName().withSimpleName(CONVERTER_METHOD))
                                  .withArguments(List.of(reference));
                convertedSerializerCalls.add(converted.getId());
                return converted;
            }

            /**
             * Whether the given call is the last call of its chain, so the chain is complete when it is visited.
             */
            private boolean isChainTop(J.MethodInvocation original) {
                Object parent = getCursor().getParentTreeCursor().getValue();
                return !(parent instanceof J.MethodInvocation outer
                        && outer.getSelect() != null
                        && outer.getSelect().getId().equals(original.getId()));
            }

            /**
             * Inserts {@code unitOfWorkFactory(..)} right after {@code <Scheduler>.builder()} in a Java builder chain
             * lacking it, when the scheduler needs one and a factory is in reach. Without one,
             * {@link #markBuilders(Statement, Set)} marks the chain.
             */
            private J.MethodInvocation addUnitOfWorkFactory(J.MethodInvocation chain) {
                Scheduler scheduler = rootScheduler(chain);
                if (scheduler == null
                        || !scheduler.needsUnitOfWorkFactory()
                        || chainedMethodNames(chain).contains(UNIT_OF_WORK_FACTORY_METHOD)
                        || getCursor().firstEnclosing(J.CompilationUnit.class) == null) {
                    return chain;
                }
                Expression factory = unitOfWorkFactoryInScope();
                return factory == null ? chain : insertAfterBuilder(chain, factory);
            }

            /**
             * Finds the {@code UnitOfWorkFactory} the builder can use, from the innermost scope outwards: an Axon
             * Framework 4 {@code Configuration} that is a lambda or method parameter, or a local declared before
             * the statement holding the builder; otherwise, in a Spring {@code @Bean} method, a
             * {@code UnitOfWorkFactory} parameter, added when missing. A field, or a class boundary, ends the search,
             * as the recipe cannot tell whether a field is set by the time the builder runs.
             */
            private @Nullable Expression unitOfWorkFactoryInScope() {
                J child = null;
                for (Iterator<Object> path = getCursor().getPath(); path.hasNext(); ) {
                    Object value = path.next();
                    if (!(value instanceof J tree)) {
                        continue;
                    }
                    if (tree instanceof J.Lambda lambda) {
                        J.Identifier configuration = configurationVariable(lambda.getParameters().getParameters());
                        if (configuration != null) {
                            return componentLookup(configuration);
                        }
                    } else if (tree instanceof J.Block block && child != null) {
                        J.Identifier configuration = configurationDeclaredBefore(block, child);
                        if (configuration != null) {
                            return componentLookup(configuration);
                        }
                    } else if (tree instanceof J.MethodDeclaration declaration) {
                        J.Identifier configuration = configurationVariable(declaration.getParameters());
                        if (configuration != null) {
                            return componentLookup(configuration);
                        }
                        return isSpringBean(declaration) ? beanParameter(declaration) : null;
                    } else if (tree instanceof J.ClassDeclaration
                            || tree instanceof J.NewClass created && created.getBody() == child) {
                        return null;
                    }
                    child = tree;
                }
                return null;
            }

            private Expression componentLookup(J.Identifier configuration) {
                maybeAddImport(UNIT_OF_WORK_FACTORY_FQN, null, false);
                return JavaTemplate.builder("#{any(" + CONFIGURATION_FQN + ")}.getComponent(UnitOfWorkFactory.class)")
                                   .imports(UNIT_OF_WORK_FACTORY_FQN)
                                   .javaParser(JavaParser.fromJavaVersion()
                                                         .classpath(JavaParser.runtimeClasspath()))
                                   .build()
                                   .apply(new Cursor(getCursor(), configuration),
                                          configuration.getCoordinates().replace(),
                                          configuration);
            }

            /**
             * Returns the {@code UnitOfWorkFactory} parameter of the given Spring {@code @Bean} method, asking
             * {@link #visitMethodDeclaration} to add one, under a name no other variable of the method uses, when
             * it has none. All builders of the method share the parameter.
             */
            private J.Identifier beanParameter(J.MethodDeclaration declaration) {
                for (Statement parameter : declaration.getParameters()) {
                    if (parameter instanceof J.VariableDeclarations variables
                            && variables.getTypeExpression() != null
                            && isUnitOfWorkFactoryType(variables.getTypeExpression())) {
                        return parameterReference(variables.getVariables().getFirst().getSimpleName());
                    }
                }
                Cursor methodCursor = getCursor().dropParentUntil(J.MethodDeclaration.class::isInstance);
                String name = methodCursor.getMessage(UNIT_OF_WORK_FACTORY_PARAMETER_KEY);
                if (name == null) {
                    name = unusedName(declaration, UNIT_OF_WORK_FACTORY_METHOD);
                    methodCursor.putMessage(UNIT_OF_WORK_FACTORY_PARAMETER_KEY, name);
                }
                maybeAddImport(UNIT_OF_WORK_FACTORY_FQN, null, false);
                return parameterReference(name);
            }
        };
    }

    /**
     * Wraps the {@code <Scheduler>.builder()} call of the given chain in {@code .unitOfWorkFactory(factory)}, laid out
     * like the call that follows it.
     */
    private static J.MethodInvocation insertAfterBuilder(J.MethodInvocation invocation, Expression factory) {
        if (isBuilderCall(invocation)) {
            return unitOfWorkFactoryCall(invocation, Space.EMPTY, factory);
        }
        JRightPadded<Expression> select = invocation.getPadding().getSelect();
        if (select == null || !(select.getElement() instanceof J.MethodInvocation inner)) {
            return invocation;
        }
        J.MethodInvocation replaced = isBuilderCall(inner)
                ? unitOfWorkFactoryCall(inner, select.getAfter(), factory)
                : insertAfterBuilder(inner, factory);
        return invocation.getPadding().withSelect(select.withElement(replaced));
    }

    private static boolean isBuilderCall(J.MethodInvocation invocation) {
        return "builder".equals(invocation.getSimpleName())
                && invocation.getSelect() != null
                && schedulerOfTypeReference(invocation.getSelect()) != null;
    }

    /**
     * Returns the event scheduler whose builder the given call is made on, or {@code null} when it is not an event
     * scheduler builder call. Without Quartz, JobRunr or db-scheduler on the classpath, a call after one taking their
     * types does not resolve, so the chain is followed down to {@code <Scheduler>.builder()}.
     */
    private static @Nullable Scheduler schedulerOf(J.MethodInvocation invocation) {
        JavaType.Method methodType = invocation.getMethodType();
        if (methodType != null) {
            Scheduler scheduler = schedulerOfBuilderType(methodType.getDeclaringType().getFullyQualifiedName());
            if (scheduler != null) {
                return scheduler;
            }
        }
        Scheduler scheduler = rootScheduler(invocation);
        if (scheduler != null) {
            return scheduler;
        }
        Expression receiver = invocation.getSelect();
        while (receiver instanceof J.MethodInvocation chained) {
            receiver = chained.getSelect();
        }
        String receiverType = receiver == null ? null : resolvedName(receiver.getType());
        return receiverType == null ? null : schedulerOfBuilderType(receiverType);
    }

    /**
     * Returns the event scheduler when the call chain of the given invocation starts with
     * {@code <Scheduler>.builder()}, or {@code null} otherwise.
     */
    private static @Nullable Scheduler rootScheduler(J.MethodInvocation invocation) {
        Expression current = invocation;
        while (current instanceof J.MethodInvocation chained) {
            if ("builder".equals(chained.getSimpleName()) && chained.getSelect() != null) {
                Scheduler scheduler = schedulerOfTypeReference(chained.getSelect());
                if (scheduler != null) {
                    return scheduler;
                }
            }
            current = chained.getSelect();
        }
        return null;
    }

    private static @Nullable Scheduler schedulerOfBuilderType(String fullyQualifiedName) {
        String normalized = fullyQualifiedName.replace('$', '.');
        for (Scheduler scheduler : SCHEDULERS) {
            if (normalized.equals(scheduler.fullyQualifiedName() + ".Builder")) {
                return scheduler;
            }
        }
        return null;
    }

    private static @Nullable Scheduler schedulerOfTypeReference(Expression typeReference) {
        String type = resolvedName(typeReference.getType());
        String simpleName = typeReference instanceof J.Identifier identifier ? identifier.getSimpleName()
                : typeReference instanceof J.FieldAccess fieldAccess ? fieldAccess.getSimpleName() : null;
        for (Scheduler scheduler : SCHEDULERS) {
            if (type != null ? type.equals(scheduler.fullyQualifiedName())
                    : scheduler.simpleName().equals(simpleName)) {
                return scheduler;
            }
        }
        return null;
    }

    /**
     * Marks the statement for each event scheduler builder chain in it, not looking into nested blocks, which mark
     * their own statements. A statement holding a {@code converter(..)} call that replaced a serializer call is marked
     * to check the converter against the events scheduled before.
     */
    private static Statement markBuilders(Statement statement, Set<UUID> convertedSerializerCalls) {
        Set<String> markers = new HashSet<>();
        Statement[] marked = {statement};
        new JavaIsoVisitor<Integer>() {
            @Override
            public J.Block visitBlock(J.Block block, Integer p) {
                return block;
            }

            @Override
            public J.MethodInvocation visitMethodInvocation(J.MethodInvocation invocation, Integer p) {
                Expression call = invocation;
                while (call instanceof J.MethodInvocation chained) {
                    if (convertedSerializerCalls.contains(chained.getId()) && markers.add(STORED_EVENTS_MARKER)) {
                        marked[0] = mark(marked[0], STORED_EVENTS_MARKER, STORED_EVENTS_TODO);
                    }
                    call = chained.getSelect();
                }
                Scheduler scheduler = rootScheduler(invocation);
                if (scheduler == null) {
                    Scheduler held = SERIALIZER_METHODS.contains(invocation.getSimpleName())
                            ? schedulerOf(invocation)
                            : null;
                    if (held != null
                            && invocation.getSimpleName().equals(held.serializerMethod())
                            && markers.add(SERIALIZER_MARKER)) {
                        // A serializer call on a builder held in a variable.
                        marked[0] = mark(marked[0], SERIALIZER_MARKER, SERIALIZER_TODO);
                    }
                    return super.visitMethodInvocation(invocation, p);
                }
                Set<String> calls = chainedMethodNames(invocation);
                if (scheduler.needsUnitOfWorkFactory()
                        && !calls.contains(UNIT_OF_WORK_FACTORY_METHOD)
                        && markers.add(UNIT_OF_WORK_FACTORY_MARKER)) {
                    marked[0] = mark(marked[0], UNIT_OF_WORK_FACTORY_MARKER, UNIT_OF_WORK_FACTORY_TODO);
                }
                if (calls.size() == 1 || scheduler.serializerMethod() == null || calls.contains(CONVERTER_METHOD)) {
                    // A builder held in a variable gets its converter in a later statement.
                    return invocation;
                }
                if (calls.contains(scheduler.serializerMethod())) {
                    if (markers.add(SERIALIZER_MARKER)) {
                        marked[0] = mark(marked[0], SERIALIZER_MARKER, SERIALIZER_TODO);
                    }
                } else if (!(scheduler == QUARTZ && calls.contains(JOB_DATA_BINDER_METHOD))
                        && markers.add(CONVERTER_MARKER)) {
                    marked[0] = mark(marked[0],
                                     CONVERTER_MARKER,
                                     scheduler.defaultedToXStream() ? XSTREAM_CONVERTER_TODO : CONVERTER_TODO);
                }
                return invocation;
            }
        }.visit(statement, 0);
        return marked[0];
    }
}
