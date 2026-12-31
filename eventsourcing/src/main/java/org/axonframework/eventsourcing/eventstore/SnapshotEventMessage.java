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

import org.axonframework.common.ClockUtils;
import org.axonframework.common.annotation.Internal;
import org.axonframework.conversion.Converter;
import org.axonframework.eventsourcing.snapshot.api.Snapshot;
import org.axonframework.messaging.core.GenericMessage;
import org.axonframework.messaging.core.Message;
import org.axonframework.messaging.core.MessageType;
import org.axonframework.messaging.core.QualifiedName;
import org.axonframework.messaging.core.VersionedType;
import org.axonframework.messaging.eventhandling.GenericEventMessage;
import org.jspecify.annotations.Nullable;

import java.lang.reflect.Type;
import java.time.Instant;
import java.util.Map;
import java.util.Objects;

/**
 * Message containing a snapshot.
 * <p>
 * This message can be emitted when calling {@link EventStoreTransaction#source(SourcingCondition)}
 * when using the {@link SourcingStrategy.Snapshot snapshot sourcing strategy} and a suitable snapshot
 * was available.
 * <p>
 * The {@link #type()} of this message is the same for every snapshot, so it is never mistaken for an event type. The
 * type of the snapshot itself is available separately, as its {@link #snapshotType() snapshot type}.
 * <p>
 * The {@link #payload() payload} is the {@link Snapshot} as a whole. The conversion operations, such as
 * {@link #payloadAs(Class)} and {@link #withConvertedPayload(Type, Converter)}, act on the state inside it, as that is
 * the part a {@link Converter} can convert.
 *
 * @author John Hendrikx
 * @since 5.1.0
 */
@Internal
public class SnapshotEventMessage extends GenericEventMessage {

    private static final MessageType TYPE = new MessageType(SnapshotEventMessage.class);

    private final Snapshot snapshot;
    private final VersionedType snapshotType;

    /**
     * Constructs a new instance.
     * <p>
     * The {@link #snapshotType() snapshot type} of this message describes the snapshot as it was stored, combining
     * the {@link QualifiedName} it was found under with the {@link Snapshot#version() version} it carries. This is
     * what allows a snapshot taken under an older name or version to be recognized and transformed, rather than only
     * compared against the type an entity is currently declared with.
     *
     * @param qualifiedName the name the snapshot was found under, cannot be {@code null}
     * @param snapshot      the snapshot, cannot be {@code null}
     * @throws NullPointerException when any argument is {@code null}
     * @since 5.4.3
     */
    public SnapshotEventMessage(QualifiedName qualifiedName, Snapshot snapshot) {
        this(
            new GenericMessage(TYPE, Objects.requireNonNull(snapshot, "The snapshot parameter cannot be null.").payload()),
            ClockUtils.instant(),
            snapshot,
            VersionedType.of(
                Objects.requireNonNull(qualifiedName, "The qualifiedName parameter cannot be null."),
                snapshot.version()
            )
        );
    }

    /*
     * The delegate holds the state inside the snapshot, so that all conversion is done by the delegate.
     */
    private SnapshotEventMessage(Message delegate, Instant timestamp, Snapshot snapshot, VersionedType snapshotType) {
        super(delegate, timestamp);
        this.snapshot = snapshot;
        this.snapshotType = snapshotType;
    }

    /**
     * Returns the type of this snapshot: the name it was found under, together with its
     * {@link Snapshot#version() version}.
     * <p>
     * This is the stored identity of the snapshot, which may differ from the type it is used for when the snapshot was
     * taken under an older name or version.
     *
     * @return the snapshot type, never {@code null}
     * @since 5.4.3
     */
    public VersionedType snapshotType() {
        return snapshotType;
    }

    @Override
    public Snapshot payload() {
        return snapshot;
    }

    @Override
    public Class<?> payloadType() {
        return Snapshot.class;
    }

    @Override
    public SnapshotEventMessage withMetadata(Map<String, String> metadata) {
        if (metadata().equals(metadata)) {
            return this;
        }
        return copy(delegate().withMetadata(metadata), snapshot);
    }

    @Override
    public SnapshotEventMessage andMetadata(Map<String, String> metadata) {
        //noinspection ConstantConditions
        if (metadata == null || metadata.isEmpty() || metadata().equals(metadata)) {
            return this;
        }
        return copy(delegate().andMetadata(metadata), snapshot);
    }

    /**
     * {@inheritDoc}
     * <p>
     * Converts the state inside the {@link Snapshot}. The position, version, timestamp and metadata of the snapshot are
     * left as they are.
     */
    @Override
    public SnapshotEventMessage withConvertedPayload(Type type, Converter converter) {
        Message converted = delegate().withConvertedPayload(type, converter);
        if (converted == delegate()) {
            return this;
        }
        return copy(converted, snapshot.payload(converted.payload()));
    }

    @Override
    public SnapshotEventMessage withConverter(@Nullable Converter converter) {
        Message updated = delegate() instanceof GenericMessage gm
                ? gm.withConverter(converter)
                : delegate();
        return copy(updated, snapshot);
    }

    private SnapshotEventMessage copy(Message delegate, Snapshot snapshot) {
        return new SnapshotEventMessage(delegate, timestamp(), snapshot, snapshotType);
    }
}
