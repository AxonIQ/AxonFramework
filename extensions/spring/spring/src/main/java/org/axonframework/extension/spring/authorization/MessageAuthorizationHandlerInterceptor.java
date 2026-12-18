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

import org.axonframework.common.annotation.AnnotationUtils;
import org.axonframework.messaging.core.Message;
import org.axonframework.messaging.core.MessageHandlerInterceptor;
import org.axonframework.messaging.core.MessageHandlerInterceptorChain;
import org.axonframework.messaging.core.MessageStream;
import org.axonframework.messaging.core.unitofwork.ProcessingContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.access.annotation.Secured;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;


/**
 * A {@link MessageHandlerInterceptor} that verifies authorization based on {@link Secured} annotations on the payload
 * of {@link Message Messages}.
 * <p>
 * The check relies on {@link Message#payloadType()}, which is a serialized type such as {@code byte[]} for messages
 * received from a distributed bus or read from an event store. The check is skipped for those messages.
 * {@link SecuredMessageHandlerDefinition} secures handlers through the payload type they declare, which does not have
 * this limitation, and is registered automatically by the Spring Boot starter.
 *
 * @param <M> The message type this interceptor can process
 * @author Roald Bankras
 * @since 4.11.0
 * @deprecated in favor of {@link SecuredMessageHandlerDefinition}, which applies {@link Secured} annotations on the
 * payload type a handler declares
 */
@Deprecated(since = "5.5.0", forRemoval = true)
public class MessageAuthorizationHandlerInterceptor<M extends Message> implements MessageHandlerInterceptor<M> {

    /**
     * Metadata key for authorities.
     */
    public static final String METADATA_AUTHORITIES_KEY =
            MessageAuthorizationDispatchInterceptor.METADATA_AUTHORITIES_KEY;
    private static final Logger logger = LoggerFactory.getLogger(MessageAuthorizationHandlerInterceptor.class);

    @Override
    public MessageStream<?> interceptOnHandle(M message,
                                              ProcessingContext context,
                                              MessageHandlerInterceptorChain<M> interceptorChain) {
        if (!AnnotationUtils.isAnnotationPresent(message.payloadType(), Secured.class)) {
            return interceptorChain.proceed(message, context);
        }
        Secured annotation = message.payloadType().getAnnotation(Secured.class);
        Set<String> requiredAuthorities = Arrays.stream(annotation.value()).collect(Collectors.toSet());
        try {
            Set<String> messageAuthorities =
                    Optional.ofNullable(message.metadata().get(METADATA_AUTHORITIES_KEY))
                            .map(authorityMetadata -> {
                                if (logger.isDebugEnabled()) {
                                    logger.debug("Found authorities [{}]", authorityMetadata);
                                }
                                return new HashSet<>(Arrays.asList(authorityMetadata.split(",")));
                            })
                            .orElseThrow(() -> new UnauthorizedMessageException(
                                    "No authorities found for message with identifier [" + message.identifier() + "]"
                            ));

            if (logger.isDebugEnabled()) {
                logger.debug("Authorizing for [{}] and [{}]", message.type().name(), annotation.value());
            }

            messageAuthorities.retainAll(requiredAuthorities);
            if (!messageAuthorities.isEmpty()) {
                return interceptorChain.proceed(message, context);
            }
            throw new UnauthorizedMessageException(
                    "Unauthorized message with identifier [" + message.identifier() + "]"
            );
        } catch (UnauthorizedMessageException e) {
            return MessageStream.failed(new UnauthorizedMessageException(
                    "Unauthorized message with identifier [" + message.identifier() + "]"
            ));
        }
    }
}

