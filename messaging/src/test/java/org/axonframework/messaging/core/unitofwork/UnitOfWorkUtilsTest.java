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

package org.axonframework.messaging.core.unitofwork;

import org.axonframework.common.DirectExecutor;
import org.axonframework.messaging.core.Context;
import org.axonframework.messaging.core.EmptyApplicationContext;
import org.junit.jupiter.api.*;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Test class validating the {@link UnitOfWorkUtils}.
 *
 * @author Steven van Beelen
 */
class UnitOfWorkUtilsTest {

    @Nested
    class SameThreadProcessingRequiredFor {

        @Test
        void isTrueForAUnitOfWorkThatForcesSyncProcessing() {
            // given
            UnitOfWork unitOfWork = unitOfWork(true);

            // when
            boolean result = resolveWithin(unitOfWork);

            // then
            assertThat(result).isTrue();
        }

        @Test
        void isFalseForAUnitOfWorkThatDoesNotForceSyncProcessing() {
            // given
            UnitOfWork unitOfWork = unitOfWork(false);

            // when
            boolean result = resolveWithin(unitOfWork);

            // then
            assertThat(result).isFalse();
        }

        @Test
        void isFalseForAContextWithoutTheResource() {
            // when / then
            assertThat(UnitOfWorkUtils.sameThreadProcessingRequiredFor(new StubProcessingContext())).isFalse();
        }

        @Test
        void isTrueForAContextWithTheResourceSetToTrue() {
            // given
            ProcessingContext context =
                    new StubProcessingContext().withResource(UnitOfWorkUtils.SAME_THREAD_PROCESSING, true);

            // when / then
            assertThat(UnitOfWorkUtils.sameThreadProcessingRequiredFor(context)).isTrue();
        }

        @Test
        void isFalseForAContextWithTheResourceSetToFalse() {
            // given
            ProcessingContext context =
                    new StubProcessingContext().withResource(UnitOfWorkUtils.SAME_THREAD_PROCESSING, false);

            // when / then
            assertThat(UnitOfWorkUtils.sameThreadProcessingRequiredFor(context)).isFalse();
        }

        @Test
        void isResolvedThroughABranchedContext() {
            // given
            UnitOfWork unitOfWork = unitOfWork(true);
            AtomicBoolean result = new AtomicBoolean();

            // when
            unitOfWork.executeWithResult(pc -> {
                ProcessingContext branch = pc.withResource(Context.ResourceKey.withLabel("other"), "value");
                result.set(UnitOfWorkUtils.sameThreadProcessingRequiredFor(branch));
                return CompletableFuture.completedFuture(null);
            });

            // then
            assertThat(result).isTrue();
        }

        private UnitOfWork unitOfWork(boolean forceSyncProcessing) {
            return new UnitOfWork("unit-of-work-id",
                                  DirectExecutor.instance(),
                                  forceSyncProcessing,
                                  EmptyApplicationContext.INSTANCE,
                                  null);
        }

        private boolean resolveWithin(UnitOfWork unitOfWork) {
            AtomicBoolean result = new AtomicBoolean();
            unitOfWork.executeWithResult(pc -> {
                result.set(UnitOfWorkUtils.sameThreadProcessingRequiredFor(pc));
                return CompletableFuture.completedFuture(null);
            });
            return result.get();
        }
    }
}
