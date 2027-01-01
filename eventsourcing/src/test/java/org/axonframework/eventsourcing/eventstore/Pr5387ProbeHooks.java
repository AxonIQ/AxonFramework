package org.axonframework.eventsourcing.eventstore;

import org.jspecify.annotations.Nullable;

import java.lang.reflect.Member;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.function.IntSupplier;

/**
 * Side-specific hooks, b87991de24: valueReaderOf(Member), called while the payload type is inspected.
 */
final class Pr5387ProbeHooks {

    static final String SIDE = "pr b87991de24 (valueReaderOf)";

    static AnnotationBasedTagResolver throwingHook(RuntimeException failure, AtomicInteger calls) {
        return new AnnotationBasedTagResolver() {
            @Override
            protected Function<Object, @Nullable Object> valueReaderOf(Member member) {
                calls.incrementAndGet();
                throw failure;
            }
        };
    }

    static AnnotationBasedTagResolver countingHook(AtomicInteger calls, IntSupplier readerId) {
        return new AnnotationBasedTagResolver() {
            @Override
            protected Function<Object, @Nullable Object> valueReaderOf(Member member) {
                calls.incrementAndGet();
                // widen the window in which other threads inspect the same payload type
                try {
                    Thread.sleep(Long.getLong("probe.sleep", 5));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                var id = "reader-" + readerId.getAsInt();
                return payload -> id;
            }
        };
    }

    static AnnotationBasedTagResolver capturingThis() {
        return new CapturingResolver();
    }

    static String[] throwawayResolverClassNames() {
        return new String[]{CapturingResolver.class.getName(), NonCapturingResolver.class.getName()};
    }

    /** Returns a lambda that captures nothing: its class is still defined by the subclass' class loader. */
    public static class NonCapturingResolver extends AnnotationBasedTagResolver {

        @Override
        protected Function<Object, @Nullable Object> valueReaderOf(Member member) {
            return payload -> "constant";
        }
    }

    /** Converts through an instance method, so the returned function captures this resolver. */
    public static class CapturingResolver extends AnnotationBasedTagResolver {

        @Override
        protected Function<Object, @Nullable Object> valueReaderOf(Member member) {
            var valueReader = super.valueReaderOf(member);
            return payload -> convert(valueReader.apply(payload));
        }

        private Object convert(@Nullable Object value) {
            return "converted-" + value;
        }
    }
}
