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

package org.axonframework.messaging.core.annotation;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Test class validating the {@link UnsupportedHandlerException}.
 */
class UnsupportedHandlerExceptionTest {

    @ParameterizedTest
    @CsvSource({
            "1, 1st", "2, 2nd", "3, 3rd", "4, 4th", "10, 10th",
            "11, 11th", "12, 12th", "13, 13th", "21, 21st", "22, 22nd", "111, 111th", "123, 123rd"
    })
    void writesTheOrdinalOfAParameterPosition(int number, String expected) {
        assertThat(UnsupportedHandlerException.ordinal(number)).isEqualTo(expected);
    }
}
