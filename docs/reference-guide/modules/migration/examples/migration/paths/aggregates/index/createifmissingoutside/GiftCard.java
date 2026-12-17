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
package migration.paths.aggregates.index.createifmissingoutside;

import migration.paths.aggregates.index.creationpolicycreateifmissing.GiftCardIssued;
import org.axonframework.eventsourcing.annotation.EventSourcedEntity;
import org.axonframework.eventsourcing.annotation.EventSourcingHandler;
import org.axonframework.eventsourcing.annotation.reflection.EntityCreator;

@EventSourcedEntity
public class GiftCard {

    private boolean issued;

    @EntityCreator
    protected GiftCard() {
    }

    public static GiftCard initial() {
        return new GiftCard();
    }

    public boolean isIssued() {
        return issued;
    }

    @EventSourcingHandler
    public void on(GiftCardIssued event) {
        this.issued = true;
    }
}
