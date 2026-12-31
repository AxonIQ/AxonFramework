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
import org.axonframework.eventsourcing.annotation.EventTags;
import org.axonframework.messaging.core.MessageType;
import org.axonframework.messaging.eventhandling.EventMessage;
import org.axonframework.messaging.eventhandling.GenericEventMessage;
import org.axonframework.messaging.eventstreaming.Tag;
import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.*;

import java.lang.annotation.ElementType;
import java.lang.annotation.Repeatable;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.lang.reflect.Member;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Validates the behaviour of the {@link AnnotationBasedTagResolver}.
 *
 * @author Mateusz Nowak
 * @since 5.0.0
 */
class AnnotationBasedTagResolverTest {

    private final AnnotationBasedTagResolver tagResolver = new AnnotationBasedTagResolver();

    @Test
    void shouldThrowExceptionOnNullEvent() {
        // when/then
        //noinspection DataFlowIssue
        assertThrows(NullPointerException.class, () -> tagResolver.resolve(null));
    }

    @Nested
    class RecordTests {

        record TestRecord(
                @EventTag String id,
                @EventTag(key = "customKey") String value,
                String nonTagged
        ) {

        }

        record NullableRecord(
                @EventTag String id,
                @EventTag String nullValue
        ) {

        }

        static final class CountingValue {

            private int toStringCalls;

            @Override
            public String toString() {
                toStringCalls++;
                return "c-1";
            }
        }

        record CountedRecord(@EventTag CountingValue courseId) {

        }

        record ExplicitAccessorRecord(@EventTag String courseId) {

            public String courseId() {
                return courseId.toUpperCase();
            }
        }

        record AnnotatedAccessorRecord(@EventTag(key = "course") String courseId) {

            @EventTag
            public String courseId() {
                return courseId.toUpperCase();
            }
        }

        record StaticFieldRecord(String kind) {

            @EventTag(key = "family")
            static final String category = "course";

            @EventTag(key = "category")
            public String category() {
                return kind;
            }
        }

        interface CourseIdTagged {

            @EventTag(key = "id")
            String courseId();
        }

        record InterfaceTaggedRecord(@EventTag(key = "course") String courseId) implements CourseIdTagged {

            @Override
            public String courseId() {
                return courseId.toUpperCase();
            }
        }

        record GetterNamedComponentRecord(@EventTag String getCategory) {

        }

        @Target(ElementType.FIELD)
        @Retention(RetentionPolicy.RUNTIME)
        @EventTag(key = "courseRef") @interface CourseRef {

        }

        record FieldOnlyMetaTaggedRecord(@CourseRef @EventTag String courseId) {

        }

        // Public, as the public interface below exposes it
        public static final class CountedCourseId {

            private int accessorCalls;

            @Override
            public String toString() {
                return "c-1";
            }
        }

        // Public, so that this declaration of the accessor needs no setAccessible and the resolver prefers it
        public interface CountedCourseIdTagged {

            @EventTag(key = "id")
            CountedCourseId courseId();
        }

        record InterfaceAndAccessorTaggedRecord(CountedCourseId courseId) implements CountedCourseIdTagged {

            @Override
            @EventTag(key = "course")
            public CountedCourseId courseId() {
                courseId.accessorCalls++;
                return courseId;
            }
        }

        @Test
        void shouldResolveTagsFromRecord() {
            // given
            var payload = new TestRecord("123", "test", "ignored");
            var event = anEventMessage(payload);

            // when
            var result = tagResolver.resolve(event);

            // then
            assertEquals(2, result.size());
            assertTrue(result.contains(new Tag("id", "123")));
            assertTrue(result.contains(new Tag("customKey", "test")));
        }

        @Test
        void shouldIgnoreTagsWithNullValues() {
            // given
            var payload = new NullableRecord("123", null);
            var event = anEventMessage(payload);

            // when
            var result = tagResolver.resolve(event);

            // then
            var nullValueTagNotPresent = result.stream().noneMatch(it -> it.key().equals("nullValue"));
            assertTrue(nullValueTagNotPresent);
        }

        @Test
        void shouldEvaluateTaggedRecordComponentOnce() {
            // given
            var courseId = new CountingValue();
            var event = anEventMessage(new CountedRecord(courseId));

            // when
            var result = tagResolver.resolve(event);

            // then
            assertEquals(Set.of(new Tag("courseId", "c-1")), result);
            assertEquals(1, courseId.toStringCalls);
        }

        @Test
        void shouldResolveTagFromFieldWhenExplicitAccessorIsNotAnnotated() {
            // given
            var courseId = "c-1";
            var payload = new ExplicitAccessorRecord(courseId);
            assertNotEquals(courseId, payload.courseId());
            var event = anEventMessage(payload);

            // when
            var result = tagResolver.resolve(event);

            // then
            assertEquals(Set.of(new Tag("courseId", courseId)), result);
        }

        @Test
        void shouldResolveTagsOfComponentFromExplicitAccessorWhenBothAreAnnotated() {
            // given
            var courseId = "c-1";
            var payload = new AnnotatedAccessorRecord(courseId);
            var event = anEventMessage(payload);

            // when
            var result = tagResolver.resolve(event);

            // then
            assertEquals(Set.of(new Tag("course", payload.courseId()), new Tag("courseId", payload.courseId())),
                         result);
        }

        @Test
        void shouldKeepTagOfFieldWhenOnlyAnInterfaceDeclarationOfTheAccessorIsAnnotated() {
            // given
            var courseId = "c-1";
            CourseIdTagged payload = new InterfaceTaggedRecord(courseId);
            var event = anEventMessage(payload);

            // when
            var result = tagResolver.resolve(event);

            // then
            assertEquals(Set.of(new Tag("course", courseId), new Tag("id", payload.courseId())), result);
        }

        @Test
        void shouldResolveTagsFromStaticFieldAndSameNamedMethodOfRecord() {
            // given
            var kind = "created";
            var payload = new StaticFieldRecord(kind);
            var event = anEventMessage(payload);

            // when
            var result = tagResolver.resolve(event);

            // then
            assertEquals(Set.of(new Tag("family", StaticFieldRecord.category),
                                new Tag("category", payload.category())), result);
        }

