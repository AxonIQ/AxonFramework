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

package org.axonframework.modelling.entity;

import org.axonframework.messaging.core.unitofwork.ProcessingContext;
import org.axonframework.messaging.core.unitofwork.StubProcessingContext;
import org.junit.jupiter.api.*;

import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Test class validating the create-if-missing mark of {@link EntityMetamodel}: the entity loaded through
 * {@link EntityMetamodel#loadCreatingIfMissing} is marked only while its load runs, and only for its own type and
 * identifier.
 *
 * @author Mateusz Nowak
 */
class EntityMetamodelCreateIfMissingTest {

    private final ProcessingContext context = new StubProcessingContext();

    @Nested
    class WhileTheLoadRuns {

        @Test
        void marksOnlyTheLoadedEntity() {
            // given
            CompletableFuture<String> load = new CompletableFuture<>();

            // when
            EntityMetamodel.loadCreatingIfMissing(String.class, "id-1", context, () -> load);

            // then
            assertThat(EntityMetamodel.isMarkedCreateIfMissing(String.class, "id-1", context)).isTrue();
            assertThat(EntityMetamodel.isMarkedCreateIfMissing(String.class, "id-2", context)).isFalse();
            assertThat(EntityMetamodel.isMarkedCreateIfMissing(Integer.class, "id-1", context)).isFalse();
        }
    }

    @Nested
    class AfterTheLoad {

        @Test
        void removesTheMarkWhenTheLoadCompletes() {
            // given
            CompletableFuture<String> load = new CompletableFuture<>();
            CompletableFuture<String> result =
                    EntityMetamodel.loadCreatingIfMissing(String.class, "id-1", context, () -> load);

            // when
            load.complete("loaded");

            // then
            assertThat(result).isCompletedWithValue("loaded");
            assertThat(EntityMetamodel.isMarkedCreateIfMissing(String.class, "id-1", context)).isFalse();
        }

        @Test
        void removesTheMarkWhenTheLoadFails() {
            // given
            CompletableFuture<String> load = new CompletableFuture<>();
            CompletableFuture<String> result =
                    EntityMetamodel.loadCreatingIfMissing(String.class, "id-1", context, () -> load);

            // when
            load.completeExceptionally(new IllegalStateException("load failed"));

            // then
            assertThat(result).isCompletedExceptionally();
            assertThat(EntityMetamodel.isMarkedCreateIfMissing(String.class, "id-1", context)).isFalse();
        }

        @Test
        void removesTheMarkAndRethrowsWhenTheLoadThrowsBeforeReturningAFuture() {
            // given
            IllegalStateException failure = new IllegalStateException("load failed");

            // when / then
            assertThatThrownBy(() -> EntityMetamodel.<String>loadCreatingIfMissing(
                    String.class, "id-1", context, () -> {
                        throw failure;
                    }
            )).isSameAs(failure);
            assertThat(EntityMetamodel.isMarkedCreateIfMissing(String.class, "id-1", context)).isFalse();
        }
    }

    @Test
    void nothingIsMarkedWithoutACreateIfMissingLoad() {
        assertThat(EntityMetamodel.isMarkedCreateIfMissing(String.class, "id-1", context)).isFalse();
    }
}
