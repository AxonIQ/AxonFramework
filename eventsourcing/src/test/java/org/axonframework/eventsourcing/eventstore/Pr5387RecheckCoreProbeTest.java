package org.axonframework.eventsourcing.eventstore;

import org.axonframework.eventsourcing.annotation.EventTag;
import org.axonframework.messaging.eventhandling.EventMessage;
import org.axonframework.messaging.eventstreaming.Tag;
import org.junit.jupiter.api.*;

import java.io.IOException;
import java.io.InputStream;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;

import static org.axonframework.messaging.eventhandling.EventTestUtils.asEventMessage;

/**
 * Probes for the recheck of PR 5387 at b87991de24 (valueReaderOf) against 88e376f211 (readValue) and main (no hook).
 * Prints "PROBE ..." lines; diff them between the sides. Only the side-specific Pr5387ProbeHooks differs per side.
 */
class Pr5387RecheckCoreProbeTest {

    // ---- 1. stored tags of Java payloads --------------------------------------------------------------------------

    record RecordPayload(@EventTag String id, @EventTag(key = "course") String courseId) {

    }

    static class FieldPayload {

        @EventTag
        private final String id = "f-1";
        @EventTag
        private final String absent = null;
    }

    static class GetterPayload {

        @EventTag(key = "student")
        public String getStudentId() {
            return "s-1";
        }
    }

    interface Tagged {

        @EventTag
        String getCourse();
    }

    static class TaggedImpl implements Tagged {

        @EventTag(key = "courseKey")
        @Override
        public String getCourse() {
            return "c-1";
        }
    }

    @Retention(RetentionPolicy.RUNTIME)
    @Target({ElementType.FIELD, ElementType.METHOD, ElementType.ANNOTATION_TYPE})
    @EventTag(key = "meta")
    @interface MetaTag {

    }

    record MetaPayload(@MetaTag String value) {

    }

    record ContainerPayload(@EventTag Optional<String> opt,
                            @EventTag Optional<String> emptyOpt,
                            @EventTag List<String> list,
                            @EventTag Map<String, String> map,
                            @EventTag String[] array,
                            @EventTag Integer number) {

    }

    @Test
    void storedTagsOfJavaPayloads() {
        var resolver = new AnnotationBasedTagResolver();
        var payloads = new TreeMap<String, Object>();
        payloads.put("record", new RecordPayload("r-1", "c-9"));
        payloads.put("field+null", new FieldPayload());
        payloads.put("getter", new GetterPayload());
        payloads.put("interface+impl", new TaggedImpl());
        payloads.put("meta", new MetaPayload("m-1"));
        payloads.put("containers", new ContainerPayload(Optional.of("o-1"), Optional.empty(), List.of("l-1", "l-2"),
                                                        Map.of("mk", "mv"), new String[]{"a-1", "a-2"}, 7));
        payloads.forEach((name, payload) -> {
            // resolve twice: the second one comes from the cache
            resolver.resolve(asEventMessage(payload));
            System.out.println("PROBE tags " + name + " -> " + sorted(resolver.resolve(asEventMessage(payload))));
        });
    }

    // ---- 2. exceptions ---------------------------------------------------------------------------------------------

    record SimpleTagged(@EventTag String id) {

    }

    static class InvalidTagMethod {

        @EventTag
        public String tag(String argument) {
            return argument;
        }
    }

    @Test
    void exceptionOfHookAndOfInspection() {
        var calls = new AtomicInteger();
        var resolver = Pr5387ProbeHooks.throwingHook(new IllegalStateException("hook failed"), calls);
        if (resolver == null) {
            System.out.println("PROBE hook-exception " + Pr5387ProbeHooks.SIDE + " -> n/a");
        } else {
            for (int i = 1; i <= 3; i++) {
                System.out.println("PROBE hook-exception event " + i + " -> " + outcome(resolver, new SimpleTagged("x")));
            }
            System.out.println("PROBE hook-exception hook calls after 3 events -> " + calls.get());
        }
        var plain = new AnnotationBasedTagResolver();
        for (int i = 1; i <= 2; i++) {
            System.out.println("PROBE inspection-exception (method with parameter) event " + i + " -> "
                                       + outcome(plain, new InvalidTagMethod()));
        }
    }

    // ---- 3. concurrent first resolution -----------------------------------------------------------------------------