        @Test
        void shouldKeepDefaultKeysOfFieldAndAccessorForGetterNamedRecordComponent() {
            // given
            var category = "created";
            var event = anEventMessage(new GetterNamedComponentRecord(category));

            // when
            var result = tagResolver.resolve(event);

            // then
            assertEquals(Set.of(new Tag("getCategory", category), new Tag("category", category)), result);
        }

        @Test
        void shouldKeepTagsOfFieldOnlyAnnotationWhenAccessorIsAnnotatedToo() {
            // given
            var courseId = "c-1";
            var accessor = FieldOnlyMetaTaggedRecord.class.getRecordComponents()[0].getAccessor();
            assertFalse(accessor.isAnnotationPresent(CourseRef.class));
            var event = anEventMessage(new FieldOnlyMetaTaggedRecord(courseId));

            // when
            var result = tagResolver.resolve(event);

            // then
            assertEquals(Set.of(new Tag("courseRef", courseId), new Tag("courseId", courseId)), result);
        }

        @Test
        void shouldInvokeAccessorOnceWhenItsInterfaceDeclarationIsAnnotatedToo() {
            // given
            var courseId = new CountedCourseId();
            CountedCourseIdTagged payload = new InterfaceAndAccessorTaggedRecord(courseId);
            var event = anEventMessage(payload);

            // when
            var result = tagResolver.resolve(event);

            // then
            assertEquals(1, courseId.accessorCalls);
            var value = payload.courseId().toString();
            assertEquals(Set.of(new Tag("course", value), new Tag("id", value)), result);
        }
    }

    @Nested
    class ClassTests {

        static class TestClass {

            @EventTag
            private final String id;

            @EventTag(key = "customField")
            private final Integer value;

            @SuppressWarnings("unused")
            private final String nonTagged;

            TestClass(String id, Integer value, String nonTagged) {
                this.id = id;
                this.value = value;
                this.nonTagged = nonTagged;
            }

            @EventTag
            public String getTaggedMethod() {
                return "methodValue";
            }

            @EventTag(key = "customMethod")
            public String getCustomTaggedMethod() {
                return "customMethodValue";
            }
        }

        static class StaticMembersClass {

            @EventTag
            static final String TYPE = "order";

            @EventTag
            static String getSource() {
                return "webshop";
            }
        }

        static class FieldAndGetterClass {

            @EventTag
            private final String name = "bob";

            @EventTag
            public String getName() {
                return name.toUpperCase();
            }
        }

        static class BlankKeyClass {

            @EventTag(key = "   ")
            private final String code = "c-1";
        }

        static class EmptyValueClass {

            @EventTag
            private final String code = "";
        }

        static class OuterClass {

            // Not final, so that the inner class keeps a reference to the outer instance to read it
            @EventTag
            private String outerId = "outer";

            class InnerClass {

                @EventTag
                private final String innerId = outerId + "-inner";
            }
        }

        @Test
        void shouldResolveTagsFromFieldsAndMethods() {
            // given
            var payload = new TestClass("123", 456, "ignored");
            var event = anEventMessage(payload);

            // when
            var result = tagResolver.resolve(event);

            // then
            assertEquals(4, result.size());
            assertTrue(result.contains(new Tag("id", "123")));
            assertTrue(result.contains(new Tag("customField", "456")));
            assertTrue(result.contains(new Tag("taggedMethod", "methodValue")));
            assertTrue(result.contains(new Tag("customMethod", "customMethodValue")));
        }

        @Test
        void shouldNotResolveTagsFromNotAnnotatedMembers() {
            // given
            var payload = new TestClass("123", 456, "ignored");
            var event = anEventMessage(payload);

            // when
            var result = tagResolver.resolve(event);

            // then
            assertFalse(result.contains(new Tag("nonTagged", "ignored")));
        }

        @Test
        void shouldResolveTagsFromStaticMembers() {
            // given
            var event = anEventMessage(new StaticMembersClass());

            // when
            var result = tagResolver.resolve(event);

            // then
            assertEquals(Set.of(new Tag("TYPE", "order"), new Tag("source", "webshop")), result);
        }

        @Test
        void shouldResolveTagsFromFieldAndItsGetterWhenBothAreAnnotated() {
            // given
            var event = anEventMessage(new FieldAndGetterClass());

            // when
            var result = tagResolver.resolve(event);

            // then
            assertEquals(Set.of(new Tag("name", "bob"), new Tag("name", "BOB")), result);
        }

        @Test
        void shouldUseMemberNameWhenKeyIsBlank() {
            // given
            var event = anEventMessage(new BlankKeyClass());

            // when
            var result = tagResolver.resolve(event);

            // then
            assertEquals(Set.of(new Tag("code", "c-1")), result);
        }

        @Test
        void shouldResolveTagWithEmptyValueFromEmptyString() {
            // given
            var event = anEventMessage(new EmptyValueClass());

            // when
            var result = tagResolver.resolve(event);

            // then
            assertEquals(Set.of(new Tag("code", "")), result);
        }

        @Test
        void shouldNotResolveTagsFromEnclosingInstance() {
            // given
            var event = anEventMessage(new OuterClass().new InnerClass());

            // when
            var result = tagResolver.resolve(event);

            // then
            assertEquals(Set.of(new Tag("innerId", "outer-inner")), result);
        }
    }

    @Nested
    class ComplexCases {

        record ComplexRecord(
                @EventTag String id,
                @EventTag(key = "count") Integer count,
                @EventTag(key = "complexTag") ComplexTag complexTag
        ) {

        }

        record ComplexTag(String value1, boolean value2) {

        }

        static class Money {

        }

        record PriceRecord(@EventTag Money total) {

        }

        @Test
        void shouldHandleComplexTypes() {
            // given
            var complexTag = new ComplexTag("value1", true);
            var payload = new ComplexRecord("123",
                                            42,
                                            complexTag);
            var event = anEventMessage(payload);

            // when
            var result = tagResolver.resolve(event);

            // then
            assertEquals(3, result.size());
            assertTrue(result.contains(new Tag("id", "123")));
            assertTrue(result.contains(new Tag("complexTag", complexTag.toString())));
            assertTrue(result.contains(new Tag("count", "42")));
        }

        @Test
        void shouldResolveTagFromValueWithoutItsOwnToString() {
            // given
            var total = new Money();
            var event = anEventMessage(new PriceRecord(total));

            // when
            var result = tagResolver.resolve(event);

            // then
            assertEquals(Set.of(new Tag("total", total.toString())), result);
        }
    }

