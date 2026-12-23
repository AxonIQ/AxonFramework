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

import org.junit.jupiter.api.*;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Test class validating that the implementations of {@link VersionedType} follow its equality contract, so they can
 * be compared and used as keys interchangeably.
 *
 * @author John Hendrikx
 */
class VersionedTypeTest {

    private static final MessageType MESSAGE_TYPE = new MessageType("com.example.Account", "1.0.0");
    private static final VersionedType SIMPLE_TYPE = VersionedType.of("com.example.Account", "1.0.0");

    @Test
    void shouldBeEqualAcrossImplementationsInBothDirections() {
        assertThat(MESSAGE_TYPE).isEqualTo(SIMPLE_TYPE);
        assertThat(SIMPLE_TYPE).isEqualTo(MESSAGE_TYPE);
    }

    @Test
    void shouldHaveTheSameHashCodeAcrossImplementations() {
        assertThat(MESSAGE_TYPE.hashCode()).isEqualTo(SIMPLE_TYPE.hashCode());
    }

    @Test
    void shouldHaveTheHashCodeTheContractSpecifies() {
        int expected = 31 * MESSAGE_TYPE.qualifiedName().hashCode() + MESSAGE_TYPE.version().hashCode();

        assertThat(MESSAGE_TYPE.hashCode()).isEqualTo(expected);
        assertThat(SIMPLE_TYPE.hashCode()).isEqualTo(expected);
    }

    @Test
    void shouldNotBeEqualWhenTheVersionDiffers() {
        assertThat(MESSAGE_TYPE).isNotEqualTo(VersionedType.of("com.example.Account", "2.0.0"));
        assertThat(VersionedType.of("com.example.Account", "2.0.0")).isNotEqualTo(MESSAGE_TYPE);
    }

    @Test
    void shouldNotBeEqualWhenTheNameDiffers() {
        assertThat(MESSAGE_TYPE).isNotEqualTo(VersionedType.of("com.example.Ledger", "1.0.0"));
        assertThat(VersionedType.of("com.example.Ledger", "1.0.0")).isNotEqualTo(MESSAGE_TYPE);
    }

    @Test
    void shouldFindAKeyOfOneImplementationWithAnotherImplementation() {
        Map<VersionedType, String> byType = Map.of(MESSAGE_TYPE, "found");

        assertThat(byType.get(SIMPLE_TYPE)).isEqualTo("found");
    }
}
