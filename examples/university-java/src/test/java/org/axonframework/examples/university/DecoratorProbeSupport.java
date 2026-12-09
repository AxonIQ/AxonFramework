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

package org.axonframework.examples.university;

import org.axonframework.common.configuration.Configuration;
import org.axonframework.common.infra.ComponentDescriptor;
import org.axonframework.eventsourcing.eventstore.EventStorageEngine;
import org.axonframework.eventsourcing.eventstore.EventStore;
import org.axonframework.examples.university.event.StudentEnrolledInFaculty;
import org.axonframework.examples.university.shared.CourseId;
import org.axonframework.examples.university.write.createcourse.CreateCourse;
import org.axonframework.examples.university.write.subscribestudent.SubscribeStudentToCourse;
import org.axonframework.messaging.commandhandling.CommandBus;
import org.axonframework.messaging.commandhandling.gateway.CommandGateway;
import org.axonframework.messaging.core.Message;
import org.axonframework.messaging.core.unitofwork.ProcessingContext;
import org.axonframework.messaging.eventhandling.EventBus;
import org.axonframework.messaging.eventhandling.EventHandlingComponent;
import org.axonframework.messaging.eventhandling.EventSink;
import org.axonframework.messaging.eventhandling.gateway.EventGateway;
import org.axonframework.messaging.eventhandling.processing.EventProcessor;
import org.axonframework.messaging.queryhandling.QueryBus;
import org.axonframework.messaging.queryhandling.gateway.QueryGateway;
import org.axonframework.messaging.tracing.Span;
import org.axonframework.messaging.tracing.SpanFactory;
import org.axonframework.messaging.tracing.SpanScope;
import org.axonframework.modelling.StateManager;
import org.axonframework.modelling.repository.Repository;
import org.jspecify.annotations.Nullable;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/**
 * Probe support for PR 5305: prints the effective decorator chain of every decorated component of a started example
 * application ({@code CHAIN} lines) and the span tree of one command flow and one automation flow ({@code SPAN}
 * lines), so the output of the merge base and the PR head can be diffed. Only uses API that exists on both sides.
 */
final class DecoratorProbeSupport {

    private static final List<Class<?>> SINGLE_COMPONENTS = List.of(
            CommandBus.class, CommandGateway.class, QueryBus.class, QueryGateway.class, EventBus.class,
            EventSink.class, EventStore.class, EventStorageEngine.class, StateManager.class
    );

    private DecoratorProbeSupport() {
    }

    /**
     * Prints one {@code CHAIN} line per decorated component of the root configuration and of every module
     * configuration, plus every named event handling component, repository and event processor.
     */
    static void printChains(String label, Configuration root) {
        Map<Class<?>, Object> rootInstances = new IdentityHashMap<>();
        printScope(label, "root", root, rootInstances);
        List<Configuration> modules = root.getModuleConfigurations();
        for (int i = 0; i < modules.size(); i++) {
            printScope(label, "module[" + i + "]", modules.get(i), rootInstances);
        }
        printNamed(label, root, EventHandlingComponent.class, EventHandlingComponent.class);
        printNamed(label, root, Repository.class, Repository.class);
        printNamed(label, root, EventProcessor.class, EventHandlingComponent.class);
    }

    private static void printScope(String label, String scope, Configuration config,
                                   Map<Class<?>, Object> rootInstances) {
        for (Class<?> type : SINGLE_COMPONENTS) {
            Object component = config.getOptionalComponent(type).orElse(null);
            if (component == null) {
                System.out.println("CHAIN " + label + " " + scope + " " + type.getSimpleName() + " = <absent>");
                continue;
            }
            if (scope.equals("root")) {
                rootInstances.put(type, component);
            } else if (rootInstances.get(type) == component) {
                System.out.println("CHAIN " + label + " " + scope + " " + type.getSimpleName() + " = <same as root>");
                continue;
            }
            System.out.println("CHAIN " + label + " " + scope + " " + type.getSimpleName() + " = "
                                       + chain(component, type));
        }
    }

    private static void printNamed(String label, Configuration root, Class<?> type, Class<?> walkType) {
        Map<String, ?> components = new TreeMap<>(root.getComponents(type));
        components.forEach((name, component) -> System.out.println(
                "CHAIN " + label + " named " + type.getSimpleName() + "[" + name + "] = " + chain(component, walkType)
        ));
    }

