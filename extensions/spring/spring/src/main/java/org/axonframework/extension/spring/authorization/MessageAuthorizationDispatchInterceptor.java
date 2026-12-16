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

import static org.axonframework.extension.spring.authorization.MessageAuthorizationHandlerInterceptor.METADATA_AUTHORITIES_KEY;

/**
 * A {@link MessageDispatchInterceptor} that adds the {@code username} and {@code authorities} of the current
 * {@link Authentication} to the {@link Metadata} of outgoing {@link Message Messages}.
 * <p>
 * The {@code username} is the {@link Authentication#getName() name} of the authentication. The {@code authorities} are
 * the comma-separated {@link GrantedAuthority#getAuthority() authorities} of the authentication.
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
     * Construct a {@code MessageAuthorizationDispatchInterceptor}.
     *
     * @since 5.5.0
     */
    public MessageAuthorizationDispatchInterceptor() {
        // Nothing to initialize.
    }

    /**
     * Construct a {@code MessageAuthorizationDispatchInterceptor}.
     *
     * @param converter ignored, as the {@link Authentication#getName() name} of the authentication is a {@code String}
     *                  and requires no conversion
     * @deprecated in favor of {@link #MessageAuthorizationDispatchInterceptor()}, as the {@link Converter} is no longer
     * required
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

        logger.debug("Adding message metadata for username & authorities.");
        Map<String, String> authenticationDetails = new java.util.HashMap<>();
        authenticationDetails.put(METADATA_USERNAME_KEY, authentication.getName());
        String authorities = authentication.getAuthorities()
                                           .stream()
                                           .map(GrantedAuthority::getAuthority)
                                           .collect(Collectors.joining(","));
        authenticationDetails.put(METADATA_AUTHORITIES_KEY, authorities);
        //noinspection unchecked
        return interceptorChain.proceed((T) message.andMetadata(authenticationDetails), context);
    }
}