    @Nested
    class CollectionTests {

        static class CollectionTagClass {

            @EventTag
            private final List<Integer> numbers = List.of(1, 2, 3);

            @EventTag(key = "customKey")
            private final Set<String> words = Set.of("hello", "world");

            @EventTag
            public Collection<Double> getScores() {
                return List.of(95.5, 87.3);
            }
        }

        @Test
        void shouldCreateTagsFromCollection() {
            // given
            var payload = new CollectionTagClass();
            var event = anEventMessage(payload);

            // when
            var result = tagResolver.resolve(event);

            // then
            assertEquals(7, result.size());
            // Tags from numbers list
            assertTrue(result.contains(new Tag("numbers", "1")));
            assertTrue(result.contains(new Tag("numbers", "2")));
            assertTrue(result.contains(new Tag("numbers", "3")));
            // Tags from words set with custom key
            assertTrue(result.contains(new Tag("customKey", "hello")));
            assertTrue(result.contains(new Tag("customKey", "world")));
            // Tags from scores method
            assertTrue(result.contains(new Tag("scores", "95.5")));
            assertTrue(result.contains(new Tag("scores", "87.3")));
        }

        static class ListWithNullClass {

            @EventTag
            private final List<String> withNull = Arrays.asList("valid", null, "alsoValid");
        }

        @Test
        void shouldSkipTagsWithNullValue() {
            // given
            var payload = new ListWithNullClass();
            var event = anEventMessage(payload);

            // when
            var result = tagResolver.resolve(event);

            // then
            assertEquals(2, result.size());
            assertTrue(result.contains(new Tag("withNull", "valid")));
            assertTrue(result.contains(new Tag("withNull", "alsoValid")));
        }
    }

    @Nested
    class IterableTests {

        static class CustomIterable implements Iterable<String> {

            @Override
            public @NonNull Iterator<String> iterator() {
                return Arrays.asList("one", "two", "three").iterator();
            }
        }

        static class IterableTagClass {

            @EventTag
            private final CustomIterable customIterable = new CustomIterable();

            @EventTag(key = "range")
            private final Iterable<Integer> numberRange = () ->
                    IntStream.range(1, 4).boxed().iterator();
        }

        @Test
        void shouldHandleCustomIterables() {
            // given
            var payload = new IterableTagClass();
            var event = anEventMessage(payload);

            // when
            var result = tagResolver.resolve(event);

            // then
            assertEquals(6, result.size());
            // Tags from custom iterable
            assertTrue(result.contains(new Tag("customIterable", "one")));
            assertTrue(result.contains(new Tag("customIterable", "two")));
            assertTrue(result.contains(new Tag("customIterable", "three")));
            // Tags from number range
            assertTrue(result.contains(new Tag("range", "1")));
            assertTrue(result.contains(new Tag("range", "2")));
            assertTrue(result.contains(new Tag("range", "3")));
        }

        static class SinglePassIterableTagClass {

            private static final List<String> COURSE_IDS = List.of("c-1", "c-2");

            @EventTag(key = "ids")
            @EventTag(key = "courseIds")
            public Iterable<String> getCourseIds() {
                var iterator = COURSE_IDS.iterator();
                return () -> iterator;
            }
        }

        static class ReusedElementIterableTagClass {

            @EventTag(key = "ids")
            public Iterable<StringBuilder> getCourseIds() {
                var element = new StringBuilder();
                return () -> Stream.of("c-1", "c-2").map(id -> {
                    element.setLength(0);
                    return element.append(id);
                }).iterator();
            }
        }

        @Test
        void shouldResolveEveryElementOfIterableThatReusesItsElement() {
            // given
            var payload = new ReusedElementIterableTagClass();
            var event = anEventMessage(payload);

            // when
            var result = tagResolver.resolve(event);

            // then
            var expected = new HashSet<Tag>();
            payload.getCourseIds().forEach(courseId -> expected.add(new Tag("ids", courseId.toString())));
            assertEquals(2, expected.size());
            assertEquals(expected, result);
        }

        @Test
        void shouldResolveEveryKeyOfSinglePassIterable() {
            // given
            var payload = new SinglePassIterableTagClass();
            var event = anEventMessage(payload);

            // when
            var result = tagResolver.resolve(event);

            // then
            var expected = new HashSet<Tag>();
            payload.getCourseIds().forEach(courseId -> {
                expected.add(new Tag("ids", courseId));
                expected.add(new Tag("courseIds", courseId));
            });
            assertEquals(expected, result);
        }
    }

    @Nested
    class MapTests {

        static class MapTagClass {

            @EventTag
            private final Map<String, Integer> counts = Map.of(
                    "apple", 5,
                    "banana", 3
            );

            @EventTag(key = "fruit")
            private final Map<String, String> fruits = Map.of(
                    "color1", "red",
                    "color2", "yellow"
            );

            @EventTag
            public Map<String, Double> getPrices() {
                return Map.of(
                        "item1", 10.5,
                        "item2", 20.75
                );
            }
        }

        @Test
        void shouldUseMapKeysWhenNoAnnotationKeyProvided() {
            // given
            var payload = new MapTagClass();
            var event = anEventMessage(payload);

            // when
            var result = tagResolver.resolve(event);

            // then
            assertEquals(6, result.size());
            // Tags from counts map (using map keys, not property name)
            assertTrue(result.contains(new Tag("apple", "5")));
            assertTrue(result.contains(new Tag("banana", "3")));
            // Tags from fruits map (using annotation key)
            assertTrue(result.contains(new Tag("fruit", "red")));
            assertTrue(result.contains(new Tag("fruit", "yellow")));
            // Tags from prices method (using map keys, not method name)
            assertTrue(result.contains(new Tag("item1", "10.5")));
            assertTrue(result.contains(new Tag("item2", "20.75")));

            // Verify property/method names are NOT used as keys
            assertFalse(result.stream().anyMatch(tag -> tag.key().equals("counts")));
            assertFalse(result.stream().anyMatch(tag -> tag.key().equals("prices")));
        }

        static class NullableMapClass {

            @EventTag
            private final Map<String, String> withNullValues = new HashMap<>() {{
                put("key1", "value1");
                put("key2", null);
                put(null, "value3");
            }};

