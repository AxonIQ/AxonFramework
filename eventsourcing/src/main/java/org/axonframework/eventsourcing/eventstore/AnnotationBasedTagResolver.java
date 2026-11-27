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

import org.axonframework.common.ReflectionUtils;
import org.axonframework.common.annotation.AnnotationUtils;
import org.axonframework.common.property.DirectlyAccessedProperty;
import org.axonframework.common.property.Property;
import org.axonframework.common.property.PropertyAccessStrategy;
import org.axonframework.eventsourcing.annotation.EventTag;
import org.axonframework.eventsourcing.annotation.EventTags;
import org.axonframework.messaging.eventhandling.EventMessage;
import org.axonframework.messaging.eventstreaming.Tag;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.lang.invoke.MethodHandles;
import java.lang.reflect.AnnotatedElement;
import java.lang.reflect.Field;
import java.lang.reflect.Member;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.StreamSupport;

import static java.lang.String.format;
import static org.axonframework.common.ReflectionUtils.getMemberValue;

/**
 * Implementation of {@link TagResolver} that processes {@link EventTag} and {@link EventTags} annotation on fields and
 * methods of event payload objects to create {@link Tag} instances. Supports inherited fields and methods.
 * <p>
 * The {@link EventTag} annotation can be used in two ways:
 * <ul>
 *     <li>Directly on fields and methods using the repeatable syntax:
 *         <pre>
 *         {@literal @}EventTag
 *         {@literal @}EventTag(key = "identifier")
 *         private String id;
 *         </pre>
 *     </li>
 *     <li>Using the container annotation {@link EventTags}:
 *         <pre>
 *         {@literal @}EventTags({
 *             {@literal @}EventTag,
 *             {@literal @}EventTag(key = "identifier")
 *         })
 *         private String id;
 *         </pre>
 *     </li>
 * </ul>
 * Both approaches are equivalent and will produce the same tags.
 * <p>
 * Besides direct use, the {@link EventTag} annotation is also detected when it is used as a meta-annotation, on any
 * level:
 * <pre>
 * {@literal @}Retention(RetentionPolicy.RUNTIME)
 * {@literal @}Target({ElementType.FIELD, ElementType.METHOD})
 * {@literal @}EventTag(key = "orderId")
 * public {@literal @}interface OrderIdTag {
 * }
 *
 * {@literal @}OrderIdTag
 * private String id;
 * </pre>
 * Every occurrence of the {@link EventTag} annotation on a member, whether direct, repeated or meta-annotated,
 * results in tags for that member. An annotation meta-annotated with {@link EventTag} may declare a {@code key}
 * attribute itself, which then overrides the {@link EventTag#key()} of every {@link EventTag} meta-annotation on it.
 * <p>
 * The value of a tagged field is read through the {@link PropertyAccessStrategy}, by the name of the field. When a
 * strategy resolves a public accessor for that name, such as a JavaBean getter ({@code getId()}) or a record-style
 * accessor ({@code id()}), the value returned by that accessor is used, even if it differs from the raw field value.
 * With the default strategies, an accessor of a field {@code id} is any public instance method of the class declaring
 * the field, including inherited ones such as {@link Enum#name()}, named {@code id()} or {@code getId()}, without
 * parameters and not returning {@code void}. When both exist, {@code getId()} takes precedence over {@code id()}. The
 * field is read directly when no strategy resolves the property, for example for a private field without a public
 * accessor, when resolving the property fails, and when the strategies resolve a non-public field only to a public
 * field of the same name that it hides, such as a field of a superclass or an interface constant. This lets
 * language-specific strategies decide how a property is read. The {@code KotlinReflectPropertyAccessStrategy} of the
 * Kotlin extension, for example, reads a property typed as a Kotlin {@code value class} as an instance of that value
 * class, instead of the underlying value its backing field holds, so the tag value is the {@code toString()} of the
 * value class. Tagged methods are always invoked directly.
 * <p>
 * Reading a tagged field through its public accessor has the following consequences:
 * <ul>
 *     <li>The accessor determines the tag value. An accessor returning an {@link java.util.Optional} results in a tag
 *     holding the {@code toString()} of that {@code Optional}, an accessor formatting the field results in the
 *     formatted value, and an accessor returning {@code null} results in no tag.</li>
 *     <li>An exception thrown by the accessor results in a {@link TagResolutionException}.</li>
 *     <li>The property is resolved on the class declaring the tagged field, so only accessors that class declares or
 *     inherits count, whatever the visibility of the field. A tagged field of a superclass, including a protected or
 *     package-private one, is therefore read through an accessor of that superclass, or directly, and never through
 *     an accessor of the same name that only a subclass declares. An accessor of the superclass that a subclass
 *     overrides is invoked as usual, so the override provides the value.</li>
 * </ul>
 * <p>
 * With the Kotlin extension on the classpath, a property of a Kotlin class is read through the
 * {@code KotlinReflectPropertyAccessStrategy}, which takes precedence over the accessor strategies and reads the Kotlin
 * property itself, whatever its visibility. A private Kotlin property is therefore read from the property, even when
 * the class declares a public {@code getId()} function of the same name.
 * <p>
 * Reading a property through its getter also runs the checks of that getter. An uninitialized Kotlin
 * {@code lateinit} property is read through its getter when the strategy that resolves it uses one, which results in a
 * {@link TagResolutionException} rather than in no tag. An uninitialized private {@code lateinit} property has no
 * getter and still results in no tag.
 * <p>
 * The tagged fields and methods, and the accessors used to read tagged fields, are inspected once per payload type and
 * cached for subsequent resolutions. A {@link PropertyAccessStrategy} registered after a payload type was inspected is
 * therefore not used for that payload type.
 *
 * @author Mateusz Nowak
 * @see EventTag for more information on how to use the annotation
 * @see EventTags for more information on how to use the annotation
 * @since 5.0.0
 */