    /**
     * Describes the wrapping chain of {@code component}: its class, then every field that holds another instance of
     * {@code type} (the delegate), recursively.
     */
    static String chain(Object component, Class<?> type) {
        return chain(component, type, Collections.newSetFromMap(new IdentityHashMap<>()), 0);
    }

    private static String chain(Object component, Class<?> type, Set<Object> seen, int depth) {
        String name = component.getClass().getSimpleName().replaceAll("/0x[0-9a-f]+", "");
        if (name.isEmpty()) {
            name = component.getClass().getName().replaceAll("/0x[0-9a-f]+", "");
        }
        if (depth > 12 || !seen.add(component)) {
            return name + "(...)";
        }
        List<String> children = new ArrayList<>();
        for (Class<?> c = component.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            for (Field field : c.getDeclaredFields()) {
                if (Modifier.isStatic(field.getModifiers()) || field.getType().isPrimitive()) {
                    continue;
                }
                Object value;
                try {
                    field.setAccessible(true);
                    value = field.get(component);
                } catch (RuntimeException | IllegalAccessException e) {
                    continue;
                }
                if (type.isInstance(value)) {
                    children.add(field.getName() + "=" + chain(value, type, seen, depth + 1));
                } else if (value instanceof Collection<?> collection) {
                    for (Object element : collection) {
                        if (type.isInstance(element)) {
                            children.add(field.getName() + "[]=" + chain(element, type, seen, depth + 1));
                        }
                    }
                }
            }
        }
        return children.isEmpty() ? name : name + "(" + String.join(", ", children) + ")";
    }

    /**
     * Runs the command flow (enroll a student, create a course with capacity 1) and the automation flow (subscribe
     * the student, which fully books the course, so {@code WhenCourseFullyBookedThenSendNotification} loads its state
     * through the {@link StateManager} and sends a command), printing the span tree after each.
     */
    static void runFlows(String label, CommandGateway gateway, EventGateway events, RecordingSpanFactory spans)
            throws Exception {
        String run = UUID.randomUUID().toString().substring(0, 8);
        String studentId = "student-" + run;
        CourseId courseId = CourseId.of("course-" + run);
        sleep(2000);
        spans.clear();

        try {
            gateway.sendAndWait(enrollCommand(studentId));
            System.out.println("SPAN " + label + " enroll command result = ok");
        } catch (RuntimeException e) {
            Throwable cause = e;
            while (cause.getCause() != null) {
                cause = cause.getCause();
            }
            System.out.println("SPAN " + label + " enroll command result = " + e.getClass().getSimpleName()
                                       + " caused by " + cause.getClass().getSimpleName()
                                       + "; publishing StudentEnrolledInFaculty directly");
            events.publish(null, new StudentEnrolledInFaculty(studentId, "Ada", "Lovelace"))
                  .get(10, TimeUnit.SECONDS);
        }
        gateway.sendAndWait(new CreateCourse(courseId, "Probe course", 1));
        sleep(3000);
        spans.printTree(label + " command-flow");
        spans.clear();

        gateway.sendAndWait(new SubscribeStudentToCourse(studentId, courseId));
        long deadline = System.currentTimeMillis() + TimeUnit.SECONDS.toMillis(30);
        while (System.currentTimeMillis() < deadline && !spans.anyNameContains("SendCourseFullyBookedNotification")) {
            sleep(200);
        }
        sleep(3000);
        System.out.println("SPAN " + label + " automation-flow notification command seen = "
                                   + spans.anyNameContains("SendCourseFullyBookedNotification"));
        spans.printTree(label + " automation-flow");
    }

    /**
     * The enroll command record is package-private in both examples, so it is built reflectively.
     */
    private static Object enrollCommand(String studentId) throws Exception {
        Class<?> type = Class.forName(
                "org.axonframework.examples.university.write.enrollstudent.EnrollStudentInFaculty"
        );
        var constructor = type.getDeclaredConstructors()[0];
        constructor.setAccessible(true);
        return constructor.newInstance(studentId, "Ada", "Lovelace");
    }

    private static void sleep(long millis) throws InterruptedException {
        Thread.sleep(millis);
    }

    /**
     * A {@link SpanFactory} that records every span with the span that was active in the {@link ProcessingContext}
     * when it was created, and any recorded exception.
     */
    static final class RecordingSpanFactory implements SpanFactory {

