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

package org.axonframework.eventsourcing.eventstore;

import org.axonframework.common.TypeReference;
import org.axonframework.conversion.ConversionException;
import org.axonframework.conversion.Converter;
import org.axonframework.eventsourcing.snapshot.api.Snapshot;
import org.axonframework.messaging.core.MessageType;
import org.axonframework.messaging.core.QualifiedName;
import org.axonframework.messaging.core.VersionedType;
import org.junit.jupiter.api.*;

import java.lang.reflect.Type;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Test class validating the {@link SnapshotEventMessage}.
 *
 * @author John Hendrikx
 */
class SnapshotEventMessageTest {

    private static final QualifiedName NAME = new QualifiedName("account");
    private static final Snapshot SNAPSHOT =
        new Snapshot(new GlobalIndexPosition(42), "1.0.0", "state", Instant.EPOCH, Map.of("source", "store"));

    @Test
    void shouldHaveTheSameTypeForEverySnapshot() {
        // given
        SnapshotEventMessage message = new SnapshotEventMessage(NAME, SNAPSHOT);
        SnapshotEventMessage other = new SnapshotEventMessage(new QualifiedName("customer"), SNAPSHOT);

        // when / then
        assertThat(message.type()).isEqualTo(new MessageType(SnapshotEventMessage.class));
        assertThat(other.type()).isEqualTo(message.type());
    }

    @Test
    void shouldCarryTheNameItWasFoundUnderAndItsVersionAsSnapshotType() {
        // when
        SnapshotEventMessage message = new SnapshotEventMessage(NAME, SNAPSHOT);

        // then
        assertThat(message.snapshotType()).isEqualTo(VersionedType.of(NAME, "1.0.0"));
        assertThat(message.payload()).isSameAs(SNAPSHOT);
    }

    @Test
    void shouldRejectANullQualifiedName() {
        assertThatThrownBy(() -> new SnapshotEventMessage(null, SNAPSHOT))
            .isInstanceOf(NullPointerException.class);
    }

    @Test
    void shouldRejectANullSnapshot() {
        assertThatThrownBy(() -> new SnapshotEventMessage(NAME, null))
            .isInstanceOf(NullPointerException.class);
    }

    @Test
    void preservesSnapshotAndMessageIdentityAcrossMetadataAndConverterChanges() {
        SnapshotEventMessage original = new SnapshotEventMessage(NAME, SNAPSHOT);
        SnapshotEventMessage replaced = original.andMetadata(Map.of("old", "value"))
                                                .withMetadata(Map.of("key", "value"));
        SnapshotEventMessage merged = replaced.andMetadata(Map.of("extra", "entry"));
        SnapshotEventMessage updated = merged.withConverter(mock(Converter.class));

        for (SnapshotEventMessage copy : List.of(replaced, merged, updated)) {
            assertSameIdentity(copy, original);
            assertThat(copy.payload()).isSameAs(SNAPSHOT);
        }
        assertThat(original.metadata()).isEmpty();
        assertThat(replaced.metadata()).isEqualTo(Map.of("key", "value"));
        assertThat(merged.metadata()).isEqualTo(Map.of("key", "value", "extra", "entry"));
        assertThat(updated.metadata()).isEqualTo(merged.metadata());
        assertThat(merged.withMetadata(merged.metadata())).isSameAs(merged);
        assertThat(merged.andMetadata(Map.of())).isSameAs(merged);
    }

    @Test
    void payloadAsConvertsTheSnapshotStateWithTheAttachedConverter() {
        Converter converter = mock(Converter.class);
        when(converter.convert(SNAPSHOT.payload(), (Type) Integer.class)).thenReturn(42);
        SnapshotEventMessage message = new SnapshotEventMessage(NAME, SNAPSHOT).withConverter(converter);

        assertThat(message.payloadAs(Integer.class)).isEqualTo(42);
        assertThat(message.andMetadata(Map.of("key", "value")).payloadAs(Integer.class)).isEqualTo(42);
        assertThatThrownBy(() -> message.withConverter(null).payloadAs(Integer.class))
            .isInstanceOf(ConversionException.class);
    }

    @Test
    void withConvertedPayloadConvertsTheSnapshotStateAndKeepsTheRest() {
        Type target = new TypeReference<List<String>>() { }.getType();
        Converter converter = mock(Converter.class);
        when(converter.convert(SNAPSHOT.payload(), target)).thenReturn(List.of("converted"));
        SnapshotEventMessage original = new SnapshotEventMessage(NAME, SNAPSHOT)
            .withMetadata(Map.of("source", "message"));

        SnapshotEventMessage converted = original.withConvertedPayload(target, converter);

        assertSameIdentity(converted, original);
        assertThat(converted.payload()).isEqualTo(SNAPSHOT.payload(List.of("converted")));
        assertThat(converted.metadata()).isEqualTo(Map.of("source", "message"));
        assertThat(original.payload()).isSameAs(SNAPSHOT);
    }

    @Test
    void withConvertedPayloadReturnsTheSameMessageWhenTheStateAlreadyMatches() {
        SnapshotEventMessage message = new SnapshotEventMessage(NAME, SNAPSHOT);

        assertThat(message.withConvertedPayload(String.class, mock(Converter.class))).isSameAs(message);
    }

    @Test
    void payloadTypeIsTheSnapshot() {
        assertThat(new SnapshotEventMessage(NAME, SNAPSHOT).payloadType()).isEqualTo(Snapshot.class);
    }

    private static void assertSameIdentity(SnapshotEventMessage actual, SnapshotEventMessage expected) {
        assertThat(actual.identifier()).isEqualTo(expected.identifier());
        assertThat(actual.type()).isEqualTo(expected.type());
        assertThat(actual.timestamp()).isEqualTo(expected.timestamp());
        assertThat(actual.snapshotType()).isEqualTo(expected.snapshotType());
    }
}