            @EventTag(key = "customKey")
            private final Map<String, String> withCustomKey = new HashMap<>() {{
                put("key1", "value1");
                put("key2", null);
                put(null, "value3");
            }};
        }

        @Test
        void shouldHandleNullKeysAndValues() {
            // given
            var payload = new NullableMapClass();
            var event = anEventMessage(payload);

            // when
            var result = tagResolver.resolve(event);

            // then
            assertEquals(3, result.size());
            // For map without custom key - use map keys, skip null entries
            assertTrue(result.contains(new Tag("key1", "value1")));
            // For map with custom key - use custom key, skip null values
            assertTrue(result.contains(new Tag("customKey", "value1")));
            assertTrue(result.contains(new Tag("customKey", "value3")));
        }

        static class BlankKeyMapClass {

            @EventTag(key = "   ")
            private final Map<String, String> codes = Map.of("k1", "v1");
        }

        @Test
        void shouldUseMapKeysWhenKeyIsBlank() {
            // given
            var event = anEventMessage(new BlankKeyMapClass());

            // when
            var result = tagResolver.resolve(event);

            // then
            assertEquals(Set.of(new Tag("k1", "v1")), result);
        }
    }

    @Nested
    class InvalidMethodTests {

        static class InvalidMethodClass {

            @EventTag
            public String methodWithParameters(String param) {
                return param;
            }
        }

        static class VoidMethodClass {

            @EventTag
            public void voidMethod() {
                // Method with void return type
            }
        }

        static class ExceptionThrowingMethodClass {

            @EventTag
            private String methodThrowingException() {
                throw new RuntimeException("Test exception");
            }
        }

        static class GetterMethodClass {

            @EventTag
            public String getName() {
                return "name";
            }

            @EventTag
            public String getidentifier() { // doesn't follow getter convention (lowercase after 'get')
                return "123";
            }

            @EventTag
            public String get() { // too short to be a getter
                return "value";
            }
        }

        @Test
        void shouldThrowExceptionForVoidMethod() {
            // given
            var payload = new VoidMethodClass();
            var event = anEventMessage(payload);

            // when/then
            var exception = assertThrows(
                    AnnotationBasedTagResolver.TagResolutionException.class,
                    () -> tagResolver.resolve(event)
            );
            assertTrue(exception.getMessage().contains("should not return void"));
        }

        @Test
        void shouldThrowExceptionForMethodWithParameters() {
            // given
            var payload = new InvalidMethodClass();
            var event = anEventMessage(payload);

            // when/then
            var exception = assertThrows(
                    AnnotationBasedTagResolver.TagResolutionException.class,
                    () -> tagResolver.resolve(event)
            );
            assertTrue(exception.getMessage().contains("should not contain any parameters"));
        }

        @Test
        void shouldStripGetPartFromGetterMethods() {
            // given
            var payload = new GetterMethodClass();
            var event = anEventMessage(payload);

            // when
            var result = tagResolver.resolve(event);

            // then
            assertEquals(3, result.size());
            assertTrue(result.contains(new Tag("name", "name")));
            assertTrue(result.contains(new Tag("getidentifier", "123"))); // not a proper getter
            assertTrue(result.contains(new Tag("get", "value"))); // not a proper getter
        }
    }

    @Nested
    class InheritanceAndVisibilityTests {

        static class BaseClass {

            @EventTag
            private final String privateBaseField = "privateBaseValue";

            @EventTag(key = "customBase")
            protected String protectedBaseField = "protectedBaseValue";

            @EventTag
            private String getBaseValue() {
                return "baseMethodValue";
            }
        }

        static class InheritedTagClass extends BaseClass {

            @EventTag
            private final String privateChildField = "privateChildValue";

            @EventTag
            public String publicChildField = "publicChildValue";

            @EventTag
            public String getChildValue() {
                return "childMethodValue";
            }
        }

        abstract static class OverriddenTagClass {

            int invocations;

            @EventTag(key = "base")
            public abstract String getOverriddenValue();
        }

        // Public, so that its method needs no setAccessible and the resolver prefers it
        public static class OverridingTagClass extends OverriddenTagClass {

            @Override
            @EventTag(key = "override")
            public String getOverriddenValue() {
                invocations++;
                return getClass().getSimpleName();
            }
        }

        interface GenericTagged<T> {

            @EventTag(key = "generic")
            T getGenericValue();
        }

        static final class InvocationCounter {

            private int invocations;
        }

        static class GenericTagClass implements GenericTagged<String> {

            private final InvocationCounter counter;

            GenericTagClass(InvocationCounter counter) {
                this.counter = counter;
            }

            @Override
            @EventTag(key = "specific")
            public String getGenericValue() {
                counter.invocations++;
                return getClass().getSimpleName();
            }
        }

        static class RedeclaredFieldBaseClass {

            @EventTag
            protected String id = "base";
        }

        static class RedeclaredFieldClass extends RedeclaredFieldBaseClass {

            @EventTag
            protected String id = "child";
        }

        static class ReplaceableValuesClass {

            @EventTag
            protected String id = "base";

            @EventTag
            public String getName() {
                return "base";
            }
        }

        static class ReplacingValuesClass extends ReplaceableValuesClass {

            ReplacingValuesClass() {
                id = "child";
            }

            @Override
            public String getName() {
                return "child";
            }
        }

        interface DefaultMethodTagged {

            // A constant of an interface provides no tag
            @EventTag
            String TYPE = "person";

            String personId();

            @EventTag(key = "person")
            default String personTag() {
                return personId();
            }
        }

        record DefaultMethodRecord(String personId) implements DefaultMethodTagged {

        }

        @Test
        void shouldInvokeGenericMethodOnceThroughItsBridgeAndDeclarations() {
            // given
            var counter = new InvocationCounter();
            GenericTagged<String> payload = new GenericTagClass(counter);
            var event = anEventMessage(payload);

            // when
            var result = tagResolver.resolve(event);

            // then
            assertEquals(1, counter.invocations);
            var value = payload.getGenericValue();
            assertEquals(Set.of(new Tag("generic", value), new Tag("specific", value)), result);
        }

        @Test
        void shouldInvokeOverriddenMethodOnceWithTagsOfAllItsDeclarations() {
            // given
            OverriddenTagClass payload = new OverridingTagClass();
            var event = anEventMessage(payload);

            // when
            var result = tagResolver.resolve(event);

            // then
            assertEquals(1, payload.invocations);
            var value = payload.getOverriddenValue();
            assertEquals(Set.of(new Tag("base", value), new Tag("override", value)), result);
        }

