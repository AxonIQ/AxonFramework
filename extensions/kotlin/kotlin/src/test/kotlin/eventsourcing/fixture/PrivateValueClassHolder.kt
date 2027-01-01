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

package org.axonframework.extension.kotlin.eventsourcing.fixture

import org.axonframework.eventsourcing.annotation.EventTag

@JvmInline
private value class Code(val value: String) {
    override fun toString() = "code_$value"
}

/** Its value class is not accessible from the package of the resolver. */
class PrivateValueClassHolder(code: String) {

    @field:EventTag
    private val code = Code(code)
}
