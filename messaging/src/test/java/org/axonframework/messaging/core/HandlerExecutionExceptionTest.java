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

package org.axonframework.messaging.core;

import org.axonframework.common.TypeReference;
import org.axonframework.conversion.ChainingContentTypeConverter;
import org.axonframework.conversion.ConversionException;
import org.axonframework.conversion.Converter;
import org.junit.jupiter.api.*;

import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * Test class validating the {@link HandlerExecutionException}.
 */
class HandlerExecutionExceptionTest {

    @Test
    void resolveDetailsFromNestedExecutionException() {
        Exception exception = new RuntimeException(new StubHandlerExecutionException("test", null, "Details!"));

        assertEquals("Details!", HandlerExecutionException.resolveDetails(exception).orElse(null));
    }

    @Test
    void resolveDetailsFromExecutionException() {
        Exception exception = new StubHandlerExecutionException("test", null, "Details!");

        assertEquals("Details!", HandlerExecutionException.resolveDetails(exception).orElse(null));
    }

    @Test
    void resolveDetailsFromNull() {
        assertFalse(HandlerExecutionException.resolveDetails(null).isPresent());
    }

    @Test
    void resolveDetailsFromRuntimeException() {
        assertFalse(HandlerExecutionException.resolveDetails(new RuntimeException()).isPresent());
    }

    @Test
    void resolveDetailsTypeFromNestedExecutionException() {
        VersionedType type = VersionedType.of("MyErrorType", "1.0.0");
        Exception exception = new RuntimeException(new StubHandlerExecutionException("test", null, "Details!", type));

        assertThat(HandlerExecutionException.resolveDetailsType(exception)).contains(type);
    }

    @Test
    void resolveDetailsTypeFromExecutionException() {
        VersionedType type = VersionedType.of("MyErrorType", "1.0.0");
        Exception exception = new StubHandlerExecutionException("test", null, "Details!", type);

        assertThat(HandlerExecutionException.resolveDetailsType(exception)).contains(type);
    }

    @Test
    void resolveDetailsTypeFromNull() {
        assertThat(HandlerExecutionException.resolveDetailsType(null)).isEmpty();
    }

    @Test
    void resolveDetailsTypeFromRuntimeException() {
        assertThat(HandlerExecutionException.resolveDetailsType(new RuntimeException())).isEmpty();
    }

    @Test
    void detailsTypeReturnsEmptyWhenNotProvided() {
        StubHandlerExecutionException exception = new StubHandlerExecutionException("test", null, "Details!");

        assertThat(exception.detailsType()).isEmpty();
    }

    @Test
    void detailsTypeReturnsProvidedType() {
        VersionedType type = VersionedType.of("MyErrorType", "1.0.0");
        StubHandlerExecutionException exception =
                new StubHandlerExecutionException("test", null, "Details!", type);

        assertThat(exception.detailsType()).contains(type);
    }

    @Test
    void detailsTypeInheritedFromCause() {
        VersionedType type = VersionedType.of("MyErrorType", "1.0.0");
        StubHandlerExecutionException cause =
                new StubHandlerExecutionException("cause", null, "Details!", type);
        StubHandlerExecutionException outer = new StubHandlerExecutionException("outer", cause);

        assertThat(outer.detailsType()).contains(type);
        assertThat(outer.getDetails(String.class)).contains("Details!");
    }

    @Test
    void resolveDetailsDoesNotStopOnExceptionWithDetailsTypeOnly() {
        VersionedType type = VersionedType.of("MyErrorType", "1.0.0");
        StubHandlerExecutionException inner =
                new StubHandlerExecutionException("inner", null, "InnerDetails!");
        StubHandlerExecutionException outer =
                new StubHandlerExecutionException("outer", inner, null, type);

        assertThat(HandlerExecutionException.resolveDetails(outer)).contains("InnerDetails!");
    }

    @Test
    void constructorWithDetailsTypeAndConverterAppliesItLazily() {
        String stringDetails = "details";
        byte[] byteDetails = stringDetails.getBytes(StandardCharsets.UTF_8);
        Converter converter = spy(new ChainingContentTypeConverter());
        VersionedType type = VersionedType.of("MyErrorType", "1.0.0");

        StubHandlerExecutionException exception =
                new StubHandlerExecutionException("test", null, byteDetails, type, converter, false);
        String result = exception.getDetails(String.class).orElse(null);

        assertThat(result).isEqualTo(stringDetails);
        assertThat(exception.detailsType()).contains(type);
        verify(converter).convert(eq(byteDetails), eq((Type) String.class));
    }

