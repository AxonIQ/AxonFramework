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

package org.axonframework.messaging.eventhandling.processing.streaming.pooled;

import org.axonframework.common.configuration.AxonConfiguration;
import org.axonframework.messaging.core.configuration.MessagingConfigurer;
import org.axonframework.messaging.core.unitofwork.ProcessingContext;
import org.axonframework.messaging.eventhandling.AsyncInMemoryStreamableEventSource;
import org.axonframework.messaging.eventhandling.EventTestUtils;
import org.axonframework.messaging.eventhandling.annotation.EventHandler;
import org.axonframework.messaging.eventhandling.configuration.EventProcessorModule;
import org.axonframework.messaging.eventhandling.processing.EventProcessor;
import org.axonframework.messaging.eventhandling.processing.streaming.segmenting.Segment;
import org.axonframework.messaging.eventhandling.processing.streaming.token.store.inmemory.InMemoryTokenStore;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * Probe: one event, handled and committed by one of four segments, is handled again once the four segments are merged
 * back into one with three explicit merges. No release, no concurrency: the second merge stores a nested
 * {@code MergedTrackingToken} and the work package of the merged segment does not narrow it.
 */
class NestedMergeDuplicateHandlingProbeTest {

    private static final String NAME = "nested-merge";
    private static final Duration WAIT = Duration.ofSeconds(10);
    private final AsyncInMemoryStreamableEventSource source = new AsyncInMemoryStreamableEventSource(false, false);
    private final List<String> committedBy = new CopyOnWriteArrayList<>();
    private AxonConfiguration config;

    @AfterEach
    void close() {
        config.shutdown();
    }

    private PooledStreamingEventProcessor fourSegments() {
        var module = EventProcessorModule.pooledStreaming(NAME)
                                         .eventHandlingComponents(c -> c.autodetected("handler", cfg -> new Handler()))
                                         .customized((cfg, c) -> c.eventSource(source)
                                                                  .tokenStore(new InMemoryTokenStore())
                                                                  .initialSegmentCount(4)
                                                                  .tokenClaimInterval(25));
        config = MessagingConfigurer.create()
                                    .eventProcessing(ep -> ep.pooledStreaming(ps -> ps.processor(module)))
                                    .build();
        config.start();
        var processor = (PooledStreamingEventProcessor) config.getComponents(EventProcessor.class).get(NAME);
        await().atMost(WAIT).until(() -> processor.processingStatus().size() == 4);
        return processor;
    }

    private static boolean merge(PooledStreamingEventProcessor processor, int segmentId) {
        return processor.mergeSegment(segmentId).orTimeout(10, TimeUnit.SECONDS).join();
    }

    private static void settle() {
        try {
            Thread.sleep(1000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @Test
    void oneMergeDoesNotHandleTheEventAgain() {
        // given - one event, handled and committed by one of the four segments
        var processor = fourSegments();
        source.publishMessage(EventTestUtils.asEventMessage("event"));
        await().atMost(WAIT).until(() -> committedBy.size() == 1);
        int handlingSegment = Integer.parseInt(committedBy.getFirst().split("/")[0]);

        // when - the handling segment is merged with its sibling
        boolean merged = merge(processor, handlingSegment);
        await().atMost(WAIT).until(() -> processor.processingStatus().size() == 3);
        settle();

        // then
        System.out.println("PROBE oneMerge merged=" + merged + " committedBy=" + committedBy);
        assertThat(committedBy).hasSize(1);
    }

    @Test
    void threeMergesIntoOneSegmentDoNotHandleTheEventAgain() {
        // given - one event, handled and committed by one of the four segments
        var processor = fourSegments();
        source.publishMessage(EventTestUtils.asEventMessage("event"));
        await().atMost(WAIT).until(() -> committedBy.size() == 1);
        int handlingSegment = Integer.parseInt(committedBy.getFirst().split("/")[0]);
        int otherPair = (handlingSegment % 2) ^ 1;

        // when - both pairs are merged, then the two halves
        boolean first = merge(processor, handlingSegment);
        boolean second = merge(processor, otherPair);
        boolean third = merge(processor, 0);
        await().atMost(WAIT).until(() -> processor.processingStatus().size() == 1);
        settle();

        // then
        System.out.println("PROBE threeMerges merged=" + List.of(first, second, third)
                                   + " committedBy=" + committedBy);
        assertThat(committedBy).hasSize(1);
    }

    private class Handler {

        @EventHandler
        void on(String event, ProcessingContext context) {
            String segment = Segment.fromContext(context).map(s -> s.getSegmentId() + "/" + s.getMask()).orElse("?");
            context.runOnAfterCommit(c -> committedBy.add(segment));
        }
    }
}
