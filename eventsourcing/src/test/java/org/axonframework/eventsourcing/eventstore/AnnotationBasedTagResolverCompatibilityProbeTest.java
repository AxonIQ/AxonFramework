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

import org.axonframework.eventsourcing.annotation.EventTag;
import org.axonframework.messaging.core.MessageType;
import org.axonframework.messaging.eventhandling.GenericEventMessage;
import org.axonframework.messaging.eventstreaming.Tag;
import org.junit.jupiter.api.*;

import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Pins the tags {@link AnnotationBasedTagResolver} produces on {@code main} for payload shapes that the "read once"
 * change can affect. Tags are stored with every event and are matched by sourcing and append criteria, so each
 * expectation here is the stored contract of today. Every test prints one {@code ROW} line, so the same class run on two
 * branches gives an input to tags table.
 */
class AnnotationBasedTagResolverCompatibilityProbeTest {

    private final AnnotationBasedTagResolver testSubject = new AnnotationBasedTagResolver();

    private Set<String> tagsOf(String row, Object payload) {
        var event = new GenericEventMessage(new MessageType("event"), payload);
        Set<String> tags = new TreeSet<>();
        try {
            for (Tag tag : testSubject.resolve(event)) {
                tags.add(tag.key() + "=" + tag.value());
            }
        } catch (RuntimeException e) {
            System.out.println("ROW|" + row + "|THROWS " + e.getMessage());
            throw e;
        }
        System.out.println("ROW|" + row + "|" + tags);
        return tags;
    }

    @Nested
    class Records {

        record PlainRecord(@EventTag String courseId) {

        }

        record ComponentTaggedExplicitUntaggedAccessor(@EventTag String courseId) {

            @Override
            public String courseId() {
                return courseId.toUpperCase();
            }
        }

        record AccessorOnlyTagged(String courseId) {

            @EventTag
            @Override
            public String courseId() {
                return courseId.toUpperCase();
            }
        }

        record BothTaggedAccessorUpperCases(@EventTag String courseId) {

            @EventTag
            @Override
            public String courseId() {
                return courseId.toUpperCase();
            }
        }

        record BothTaggedDifferentKeys(@EventTag(key = "course") String courseId) {

            @EventTag(key = "courseId")
            @Override
            public String courseId() {
                return courseId.toUpperCase();
            }
        }

        record BothTaggedAccessorReturnsNull(@EventTag String courseId) {

            @EventTag
            @Override
            public String courseId() {
                return null;
            }
        }

        record BothTaggedAccessorReturnsEmptyList(@EventTag List<String> studentIds) {

            @EventTag
            @Override
            public List<String> studentIds() {
                return List.of();
            }
        }

        record BothTaggedAccessorDefaultsNull(@EventTag String region) {

            @EventTag
            @Override
            public String region() {
                return region == null ? "eu" : region;
            }
        }

        record GetterNamedComponent(@EventTag String getCategory) {

        }

        interface HasId<T> {

            @EventTag
            T id();
        }

        record GenericInterfaceAndTaggedComponent(@EventTag String id) implements HasId<String> {

        }

        record MapComponent(@EventTag Map<String, String> labels) {

        }

        @Test
        void plainTaggedComponent() {
            // when
            var tags = tagsOf("record: @EventTag component", new PlainRecord("c-1"));
            // then
            assertThat(tags).containsExactly("courseId=c-1");
        }

        @Test
        void taggedComponentWithExplicitUntaggedAccessor() {
            // when
            var tags = tagsOf("record: @EventTag component, explicit untagged accessor upper-cases",
                              new ComponentTaggedExplicitUntaggedAccessor("c-1"));
            // then the annotation is only on the field, so the field value is the tag
            assertThat(tags).containsExactly("courseId=c-1");
        }

        @Test
        void taggedAccessorOnly() {
            // when
            var tags = tagsOf("record: untagged component, @EventTag accessor upper-cases",
                              new AccessorOnlyTagged("c-1"));
            // then
            assertThat(tags).containsExactly("courseId=C-1");
        }