    @Test
    void validatePresenceOfStackTraceWithWritableStackTraceSetting() {
        Exception exception = new StubHandlerExecutionException("Some message");
        assertEquals(0, exception.getStackTrace().length);

        exception = new StubHandlerExecutionException("Some message", new RuntimeException());
        assertEquals(0, exception.getStackTrace().length);

        exception = new StubHandlerExecutionException("Some message", new RuntimeException(), "Some details");
        assertEquals(0, exception.getStackTrace().length);

        exception = new StubHandlerExecutionException("Some message", new RuntimeException(), "Some details", false);
        assertEquals(0, exception.getStackTrace().length);

        exception = new StubHandlerExecutionException("Some message", new RuntimeException(), "Some details", true);
        assertTrue(exception.getStackTrace().length > 0);
    }

    @Nested
    class TypedDetails {

        private Converter converter;
        private final String exStringDetails = "details";
        private final byte[] exByteDetails = exStringDetails.getBytes(StandardCharsets.UTF_8);

        @BeforeEach
        void setUp() {
            converter = spy(new ChainingContentTypeConverter());
        }

        @Test
        void getDetailsClassReturnsDetailsWithoutConversionOnSameType() {
            StubHandlerExecutionException exception =
                    new StubHandlerExecutionException("test", null, exStringDetails, converter, false);

            String result = exception.getDetails(String.class).orElse(null);

            assertThat(result).isEqualTo(exStringDetails);
        }

        @Test
        void getDetailsClassInvokesConverterOnDifferentType() {
            StubHandlerExecutionException exception =
                    new StubHandlerExecutionException("test", null, exByteDetails, converter, false);

            String result = exception.getDetails(String.class).orElse(null);

            assertThat(result).isEqualTo(exStringDetails);
            verify(converter).convert(eq(exByteDetails), eq((Type) String.class));
        }

        @Test
        void getDetailsClassFailsWithConversionExceptionWithoutConverter() {
            StubHandlerExecutionException exception =
                    new StubHandlerExecutionException("test", null, exByteDetails);

            assertThatThrownBy(() -> exception.getDetails(Integer.class))
                    .isInstanceOf(ConversionException.class);
        }

        @Test
        void getDetailsClassWithExplicitConverterOverridesStoredConverter() {
            StubHandlerExecutionException exception =
                    new StubHandlerExecutionException("test", null, exByteDetails, converter, false);
            Converter explicitConverter = spy(new ChainingContentTypeConverter());

            String result = exception.getDetails(String.class, explicitConverter).orElse(null);

            assertThat(result).isEqualTo(exStringDetails);
            verify(explicitConverter).convert(eq(exByteDetails), eq((Type) String.class));
            verifyNoInteractions(converter);
        }

        @Test
        void getDetailsClassReturnsEmptyWhenNoDetailsPresent() {
            StubHandlerExecutionException exception = new StubHandlerExecutionException("test");

            assertThat(exception.getDetails(String.class)).isEmpty();
        }

        @Test
        void getDetailsTypeReferenceInvokesConverter() {
            StubHandlerExecutionException exception =
                    new StubHandlerExecutionException("test", null, exByteDetails, converter, false);

            String result = exception.getDetails(new TypeReference<String>() {
            }).orElse(null);

            assertThat(result).isEqualTo(exStringDetails);
            verify(converter).convert(eq(exByteDetails), eq((Type) String.class));
        }

        @Test
        void getDetailsTypeReferenceFailsWithConversionExceptionWithoutConverter() {
            StubHandlerExecutionException exception =
                    new StubHandlerExecutionException("test", null, exByteDetails);

            assertThatThrownBy(() -> exception.getDetails(new TypeReference<Integer>() {
                    }))
                    .isInstanceOf(ConversionException.class);
        }

        @Test
        void getDetailsTypeReferenceWithExplicitConverterOverridesStoredConverter() {
            StubHandlerExecutionException exception =
                    new StubHandlerExecutionException("test", null, exByteDetails, converter, false);
            Converter explicitConverter = spy(new ChainingContentTypeConverter());

            String result = exception.getDetails(new TypeReference<String>() {
            }, explicitConverter).orElse(null);

            assertThat(result).isEqualTo(exStringDetails);
            verify(explicitConverter).convert(eq(exByteDetails), eq((Type) String.class));
            verifyNoInteractions(converter);
        }

