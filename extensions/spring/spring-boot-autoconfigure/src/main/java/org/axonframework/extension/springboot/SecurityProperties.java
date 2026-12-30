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
     * Whether the Spring Security support is enabled.
     * <p>
     * Defaults to {@code true}.
     * <p>
     * When {@code false}, neither the {@code SecuredMessageHandlerDefinition} nor the
     * {@code MessageAuthorizationDispatchInterceptor} is registered, so {@code @Secured} is not enforced and no
     * {@code authorities} are added to message metadata.
     */
    private boolean enabled = true;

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
     * Whether {@code @EventHandler} methods are secured by {@code @Secured}.
     * <p>
     * Defaults to {@code false}. Enabling this also registers a {@code MessageAuthorizationDispatchInterceptor} for
     * events to ensure they carry {@code authorities} to be validated.
     */
    private boolean eventHandler = false;

    /**
     * Whether the Spring Security support is enabled.
     * <p>
     * Defaults to {@code true}.
     *
     * @return {@code true} if the Spring Security support is enabled, {@code false} otherwise
     */
    public boolean isEnabled() {
        return enabled;
    }

    /**
     * Sets whether the Spring Security support is enabled.
     *
     * @param enabled {@code true} to enable the Spring Security support, {@code false} otherwise
     */
    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    /**
     * Whether the {@code username} is added to the metadata of dispatched messages.
     * <p>
     * Defaults to {@code false}.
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

    /**
     * Whether {@code @EventHandler} methods are secured by {@code @Secured}.
     * <p>
     * Defaults to {@code false}.
     *
     * @return {@code true} if {@code @EventHandler} methods are secured, {@code false} otherwise
     */
    public boolean isEventHandler() {
        return eventHandler;
    }

    /**
     * Sets whether {@code @EventHandler} methods are secured by {@code @Secured}.
     *
     * @param eventHandler {@code true} to secure {@code @EventHandler} methods, {@code false} otherwise
     */
    public void setEventHandler(boolean eventHandler) {
        this.eventHandler = eventHandler;
    }
}
