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
package org.axonframework.eventsourcing.annotation;

import org.axonframework.messaging.eventstreaming.Tag;

import java.lang.annotation.ElementType;
import java.lang.annotation.Repeatable;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Field or method level annotation that marks a field or method providing the {@link Tag} for the Event. The key of the
 * tag is the member name by default, see {@link #key()}, and its value is the {@code toString()} of the member's value.
 * In the following example, the created tag has key "orderId" and value "Order:123":
 * <pre>
 * {@literal @}EventTag OrderId orderId = new OrderId("123")
 *
 * record OrderId(String id) {
 *     {@literal @}Override
 *     public String toString() {
 *         return "Order" + ":" + id;
 *     }
 * }
 * </pre>
 * <p>
 * <b>Members that provide tags</b>
 * <ul>
 *     <li>Fields, and methods without parameters that return a value, such as getters, regardless of their
 *         visibility.</li>
 *     <li>Fields and methods of superclasses, and methods of interfaces, including default methods.</li>
 *     <li>Static fields and methods.</li>
 *     <li>Not: constants of interfaces, enum constants, and the members of the outer instance of an inner class. An
 *         enum constant is the same for every value of the enum. To tag an event by an enum value, annotate the field
 *         that holds the value.</li>
 * </ul>
 * <p>
 * <b>Values that provide tags</b>
 * <ul>
 *     <li>Any other value: a single tag with the {@code toString()} of the value.</li>
 *     <li>{@code null}, or a {@code toString()} that returns {@code null}: no tag. An empty text does result in a
 *         tag, with an empty value.</li>
 *     <li>{@link java.util.Optional}: the content is used, and no tag is created when it is empty.</li>
 *     <li>{@link Iterable} and arrays, including arrays of primitives: a tag for each non-null element, all with the
 *         same key. {@code @EventTag List<Integer> numbers = List.of(1, 2)} creates {@code Tag("numbers", "1")} and
 *         {@code Tag("numbers", "2")}.</li>
 *     <li>{@link java.util.Map}: a tag for each entry with a non-null value. Without a key on the annotation, the map
 *         key is the tag key, so entries with a null key are ignored, and
 *         {@code @EventTag Map<String, String> map = Map.of("k1", "v1")} creates {@code Tag("k1", "v1")}. With a key
 *         on the annotation, that key is used for every value and the map keys are ignored, so
 *         {@code @EventTag(key = "custom")} on the same map creates {@code Tag("custom", "v1")}, also for an entry
 *         with a null key.</li>
 * </ul>
 * <p>
 * <b>Things to watch</b>
 * <ul>
 *     <li>Criteria match the exact text of a tag, so {@code toString()} should return the same text for equal values.
 *         The one inherited from {@link Object#toString()} usually does not.</li>
 *     <li>When a field and its getter, or a field and its redeclaration in a subclass, are both annotated, each
 *         provides its own value. Under the same key, different values then result in two tags. To change an
 *         inherited tag in a subclass, assign the inherited field, or override the annotated getter.</li>
 *     <li>A record component whose accessor is itself annotated provides only the value of that accessor.</li>
 *     <li>An event store that supports a single tag per event, such as the aggregate-based JPA event storage engine,
 *         rejects events with more tags.</li>
 * </ul>
 * <p>
 * This annotation is repeatable, allowing multiple tags to be created from the same field or method.
 * <p>
 * This annotation can also be used as a meta-annotation, to define custom tag annotations:
 * <pre>
 * {@literal @}Retention(RetentionPolicy.RUNTIME)
 * {@literal @}Target({ElementType.FIELD, ElementType.METHOD})
 * {@literal @}EventTag(key = "orderId")
 * public {@literal @}interface OrderIdTag {
 * }
 * </pre>
 * A member annotated with {@code @OrderIdTag} results in a tag with key {@code "orderId"}. When the custom annotation
 * declares a {@code key} attribute itself, its value overrides the {@link #key()} of every {@code EventTag}
 * meta-annotation on that custom annotation. Custom annotations may be combined with direct use of this annotation on
 * the same member, each resulting in tags.
 *
 * @author Mateusz Nowak
 * @since 5.0.0
 */
@Target({ElementType.METHOD, ElementType.FIELD, ElementType.ANNOTATION_TYPE})
@Retention(RetentionPolicy.RUNTIME)
@Repeatable(EventTags.class)
public @interface EventTag {

    /**
     * The key of the {@link Tag} which will be assigned to the
     * {@link org.axonframework.messaging.eventhandling.EventMessage}. Optional.
     * <p>
     * If left empty or blank, the key is the name of the member, except for {@link java.util.Map} values, which use
     * their map keys. For a getter, {@code "get"} is stripped from the name and the first letter is lower-cased, unless
     * the next letter is a capital as well. So {@code getUrl()} gives "url", and {@code getURL()} gives "URL".
     *
     * @return the tag key
     */
    String key() default "";
}