    @Test
    void concurrentFirstResolutionOfOnePayloadType() throws Exception {
        int rounds = 30;
        int threads = 32;
        int roundsWithExtraCalls = 0;
        int roundsWithDifferentReaders = 0;
        int maxCalls = 0;
        for (int round = 0; round < rounds; round++) {
            var calls = new AtomicInteger();
            var ids = new AtomicInteger();
            var resolver = Pr5387ProbeHooks.countingHook(calls, ids::incrementAndGet);
            if (resolver == null) {
                System.out.println("PROBE race " + Pr5387ProbeHooks.SIDE + " -> n/a");
                return;
            }
            var start = new CountDownLatch(1);
            var seen = ConcurrentHashMap.<String>newKeySet();
            var workers = new ArrayList<Thread>();
            for (int t = 0; t < threads; t++) {
                var worker = new Thread(() -> {
                    try {
                        start.await();
                        resolver.resolve(asEventMessage(new SimpleTagged("x")))
                                .forEach(tag -> seen.add(tag.value()));
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                });
                worker.start();
                workers.add(worker);
            }
            start.countDown();
            for (Thread worker : workers) {
                worker.join(10_000);
            }
            // after the race every later event must use the same reader as the threads did
            resolver.resolve(asEventMessage(new SimpleTagged("x"))).forEach(tag -> seen.add(tag.value()));
            maxCalls = Math.max(maxCalls, calls.get());
            if (calls.get() > 1) {
                roundsWithExtraCalls++;
            }
            if (seen.size() > 1) {
                roundsWithDifferentReaders++;
            }
        }
        System.out.println("PROBE race " + Pr5387ProbeHooks.SIDE + " sleep=" + Long.getLong("probe.sleep", 5)
                                   + "ms rounds=" + rounds + " threads=" + threads
                                   + " (+1 event after) -> rounds with >1 hook call: " + roundsWithExtraCalls
                                   + ", max hook calls in a round: " + maxCalls
                                   + ", rounds where events saw >1 reader: " + roundsWithDifferentReaders);
    }

    // ---- 4. class unloading -----------------------------------------------------------------------------------------

    @Test
    void payloadClassOfThrowawayLoaderUnloads() throws Exception {
        report("default resolver", new AnnotationBasedTagResolver());
        var capturing = Pr5387ProbeHooks.capturingThis();
        if (capturing != null) {
            report("subclass whose reader captures this", capturing);
        }
    }

    private static void report(String name, AnnotationBasedTagResolver resolver) throws Exception {
        var loader = payloadInThrowawayLoader(resolver);
        System.out.println("PROBE unload payload loader, " + name + ", resolver still in use -> unloaded="
                                   + cleared(loader) + " (resolver " + resolver.getClass().getSimpleName() + ")");
    }

    private static WeakReference<ClassLoader> payloadInThrowawayLoader(AnnotationBasedTagResolver resolver)
            throws Exception {
        var loader = new ChildFirstLoader(Pr5387UnloadPayload.class.getName());
        var type = loader.loadClass(Pr5387UnloadPayload.class.getName());
        if (type == Pr5387UnloadPayload.class) {
            throw new IllegalStateException("payload not loaded by the throwaway loader");
        }
        Object payload = type.getConstructor().newInstance();
        System.out.println("PROBE unload tags -> " + sorted(resolver.resolve(asEventMessage(payload))));
        return new WeakReference<>(loader);
    }

    record AppPayload(@EventTag String id) {

    }

    @Test
    void subclassOfThrowawayLoaderUnloadsWhilePayloadTypeLives() throws Exception {
        var classNames = Pr5387ProbeHooks.throwawayResolverClassNames();
        if (classNames.length == 0) {
            System.out.println("PROBE unload resolver loader " + Pr5387ProbeHooks.SIDE + " -> n/a");
            return;
        }
        for (String className : classNames) {
            var loader = resolverInThrowawayLoader(className);
            System.out.println("PROBE unload resolver loader " + Pr5387ProbeHooks.SIDE + " "
                                       + className.substring(className.lastIndexOf('$') + 1)
                                       + ", payload type in app loader still used -> unloaded=" + cleared(loader));
        }
        // keep the payload type reachable until here
        System.out.println("PROBE unload app payload still here -> " + AppPayload.class.getSimpleName());
    }

    private static WeakReference<ClassLoader> resolverInThrowawayLoader(String className) throws Exception {
        var loader = new ChildFirstLoader(className);
        var type = loader.loadClass(className);
        if (type.getClassLoader() != loader) {
            throw new IllegalStateException("resolver not loaded by the throwaway loader");
        }
        var resolver = (AnnotationBasedTagResolver) type.getConstructor().newInstance();
        System.out.println("PROBE unload resolver tags -> " + sorted(resolver.resolve(asEventMessage(new AppPayload("a-1")))));
        return new WeakReference<>(loader);
    }

    record ManyResolversPayload(@EventTag String id) {

    }

    @Test
    void shortLivedResolversAreCollectedWhilePayloadTypeLives() throws Exception {
        report(1000, "default resolver", AnnotationBasedTagResolver::new);
        if (Pr5387ProbeHooks.capturingThis() != null) {
            report(1000, "subclass whose reader captures this", Pr5387ProbeHooks::capturingThis);
        }
    }

    private static void report(int count, String name,
                               java.util.function.Supplier<AnnotationBasedTagResolver> resolvers)
            throws InterruptedException {
        var references = new ArrayList<WeakReference<AnnotationBasedTagResolver>>();
        for (int i = 0; i < count; i++) {
            var resolver = resolvers.get();
            resolver.resolve(asEventMessage(new ManyResolversPayload("m-" + i)));
            references.add(new WeakReference<>(resolver));
        }
        cleared(references.get(count - 1));
        cleared(new WeakReference<>(new Object()));
        long alive = references.stream().filter(reference -> reference.get() != null).count();
        System.out.println("PROBE many resolvers " + name + ": " + count + " created, each resolved one event,"
                                   + " dropped -> still reachable: " + alive);
    }

    // ---- helpers ------------------------------------------------------------------------------------------------------

    private static boolean cleared(WeakReference<?> reference) throws InterruptedException {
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

    private static String outcome(AnnotationBasedTagResolver resolver, Object payload) {
        try {
            EventMessage event = asEventMessage(payload);
            return "tags " + sorted(resolver.resolve(event));
        } catch (RuntimeException e) {
            return e.getClass().getSimpleName() + (e.getCause() != null ? " caused by "
                    + e.getCause().getClass().getSimpleName() : "") + ": " + e.getMessage();
        }
    }

    private static List<String> sorted(Set<Tag> tags) {
        return tags.stream().map(tag -> tag.key() + "=" + tag.value()).sorted().toList();
    }

    /** Defines the named classes itself from the bytes of the test classes, and delegates everything else. */
    static class ChildFirstLoader extends ClassLoader {

        private final Set<String> names;

        ChildFirstLoader(String... names) {
            super(Pr5387RecheckCoreProbeTest.class.getClassLoader());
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