        @Test
        void componentAndAccessorBothTaggedWithDifferentValues() {
            // when
            var tags = tagsOf("record: @EventTag component and @EventTag accessor upper-cases",
                              new BothTaggedAccessorUpperCases("c-1"));
            // then the field and the accessor each give their own value
            assertThat(tags).containsExactly("courseId=C-1", "courseId=c-1");
        }

        @Test
        void componentAndAccessorBothTaggedWithDifferentKeys() {
            // when
            var tags = tagsOf("record: @EventTag(key=course) component, @EventTag(key=courseId) accessor upper-cases",
                              new BothTaggedDifferentKeys("c-1"));
            // then the key of the component carries the field value
            assertThat(tags).containsExactly("course=c-1", "courseId=C-1");
        }

        @Test
        void componentAndAccessorBothTaggedAccessorReturnsNull() {
            // when
            var tags = tagsOf("record: @EventTag component, @EventTag accessor returns null",
                              new BothTaggedAccessorReturnsNull("c-1"));
            // then the field still gives its tag
            assertThat(tags).containsExactly("courseId=c-1");
        }

        @Test
        void componentAndAccessorBothTaggedAccessorReturnsEmptyList() {
            // when
            var tags = tagsOf("record: @EventTag List component, @EventTag accessor returns List.of()",
                              new BothTaggedAccessorReturnsEmptyList(List.of("s-1", "s-2")));
            // then the field still gives its tags
            assertThat(tags).containsExactly("studentIds=s-1", "studentIds=s-2");
        }

        @Test
        void componentAndAccessorBothTaggedAccessorDefaultsANullComponent() {
            // when
            var tags = tagsOf("record: @EventTag component null, @EventTag accessor defaults it to eu",
                              new BothTaggedAccessorDefaultsNull(null));
            // then the field gives no tag and the accessor gives its default
            assertThat(tags).containsExactly("region=eu");
        }

        @Test
        void getterNamedComponent() {
            // when
            var tags = tagsOf("record: @EventTag component named getCategory", new GetterNamedComponent("x"));
            // then the field keeps its name and the accessor loses the get prefix
            assertThat(tags).containsExactly("category=x", "getCategory=x");
        }

        @Test
        void taggedComponentImplementingTaggedGenericInterfaceMethod() {
            // when
            var tags = tagsOf("record: @EventTag component implementing @EventTag T id() (bridge)",
                              new GenericInterfaceAndTaggedComponent("i-1"));
            // then
            assertThat(tags).containsExactly("id=i-1");
        }

        @Test
        void mapComponent() {
            // when
            var tags = tagsOf("record: @EventTag Map component", new MapComponent(Map.of("color", "red")));
            // then
            assertThat(tags).containsExactly("color=red");
        }
    }

    @Nested
    class Classes {

        static class FieldAndGetterWithDifferentValues {

            @EventTag
            private final String id = "x";

            @EventTag
            public String getId() {
                return id.toUpperCase();
            }
        }

        interface Identified {

            @EventTag(key = "fromInterface")
            String getId();
        }

        static class ImplementsTaggedInterfaceWithOwnKey implements Identified {

            @EventTag(key = "fromClass")
            @Override
            public String getId() {
                return "i-1";
            }
        }

        abstract static class GenericBase<T> {

            @EventTag
            public abstract T ref();
        }

        static class GenericSub extends GenericBase<String> {

            @EventTag
            @Override
            public String ref() {
                return "r-1";
            }
        }

        static class PrivateMembers {

            @EventTag
            private final String secret = "s-1";

            @EventTag(key = "hidden")
            private String hiddenValue() {
                return "h-1";
            }
        }

        static class TwoMembersSameKey {

            @EventTag(key = "id")
            private final String first = "a";

            @EventTag(key = "id")
            private final String second = "b";
        }

        static class ShadowingParent {

            @EventTag
            private final String id = "parent";
        }

        static class ShadowingChild extends ShadowingParent {

            @EventTag
            private final String id = "child";
        }

        interface Counted {

            @EventTag(key = "n")
            int next();
        }

