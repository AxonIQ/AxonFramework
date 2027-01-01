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
import org.axonframework.common.StringUtils;
import org.axonframework.common.annotation.AnnotationUtils;
import org.axonframework.eventsourcing.annotation.EventTag;
import org.axonframework.eventsourcing.annotation.EventTags;
import org.axonframework.messaging.eventhandling.EventMessage;
import org.axonframework.messaging.eventstreaming.Tag;
import org.jspecify.annotations.Nullable;

import java.beans.Introspector;
import java.lang.reflect.AnnotatedElement;
import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.lang.reflect.Member;
import java.lang.reflect.Method;
import java.lang.reflect.RecordComponent;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

import static java.lang.String.format;
import static org.axonframework.common.ReflectionUtils.getMemberValue;
import static org.axonframework.common.StringUtils.toStringOrNull;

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
 * A tagged member is read once per resolution, with the tags of all its declarations: a tagged method declared more
 * than once, such as by an interface and by the class that implements it, is invoked once, and the field of a record
 * component whose accessor itself carries the {@link EventTag} is read through that accessor.
 * <p>
 * The tagged fields and methods are inspected when a payload type is first resolved, and cached for subsequent
 * resolutions.
 *
 * @author Mateusz Nowak
 * @see EventTag for more information on how to use the annotation
 * @see EventTags for more information on how to use the annotation
 * @since 5.0.0
 */