public class AnnotationBasedTagResolver implements TagResolver {

    private static final Logger logger = LoggerFactory.getLogger(MethodHandles.lookup().lookupClass());

    private static final Class<EventTag> EVENT_TAG_ANNOTATION = EventTag.class;
    private static final String KEY_ATTRIBUTE = "key";

    private final ClassValue<List<TaggedMember>> taggedMembersCache = new ClassValue<>() {
        @Override
        protected List<TaggedMember> computeValue(Class<?> payloadType) {
            return taggedMembersOf(payloadType);
        }
    };

    @Override
    public Set<Tag> resolve(EventMessage event) {
        Objects.requireNonNull(event, "Event cannot be null");
        var payload = event.payload();
        if (payload == null) {
            return Set.of();
        }
        return taggedMembersCache.get(payload.getClass())
                                 .stream()
                                 .flatMap(taggedMember -> tagsFrom(taggedMember, payload).stream())
                                 .collect(Collectors.toSet());
    }

    private List<TaggedMember> taggedMembersOf(Class<?> payloadType) {
        var taggedMembers = new ArrayList<TaggedMember>();
        for (Field field : ReflectionUtils.fieldsOf(payloadType)) {
            var keys = tagKeysOf(field);
            if (!keys.isEmpty()) {
                taggedMembers.add(new TaggedMember(field, field.getName(), keys, fieldReader(field)));
            }
        }
        for (Method method : ReflectionUtils.methodsOf(payloadType)) {
            var keys = tagKeysOf(method);
            if (!keys.isEmpty()) {
                assertValidTagMethod(method);
                taggedMembers.add(new TaggedMember(
                        method, getMemberIdentifierName(method), keys, payload -> getMemberValue(method, payload)
                ));
            }
        }
        return List.copyOf(taggedMembers);
    }

    private static List<String> tagKeysOf(AnnotatedElement member) {
        return AnnotationUtils.findAllAnnotationAttributes(member, EVENT_TAG_ANNOTATION)
                              .stream()
                              .map(attributes -> (String) attributes.get(KEY_ATTRIBUTE))
                              .distinct()
                              .toList();
    }

    /**
     * Returns the reader of the given tagged {@code field}. It reads the property with the field's name through the
     * {@link PropertyAccessStrategy}, so an accessor of that property takes precedence over the raw field value. The
     * property is resolved on the class declaring the field, so a field is never read through an unrelated property of
     * the same name declared by a subclass, while an accessor overridden by a subclass is still invoked on the payload.
     * When no strategy resolves the property, when resolving it fails, or when the strategies resolve a non-public
     * field only to a public field of the same name that it hides, such as a field of a superclass or an interface
     * constant, the field is read directly.
     *
     * @param field the tagged field to read
     * @return the reader of the value of the given {@code field}
     */
    private static ValueReader fieldReader(Field field) {
        Property<Object> property = propertyOf(field.getDeclaringClass(), field);
        if (property == null || readsHiddenField(property, field)) {
            return payload -> getMemberValue(field, payload);
        }
        return property::getValue;
    }

    // DirectPropertyAccessStrategy resolves only public fields, so for a non-public field it reads one that field hides
    private static boolean readsHiddenField(Property<Object> property, Field field) {
        return property instanceof DirectlyAccessedProperty<?> && !Modifier.isPublic(field.getModifiers());
    }

