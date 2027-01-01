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

package org.axonframework.extension.kotlin.common.fixture;

import kotlin.jvm.JvmInline;

/**
 * A value class that lacks the {@code box-impl} method. Kotlin generates this method for every {@code @JvmInline} value
 * class, so none is expected to lack it. As a precaution, this class serves to test that the failure would be clear. It
 * is written in Java, because the Kotlin compiler cannot produce such a class.
 */
@JvmInline
public final class WithoutBoxMethod {

}