        @Test
        void shouldResolveAllFieldsAndMethodsRegardlessOfVisibility() {
            // given
            var payload = new InheritedTagClass();
            var event = anEventMessage(payload);

            // when
            var result = tagResolver.resolve(event);

            // then
            assertEquals(6, result.size());
            // Parent class tags
            assertTrue(result.contains(new Tag("privateBaseField", "privateBaseValue")));
            assertTrue(result.contains(new Tag("customBase", "protectedBaseValue")));
            assertTrue(result.contains(new Tag("baseValue", "baseMethodValue")));
            // Child class tags
            assertTrue(result.contains(new Tag("privateChildField", "privateChildValue")));
            assertTrue(result.contains(new Tag("publicChildField", "publicChildValue")));
            assertTrue(result.contains(new Tag("childValue", "childMethodValue")));
        }

        @Test
        void shouldResolveTagsFromInheritedFieldAndItsRedeclaration() {
            // given
            var event = anEventMessage(new RedeclaredFieldClass());

            // when
            var result = tagResolver.resolve(event);

            // then
            assertEquals(Set.of(new Tag("id", "base"), new Tag("id", "child")), result);
        }

        @Test
        void shouldResolveOnlyTheReplacedValuesOfInheritedMembers() {
            // given
            var event = anEventMessage(new ReplacingValuesClass());

            // when
            var result = tagResolver.resolve(event);

            // then
            assertEquals(Set.of(new Tag("id", "child"), new Tag("name", "child")), result);
        }

        @Test
        void shouldResolveTagFromDefaultMethodButNotFromConstantOfInterface() {
            // given
            var event = anEventMessage(new DefaultMethodRecord("p-1"));

            // when
            var result = tagResolver.resolve(event);

            // then
            assertEquals(Set.of(new Tag("person", "p-1")), result);
        }
    }

    @Nested
    class RepeatableAnnotationTests {

        static class MultiTagClass {

            @EventTag(key = "classId")
            @EventTag(key = "identifier")
            @EventTag // will use field name
            private final String id = "123";

            @EventTag(key = "value")
            @EventTag(key = "amount")
            private final Integer value = 456;

            @EventTag // will use method name (without 'get')
            public String getName() {
                return "test";
            }

            @EventTag(key = "customKey1")
            @EventTag(key = "customKey2")
            public String getCustomValue() {
                return "customValue";
            }
        }

        @Test
        void shouldHandleRepeatableAnnotationsOnFields() {
            // given
            var payload = new MultiTagClass();
            var event = anEventMessage(payload);

            // when
            var result = tagResolver.resolve(event);

            // then
            assertEquals(8, result.size());
            // Tags from 'id' field
            assertTrue(result.contains(new Tag("classId", "123")));
            assertTrue(result.contains(new Tag("identifier", "123")));
            assertTrue(result.contains(new Tag("id", "123")));
            // Tags from 'value' field
            assertTrue(result.contains(new Tag("value", "456")));
            assertTrue(result.contains(new Tag("amount", "456")));
            // Tags from getName method
            assertTrue(result.contains(new Tag("name", "test")));
            // Tags from getCustomValue method
            assertTrue(result.contains(new Tag("customKey1", "customValue")));
            assertTrue(result.contains(new Tag("customKey2", "customValue")));
        }
    }

    @Nested
    class ContainerAnnotationTests {

        static class ContainerAnnotationClass {

            @EventTags({
                    @EventTag(key = "identifier"),
                    @EventTag // will use field name
            })
            private final String id = "123";

            // Using repeatable syntax for comparison
            @EventTag(key = "value")
            @EventTag(key = "amount")
            private final Integer value = 456;

            @EventTags({
                    @EventTag(key = "methodName"),
                    @EventTag // will use method name (without 'get')
            })
            public String getName() {
                return "test";
            }
        }

        static class MixedAnnotationClass {

            // Using container annotation
            @EventTags({
                    @EventTag(key = "first"),
                    @EventTag(key = "second")
            })
            // Adding repeatable annotation
            @EventTag(key = "third")
            private final String mixedField = "mixedValue";

            // Using container annotation
            @EventTags({
                    @EventTag(key = "one"),
                    @EventTag(key = "two")
            })
            // Adding repeatable annotation
            @EventTag(key = "three")
            public String getMixedValue() {
                return "mixed";
            }
        }

        @Test
        void shouldHandleContainerAnnotation() {
            // given
            var payload = new ContainerAnnotationClass();
            var event = anEventMessage(payload);

            // when
            var result = tagResolver.resolve(event);

            // then
            assertEquals(6, result.size());
            // Tags from container annotation on 'id' field
            assertTrue(result.contains(new Tag("id", "123")));
            assertTrue(result.contains(new Tag("identifier", "123")));
            // Tags from repeatable annotation on 'value' field
            assertTrue(result.contains(new Tag("value", "456")));
            assertTrue(result.contains(new Tag("amount", "456")));
            // Tags from container annotation on getName method
            assertTrue(result.contains(new Tag("methodName", "test")));
            assertTrue(result.contains(new Tag("name", "test")));
        }

        @Test
        void shouldHandleMixedContainerAndRepeatableAnnotations() {
            // given
            var payload = new MixedAnnotationClass();
            var event = anEventMessage(payload);

            // when
            var result = tagResolver.resolve(event);

            // then
            assertEquals(6, result.size());
            // Tags from field with mixed annotation
            assertTrue(result.contains(new Tag("first", "mixedValue")));
            assertTrue(result.contains(new Tag("second", "mixedValue")));
            assertTrue(result.contains(new Tag("third", "mixedValue")));
            // Tags from method with mixed annotation
            assertTrue(result.contains(new Tag("one", "mixed")));
            assertTrue(result.contains(new Tag("two", "mixed")));
            assertTrue(result.contains(new Tag("three", "mixed")));
        }

        static class InvalidContainerClass {

            @EventTags({}) // Empty container
            private final String emptyContainer = "value";
        }

        @Test
        void shouldHandleEmptyContainer() {
            // given
            var payload = new InvalidContainerClass();
            var event = anEventMessage(payload);

            // when
            var result = tagResolver.resolve(event);

            // then
            assertTrue(result.isEmpty());
        }
    }

