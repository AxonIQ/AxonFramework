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
import org.axonframework.common.TypeReference;
import org.axonframework.common.annotation.Internal;
import org.axonframework.conversion.CachingSupplier;
import org.axonframework.conversion.ConversionException;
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
import java.util.function.Supplier;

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
 * Inherited {@link #payloadAs(Class)} and {@link #withConvertedPayload(Type, Converter)} operations convert the
 * outer {@link Snapshot}. Use {@link #withConvertedSnapshotPayload(Type)} to convert the state inside it.
 *
 * @author John Hendrikx
 * @since 5.1.0
 */
@Internal
public class SnapshotEventMessage extends GenericEventMessage {

    private static final MessageType TYPE = new MessageType(SnapshotEventMessage.class);

    private final VersionedType snapshotType;
    private final @Nullable Converter converter;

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
        this(qualifiedName, snapshot, null);
    }

    /**
     * Constructs a snapshot message with an optional converter.
     *
     * @param qualifiedName the name the snapshot was found under
     * @param snapshot the stored snapshot
     * @param converter the converter to attach, or {@code null} if unavailable
     * @throws NullPointerException if the qualified name or snapshot is {@code null}
     */
    public SnapshotEventMessage(QualifiedName qualifiedName, Snapshot snapshot, @Nullable Converter converter) {
        super(new GenericMessage(TYPE, Objects.requireNonNull(snapshot, "The snapshot parameter cannot be null."))
                  .withConverter(converter), ClockUtils.instant());
        this.converter = converter;

        this.snapshotType = VersionedType.of(
            Objects.requireNonNull(qualifiedName, "The qualifiedName parameter cannot be null."),
            snapshot.version()
        );
    }

    private SnapshotEventMessage(Message delegate, Supplier<Instant> timestampSupplier, VersionedType snapshotType,
                                 @Nullable Converter converter) {
        super(delegate, timestampSupplier);
        this.snapshotType = snapshotType;
        this.converter = converter;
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
        return (Snapshot) super.payload();
    }

    /**
     * Returns the converter configured for this message.
     *
     * @return the attached converter, or {@code null} if none is configured
     */
    public @Nullable Converter converter() {
        return converter;
    }

    @Override
    public SnapshotEventMessage withConverter(@Nullable Converter converter) {
        if (this.converter == converter) {
            return this;
        }
        Message updated = ((GenericMessage) delegate()).withConverter(converter);
        return copy(updated, converter);
    }

    @Override
    public SnapshotEventMessage withMetadata(Map<String, String> metadata) {
        if (metadata().equals(metadata)) {
            return this;
        }
        return copy(delegate().withMetadata(metadata), converter);
    }

    @Override
    public SnapshotEventMessage andMetadata(Map<String, String> metadata) {
        if (metadata == null || metadata.isEmpty() || metadata().equals(metadata)) {
            return this;
        }
        return copy(delegate().andMetadata(metadata), converter);
    }

    /**
     * Converts the state inside the snapshot using the attached converter.
     *
     * @param type the target state type
     * @return a message containing the converted state, or this message if unchanged
     * @throws ConversionException if conversion is required but no converter is attached or conversion fails
     */
    public SnapshotEventMessage withConvertedSnapshotPayload(Type type) {
        return withConvertedSnapshotPayload(type, converter);
    }

    /**
     * Converts the state inside the snapshot without changing the attached converter.
     *
     * @param type the target state type
     * @param converter the converter for this operation, which may be {@code null} for compatible state
     * @return a message containing the converted state, or this message if unchanged
     * @throws ConversionException if conversion is required but no converter is supplied or conversion fails
     */
    public SnapshotEventMessage withConvertedSnapshotPayload(Type type, @Nullable Converter converter) {
        Object state = payload().payload();
        if (type instanceof Class<?> target && target.isInstance(state)) {
            return this;
        }
        if (converter == null) {
            if (TypeReference.fromType(type).getTypeAsClass().isInstance(state)) {
                return this;
            }
            throw new ConversionException("Cannot convert " + state.getClass() + " to " + type + " without a converter.");
        }
        Object converted = converter.convert(state, type);
        if (converted == state) {
            return this;
        }
        Message updated = new GenericMessage(identifier(), type(), payload().payload(converted), metadata())
            .withConverter(this.converter);
        return copy(updated, this.converter);
    }

    private SnapshotEventMessage copy(Message delegate, @Nullable Converter converter) {
        return new SnapshotEventMessage(delegate, CachingSupplier.of(timestamp()), snapshotType, converter);
    }
}
