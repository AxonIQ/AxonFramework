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

package org.axonframework.extension.spring.authorization;

import org.axonframework.conversion.Converter;
import org.axonframework.messaging.core.Message;
import org.axonframework.messaging.core.MessageDispatchInterceptor;
import org.axonframework.messaging.core.MessageDispatchInterceptorChain;
import org.axonframework.messaging.core.MessageStream;
import org.axonframework.messaging.core.Metadata;
import org.axonframework.messaging.core.unitofwork.ProcessingContext;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.Map;
import java.util.stream.Collectors;

/**
 * A {@link MessageDispatchInterceptor} that adds the {@code authorities} of the current {@link Authentication} to the
 * {@link Metadata} of outgoing {@link Message Messages}, intended for
 * {@link org.axonframework.messaging.commandhandling.CommandMessage} and
 * {@link org.axonframework.messaging.queryhandling.QueryMessage} implementations first and foremost
 * <p>
 * The {@code authorities} are the comma-separated {@link GrantedAuthority#getAuthority() authorities} of the
 * authentication. Optionally, the {@code username}, being the {@link Authentication#getName() name} of the
 * authentication, is added too. This is disabled by default, and can be enabled through
 * {@link #MessageAuthorizationDispatchInterceptor(boolean)}.
 * <p>
 * Spring Security resolves the name from a {@link org.springframework.security.core.userdetails.UserDetails},
 * {@link org.springframework.security.core.AuthenticatedPrincipal} or {@link java.security.Principal} principal. For
 * any other principal it falls back to the {@code toString()} of the principal, which may contain a token. Custom
 * principals should therefore implement one of those interfaces.
 * <p>
 * Note that the {@code authorities} metadata is trusted as-is by {@link SecuredMessageHandlerDefinition} and
 * {@link MessageAuthorizationHandlerInterceptor}. Only dispatch messages over a bus that is itself trusted.
 *
 * @param <T> the message type this interceptor can process
 * @author Roald Bankras
 * @since 4.11.0
 */
public class MessageAuthorizationDispatchInterceptor<T extends Message> implements MessageDispatchInterceptor<T> {

    private static final Logger logger = LoggerFactory.getLogger(MessageAuthorizationDispatchInterceptor.class);

    /**
     * Metadata key under which the {@link Authentication#getName() name} of the authentication is stored.
     */
    public static final String METADATA_USERNAME_KEY = "username";

    /**
     * Metadata key under which the comma-separated {@link GrantedAuthority#getAuthority() authorities} of the
     * authentication are stored.
     */
    public static final String METADATA_AUTHORITIES_KEY = "authorities";

    private final boolean includeUsername;

    /**
     * Construct a {@code MessageAuthorizationDispatchInterceptor} that adds the {@code authorities} of the current
     * {@link Authentication} to the message {@link Metadata}, without the {@code username}.
     *
     * @since 5.4.4
     */
    public MessageAuthorizationDispatchInterceptor() {
        this(false);
    }

    /**
     * Construct a {@code MessageAuthorizationDispatchInterceptor}, choosing whether the {@code username} is added to
     * the message {@link Metadata}. The {@code authorities} are always added.
     * <p>
     * When {@code includeUsername} is {@code true}, the {@link Authentication#getName() name} of the authentication is
     * stored. For a principal other than a {@link org.springframework.security.core.userdetails.UserDetails},
     * {@link org.springframework.security.core.AuthenticatedPrincipal} or {@link java.security.Principal}, that name is
     * the {@code toString()} of the principal, which may contain more data than intended.
     *
     * @param includeUsername {@code true} to add the {@code username} to the metadata, {@code false} to leave it out
     * @since 5.4.4
     */
    public MessageAuthorizationDispatchInterceptor(boolean includeUsername) {
        this.includeUsername = includeUsername;
        if (includeUsername) {
            logger.info(
                    "This interceptor attaches the Authentication's name as the [{}] metadata value for dispatched messages. "
                            + "Spring Security resolves this name from a UserDetails, AuthenticatedPrincipal or "
                            + "java.security.Principal. For any other principal type the name may default to the toString(), "
                            + "which may store more data than intended. Implement java.security.Principal on "
                            + "custom principals, or disable the username through "
                            + "MessageAuthorizationDispatchInterceptor(false), if this is undesired.",
                    METADATA_USERNAME_KEY
            );
        }
    }

    /**
     * Construct a {@code MessageAuthorizationDispatchInterceptor}.
     *
     * @param converter ignored, as the {@link Authentication#getName() name} of the authentication is a {@code String}
     *                  and requires no conversion
     * @deprecated in favor of {@link #MessageAuthorizationDispatchInterceptor()}, as the {@link Converter} is no longer
     * required. This constructor no longer adds the {@code username} to the metadata. Use
     * {@link #MessageAuthorizationDispatchInterceptor(boolean) MessageAuthorizationDispatchInterceptor(true)} to keep
     * it. The {@code axon.security.include-username} property only applies to the interceptor the Spring Boot starter
     * registers.
     */
    @Deprecated(since = "5.5.0", forRemoval = true)
    public MessageAuthorizationDispatchInterceptor(Converter converter) {
        this();
    }

    @Override
    public MessageStream<?> interceptOnDispatch(T message,
                                                @Nullable ProcessingContext context,
                                                MessageDispatchInterceptorChain<T> interceptorChain) {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null) {
            logger.debug("No authentication found.");
            return interceptorChain.proceed(message, context);
        }

        logger.debug("Adding message metadata for authorities{}.", includeUsername ? " & username" : "");
        Map<String, String> authenticationDetails = new java.util.HashMap<>();
        if (includeUsername) {
            authenticationDetails.put(METADATA_USERNAME_KEY, authentication.getName());
        }
        String authorities = authentication.getAuthorities()
                                           .stream()
                                           .map(GrantedAuthority::getAuthority)
                                           .collect(Collectors.joining(","));
        authenticationDetails.put(METADATA_AUTHORITIES_KEY, authorities);
        //noinspection unchecked
        return interceptorChain.proceed((T) message.andMetadata(authenticationDetails), context);
    }
}
