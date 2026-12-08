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

package org.axonframework.extension.kotlin.eventsourcing

import org.axonframework.eventsourcing.eventstore.AnnotationBasedTagResolver

/**
 * Thrown by the [AnnotationBasedKotlinTagResolver] when it cannot resolve the tags of an event: a tagged member that
 * it does not support, or a failure in reading a tagged member or in building its tags. It plays the role that the
 * [AnnotationBasedTagResolver.TagResolutionException] plays for the [AnnotationBasedTagResolver].
 *
 * @param message The message describing the failure.
 * @param cause The cause of the failure, if any.
 * @author Alexey Afanasyev
 * @since 5.5.0
 */
class KotlinTagResolutionException internal constructor(message: String, cause: Throwable? = null) :
    RuntimeException(message, cause)