        static class CountsOnEveryCall implements Counted {

            private final AtomicInteger counter = new AtomicInteger();

            @EventTag(key = "n")
            @Override
            public int next() {
                return counter.incrementAndGet();
            }
        }

        @Test
        void fieldAndGetterWithDifferentValues() {
            // when
            var tags = tagsOf("class: @EventTag private field x, @EventTag getId() upper-cases",
                              new FieldAndGetterWithDifferentValues());
            // then
            assertThat(tags).containsExactly("id=X", "id=x");
        }

        @Test
        void interfaceAndImplementationWithOwnKeys() {
            // when
            var tags = tagsOf("class: @EventTag(key=fromInterface) interface getId(), @EventTag(key=fromClass) impl",
                              new ImplementsTaggedInterfaceWithOwnKey());
            // then
            assertThat(tags).containsExactly("fromClass=i-1", "fromInterface=i-1");
        }

        @Test
        void genericOverrideWithBridge() {
            // when
            var tags = tagsOf("class: @EventTag abstract T ref() overridden with String ref() (bridge)",
                              new GenericSub());
            // then
            assertThat(tags).containsExactly("ref=r-1");
        }

        @Test
        void privateFieldAndMethod() {
            // when
            var tags = tagsOf("class: @EventTag private field and private method", new PrivateMembers());
            // then
            assertThat(tags).containsExactly("hidden=h-1", "secret=s-1");
        }

        @Test
        void twoMembersWithTheSameKey() {
            // when
            var tags = tagsOf("class: two fields with @EventTag(key=id)", new TwoMembersSameKey());
            // then
            assertThat(tags).containsExactly("id=a", "id=b");
        }

        @Test
        void shadowedFields() {
            // when
            var tags = tagsOf("class: @EventTag field id in parent and child", new ShadowingChild());
            // then
            assertThat(tags).containsExactly("id=child", "id=parent");
        }

        @Test
        void interfaceAndImplementationOfAValueThatChangesOnEveryCall() {
            // when
            var tags = tagsOf("class: @EventTag interface + impl, value changes per call", new CountsOnEveryCall());
            // then each declaration is invoked separately
            assertThat(tags).containsExactly("n=1", "n=2");
        }
    }

    @Nested
    class Iterables {

        static class SinglePassIterable implements Iterable<String> {

            private final Iterator<String> iterator;

            SinglePassIterable(String... items) {
                this.iterator = List.of(items).iterator();
            }

            @Override
            public Iterator<String> iterator() {
                return iterator;
            }
        }

        static class SinglePassTwoKeys {

            @EventTag(key = "a")
            @EventTag(key = "b")
            private final SinglePassIterable items = new SinglePassIterable("x", "y");
        }

        static class SinglePassOneKey {

            @EventTag(key = "a")
            private final SinglePassIterable items = new SinglePassIterable("x", "y");
        }

        static class ListWithTwoKeysAndNull {

            @EventTag(key = "a")
            @EventTag(key = "b")
            private final List<String> items = java.util.Arrays.asList("x", null);
        }

        @Test
        void singlePassIterableWithTwoKeys() {
            // when
            var tags = tagsOf("class: single-pass Iterable field, @EventTag(key=a) @EventTag(key=b)",
                              new SinglePassTwoKeys());
            // then only the first key gets the elements, the second traversal is empty
            assertThat(tags).hasSize(2).allMatch(tag -> tag.endsWith("=x") || tag.endsWith("=y"));
        }

        @Test
        void singlePassIterableWithOneKey() {
            // when
            var tags = tagsOf("class: single-pass Iterable field, one key", new SinglePassOneKey());
            // then
            assertThat(tags).containsExactly("a=x", "a=y");
        }

        @Test
        void listWithTwoKeysAndANullElement() {
            // when
            var tags = tagsOf("class: List [x, null] field, @EventTag(key=a) @EventTag(key=b)",
                              new ListWithTwoKeysAndNull());
            // then
            assertThat(tags).containsExactly("a=x", "b=x");
        }
    }
}
