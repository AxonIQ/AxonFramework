package org.axonframework.eventsourcing.eventstore.jpa;

import jakarta.persistence.EntityManagerFactory;
import jakarta.persistence.Persistence;
import org.axonframework.common.configuration.Configuration;
import org.axonframework.conversion.jackson.JacksonConverter;
import org.axonframework.eventsourcing.configuration.EventSourcingConfigurer;
import org.axonframework.eventsourcing.eventstore.EventStore;
import org.axonframework.eventsourcing.eventstore.EventStorageEngine;
import org.axonframework.eventsourcing.eventstore.SourcingCondition;
import org.axonframework.eventsourcing.eventstore.TagResolver;
import org.axonframework.messaging.core.MessageType;
import org.axonframework.messaging.core.unitofwork.transaction.jpa.JpaTransactionalExecutorProvider;
import org.axonframework.messaging.eventhandling.EventMessage;
import org.axonframework.messaging.eventhandling.GenericEventMessage;
import org.axonframework.messaging.eventhandling.conversion.DelegatingEventConverter;
import org.axonframework.messaging.eventstreaming.EventCriteria;
import org.axonframework.messaging.eventstreaming.Tag;
import org.junit.jupiter.api.*;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import org.axonframework.messaging.core.unitofwork.UnitOfWork;
import org.axonframework.messaging.core.unitofwork.UnitOfWorkTestUtils;
import org.axonframework.messaging.core.unitofwork.transaction.jpa.EntityManagerTransactionManager;

/**
 * Review probe for PR 5387: what an existing application on the aggregate-based JPA engine sees when its tag resolver
 * changes from AnnotationBasedTagResolver to AnnotationBasedKotlinTagResolver. The two tag values are the ones the
 * Kotlin probe measured for {@code @JvmInline value class PlainId(val uuid: UUID)} without a toString override.
 */
class ReviewProbe5387TagSwitchJpaTest {

    static org.axonframework.messaging.core.unitofwork.UnitOfWorkFactory uowFactory;

    static final String UUID_TAG = "00000000-0000-0000-0000-000000000001";
    static final String KOTLIN_TAG = "PlainId(uuid=00000000-0000-0000-0000-000000000001)";

    @Test
    void switchingTheResolverSplitsTheAggregate() {
        EntityManagerFactory emf = Persistence.createEntityManagerFactory("jpaEventStorageEngineTest");
        var sharedEm = emf.createEntityManager();
        uowFactory = UnitOfWorkTestUtils.transactionalUnitOfWorkFactory(new EntityManagerTransactionManager(() -> sharedEm));
        EventStorageEngine engine = new AggregateBasedJpaEventStorageEngine(
                new JpaTransactionalExecutorProvider(emf),
                new DelegatingEventConverter(new JacksonConverter()),
                c -> c);
        Configuration before = config(engine, e -> Set.of(Tag.of("course", UUID_TAG)));
        Configuration after = config(engine, e -> Set.of(Tag.of("course", KOTLIN_TAG)));

        EventCriteria oldCriteria = EventCriteria.havingTags(Tag.of("course", UUID_TAG));
        EventCriteria newCriteria = EventCriteria.havingTags(Tag.of("course", KOTLIN_TAG));
        step("before switch, criteria from uuid", before, oldCriteria, "created");
        step("before switch, criteria from uuid", before, oldCriteria, "subscribed-1");
        step("after switch, criteria from toString()", after, newCriteria, "subscribed-2");
        step("after switch, criteria from toString()", after, newCriteria, "subscribed-3");
        step("after switch, criteria from uuid (unchanged app code)", after, oldCriteria, "subscribed-4");
        step("after switch, criteria either(uuid, toString())", after, EventCriteria.either(oldCriteria, newCriteria), "subscribed-5");
        System.out.println("PROBE| source uuid criteria   : " + source(after, EventCriteria.havingTags(Tag.of("course", UUID_TAG))));
        System.out.println("PROBE| source toString criteria: " + source(after, EventCriteria.havingTags(Tag.of("course", KOTLIN_TAG))));
        System.out.println("PROBE| source either(...)      : " + source(after, EventCriteria.either(
                EventCriteria.havingTags(Tag.of("course", UUID_TAG)),
                EventCriteria.havingTags(Tag.of("course", KOTLIN_TAG)))));
        var em = emf.createEntityManager();
        @SuppressWarnings("unchecked")
        List<Object[]> rows = em.createQuery(
                "select e.aggregateIdentifier, e.aggregateSequenceNumber, e.globalIndex from AggregateEventEntry e order by e.globalIndex")
                                .getResultList();
        rows.forEach(r -> System.out.println("PROBE| row aggregateIdentifier=" + r[0] + " seq=" + r[1] + " global=" + r[2]));
        em.close();
        emf.close();
    }

    private static Configuration config(EventStorageEngine engine, TagResolver resolver) {
        return EventSourcingConfigurer.create()
                                      .registerEventStorageEngine(c -> engine)
                                      .registerTagResolver(c -> resolver)
                                      .build();
    }

    private static void step(String label, Configuration config, EventCriteria criteria, String payload) {
        try {
            System.out.println("PROBE| " + label + ": loaded " + decide(config, criteria, payload) + ", appended " + payload);
        } catch (Exception e) {
            Throwable c = e;
            while (c.getCause() != null) c = c.getCause();
            System.out.println("PROBE| " + label + ": append of " + payload + " FAILED: " + c.getClass().getSimpleName() + ": " + String.valueOf(c.getMessage()).lines().findFirst().orElse(""));
        }
    }

    /** Sources the criteria and appends one event in the same transaction, like a command handler. */
    private static List<Object> decide(Configuration config, EventCriteria criteria, String payload) {
        EventStore store = config.getComponent(EventStore.class);
        return uowFactory.create().executeWithResult(ctx -> {
            var tx = store.transaction(ctx);
            return tx.source(SourcingCondition.conditionFor(criteria))
                     .reduce(new ArrayList<Object>(), (list, entry) -> {
                         list.add(entry.message().payloadAs(String.class));
                         return list;
                     })
                     .thenApply(seen -> {
                         tx.appendEvent(new GenericEventMessage(new MessageType("CourseEvent"), payload));
                         return seen;
                     });
        }).join();
    }

    private static List<Object> source(Configuration config, EventCriteria criteria) {
        EventStore store = config.getComponent(EventStore.class);
        return uowFactory.create().executeWithResult(ctx -> store.transaction(ctx)
                .source(SourcingCondition.conditionFor(criteria))
                .reduce(new ArrayList<Object>(), (list, entry) -> {
                    list.add(entry.message().payloadAs(String.class));
                    return list;
                })).join();
    }
}
