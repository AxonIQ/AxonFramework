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

package org.axonframework.common.configuration;

import org.junit.jupiter.api.*;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Test class validating the values and the relative order of the {@link DecoratorOrder} constants.
 *
 * @author Steven van Beelen
 */
class DecoratorOrderTest {

    @Test
    void decoratorsAreOrderedFromInnermostToOutermost() {
        // given / when / then
        assertThat(DecoratorOrder.INNERMOST).isLessThan(DecoratorOrder.INTERCEPTING);
        assertThat(DecoratorOrder.INTERCEPTING).isLessThan(DecoratorOrder.RETRYING);
        assertThat(DecoratorOrder.RETRYING).isLessThan(DecoratorOrder.DEFAULT);
        assertThat(DecoratorOrder.DEFAULT).isLessThan(DecoratorOrder.HIERARCHICAL);
        assertThat(DecoratorOrder.HIERARCHICAL).isLessThan(DecoratorOrder.MONITORING);
        assertThat(DecoratorOrder.MONITORING).isLessThan(DecoratorOrder.TRACING);
        assertThat(DecoratorOrder.TRACING).isLessThan(DecoratorOrder.OUTERMOST);
    }

    @Test
    void convertingIsPositionedBetweenInterceptingAndRetrying() {
        // given / when / then
        assertThat(DecoratorOrder.CONVERTING).isGreaterThan(DecoratorOrder.INTERCEPTING);
        assertThat(DecoratorOrder.CONVERTING).isLessThan(DecoratorOrder.RETRYING);
    }

    @Test
    void valuesAreStableApi() {
        // given / when / then
        assertThat(DecoratorOrder.INNERMOST).isEqualTo(Integer.MIN_VALUE);
        assertThat(DecoratorOrder.OUTERMOST).isEqualTo(Integer.MAX_VALUE);
        assertThat(DecoratorOrder.INTERCEPTING).isEqualTo(Integer.MIN_VALUE + 100);
        assertThat(DecoratorOrder.CONVERTING).isEqualTo(Integer.MIN_VALUE + 150);
        assertThat(DecoratorOrder.RETRYING).isEqualTo(Integer.MIN_VALUE + 1000);
        assertThat(DecoratorOrder.DEFAULT).isZero();
        assertThat(DecoratorOrder.HIERARCHICAL).isEqualTo(Integer.MAX_VALUE >> 1);
        assertThat(DecoratorOrder.MONITORING).isEqualTo(Integer.MAX_VALUE - 2000);
        assertThat(DecoratorOrder.TRACING).isEqualTo(Integer.MAX_VALUE - 1000);
    }
}