    @Nested
    class MetaAnnotationTests {

        @Target({ElementType.METHOD, ElementType.FIELD, ElementType.ANNOTATION_TYPE})
        @Retention(RetentionPolicy.RUNTIME)
        @EventTag(key = "aggregateId") @interface AggregateIdTag {

        }

        @Target({ElementType.METHOD, ElementType.FIELD})
        @Retention(RetentionPolicy.RUNTIME)
        @EventTag @interface MemberNameTag {

        }

        @Target({ElementType.METHOD, ElementType.FIELD})
        @Retention(RetentionPolicy.RUNTIME)
        @EventTag(key = "first")
        @EventTag(key = "second") @interface RepeatedTag {

        }

        @Target({ElementType.METHOD, ElementType.FIELD, ElementType.ANNOTATION_TYPE})
        @Retention(RetentionPolicy.RUNTIME)
        @AggregateIdTag @interface NestedAggregateIdTag {

        }

        @Target({ElementType.METHOD, ElementType.FIELD})
        @Retention(RetentionPolicy.RUNTIME)
        @NestedAggregateIdTag @interface DeeplyNestedAggregateIdTag {

        }

        @Target({ElementType.METHOD, ElementType.FIELD})
        @Retention(RetentionPolicy.RUNTIME)
        @EventTag(key = "defaultKey") @interface OverridableKeyTag {

            String key() default "overriddenDefaultKey";
        }

        @Target({ElementType.METHOD, ElementType.FIELD})
        @Retention(RetentionPolicy.RUNTIME)
        @Repeatable(KeyedTags.class)
        @EventTag @interface KeyedTag {

            String key();
        }

        @Target({ElementType.METHOD, ElementType.FIELD})
        @Retention(RetentionPolicy.RUNTIME) @interface KeyedTags {

            KeyedTag[] value();
        }

        static class EventWithMetaAnnotation {

            @AggregateIdTag
            private final String id = "123";

            @AggregateIdTag
            public String getAnotherId() {
                return "456";
            }

            // Mix of standard and custom annotations
            @EventTag(key = "customKey")
            @AggregateIdTag
            private final String mixedId = "789";
        }

        static class InheritedMetaAnnotation extends EventWithMetaAnnotation {

            @AggregateIdTag
            private final String childId = "child123";
        }

        static class EventWithMemberNameMetaAnnotation {

            @MemberNameTag
            private final String orderId = "order";

            @MemberNameTag
            public String getCustomerId() {
                return "customer";
            }
        }

        static class EventWithRepeatedMetaAnnotation {

            @RepeatedTag
            private final String id = "123";

            @RepeatedTag
            @EventTag(key = "third")
            @EventTag(key = "fourth")
            public String getValue() {
                return "value";
            }
        }

        static class EventWithNestedMetaAnnotations {

            @NestedAggregateIdTag
            private final String nested = "nestedValue";

            @DeeplyNestedAggregateIdTag
            private final String deeplyNested = "deeplyNestedValue";
        }

        static class EventWithOverriddenKeys {

            @OverridableKeyTag
            private final String defaultOverride = "defaultValue";

            @OverridableKeyTag(key = "explicitKey")
            private final String explicitOverride = "explicitValue";

            @OverridableKeyTag(key = "")
            private final String memberNameOverride = "memberNameValue";
        }

        static class EventWithRepeatedCustomTagAnnotation {

            @KeyedTag(key = "x")
            private final String single = "singleValue";

            @KeyedTag(key = "x")
            @KeyedTag(key = "y")
            private final String repeated = "repeatedValue";
        }

        static class EventWithInvalidMetaAnnotatedMethod {

            @AggregateIdTag
            public void invalidMethod() {
                // Method with void return type
            }
        }

        @Test
        void shouldResolveMetaAnnotations() {
            // given
            var payload = new EventWithMetaAnnotation();
            var event = anEventMessage(payload);

            // when
            var result = tagResolver.resolve(event);

            // then
            assertEquals(4, result.size());
            // Tags from AggregateIdTag
            assertTrue(result.contains(new Tag("aggregateId", "123")));
            assertTrue(result.contains(new Tag("aggregateId", "456")));
            // Tags from mixed annotations
            assertTrue(result.contains(new Tag("aggregateId", "789")));
            assertTrue(result.contains(new Tag("customKey", "789")));
        }

        @Test
        void shouldResolveInheritedMetaAnnotations() {
            // given
            var payload = new InheritedMetaAnnotation();
            var event = anEventMessage(payload);

            // when
            var result = tagResolver.resolve(event);

            // then
            assertEquals(5, result.size());
            // Tags from parent class
            assertTrue(result.contains(new Tag("aggregateId", "123")));
            assertTrue(result.contains(new Tag("aggregateId", "456")));
            assertTrue(result.contains(new Tag("aggregateId", "789")));
            assertTrue(result.contains(new Tag("customKey", "789")));
            // Tags from child class
            assertTrue(result.contains(new Tag("aggregateId", "child123")));
        }

        @Test
        void shouldUseMemberNameWhenMetaAnnotationDefinesNoKey() {
            // given
            var payload = new EventWithMemberNameMetaAnnotation();
            var event = anEventMessage(payload);

            // when
            var result = tagResolver.resolve(event);

            // then
            assertEquals(2, result.size());
            assertTrue(result.contains(new Tag("orderId", "order")));
            assertTrue(result.contains(new Tag("customerId", "customer")));
        }

        @Test
        void shouldResolveRepeatedEventTagsOnMetaAnnotation() {
            // given
            var payload = new EventWithRepeatedMetaAnnotation();
            var event = anEventMessage(payload);

            // when
            var result = tagResolver.resolve(event);

            // then
            assertEquals(6, result.size());
            // Tags from field with repeated meta-annotation
            assertTrue(result.contains(new Tag("first", "123")));
            assertTrue(result.contains(new Tag("second", "123")));
            // Tags from method with repeated meta-annotation and repeated direct annotations
            assertTrue(result.contains(new Tag("first", "value")));
            assertTrue(result.contains(new Tag("second", "value")));
            assertTrue(result.contains(new Tag("third", "value")));
            assertTrue(result.contains(new Tag("fourth", "value")));
        }

