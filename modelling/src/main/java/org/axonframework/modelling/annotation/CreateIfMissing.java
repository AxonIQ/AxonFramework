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

package org.axonframework.modelling.annotation;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Marks an instance command handler of an entity as create-if-missing: when the entity has no events yet, it is
 * constructed for this handler instead of being reported as missing.
 * <p>
 * When an entity is constructed by a no-argument or identifier-based {@code @EntityCreator}, an instance command
 * handler of that entity without events fails with an
 * {@link org.axonframework.modelling.entity.EntityMissingForInstanceCommandHandlerException}. With this annotation,
 * that creator constructs the entity in its default state, the handler runs on that instance, and the events it appends
 * evolve the entity as usual. Once the entity has events, the handler runs on the sourced entity like any other
 * instance command handler. This is the Axon Framework 4
 * {@code @CreationPolicy(AggregateCreationPolicy.CREATE_IF_MISSING)} behaviour, so the annotation mainly serves
 * aggregates migrated from Axon Framework 4. A command handler outside the entity reaches the same result without it:
 * inject the entity with {@link InjectEntity} as a {@code @Nullable} parameter and start from a default state when it
 * is {@code null}.
 * <p>
 * Only the entity loaded for the annotated handler is constructed. Other instance command handlers of the entity,
 * {@link InjectEntity} parameters of command, event and query handlers outside the entity, and other entities loaded
 * while the annotated handler runs keep seeing a missing entity as missing.
 * <p>
 * Example usage:
 * <pre>{@code
 * @EventSourcedEntity(tagKey = "cardId")
 * public class GiftCard {
 *
 *     private boolean issued;
 *
 *     @EntityCreator
 *     public GiftCard() {
 *     }
 *
 *     @CommandHandler
 *     @CreateIfMissing
 *     public void handle(LoadGiftCard command, EventAppender appender) {
 *         if (!issued) {
 *             appender.append(new GiftCardIssued(command.cardId(), command.amount()));
 *         } else {
 *             appender.append(new GiftCardToppedUp(command.cardId(), command.amount()));
 *         }
 *     }
 *
 *     @EventSourcingHandler
 *     public void on(GiftCardIssued event) {
 *         this.issued = true;
 *     }
 * }
 * }</pre>
 * <p>
 * The annotation is rejected at startup with an {@link org.axonframework.common.AxonConfigurationException} where it
 * could never take effect: on a handler that is not a command handler (event, event sourcing or query handler), on a
 * {@code static} command handler, on a handler of a child entity, on a handler whose command also has a {@code static}
 * command handler in the entity, on a handler that one concrete type of a polymorphic entity marks while another
 * concrete type handles the same command without it, and, for event-sourced entities, on an entity without a
 * no-argument or identifier-based {@code @EntityCreator}. On an instance command handler of a component that is not an
 * entity it has no effect.
 * <p>
 * The entity is constructed by the annotation-based entity factory of event-sourced entities. A repository that loads
 * entities on its own, such as {@link org.axonframework.modelling.repository.SimpleRepository}, decides itself what it
 * returns for a missing entity.
 *
 * @author Mateusz Nowak
 * @since 5.5.0
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.METHOD, ElementType.ANNOTATION_TYPE})
public @interface CreateIfMissing {

}
