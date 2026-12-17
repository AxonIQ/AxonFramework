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
 * Marks a command handler as create-if-missing: when an entity the handler works on has no events yet, that entity is
 * constructed in its default state instead of being reported as missing.
 * <p>
 * On an instance command handler of an entity: when the entity is constructed by a no-argument or identifier-based
 * {@code @EntityCreator}, an instance command handler of that entity without events fails with an
 * {@link org.axonframework.modelling.entity.EntityMissingForInstanceCommandHandlerException}. With this annotation,
 * that creator constructs the entity in its default state, the handler runs on that instance, and the events it appends
 * evolve the entity as usual. Once the entity has events, the handler runs on the sourced entity like any other
 * instance command handler. This is the Axon Framework 4
 * {@code @CreationPolicy(AggregateCreationPolicy.CREATE_IF_MISSING)} behaviour, so this placement mainly serves
 * aggregates migrated from Axon Framework 4:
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
 * On an instance command handler outside the entity, it applies to every {@link InjectEntity} parameter of the
 * handler: an injected entity without events is constructed in its default state, so the parameter is never
 * {@code null}:
 * <pre>{@code
 * public class BuildDwellingCommandHandler {
 *
 *     @CommandHandler
 *     @CreateIfMissing
 *     public void handle(BuildDwelling command, @InjectEntity DwellingState state, EventAppender appender) {
 *         if (!state.isBuilt()) {
 *             appender.append(new DwellingBuilt(command.dwellingId()));
 *         }
 *     }
 * }
 * }</pre>
 * Without the annotation, such a handler injects the entity as a {@code @Nullable} parameter and starts from a default
 * state when it is {@code null}.
 * <p>
 * Only the entities loaded for the annotated handler are constructed. Other command handlers, {@link InjectEntity}
 * parameters of event and query handlers, and entities of other identifiers or types loaded while the annotated
 * handler runs keep seeing a missing entity as missing. That includes other loads of the same entity in the same
 * unit of work, such as a subscribing event handler of an event the annotated handler appended: they see the entity
 * only once an event of that entity is applied to it. An entity the handler appended no event for has still no
 * events, so the next command finds it missing again.
 * <p>
 * The annotation is rejected at startup with an {@link org.axonframework.common.AxonConfigurationException} where it
 * could never take effect or contradicts the handler: on a handler that is not a command handler (event, event
 * sourcing or query handler), on a {@code static} command handler, on a handler with an {@link InjectEntity} parameter
 * that is {@code @Nullable} (including a nullable Kotlin type) or an {@link java.util.Optional}, on a handler of a
 * child entity, on a handler whose command also has a {@code static} command handler in the entity, on a handler that
 * one concrete type of a polymorphic entity marks while another concrete type handles the same command without it,
 * and, for event-sourced entities, on an entity handler of an entity without a no-argument or identifier-based
 * {@code @EntityCreator}.
 * <p>
 * Two placements are not detected at startup. On a command handler outside the entity without an {@link InjectEntity}
 * parameter, the annotation has no effect. For an {@link InjectEntity} parameter whose entity has only a
 * payload-based {@code @EntityCreator}, the entity cannot be constructed without an event, so the handler fails with
 * an {@link org.axonframework.modelling.repository.EntityNotFoundException} when the entity has no events.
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