        @Test
        void getDetailsTypeReferenceInvokesConverterForParameterizedTypeEvenWhenRawTypeMatches() {
            // given: details whose raw type (List) matches the requested TypeReference's raw type, but not its
            // generic parameter
            List<String> storedDetails = List.of("a", "b");
            List<Integer> convertedDetails = List.of(1, 2);
            Converter explicitConverter = mock(Converter.class);
            when(explicitConverter.convert(eq(storedDetails), any(Type.class))).thenReturn(convertedDetails);
            StubHandlerExecutionException exception =
                    new StubHandlerExecutionException("test", null, storedDetails);

            // when
            List<Integer> result = exception.getDetails(new TypeReference<List<Integer>>() {
            }, explicitConverter).orElse(null);

            // then: the converter is invoked rather than the raw-type match being (unsafely) treated as a hit
            assertThat(result).isEqualTo(convertedDetails);
            verify(explicitConverter).convert(eq(storedDetails), any(Type.class));
        }

        @Test
        void getDetailsTypeInvokesConverter() {
            StubHandlerExecutionException exception =
                    new StubHandlerExecutionException("test", null, exByteDetails, converter, false);
            Type type = String.class;

            String result = exception.<String>getDetails(type).orElse(null);

            assertThat(result).isEqualTo(exStringDetails);
            verify(converter).convert(eq(exByteDetails), eq(type));
        }

        @Test
        void getDetailsTypeFailsWithConversionExceptionWithoutConverter() {
            StubHandlerExecutionException exception =
                    new StubHandlerExecutionException("test", null, exByteDetails);
            Type type = Integer.class;

            assertThatThrownBy(() -> exception.<Integer>getDetails(type))
                    .isInstanceOf(ConversionException.class);
        }

        @Test
        void getDetailsTypeWithExplicitConverterOverridesStoredConverter() {
            StubHandlerExecutionException exception =
                    new StubHandlerExecutionException("test", null, exByteDetails, converter, false);
            Converter explicitConverter = spy(new ChainingContentTypeConverter());
            Type type = String.class;

            String result = exception.<String>getDetails(type, explicitConverter).orElse(null);

            assertThat(result).isEqualTo(exStringDetails);
            verify(explicitConverter).convert(eq(exByteDetails), eq(type));
            verifyNoInteractions(converter);
        }

        @Test
        void getDetailsUsesConverterInheritedFromCause() {
            // given: a cause carrying raw details alongside a Converter able to convert them
            StubHandlerExecutionException cause =
                    new StubHandlerExecutionException("cause", null, exByteDetails, converter, false);
            StubHandlerExecutionException exception =
                    new StubHandlerExecutionException("outer", cause);

            // when
            String result = exception.getDetails(String.class).orElse(null);

            // then: the outer exception inherited both the details and the converter from the cause
            assertThat(result).isEqualTo(exStringDetails);
            verify(converter).convert(eq(exByteDetails), eq((Type) String.class));
        }
    }

    private static class StubHandlerExecutionException extends HandlerExecutionException {

        public StubHandlerExecutionException(String message) {
            super(message);
        }

        public StubHandlerExecutionException(String message, Throwable cause) {
            super(message, cause);
        }

        public StubHandlerExecutionException(String message, Throwable cause, Object details) {
            super(message, cause, details);
        }

        public StubHandlerExecutionException(String message,
                                             Throwable cause,
                                             Object details,
                                             boolean writableStackTrace) {
            super(message, cause, details, writableStackTrace);
        }

        public StubHandlerExecutionException(String message,
                                             Throwable cause,
                                             Object details,
                                             VersionedType detailsType) {
            super(message, cause, details, detailsType);
        }

        public StubHandlerExecutionException(String message,
                                             Throwable cause,
                                             Object details,
                                             Converter converter,
                                             boolean writableStackTrace) {
            super(message, cause, details, converter, writableStackTrace);
        }

        public StubHandlerExecutionException(String message,
                                             Throwable cause,
                                             Object details,
                                             VersionedType detailsType,
                                             Converter converter,
                                             boolean writableStackTrace) {
            super(message, cause, details, detailsType, converter, writableStackTrace);
        }
    }
}