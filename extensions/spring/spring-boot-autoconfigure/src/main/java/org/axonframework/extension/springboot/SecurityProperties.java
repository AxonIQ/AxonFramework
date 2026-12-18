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
package org.axonframework.extension.springboot;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Configuration properties for the Spring Security support of Axon Framework.
 *
 * @author Steven van Beelen
 * @since 5.4.4
 */
@ConfigurationProperties(prefix = "axon.security")
public class SecurityProperties {

    /**
     * Whether the {@code username} of the current {@code Authentication} is added to the metadata of dispatched
     * messages. Defaults to {@code false}.
     * <p>
     * The {@code authorities} are always added. Note that {@code Authentication#getName()} falls back to the
     * {@code toString()} of the principal when it is not a {@code UserDetails}, {@code AuthenticatedPrincipal} or
     * {@code java.security.Principal}, which may expose more than a name.
     */
    private boolean includeUsername = false;

    /**
     * Whether the {@code username} is added to the metadata of dispatched messages. Defaults to {@code false}.
     *
     * @return {@code true} if the {@code username} is added, {@code false} otherwise
     */
    public boolean isIncludeUsername() {
        return includeUsername;
    }

    /**
     * Sets whether the {@code username} is added to the metadata of dispatched messages.
     *
     * @param includeUsername {@code true} to add the {@code username}, {@code false} otherwise
     */
    public void setIncludeUsername(boolean includeUsername) {
        this.includeUsername = includeUsername;
    }
}
