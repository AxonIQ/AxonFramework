package org.axonframework.eventsourcing.eventstore;

import org.axonframework.eventsourcing.annotation.EventTag;
import org.junit.jupiter.api.*;

import java.io.IOException;
import java.io.InputStream;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.axonframework.messaging.eventhandling.EventTestUtils.asEventMessage;

/**
 * Fails at b87991de24, passes at 88e376f211: a resolver subclass whose returned reader refers to the resolver (or whose
 * reader class comes from the subclass' class loader) stays reachable for as long as a payload type it resolved is
 * loaded. The reader is stored in the ClassValue entry of the payload type, and it reaches the resolver's own ClassValue,
 * so that entry is never cleared.
 */
class Pr5387ReaderRetentionProbeTest {

    record RetentionPayload(@EventTag String id) {

    }

    @Test
    void shortLivedSubclassResolversAreCollectedWhileThePayloadTypeIsLoaded() throws InterruptedException {
        // given 200 resolvers, as a test suite that builds one configuration per test would create
        var references = new ArrayList<WeakReference<AnnotationBasedTagResolver>>();
        for (int i = 0; i < 200; i++) {
            var resolver = Pr5387ProbeHooks.capturingThis();
            Assumptions.assumeTrue(resolver != null, "no hook on this side");
            resolver.resolve(asEventMessage(new RetentionPayload("r-" + i)));
            references.add(new WeakReference<>(resolver));
        }

        // when none of them is used anymore
        awaitCleared(references.getLast());

        // then
        assertThat(references.stream().filter(reference -> reference.get() != null).count())
                .as("resolvers still reachable after GC").isZero();
    }

    @Test
    void subclassOfRedeployedClassLoaderUnloadsWhileThePayloadTypeIsLoaded() throws Exception {
        for (String className : Pr5387ProbeHooks.throwawayResolverClassNames()) {
            // given a resolver subclass from a class loader that is thrown away, as on a redeploy or devtools restart
            var loader = resolverInThrowawayLoader(className);

            // when / then
            assertThat(awaitCleared(loader)).as("class loader of " + className + " unloaded").isTrue();
        }
    }

    private static WeakReference<ClassLoader> resolverInThrowawayLoader(String className) throws Exception {
        var loader = new ChildFirstLoader(className);
        var resolver = (AnnotationBasedTagResolver) loader.loadClass(className).getConstructor().newInstance();
        resolver.resolve(asEventMessage(new RetentionPayload("a-1")));
        return new WeakReference<>(loader);
    }

    private static boolean awaitCleared(WeakReference<?> reference) throws InterruptedException {
        for (int i = 0; i < 50 && reference.get() != null; i++) {
            System.gc();
            byte[][] pressure = new byte[64][];
            for (int j = 0; j < pressure.length; j++) {
                pressure[j] = new byte[1024 * 1024];
            }
            Thread.sleep(20);
        }
        return reference.get() == null;
    }

    static class ChildFirstLoader extends ClassLoader {

        private final Set<String> names;

        ChildFirstLoader(String... names) {
            super(Pr5387ReaderRetentionProbeTest.class.getClassLoader());
            this.names = Set.of(names);
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            synchronized (getClassLoadingLock(name)) {
                if (!names.contains(name)) {
                    return super.loadClass(name, resolve);
                }
                var loaded = findLoadedClass(name);
                if (loaded != null) {
                    return loaded;
                }
                try (InputStream in = getParent().getResourceAsStream(name.replace('.', '/') + ".class")) {
                    byte[] bytes = in.readAllBytes();
                    return defineClass(name, bytes, 0, bytes.length);
                } catch (IOException e) {
                    throw new ClassNotFoundException(name, e);
                }
            }
        }
    }
}