    private static @Nullable Property<Object> propertyOf(Class<?> type, Field field) {
        try {
            return PropertyAccessStrategy.getProperty(type, field.getName());
        } catch (RuntimeException e) {
            logger.warn(
                    "Failed to resolve the property for tagged field [{}] on [{}]. Reading the field directly.",
                    field.getName(), type.getName(), e
            );
            return null;
        }
    }

    private Set<Tag> tagsFrom(TaggedMember taggedMember, Object payload) {
        var member = taggedMember.member();
        try {
            Object value = taggedMember.reader().read(payload);
            if (value == null) {
                return Set.of();
            }

            var tags = new HashSet<Tag>();
            for (var key : taggedMember.keys()) {
                tags.addAll(createTagsForValue(value, taggedMember.name(), key));
            }
            return tags;
        } catch (Exception e) {
            throw new TagResolutionException(
                    "Failed to resolve tag from " + (member instanceof Field ? "field: " : "method: ")
                            + member.getName(),
                    e
            );
        }
    }

    private Set<Tag> createTagsForValue(Object value, String memberName, String annotationKey) {
        if (value instanceof Iterable<?> iterable) {
            var key = annotationKeyOrMemberName(annotationKey, memberName);
            return StreamSupport.stream(iterable.spliterator(), false)
                                .filter(Objects::nonNull)
                                .map(item -> new Tag(key, item.toString()))
                                .collect(Collectors.toSet());
        }
        if (value instanceof Map<?, ?> map) {
            var annotationKeyProvided = !annotationKey.isBlank();
            if (annotationKeyProvided) {
                // If key provided in annotation, use it for all values
                return map.values().stream()
                          .filter(Objects::nonNull)
                          .map(val -> new Tag(annotationKey, val.toString()))
                          .collect(Collectors.toSet());
            }
            // If no key provided in annotation, use map keys regardless of property name
            return map.entrySet().stream()
                      .filter(entry -> entry.getKey() != null && entry.getValue() != null)
                      .map(entry -> new Tag(entry.getKey().toString(), entry.getValue().toString()))
                      .collect(Collectors.toSet());
        }

        var key = annotationKeyOrMemberName(annotationKey, memberName);
        return Set.of(new Tag(key, value.toString()));
    }

    private static String annotationKeyOrMemberName(String annotationKey, String memberName) {
        return annotationKey.isBlank() ? memberName : annotationKey;
    }

    private void assertValidTagMethod(Method method) {
        if (method.getParameterCount() > 0) {
            throw new TagResolutionException(format(
                    "The @%s annotated method [%s] should not contain any parameters"
                            + " as none are allowed on event Tag providers",
                    EVENT_TAG_ANNOTATION.getSimpleName(), method
            ));
        }
        if (void.class.equals(method.getReturnType())) {
            throw new TagResolutionException(format(
                    "The @%s annotated method [%s] should not return void",
                    EVENT_TAG_ANNOTATION.getSimpleName(), method
            ));
        }
    }

    /**
     * Return the given {@code member}'s name. If the given {@code member} is of type {@link Method} and it resembles a
     * regular getter method, the {@code "get"} will be stripped off.
     *
     * @param member the {@link Member} to retrieve the name for
     * @return the identifier name tied to the given {@code member}
     */
    private String getMemberIdentifierName(Member member) {
        var identifierName = member.getName();
        return member instanceof Method && isGetterByConvention(identifierName)
                ? stripGetterConvention(identifierName)
                : identifierName;
    }

    private boolean isGetterByConvention(String identifierName) {
        return identifierName.startsWith("get")
                && identifierName.length() >= 4
                && Character.isUpperCase(identifierName.charAt(3));
    }

    private String stripGetterConvention(String identifierName) {
        return identifierName.substring(3, 4).toLowerCase() + identifierName.substring(4);
    }

    /**
     * A field or method of an event payload type that provides tags, together with the tag keys defined through
     * (meta-annotated) {@link EventTag} annotations on that member and the reader of its value.
     *
     * @param member the field or method providing the tag value
     * @param name   the identifier name of the member, used as the tag key when no key is defined
     * @param keys   the keys defined on the {@link EventTag} occurrences on the member, which may be empty strings
     * @param reader the reader of the member's value from a payload
     */
    private record TaggedMember(Member member, String name, List<String> keys, ValueReader reader) {

    }

    /**
     * Reads the value of a tagged member from an event payload.
     */
    @FunctionalInterface
    private interface ValueReader {

        /**
         * Reads the value of the tagged member from the given {@code payload}.
         *
         * @param payload the event payload to read the value from
         * @return the value of the tagged member, or {@code null} if it has none
         */
        @Nullable
        Object read(Object payload);
    }

    /**
     * Exception thrown when tag resolution fails.
     */
    public static class TagResolutionException extends RuntimeException {

        private TagResolutionException(String message) {
            super(message);
        }

        private TagResolutionException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}