public class AnnotationBasedTagResolver implements TagResolver {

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
        var groupsByTarget = new LinkedHashMap<Member, TargetGroup>();
        for (Field field : ReflectionUtils.fieldsOf(payloadType)) {
            if (field.isEnumConstant()) {
                // An enum constant is the same for every value of the enum, so it cannot describe a single event.
                continue;
            }
            var keys = eventTagKeysOf(field);
            if (!keys.isEmpty()) {
                var target = targetOf(field);
                groupsByTarget.computeIfAbsent(target, member -> new TargetGroup(target))
                              .add(target, withMemberName(defaultKeyOf(field), keys));
            }
        }
        for (Method method : ReflectionUtils.methodsOf(payloadType)) {
            var keys = eventTagKeysOf(method);
            if (!keys.isEmpty()) {
                assertValidTagMethod(method);
                groupsByTarget.computeIfAbsent(ReflectionUtils.dispatchTarget(payloadType, method),
                                               member -> new TargetGroup(method))
                              .add(method, withMemberName(defaultKeyOf(method), keys));
            }
        }
        return groupsByTarget.values()
                             .stream()
                             .map(group -> group.toTaggedMember(valueReaderOf(group.readMember)))
                             .toList();
    }

    private static List<String> eventTagKeysOf(AnnotatedElement member) {
        return AnnotationUtils.findAllAnnotationAttributes(member, EVENT_TAG_ANNOTATION)
                              .stream()
                              .map(attributes -> (String) attributes.get(KEY_ATTRIBUTE))
                              .distinct()
                              .toList();
    }

    private static List<TagKey> withMemberName(String memberName, List<String> keys) {
        return keys.stream().map(key -> new TagKey(memberName, key)).toList();
    }

    /**
     * Returns the member that reading the given tagged field comes down to: the accessor of the record component the
     * field belongs to when that accessor carries the {@link EventTag} itself, so the component is read once, and the
     * field otherwise.
     */
    private static Member targetOf(Field field) {
        var declaringClass = field.getDeclaringClass();
        if (!declaringClass.isRecord()) {
            return field;
        }
        return Arrays.stream(declaringClass.getRecordComponents())
                     .filter(component -> component.getName().equals(field.getName()))
                     .map(RecordComponent::getAccessor)
                     .filter(accessor -> !eventTagKeysOf(accessor).isEmpty())
                     .findFirst()
                     .map(Member.class::cast)
                     .orElse(field);
    }

    private Set<Tag> tagsFrom(TaggedMember taggedMember, Object payload) {
        var member = taggedMember.member();
        try {
            Object value = unwrap(taggedMember.valueReader().apply(payload));
            if (value == null) {
                return Set.of();
            }
            if (value instanceof Iterable<?> iterable) {
                return tagsFromIterable(iterable, taggedMember.tagKeys());
            }

            var tags = new HashSet<Tag>();
            for (var tagKey : taggedMember.tagKeys()) {
                tags.addAll(createTagsForValue(value, tagKey.memberName(), tagKey.key()));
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

    /**
     * Creates the tags of all given keys in one traversal of the given {@link Iterable}, as an {@code Iterable} may
     * allow only one traversal.
     */
    private static Set<Tag> tagsFromIterable(Iterable<?> iterable, List<TagKey> tagKeys) {
        var tags = new HashSet<Tag>();
        iterable.spliterator().forEachRemaining(item -> {
            var text = toStringOrNull(item);
            if (text != null) {
                for (var tagKey : tagKeys) {
                    tags.add(new Tag(annotationKeyOrMemberName(tagKey.key(), tagKey.memberName()), text));
                }
            }
        });
        return tags;
    }

    private Set<Tag> createTagsForValue(Object value, String memberName, String annotationKey) {
        if (value instanceof Map<?, ?> map) {
            var annotationKeyProvided = !annotationKey.isBlank();
            if (annotationKeyProvided) {
                // If key provided in annotation, use it for all values
                return map.values().stream()
                          .map(StringUtils::toStringOrNull)
                          .filter(Objects::nonNull)
                          .map(text -> new Tag(annotationKey, text))
                          .collect(Collectors.toSet());
            }
            // If no key provided in annotation, use map keys regardless of property name
            var tags = new HashSet<Tag>();
            map.forEach((mapKey, mapValue) -> {
                if (mapKey == null || mapValue == null) {
                    return;
                }
                var keyText = toStringOrNull(mapKey);
                var valueText = toStringOrNull(mapValue);
                if (keyText != null && valueText != null) {
                    tags.add(new Tag(keyText, valueText));
                }
            });
            return tags;
        }

        var text = toStringOrNull(value);
        if (text == null) {
            return Set.of();
        }
        return Set.of(new Tag(annotationKeyOrMemberName(annotationKey, memberName), text));
    }

    /**
     * Returns what tags are created from, given the {@code value} of a tagged member: the content of an
     * {@link Optional}, or {@code null} when it is empty, and the elements of an array as a {@link List}. Any other
     * {@code value} is returned as is.
     */
    @Nullable
    private static Object unwrap(@Nullable Object value) {
        Object unwrapped = value instanceof Optional<?> optional ? optional.orElse(null) : value;
        if (unwrapped == null || !unwrapped.getClass().isArray()) {
            return unwrapped;
        }
        int length = Array.getLength(unwrapped);
        List<Object> elements = new ArrayList<>(length);
        for (int index = 0; index < length; index++) {
            elements.add(Array.get(unwrapped, index));
        }
        return elements;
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
     * Returns the function that takes the payload of an event and returns the value to create tags from. The function
     * of the default implementation returns the value that the given {@code member} holds or returns.
     * <p>
     * Subclasses may override this method to convert the value before its tags are created. It is usually called once
     * for each tagged member, when the payload type is first inspected. A member with several tagged declarations, such
     * as an interface method and its implementation, counts as one. Threads that inspect a payload type at the same
     * time may each call it, and only one of the functions returned for a member is kept.
     * <p>
     * The returned function is reused for all events of the same payload type. What the conversion needs to know about
     * the {@code member} is therefore best looked up in this method, and not in the function. The function can be kept
     * for as long as the payload type is loaded. Let it refer only to what it needs to read the value, as anything it
     * refers to, this resolver included, can stay in memory as long.
     * <p>
     * The function returns {@code null} to create no tags. An {@link Iterable}, {@link Map}, array or {@link Optional}
     * that it returns is expanded as {@link EventTag} describes, and an exception that it throws is wrapped in a
     * {@link TagResolutionException}. An exception of this method itself is not wrapped.
     * <p>
     * Implementations and the functions they return must be thread-safe.
     *
     * @param member the tagged {@link Field} or {@link Method} to read
     * @return the function that reads the value to create tags from
     * @since 5.6.0
     */
    protected Function<Object, @Nullable Object> valueReaderOf(Member member) {
        return payload -> getMemberValue(member, payload);
    }

    /**
     * Returns the key for the tags of the given {@code member} when its {@link EventTag} defines none. The default
     * implementation returns the name of the member, without the {@code "get"} of a regular getter method. The key is
     * not used for a {@link Map}, whose own keys are used instead.
     * <p>
     * Subclasses may override this method to derive another key from the given {@code member}. It is called for every
     * tagged declaration of a member, also when its {@link EventTag} defines a key, and the result is reused for all
     * events of the same payload type. The key must therefore depend on the {@code member} only.
     * <p>
     * Implementations must be thread-safe.
     *
     * @param member the tagged {@link Field} or {@link Method} to return the key for
     * @return the key for the tags of the given {@code member}
     * @since 5.6.0
     */
    protected String defaultKeyOf(Member member) {
        return getMemberIdentifierName(member);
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
                ? Introspector.decapitalize(identifierName.substring(3))
                : identifierName;
    }

    private boolean isGetterByConvention(String identifierName) {
        return identifierName.startsWith("get")
                && identifierName.length() >= 4
                && Character.isUpperCase(identifierName.charAt(3));
    }

    /**
     * A field or method of an event payload type that provides tags, together with the tag keys defined through
     * (meta-annotated) {@link EventTag} annotations on the declarations read through that member.
     *
     * @param member      the field or method providing the tag value
     * @param valueReader the function that reads the tag value through that member
     * @param tagKeys     the keys defined on the {@link EventTag} occurrences on those declarations
     */
    private record TaggedMember(Member member, Function<Object, @Nullable Object> valueReader, List<TagKey> tagKeys) {

    }

    /**
     * The tagged declarations whose reads come down to the same member, collected while the payload type is inspected:
     * the declaration to read them all through and the keys of all of them.
     */
    private static final class TargetGroup {

        private Member readMember;
        private final Set<TagKey> tagKeys = new LinkedHashSet<>();

        private TargetGroup(Member firstDeclaration) {
            readMember = firstDeclaration;
        }

        private void add(Member declaration, List<TagKey> keys) {
            readMember = preferredReadMember(readMember, declaration);
            tagKeys.addAll(keys);
        }

        private TaggedMember toTaggedMember(Function<Object, @Nullable Object> valueReader) {
            return new TaggedMember(readMember, valueReader, List.copyOf(tagKeys));
        }

        /**
         * Returns the declaration to read a group of declarations with the same target through. Invoking any of them
         * runs the same method, so one that can be read without making it accessible is preferred, such as the public
         * interface method that a class of a package that is neither exported nor opened implements.
         */
        private static Member preferredReadMember(Member current, Member candidate) {
            return !isReadableWithoutSetAccessible(current) && isReadableWithoutSetAccessible(candidate)
                    ? candidate
                    : current;
        }

        /**
         * Returns whether the given member is a public, non-final member of a public class in a package exported to the
         * module of {@link ReflectionUtils}, which performs the read.
         */
        private static boolean isReadableWithoutSetAccessible(Member member) {
            var declaringClass = member.getDeclaringClass();
            var readingModule = ReflectionUtils.class.getModule();
            return ReflectionUtils.isNonFinalPublicMember(member)
                    && declaringClass.getModule().isExported(declaringClass.getPackageName(), readingModule);
        }
    }

    /**
     * The key of one {@link EventTag} occurrence on a declaration read through a tagged member.
     *
     * @param memberName the identifier name of the declaration, used as the tag key when no key is defined
     * @param key        the key defined on the {@link EventTag} occurrence, which may be an empty string
     */
    private record TagKey(String memberName, String key) {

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