        private final List<RecordedSpan> spans = new CopyOnWriteArrayList<>();

        void clear() {
            spans.clear();
        }

        boolean anyNameContains(String part) {
            return spans.stream().anyMatch(span -> span.name.contains(part));
        }

        /**
         * Prints the recorded spans as a forest: roots sorted by name, children in creation order, ids removed.
         */
        void printTree(String label) {
            List<RecordedSpan> snapshot = new ArrayList<>(spans);
            List<RecordedSpan> roots = new ArrayList<>(
                    snapshot.stream().filter(span -> span.parent == null || !snapshot.contains(span.parent)).toList()
            );
            roots.sort((a, b) -> a.name.compareTo(b.name));
            System.out.println("SPAN " + label + " count = " + snapshot.size());
            for (RecordedSpan root : roots) {
                print(label, root, snapshot, 0);
            }
        }

        private void print(String label, RecordedSpan span, List<RecordedSpan> all, int depth) {
            System.out.println("SPAN " + label + " " + "  ".repeat(depth) + span.describe());
            for (RecordedSpan child : all) {
                if (child.parent == span) {
                    print(label, child, all, depth + 1);
                }
            }
        }

        private Span record(String kind, String name, @Nullable ProcessingContext context) {
            SpanScope active = context == null ? null : SpanScope.fromContext(context);
            RecordedSpan parent = active != null && active.span() instanceof RecordedSpan r ? r : null;
            RecordedSpan span = new RecordedSpan(kind, name, parent);
            spans.add(span);
            return span;
        }

        @Override
        public Span createDispatchSpan(String operationName, Message message, @Nullable ProcessingContext context) {
            return record("dispatch", operationName, context);
        }

        @Override
        public Span createHandlerSpan(String operationName, Message message, @Nullable ProcessingContext context) {
            return record("handler", operationName, context);
        }

        @Override
        public Span createContextParentHandlerSpan(String operationName, Message message,
                                                   @Nullable ProcessingContext context) {
            return record("handler", operationName, context);
        }

        @Override
        public Span createLinkedHandlerSpan(String operationName, Message message, Message linkedMessage,
                                            @Nullable ProcessingContext context) {
            return record("linked-handler", operationName, context);
        }

        @Override
        public Span createInternalSpan(String operationName, @Nullable ProcessingContext context) {
            return record("internal", operationName, context);
        }

        @Override
        public Span createDisconnectedHandlerSpan(String operationName, Message message,
                                                  @Nullable ProcessingContext context) {
            return record("disconnected", operationName, null);
        }

        @Override
        public Span createRootSpan(String operationName, @Nullable ProcessingContext context) {
            return record("root", operationName, null);
        }

        @Override
        public void describeTo(ComponentDescriptor descriptor) {
            descriptor.describeProperty("spans", spans.size());
        }
    }

    static final class RecordedSpan implements Span {

        private final String kind;
        private final String name;
        private final @Nullable RecordedSpan parent;
        private volatile @Nullable Throwable exception;

        private RecordedSpan(String kind, String name, @Nullable RecordedSpan parent) {
            this.kind = kind;
            this.name = name;
            this.parent = parent;
        }

        private String describe() {
            Throwable error = exception;
            while (error != null && error.getCause() != null
                    && (error instanceof java.util.concurrent.CompletionException
                    || error instanceof java.util.concurrent.ExecutionException)) {
                error = error.getCause();
            }
            return kind + " '" + name + "'" + (error == null ? "" : " ERROR " + error.getClass().getSimpleName());
        }

        @Override
        public SpanScope start() {
            RecordedSpan self = this;
            return new SpanScope() {
                private volatile boolean closed;

                @Override
                public Span span() {
                    return self;
                }

                @Override
                public boolean isClosed() {
                    return closed;
                }

                @Override
                public void close() {
                    closed = true;
                }

                @Override
                public <T> T within(Supplier<T> operation) {
                    return operation.get();
                }
            };
        }

        @Override
        public Span addAttribute(String key, String value) {
            return this;
        }

        @Override
        public Span recordException(Throwable t) {
            exception = t;
            return this;
        }

        @Override
        public <M extends Message> M propagateContext(M message) {
            return message;
        }
    }
}