        @Test
        void shouldResolveMetaAnnotationsOnAnyLevel() {
            // given
            var payload = new EventWithNestedMetaAnnotations();
            var event = anEventMessage(payload);

            // when
            var result = tagResolver.resolve(event);

            // then
            assertEquals(2, result.size());
            assertTrue(result.contains(new Tag("aggregateId", "nestedValue")));
            assertTrue(result.contains(new Tag("aggregateId", "deeplyNestedValue")));
        }

        @Test
        void shouldOverrideKeyWithKeyAttributeOfMetaAnnotatedAnnotation() {
            // given
            var payload = new EventWithOverriddenKeys();
            var event = anEventMessage(payload);

            // when
            var result = tagResolver.resolve(event);

            // then
            assertEquals(3, result.size());
            assertTrue(result.contains(new Tag("overriddenDefaultKey", "defaultValue")));
            assertTrue(result.contains(new Tag("explicitKey", "explicitValue")));
            assertTrue(result.contains(new Tag("memberNameOverride", "memberNameValue")));
        }

        @Test
        void shouldThrowExceptionForInvalidMetaAnnotatedMethod() {
            // given
            var payload = new EventWithInvalidMetaAnnotatedMethod();
            var event = anEventMessage(payload);

            // when/then
            var exception = assertThrows(
                    AnnotationBasedTagResolver.TagResolutionException.class,
                    () -> tagResolver.resolve(event)
            );
            assertTrue(exception.getMessage().contains("should not return void"));
        }

        @Test
        void shouldThrowExceptionForInvalidMetaAnnotatedMethodOnEveryResolution() {
            // given
            var payload = new EventWithInvalidMetaAnnotatedMethod();
            var event = anEventMessage(payload);
            assertThrows(AnnotationBasedTagResolver.TagResolutionException.class, () -> tagResolver.resolve(event));

            // when/then
            var exception = assertThrows(
                    AnnotationBasedTagResolver.TagResolutionException.class,
                    () -> tagResolver.resolve(event)
            );
            assertTrue(exception.getMessage().contains("should not return void"));
        }

        @Test
        void shouldResolveTagForEveryRepeatedCustomTagAnnotation() {
            // given
            var payload = new EventWithRepeatedCustomTagAnnotation();
            var event = anEventMessage(payload);

            // when
            var result = tagResolver.resolve(event);

            // then
            assertEquals(3, result.size());
            assertTrue(result.contains(new Tag("x", "singleValue")));
            assertTrue(result.contains(new Tag("x", "repeatedValue")));
            assertTrue(result.contains(new Tag("y", "repeatedValue")));
        }

        @Test
        void shouldReturnEmptySetForNullPayload() {
            // given
            var event = anEventMessage(null);

            // when
            var result = tagResolver.resolve(event);

            // then
            assertTrue(result.isEmpty());
        }
    }

    private EventMessage anEventMessage(Object payload) {
        return new GenericEventMessage(new MessageType("event"), payload);
    }

    @Nested
    class EdgeCaseTests {

        enum Color {
            @EventTag RED,
            GREEN
        }

        record CarPainted(@EventTag Color color) {

        }

        record ColorPicked(Color color) {

        }

        record StringArrayRecord(@EventTag String[] codes) {

        }

        record IntArrayRecord(@EventTag(key = "number") int[] numbers) {

        }

        static class OptionalGetterClass {

            private final String coupon;

            OptionalGetterClass(String coupon) {
                this.coupon = coupon;
            }

            @EventTag
            public Optional<String> getCoupon() {
                return Optional.ofNullable(coupon);
            }
        }

        record OptionalRecord(@EventTag Optional<String> coupon) {

        }

        record NullText(String value) {

            @Override
            public String toString() {
                return value;
            }
        }

        record FailingText() {

            @Override
            public String toString() {
                throw new IllegalStateException("toString must not be invoked");
            }
        }

        record FailingTextMapRecord(@EventTag Map<FailingText, String> byKey,
                                    @EventTag Map<String, FailingText> byValue) {

        }

        record NullTextRecord(@EventTag NullText coupon) {

        }

        record NullTextListRecord(@EventTag List<NullText> coupons) {

        }

        record NullTextMapRecord(@EventTag Map<NullText, String> byKey,
                                 @EventTag(key = "custom") Map<String, NullText> byValue) {

        }

        static class AcronymGetterClass {

            @EventTag
            public String getURL() {
                return "http://x";
            }

            @EventTag
            public String getXPosition() {
                return "5";
            }

            @EventTag
            public String getUrl() {
                return "http://y";
            }

            @EventTag
            public String getX() {
                return "7";
            }
        }

        @Test
        void shouldKeepCapitalsOfAcronymInGetterName() {
            // given
            var event = anEventMessage(new AcronymGetterClass());

            // when
            var result = tagResolver.resolve(event);

            // then
            assertThat(result).containsExactlyInAnyOrder(new Tag("URL", "http://x"),
                                                         new Tag("XPosition", "5"),
                                                         new Tag("url", "http://y"),
                                                         new Tag("x", "7"));
        }

        @Test
        void shouldNotResolveTagFromEnumConstant() {
            // given
            var event = anEventMessage(Color.GREEN);

            // when
            var result = tagResolver.resolve(event);

            // then
            assertThat(result).isEmpty();
        }

        @Test
        void shouldResolveTagFromFieldHoldingEnumValue() {
            // given
            var event = anEventMessage(new CarPainted(Color.GREEN));

            // when
            var result = tagResolver.resolve(event);

            // then
            assertThat(result).containsExactly(new Tag("color", "GREEN"));
        }

        @Test
        void shouldNotResolveTagsFromUnannotatedFieldHoldingEnumValue() {
            // given
            var event = anEventMessage(new ColorPicked(Color.RED));

            // when
            var result = tagResolver.resolve(event);

            // then
            assertThat(result).isEmpty();
        }

        @Test
        void shouldResolveTagForEachElementOfArray() {
            // given
            var event = anEventMessage(new StringArrayRecord(new String[]{"x", "y", null}));

            // when
            var result = tagResolver.resolve(event);

            // then
            assertThat(result).containsExactlyInAnyOrder(new Tag("codes", "x"), new Tag("codes", "y"));
        }

        @Test
        void shouldResolveTagForEachElementOfPrimitiveArray() {
            // given
            var event = anEventMessage(new IntArrayRecord(new int[]{1, 2}));

            // when
            var result = tagResolver.resolve(event);

            // then
            assertThat(result).containsExactlyInAnyOrder(new Tag("number", "1"), new Tag("number", "2"));
        }

