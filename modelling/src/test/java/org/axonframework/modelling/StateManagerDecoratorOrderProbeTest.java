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

package org.axonframework.modelling;

import org.axonframework.common.configuration.AxonConfiguration;
import org.axonframework.common.configuration.BaseModule;
import org.axonframework.common.configuration.Configuration;
import org.axonframework.messaging.core.unitofwork.StubProcessingContext;
import org.axonframework.messaging.tracing.SpanFactory;
import org.axonframework.messaging.tracing.support.TestSpanFactory;
import org.axonframework.modelling.configuration.ModellingConfigurer;
import org.axonframework.modelling.repository.InMemoryRepository;
import org.axonframework.modelling.tracing.TracingStateManager;
import org.junit.jupiter.api.*;

import java.lang.reflect.Field;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Probe for PR 5305: the effective wrapping order of the {@link StateManager} decorators in a module configuration
 * built from a {@link ModellingConfigurer} with tracing enabled.
 */
class StateManagerDecoratorOrderProbeTest {

    private final TestSpanFactory spanFactory = new TestSpanFactory();
    private AxonConfiguration configuration;

    record Foo(String id) {

    }

    static class ChildModule extends BaseModule<ChildModule> {

        ChildModule(String name) {
            super(name);
        }
    }

    @BeforeEach
    void setUp() {
        configuration = ModellingConfigurer.create()
                                           .componentRegistry(r -> r.registerComponent(SpanFactory.class,
                                                                                       c -> spanFactory))
                                           .componentRegistry(r -> r.registerModule(new ChildModule("child")))
                                           .componentRegistry(r -> r.registerModule(
                                                   new ChildModule("own").componentRegistry(cr -> cr.registerComponent(
                                                           StateManager.class,
                                                           c -> SimpleStateManager.named("own")))))
                                           .build();
    }

    @AfterEach
    void tearDown() {
        configuration.shutdown();
    }

    @Test
    void childStateManagerWrappingOrder() {
        // given
        Configuration child = configuration.getModuleConfiguration("child").orElseThrow();

        // when
        String rootChain = chain(configuration.getComponent(StateManager.class));
        String childChain = chain(child.getComponent(StateManager.class));

        // then
        System.out.println("PROBE root  StateManager = " + rootChain);
        System.out.println("PROBE child StateManager = " + childChain);
        System.out.println("PROBE child same instance as root = "
                                   + (child.getComponent(StateManager.class)
                                           == configuration.getComponent(StateManager.class)));
        String ownChain = chain(configuration.getModuleConfiguration("own").orElseThrow()
                                             .getComponent(StateManager.class));
        System.out.println("PROBE own-StateManager module chain = " + ownChain);
        assertThat(ownChain).startsWith("Hierarchical(");
    }

    @Test
    void loadingRootEntityThroughChildStateManagerSpans() throws Exception {
        // given
        Configuration child = configuration.getModuleConfiguration("own").orElseThrow();
        configuration.getComponent(StateManager.class).register(new InMemoryRepository<>(String.class, Foo.class));
        spanFactory.reset();

        // when
        Object loaded = child.getComponent(StateManager.class)
                             .loadManagedEntity(Foo.class, "id-1", new StubProcessingContext())
                             .get(5, TimeUnit.SECONDS);

        // then
        System.out.println("PROBE loaded = " + loaded);
        System.out.println("PROBE spans  = " + spans());
        spanFactory.verifySpanCount("StateManager.loadManagedEntity Foo", 2);
        spanFactory.verifySpanHasException("StateManager.loadManagedEntity Foo",
                                           MissingRepositoryException.class);
    }

    private String spans() throws Exception {
        Field f = TestSpanFactory.class.getDeclaredField("createdSpans");
        f.setAccessible(true);
        return f.get(spanFactory).toString();
    }

    private static String chain(StateManager sm) {
        if (sm instanceof HierarchicalStateManager h) {
            return "Hierarchical(parent=" + chain(h.getParent()) + ", child=" + chain(h.getChild()) + ")";
        }
        if (sm instanceof TracingStateManager t) {
            try {
                Field f = TracingStateManager.class.getDeclaredField("delegate");
                f.setAccessible(true);
                return "Tracing(" + chain((StateManager) f.get(t)) + ")";
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException(e);
            }
        }
        return sm.getClass().getSimpleName();
    }
}
