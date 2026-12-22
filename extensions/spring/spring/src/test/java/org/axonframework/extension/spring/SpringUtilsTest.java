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

package org.axonframework.extension.spring;

import org.axonframework.common.AxonConfigurationException;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.support.AutowireCandidateQualifier;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.beans.factory.support.RootBeanDefinition;

import java.util.concurrent.Executor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Test class validating the {@link SpringUtils}.
 *
 * @author Steven van Beelen
 */
class SpringUtilsTest {

    @Nested
    class FindQualifiedBeanName {

        private final DefaultListableBeanFactory beanFactory = new DefaultListableBeanFactory();

        private void register(String name) {
            register(name, StubExecutor.class);
        }

        private void register(String name, Class<?> type) {
            beanFactory.registerBeanDefinition(name, new RootBeanDefinition(type));
        }

        private void qualified(String name, String qualifier) {
            RootBeanDefinition definition = new RootBeanDefinition(StubExecutor.class);
            definition.addQualifier(new AutowireCandidateQualifier(Qualifier.class, qualifier));
            beanFactory.registerBeanDefinition(name, definition);
        }

        @Test
        void returnsNameOfBeanMatchingOnBeanName() {
            // given
            register("billing");
            register("shipping");

            // when
            String result = SpringUtils.findQualifiedBeanName(beanFactory, Executor.class, "billing");

            // then
            assertThat(result).isEqualTo("billing");
        }

        @Test
        void returnsNameOfBeanMatchingOnAlias() {
            // given
            register("executor");
            beanFactory.registerAlias("executor", "billing");

            // when
            String result = SpringUtils.findQualifiedBeanName(beanFactory, Executor.class, "billing");

            // then
            assertThat(result).isEqualTo("executor");
        }

        @Test
        void returnsNullWhenNoBeanMatches() {
            // given
            register("shipping");

            // when
            String result = SpringUtils.findQualifiedBeanName(beanFactory, Executor.class, "billing");

            // then
            assertThat(result).isNull();
        }

        @Test
        void ignoresBeansOfOtherTypes() {
            // given
            register("billing", String.class);

            // when
            String result = SpringUtils.findQualifiedBeanName(beanFactory, Executor.class, "billing");

            // then
            assertThat(result).isNull();
        }

        @Test
        void doesNotCreateTheMatchingBean() {
            // given
            register("billing", CountingExecutor.class);

            // when
            String result = SpringUtils.findQualifiedBeanName(beanFactory, Executor.class, "billing");

            // then
            assertThat(result).isEqualTo("billing");
            assertThat(CountingExecutor.created).isFalse();
        }

        @Test
        void failsWhenSeveralBeansMatch() {
            // given
            qualified("first", "billing");
            qualified("second", "billing");

            // when / then
            assertThatThrownBy(() -> SpringUtils.findQualifiedBeanName(beanFactory, Executor.class, "billing"))
                    .isInstanceOf(AxonConfigurationException.class)
                    .hasMessageContaining("Several Executor beans are qualified with [billing]");
        }
    }

    static class StubExecutor implements Executor {

        @Override
        public void execute(Runnable command) {
            command.run();
        }
    }

    static class CountingExecutor implements Executor {

        static boolean created = false;

        CountingExecutor() {
            created = true;
        }

        @Override
        public void execute(Runnable command) {
            command.run();
        }
    }
}