        @Test
        void shouldResolveTagFromContentOfOptionalGetter() {
            // given
            var event = anEventMessage(new OptionalGetterClass("SAVE10"));

            // when
            var result = tagResolver.resolve(event);

            // then
            assertThat(result).containsExactly(new Tag("coupon", "SAVE10"));
        }

        @Test
        void shouldResolveNoTagFromEmptyOptionalGetter() {
            // given
            var event = anEventMessage(new OptionalGetterClass(null));

            // when
            var result = tagResolver.resolve(event);

            // then
            assertThat(result).isEmpty();
        }

        @Test
        void shouldResolveTagFromContentOfOptionalComponent() {
            // given
            var event = anEventMessage(new OptionalRecord(Optional.of("SAVE10")));

            // when
            var result = tagResolver.resolve(event);

            // then
            assertThat(result).containsExactly(new Tag("coupon", "SAVE10"));
        }

        @Test
        void shouldResolveNoTagFromEmptyOptionalComponent() {
            // given
            var event = anEventMessage(new OptionalRecord(Optional.empty()));

            // when
            var result = tagResolver.resolve(event);

            // then
            assertThat(result).isEmpty();
        }

        @Test
        void shouldResolveNoTagWhenToStringReturnsNull() {
            // given
            var event = anEventMessage(new NullTextRecord(new NullText(null)));

            // when
            var result = tagResolver.resolve(event);

            // then
            assertThat(result).isEmpty();
        }

        @Test
        void shouldSkipElementsOfIterableWhenToStringReturnsNull() {
            // given
            var coupons = List.of(new NullText(null), new NullText("SAVE10"));
            var event = anEventMessage(new NullTextListRecord(coupons));

            // when
            var result = tagResolver.resolve(event);

            // then
            assertThat(result).containsExactly(new Tag("coupons", "SAVE10"));
        }

        @Test
        void shouldSkipEntriesOfMapWhenToStringOfKeyOrValueReturnsNull() {
            // given
            var byKey = new HashMap<NullText, String>();
            byKey.put(new NullText(null), "ignored");
            byKey.put(new NullText("k1"), "v1");
            var byValue = new HashMap<String, NullText>();
            byValue.put("k2", new NullText(null));
            byValue.put("k3", new NullText("v3"));
            var event = anEventMessage(new NullTextMapRecord(byKey, byValue));

            // when
            var result = tagResolver.resolve(event);

            // then
            assertThat(result).containsExactlyInAnyOrder(new Tag("k1", "v1"), new Tag("custom", "v3"));
        }

        @Test
        void shouldNotConvertEntryOfMapWhenOtherComponentIsNull() {
            // given
            var byKey = new HashMap<FailingText, String>();
            byKey.put(new FailingText(), null);
            var byValue = new HashMap<String, FailingText>();
            byValue.put(null, new FailingText());
            var event = anEventMessage(new FailingTextMapRecord(byKey, byValue));

            // when
            var result = tagResolver.resolve(event);

            // then
            assertThat(result).isEmpty();
        }
    }

    @Nested
    class SubclassTests {

        static class PrefixingTagResolver extends AnnotationBasedTagResolver {

            @Override
            protected Function<Object, @Nullable Object> valueReaderOf(Member member) {
                var valueReader = super.valueReaderOf(member);
                return payload -> {
                    var value = valueReader.apply(payload);
                    return "".equals(value) ? null : "read-" + value;
                };
            }

            @Override
            protected String defaultKeyOf(Member member) {
                return "name-" + super.defaultKeyOf(member);
            }
        }

        static class TaggedClass {

            @EventTag
            private final String field = "1";

            @EventTag(key = "customKey")
            private final String keyedField = "2";

            @EventTag
            private final String empty = "";

            @EventTag
            public String getMethod() {
                return "3";
            }
        }

        @Test
        void shouldCreateTagsFromValueAndNameThatSubclassReturns() {
            // given
            var event = anEventMessage(new TaggedClass());

            // when
            var result = new PrefixingTagResolver().resolve(event);

            // then
            assertEquals(
                    Set.of(
                            new Tag("name-field", "read-1"),
                            new Tag("customKey", "read-2"),
                            new Tag("name-method", "read-3")
                    ),
                    result
            );
        }

        @Test
        void shouldReuseValueReaderOfSubclassForEventsOfSamePayloadType() {
            // given
            record TaggedRecord(@EventTag String id) {

            }
            var lookups = new AtomicInteger();
            var resolver = new AnnotationBasedTagResolver() {
                @Override
                protected Function<Object, @Nullable Object> valueReaderOf(Member member) {
                    lookups.incrementAndGet();
                    return payload -> "read-" + ((TaggedRecord) payload).id();
                }
            };

            // when
            var first = resolver.resolve(anEventMessage(new TaggedRecord("1")));
            var second = resolver.resolve(anEventMessage(new TaggedRecord("2")));

            // then
            assertEquals(Set.of(new Tag("id", "read-1")), first);
            assertEquals(Set.of(new Tag("id", "read-2")), second);
            assertEquals(1, lookups.get());
        }

        @Test
        void shouldWrapExceptionOfValueReaderOfSubclass() {
            // given
            var failure = new IllegalStateException("Cannot convert the value");
            var resolver = new AnnotationBasedTagResolver() {
                @Override
                protected Function<Object, @Nullable Object> valueReaderOf(Member member) {
                    return payload -> {
                        throw failure;
                    };
                }
            };
            var event = anEventMessage(new TaggedClass());

            // when/then
            var exception = assertThrows(
                    AnnotationBasedTagResolver.TagResolutionException.class,
                    () -> resolver.resolve(event)
            );
            assertSame(failure, exception.getCause());
        }

        @Test
        void shouldNotWrapExceptionOfValueReaderLookupOfSubclass() {
            // given
            var failure = new IllegalStateException("Cannot find the conversion");
            var resolver = new AnnotationBasedTagResolver() {
                @Override
                protected Function<Object, @Nullable Object> valueReaderOf(Member member) {
                    throw failure;
                }
            };
            var event = anEventMessage(new TaggedClass());

            // when/then
            var exception = assertThrows(IllegalStateException.class, () -> resolver.resolve(event));
            assertSame(failure, exception);
        }
    }
}
