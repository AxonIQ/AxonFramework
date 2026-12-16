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

package extensions.spring.security;

// tag::class-level[]
import org.axonframework.eventsourcing.annotation.EventSourcedEntity;
import org.axonframework.messaging.commandhandling.annotation.CommandHandler;
import org.springframework.security.access.annotation.Secured;

@Secured("ROLE_USER")
@EventSourcedEntity
public class Account {

    @CommandHandler // requires ROLE_USER
    public void handle(Deposit command) {
        // ...
    }

    @Secured("ROLE_ADMIN")
    @CommandHandler // requires ROLE_ADMIN, ROLE_USER is not sufficient
    public void handle(CloseAccount command) {
        // ...
    }
}
// end::class-level[]

record Deposit(String accountId, int amount) {

}

record CloseAccount(String accountId) {

}
