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
        Converter first = mock(Converter.class);
        Converter second = mock(Converter.class);
        SnapshotEventMessage original = new SnapshotEventMessage(NAME, SNAPSHOT, first);
        SnapshotEventMessage replaced = original.andMetadata(Map.of("old", "value"))
                                                .withMetadata(Map.of("key", "value"));
        SnapshotEventMessage merged = replaced.andMetadata(Map.of("extra", "entry"));
        SnapshotEventMessage updated = merged.withConverter(second);
        SnapshotEventMessage cleared = updated.withConverter(null);

        for (SnapshotEventMessage copy : List.of(replaced, merged, updated, cleared)) {
            assertThat(copy.identifier()).isEqualTo(original.identifier());
            assertThat(copy.type()).isEqualTo(original.type());
            assertThat(copy.timestamp()).isEqualTo(original.timestamp());
            assertThat(copy.snapshotType()).isEqualTo(VersionedType.of(NAME, SNAPSHOT.version()));
            assertThat(copy.payload()).isSameAs(SNAPSHOT);
        }
        assertThat(original.metadata()).isEmpty();
        assertThat(replaced.metadata()).isEqualTo(Map.of("key", "value"));
        assertThat(replaced.converter()).isSameAs(first);
        assertThat(merged.metadata()).isEqualTo(Map.of("key", "value", "extra", "entry"));
        assertThat(merged.converter()).isSameAs(first);
        assertThat(merged.withMetadata(merged.metadata())).isSameAs(merged);
        assertThat(merged.andMetadata(Map.of())).isSameAs(merged);
        assertThat(merged.andMetadata(merged.metadata())).isSameAs(merged);
        assertThat(updated.converter()).isSameAs(second);
        assertThat(cleared.converter()).isNull();
        assertThatThrownBy(() -> cleared.payloadAs(String.class)).isInstanceOf(ConversionException.class);
    }

    @Test
    void convertsNestedStateWithAttachedOrExplicitConverterPreservingBothSetsOfMetadata() {
        Type target = new TypeReference<List<String>>() { }.getType();
        Converter attached = mock(Converter.class);
        Converter explicit = mock(Converter.class);
        when(attached.convert(SNAPSHOT.payload(), target)).thenReturn(List.of("attached"));
        when(explicit.convert(SNAPSHOT.payload(), target)).thenReturn(List.of("explicit"));
        SnapshotEventMessage original = new SnapshotEventMessage(NAME, SNAPSHOT)
            .withConverter(attached).withMetadata(Map.of("source", "message"));

        SnapshotEventMessage converted = original.withConvertedSnapshotPayload(target, explicit);

        assertThat(converted.payload()).isEqualTo(SNAPSHOT.payload(List.of("explicit")));
        assertThat(converted.converter()).isSameAs(attached);
        assertThat(converted.identifier()).isEqualTo(original.identifier());
        assertThat(converted.type()).isEqualTo(original.type());
        assertThat(converted.timestamp()).isEqualTo(original.timestamp());
        assertThat(converted.snapshotType()).isEqualTo(original.snapshotType());
        assertThat(converted.metadata()).isEqualTo(Map.of("source", "message"));
        assertThat(original.payload()).isSameAs(SNAPSHOT);
        assertThat(original.withConvertedSnapshotPayload(target).payload())
            .isEqualTo(SNAPSHOT.payload(List.of("attached")));
    }

    @Test
    void requiresAConverterOnlyForIncompatibleState() {
        SnapshotEventMessage message = new SnapshotEventMessage(NAME, SNAPSHOT);
        assertThat(message.converter()).isNull();
        assertThat(message.withConvertedSnapshotPayload(CharSequence.class)).isSameAs(message);
        assertThatThrownBy(() -> message.withConvertedSnapshotPayload(Integer.class))
            .isInstanceOf(ConversionException.class);
    }

    @Test
    void propagatesConversionFailuresAndRejectsNullState() {
        Converter converter = mock(Converter.class);
        ConversionException failure = new ConversionException("invalid state");
        when(converter.convert(SNAPSHOT.payload(), (Type) Integer.class)).thenThrow(failure).thenReturn(null);
        SnapshotEventMessage message = new SnapshotEventMessage(NAME, SNAPSHOT, converter);

        assertThatThrownBy(() -> message.withConvertedSnapshotPayload(Integer.class)).isSameAs(failure);
        assertThatThrownBy(() -> message.withConvertedSnapshotPayload(Integer.class))
            .isInstanceOf(NullPointerException.class);
    }

    @Test
    void inheritedConversionUsesTheOuterSnapshot() {
        Converter converter = mock(Converter.class);
        when(converter.convert(SNAPSHOT, (Type) String.class)).thenReturn("outer");
        SnapshotEventMessage message = new SnapshotEventMessage(NAME, SNAPSHOT, converter);

        assertThat(message.payloadAs(String.class)).isEqualTo("outer");
        assertThat(message.withConvertedPayload(String.class, converter).payload()).isEqualTo("outer");
    }
}
