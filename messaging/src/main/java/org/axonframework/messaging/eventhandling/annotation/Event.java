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

package org.axonframework.messaging.eventhandling.annotation;

import org.axonframework.messaging.core.MessageType;
import org.axonframework.messaging.core.QualifiedName;
import org.axonframework.messaging.core.annotation.Message;
import org.axonframework.messaging.eventhandling.EventMessage;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Annotation used to mark an object as an event.
 * <p>
 * Allows for specifying the business/domain {@link #name()} of the event and the {@link #version()} of the event. The
 * fields are used to map an annotated-event to a {@link EventMessage}.
 *
 * @author Steven van Beelen
 * @since 5.0.0
 */
@Message(messageType = EventMessage.class)
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.TYPE, ElementType.ANNOTATION_TYPE})
public @interface Event {

    /**
     * The namespace, or bounded context, of the event.
     * <p>
     * This becomes the {@link QualifiedName#namespace()} of the event's name.
     * <p>
     * Leave this attribute out, or set it to {@code ""} or
     * {@link org.axonframework.messaging.core.annotation.Namespace#DEFAULT}, when this annotation should not name a
     * namespace. The framework then looks for a
     * {@link org.axonframework.messaging.core.annotation.Namespace @Namespace} on the class, an enclosing class, the
     * package, or the module, and uses the first one that names a namespace. A {@code @Namespace} written on the class
     * is used even when this attribute names one. When no {@code @Namespace} names one, the stock resolver uses the
     * package name of the class.
     * <p>
     * {@link org.axonframework.messaging.core.annotation.Namespace#NONE} means the event's name has no namespace.
     *
     * @return the namespace of the event, or an empty string when this annotation does not name one
     * @see QualifiedName#namespace()
     * @see org.axonframework.messaging.core.annotation.AnnotationMessageTypeResolver
     */
    String namespace() default org.axonframework.messaging.core.annotation.Namespace.DEFAULT;

    /**
     * The business or domain name of the event.
     * <p>
     * Is used to define the {@link QualifiedName#localName()} of a fully qualified name.
     * <p>
     * Defaults to the simple name of the annotated class. Note that when a nested class is annotated, the simple name
     * does not include the names of the enclosing classes.
     *
     * @return The business or domain name of the event.
     * @see QualifiedName#localName()
     */
    String name() default "";

    /**
     * The version of the event.
     * <p>
     * Will typically be mapped to the {@link MessageType#version()}. Defaults to {@link MessageType#DEFAULT_VERSION}.
     *
     * @return The version of the event.
     */
    String version() default MessageType.DEFAULT_VERSION;
}
