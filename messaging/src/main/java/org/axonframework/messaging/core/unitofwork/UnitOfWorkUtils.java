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

import org.axonframework.common.annotation.Internal;
import org.axonframework.messaging.core.Context;

/**
 * Utility methods to resolve information about the {@link UnitOfWork} a {@link ProcessingContext} potentially belongs
 * to.
 * <p>
 * This class is internal, as it only bridges information from the {@code UnitOfWork} to the components that receive
 * nothing but the {@code ProcessingContext}.
 *
 * @author Steven van Beelen
 * @since 5.5.0
 */
@Internal
public abstract class UnitOfWorkUtils {

    static final Context.ResourceKey<Boolean> SAME_THREAD_PROCESSING =
            Context.ResourceKey.withLabel("sameThreadProcessing");

    private UnitOfWorkUtils() {
        // Utility class
    }

    /**
     * Resolves whether same-thread processing is required for the given {@code context}, which is the case when it
     * belongs to a {@link UnitOfWork} that blocks the thread invoking it until the processing completes.
     * <p>
     * Such a {@code UnitOfWork} invokes all its processing on the invoking thread. This allows for thread-bound
     * resources, such as most transactional solutions, to be started on that thread. A component that waits for another
     * process to complete within the {@code context} can in these cases not hand its continuation over to another
     * thread, as that would invoke it outside of those resources. Instead, tt should wait on the current thread
     * instead.
     *
     * @param context the {@link ProcessingContext} to resolve whether same-thread processing is required for
     * @return {@code true} if same-thread processing is required for the {@code context}, {@code false} otherwise
     */
    public static boolean sameThreadProcessingRequiredFor(ProcessingContext context) {
        return Boolean.TRUE.equals(context.getResource(SAME_THREAD_PROCESSING));
    }
}
