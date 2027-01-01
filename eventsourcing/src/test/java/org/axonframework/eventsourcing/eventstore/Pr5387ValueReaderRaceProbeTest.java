package org.axonframework.eventsourcing.eventstore;

import org.axonframework.eventsourcing.annotation.EventTag;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.*;

import java.lang.reflect.Member;
import java.util.ArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;
import static org.axonframework.messaging.eventhandling.EventTestUtils.asEventMessage;

/**
 * Fails at b87991de24: the valueReaderOf Javadoc says it "is called once for each tagged member while the payload type
 * is inspected", but threads that resolve the first events of one payload type at the same time each inspect it. Only
 * one result is kept, so all events use the same reader. 88e376f211 has no such claim (readValue ran per event).
 */
class Pr5387ValueReaderRaceProbeTest {

    record RacePayload(@EventTag String id) {

    }

    @Test
    void valueReaderOfIsCalledOncePerTaggedMemberWhenThreadsResolveTheFirstEventsTogether() throws Exception {
        int maxCalls = 0;
        for (int round = 0; round < 30; round++) {
            var calls = new AtomicInteger();
            var resolver = new AnnotationBasedTagResolver() {
                @Override
                protected Function<Object, @Nullable Object> valueReaderOf(Member member) {
                    calls.incrementAndGet();
                    return super.valueReaderOf(member);
                }
            };
            var start = new CountDownLatch(1);
            var workers = new ArrayList<Thread>();
            for (int t = 0; t < 32; t++) {
                var worker = new Thread(() -> {
                    try {
                        start.await();
                        resolver.resolve(asEventMessage(new RacePayload("x")));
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
            maxCalls = Math.max(maxCalls, calls.get());
        }
        assertThat(maxCalls).as("most valueReaderOf calls for one tagged member in a round of 32 threads").isEqualTo(1);
    }
}
