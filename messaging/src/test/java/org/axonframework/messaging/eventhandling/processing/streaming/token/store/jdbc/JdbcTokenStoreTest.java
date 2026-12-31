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

package org.axonframework.messaging.eventhandling.processing.streaming.token.store.jdbc;

import org.axonframework.common.ClockUtils;
import org.axonframework.common.jdbc.ConnectionExecutor;
import org.axonframework.conversion.TestConverter;
import org.axonframework.messaging.core.unitofwork.ProcessingContext;
import org.axonframework.messaging.core.unitofwork.StubProcessingContext;
import org.axonframework.messaging.core.unitofwork.transaction.Transaction;
import org.axonframework.messaging.core.unitofwork.transaction.TransactionManager;
import org.axonframework.messaging.core.unitofwork.transaction.jdbc.JdbcTransactionalExecutorProvider;
import org.axonframework.messaging.eventhandling.processing.streaming.segmenting.Segment;
import org.axonframework.messaging.eventhandling.processing.streaming.token.GlobalSequenceTrackingToken;
import org.axonframework.messaging.eventhandling.processing.streaming.token.TrackingToken;
import org.axonframework.messaging.eventhandling.processing.streaming.token.store.ConfigToken;
import org.axonframework.messaging.eventhandling.processing.streaming.token.store.UnableToClaimTokenException;
import org.hsqldb.jdbc.JDBCDataSource;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.extension.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.EnableMBeanExport;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DataSourceUtils;
import org.springframework.jmx.support.RegistrationPolicy;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.junit.jupiter.SpringExtension;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.DefaultTransactionDefinition;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.axonframework.common.DateTimeUtils.formatInstant;
import static org.axonframework.common.FutureUtils.joinAndUnwrap;
import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Test class validating the {@link JdbcTokenStore}.
 *
 * @author Rene de Waele
 */
@ContextConfiguration
@ExtendWith(SpringExtension.class)
@EnableMBeanExport(registration = RegistrationPolicy.IGNORE_EXISTING)
class JdbcTokenStoreTest {

    @Autowired
    private DataSource dataSource;

    @Autowired
    @jakarta.inject.Named("tokenStore")
    private JdbcTokenStore tokenStore;

    @Autowired
    @jakarta.inject.Named("concurrentTokenStore")
    private JdbcTokenStore concurrentTokenStore;

    @Autowired
    @jakarta.inject.Named("stealingTokenStore")
    private JdbcTokenStore stealingTokenStore;

    @Autowired
    private TransactionManager transactionManager;

    @BeforeEach
    void setUp() {
        transactionManager.executeInTransaction(() -> {
            try {
                dataSource.getConnection().prepareStatement("DROP TABLE IF EXISTS TokenEntry").executeUpdate();
            } catch (SQLException e) {
                throw new IllegalStateException("Failed to drop or create token table", e);
            }
            tokenStore.createSchema(GenericTokenTableFactory.INSTANCE);
        });
    }

    @AfterEach
    void tearDown() {
        ClockUtils.reset();
    }

    @Test
    void claimAndUpdateToken() {
        transactionManager.executeInTransaction(
                () -> joinAndUnwrap(tokenStore.initializeTokenSegments("test", 1, null, createProcessingContext())));

        TrackingToken actualNullToken = transactionManager.fetchInTransaction(
                () -> joinAndUnwrap(tokenStore.fetchToken("test", 0, createProcessingContext())));
        assertNull(actualNullToken);

        TrackingToken expectedToken = new GlobalSequenceTrackingToken(1L);
        transactionManager.executeInTransaction(
                () -> joinAndUnwrap(tokenStore.storeToken(expectedToken, "test", 0, createProcessingContext())));

        TrackingToken actualToken = transactionManager.fetchInTransaction(
                () -> joinAndUnwrap(tokenStore.fetchToken("test", 0, createProcessingContext())));
        assertEquals(expectedToken, actualToken);
    }

    @Test
    void updateAndLoadNullToken() {
        transactionManager.executeInTransaction(
                () -> joinAndUnwrap(tokenStore.initializeTokenSegments("test", 1, null, createProcessingContext())));

        transactionManager.executeInTransaction(
                () -> joinAndUnwrap(tokenStore.fetchToken("test", 0, createProcessingContext())));
        transactionManager.executeInTransaction(
                () -> joinAndUnwrap(tokenStore.storeToken(null, "test", 0, createProcessingContext())));

        TrackingToken token = transactionManager.fetchInTransaction(
                () -> joinAndUnwrap(tokenStore.fetchToken("test", 0, createProcessingContext())));
        assertNull(token);
    }

    @Test
    void fetchTokenBySegment() {
        TrackingToken exToken = new GlobalSequenceTrackingToken(3);
        List<Segment> createdSegments = transactionManager.fetchInTransaction(
                () -> joinAndUnwrap(tokenStore.initializeTokenSegments("test", 2, exToken, createProcessingContext())));

        Segment segmentToFetch = createdSegments.get(1);
        TrackingToken token = transactionManager.fetchInTransaction(
                () -> joinAndUnwrap(tokenStore.fetchToken("test", segmentToFetch, createProcessingContext())));
        assertEquals(exToken, token);
    }

    @Test
    void fetchInitializedNullTokenBySegmentResultsToNull() {
        List<Segment> createdSegments = transactionManager.fetchInTransaction(
                () -> joinAndUnwrap(tokenStore.initializeTokenSegments("test", 1, null, createProcessingContext())));

        Segment segmentToFetch = createdSegments.get(0);
        TrackingToken token = transactionManager.fetchInTransaction(
                () -> joinAndUnwrap(tokenStore.fetchToken("test", segmentToFetch, createProcessingContext())));
        assertNull(token);
    }

    @Test
    void fetchTokenBySegment0FailsDuringMerge() {
        transactionManager.executeInTransaction(
                () -> joinAndUnwrap(tokenStore.initializeTokenSegments("test", 1, null, createProcessingContext())));
        // Create a segment as if there would be two segments in total. This simulates that these two segments have been merged into one.
        Segment segmentToFetch = new Segment(1, 1);
        assertThrows(UnableToClaimTokenException.class,
                     () -> transactionManager.executeInTransaction(
                             () -> joinAndUnwrap(tokenStore.fetchToken("test",
                                                                       segmentToFetch,
                                                                       createProcessingContext()))));
    }

    @Test
    void fetchTokenBySegmentFailsDuringMerge() {
        transactionManager.executeInTransaction(
                () -> joinAndUnwrap(tokenStore.initializeTokenSegments("test", 1, null, createProcessingContext())));
        Segment segmentToFetch = new Segment(0, 1);

        assertThrows(UnableToClaimTokenException.class,
                     () -> transactionManager.executeInTransaction(
                             () -> joinAndUnwrap(tokenStore.fetchToken("test",
                                                                       segmentToFetch,
                                                                       createProcessingContext()))));
    }

    @Test
    void fetchTokenBySegmentFailsDuringSplit() {
        transactionManager.executeInTransaction(
                () -> joinAndUnwrap(tokenStore.initializeTokenSegments("test", 4, null, createProcessingContext())));
        // Create a segment as if there would be only two segments in total. This simulates that the segments have been split into 4 segments.
        Segment segmentToFetch = new Segment(1, 1);

        assertThrows(UnableToClaimTokenException.class,
                     () -> transactionManager.executeInTransaction(
                             () -> joinAndUnwrap(tokenStore.fetchToken("test",
                                                                       segmentToFetch,
                                                                       createProcessingContext()))));
    }

    @Test
    void fetchTokenBySegmentFailsDuringSplitSegment0() {
        transactionManager.executeInTransaction(
                () -> joinAndUnwrap(tokenStore.initializeTokenSegments("test", 2, null, createProcessingContext())));
        Segment segmentToFetch = new Segment(0, 0);

        assertThrows(UnableToClaimTokenException.class,
                     () -> transactionManager.executeInTransaction(
                             () -> joinAndUnwrap(tokenStore.fetchToken("test",
                                                                       segmentToFetch,
                                                                       createProcessingContext()))));
    }

    @Test
    void fetchSegment() {
        prepareTokenStore();
        {
            Segment segment = transactionManager.fetchInTransaction(
                    () -> joinAndUnwrap(tokenStore.fetchSegment("proc1", 1, createProcessingContext())));
            assertThat(segment).isNotNull();
        }
        {
            Segment segment = transactionManager.fetchInTransaction(
                    () -> joinAndUnwrap(tokenStore.fetchSegment("proc2", 0, createProcessingContext())));
            assertThat(segment).isNotNull();
        }
        {
            Segment segment = transactionManager.fetchInTransaction(
                    () -> joinAndUnwrap(tokenStore.fetchSegment("proc3", 1, createProcessingContext())));
            assertThat(segment).isNull();
        }
    }

    @Test
    void initializeTokenSegmentsResultsToExpectedSegments() {
        List<Segment> createdSegments = transactionManager.fetchInTransaction(
                () -> joinAndUnwrap(tokenStore.initializeTokenSegments("test1", 7, null, createProcessingContext())));

        List<Segment> actual = transactionManager.fetchInTransaction(
                () -> joinAndUnwrap(tokenStore.fetchSegments("test1", createProcessingContext())));

        assertThat(actual).containsExactlyInAnyOrderElementsOf(createdSegments);
    }

    @SuppressWarnings("Duplicates")
    @Test
    void initializeTokenSegmentsResultsToExpectedTokenAtGivenPositions() {
        List<Segment> createdSegments = transactionManager.fetchInTransaction(
                () -> joinAndUnwrap(tokenStore.initializeTokenSegments("test1",
                                                                       7,
                                                                       new GlobalSequenceTrackingToken(10),
                                                                       createProcessingContext())));

        List<Segment> actual = transactionManager.fetchInTransaction(
                () -> joinAndUnwrap(tokenStore.fetchSegments("test1", createProcessingContext())));

        assertThat(actual).containsExactlyInAnyOrderElementsOf(createdSegments);

        for (Segment segment : actual) {
            assertEquals(new GlobalSequenceTrackingToken(10),
                         transactionManager.fetchInTransaction(
                                 () -> joinAndUnwrap(tokenStore.fetchToken("test1",
                                                                           segment,
                                                                           createProcessingContext()))));
        }
    }

    @Test
    void initializeTokensFailsIfTokensPresent() {
        transactionManager.executeInTransaction(
                () -> joinAndUnwrap(tokenStore.initializeTokenSegments("test1", 7, null, createProcessingContext())));
        assertThrows(UnableToClaimTokenException.class,
                     () -> transactionManager.executeInTransaction(
                             () -> joinAndUnwrap(tokenStore.initializeTokenSegments("test1",
                                                                            7,
                                                                            null,
                                                                                    createProcessingContext()))));
    }

    @Test
    void readingMissingTokenThrowsException() {
        assertThrows(UnableToClaimTokenException.class,
                     () -> transactionManager.executeInTransaction(
                             () -> joinAndUnwrap(tokenStore.fetchToken("test1", 1, createProcessingContext()))));
    }

    @Test
    void fetchSegmentsByProcessorNameResultsToExpectedSegmentCount() {
        prepareTokenStore();

        transactionManager.executeInTransaction(() -> {
            List<Segment> segments = joinAndUnwrap(tokenStore.fetchSegments("proc1", createProcessingContext()));
            assertThat(segments.size(), is(2));
        });
        transactionManager.executeInTransaction(() -> {
            List<Segment> segments = joinAndUnwrap(tokenStore.fetchSegments("proc2", createProcessingContext()));
            assertThat(segments.size(), is(2));
        });
        transactionManager.executeInTransaction(() -> {
            List<Segment> segments = joinAndUnwrap(tokenStore.fetchSegments("proc3", createProcessingContext()));
            assertThat(segments.size(), is(0));
        });
    }

    @Test
    void releaseClaimOnSegmentMakesItAvailableForOtherProcessor() {
        prepareTokenStore();

        transactionManager.executeInTransaction(() -> {
            ProcessingContext context = createProcessingContext();
            final List<Segment> segments = joinAndUnwrap((concurrentTokenStore.fetchAvailableSegments("proc1",
                                                                                                      context)));
            assertThat(segments.size(), is(0));
            joinAndUnwrap(tokenStore.releaseClaim("proc1", 0, context));
            final List<Segment> segmentsAfterRelease = joinAndUnwrap(
                    concurrentTokenStore.fetchAvailableSegments("proc1", context));
            assertThat(segmentsAfterRelease.size(), is(1));
        });
        transactionManager.executeInTransaction(() -> {
            ProcessingContext context = createProcessingContext();
            final List<Segment> segments = joinAndUnwrap(concurrentTokenStore.fetchAvailableSegments("proc2", context));
            assertThat(segments.size(), is(1));
            joinAndUnwrap(tokenStore.releaseClaim("proc2", 1, context));
            final List<Segment> segmentsAfterRelease = joinAndUnwrap(concurrentTokenStore.fetchAvailableSegments("proc2",
                                                                                                                 context));
            assertThat(segmentsAfterRelease.size(), is(2));
        });
        transactionManager.executeInTransaction(() -> {
            final List<Segment> segments = joinAndUnwrap(tokenStore.fetchAvailableSegments("proc3",
                                                                                           createProcessingContext()));
            assertThat(segments.size(), is(0));
        });
    }

    private void prepareTokenStore() {
        var initContext = createProcessingContext();
        transactionManager.executeInTransaction(() -> {
            joinAndUnwrap(tokenStore.initializeTokenSegments("test", 1, null, initContext));
            joinAndUnwrap(tokenStore.initializeTokenSegments("proc1", 2, null, initContext));
            joinAndUnwrap(tokenStore.initializeTokenSegments("proc2", 2, null, initContext));
        });

        transactionManager.executeInTransaction(() -> tokenStore.fetchToken("test", 0, createProcessingContext()));

        transactionManager.executeInTransaction(
                () -> joinAndUnwrap(tokenStore.storeToken(new GlobalSequenceTrackingToken(1L),
                                                          "proc1",
                                                          0,
                                                          createProcessingContext())));
        transactionManager.executeInTransaction(
                () -> joinAndUnwrap(tokenStore.storeToken(new GlobalSequenceTrackingToken(2L),
                                                          "proc1",
                                                          1,
                                                          createProcessingContext())));

        transactionManager.executeInTransaction(
                () -> joinAndUnwrap(tokenStore.storeToken(
                        new GlobalSequenceTrackingToken(2L),
                        "proc2",
                        1,
                        createProcessingContext())));
    }

    @Test
    void claimAndUpdateTokenWithoutTransaction() {
        transactionManager.executeInTransaction(
                () -> joinAndUnwrap(tokenStore.initializeTokenSegments("test", 1, null, createProcessingContext())));

        TrackingToken claimedToken = transactionManager.fetchInTransaction(
                () -> joinAndUnwrap(tokenStore.fetchToken("test", 0, createProcessingContext())));
        assertNull(claimedToken);

        TrackingToken newToken = new GlobalSequenceTrackingToken(1L);
        transactionManager.executeInTransaction(
                () -> joinAndUnwrap(tokenStore.storeToken(newToken, "test", 0, createProcessingContext())));
        TrackingToken updatedToken = transactionManager.fetchInTransaction(
                () -> joinAndUnwrap(tokenStore.fetchToken("test", 0, createProcessingContext())));
        assertEquals(newToken, updatedToken);
    }

    @Test
    void claimTokenConcurrently() {
        transactionManager.executeInTransaction(
                () -> joinAndUnwrap(tokenStore.initializeTokenSegments("concurrent",
                                                                       1,
                                                                       null,
                                                                       createProcessingContext())));

        TrackingToken token = transactionManager.fetchInTransaction(
                () -> joinAndUnwrap(tokenStore.fetchToken("concurrent", 0, createProcessingContext())));
        assertNull(token);
        assertThrows(UnableToClaimTokenException.class,
                     () -> transactionManager.executeInTransaction(
                             () -> joinAndUnwrap(concurrentTokenStore.fetchToken("concurrent", 0, createProcessingContext()))));
    }

    @Test
    void claimTokenConcurrentlyAfterRelease() {
        transactionManager.executeInTransaction(
                () -> joinAndUnwrap(tokenStore.initializeTokenSegments("concurrent",
                                                                       1,
                                                                       null,
                                                                       createProcessingContext())));

        transactionManager.executeInTransaction(
                () -> joinAndUnwrap(tokenStore.fetchToken("concurrent", 0, createProcessingContext())));
        transactionManager.executeInTransaction(
                () -> joinAndUnwrap(tokenStore.releaseClaim("concurrent", 0, createProcessingContext())));
        TrackingToken token = transactionManager.fetchInTransaction(
                () -> joinAndUnwrap(concurrentTokenStore.fetchToken("concurrent", 0, createProcessingContext())));
        assertNull(token);
    }

    @Test
    void claimTokenConcurrentlyAfterTimeLimit() {
        transactionManager.executeInTransaction(
                () -> joinAndUnwrap(tokenStore.initializeTokenSegments("concurrent",
                                                                       1,
                                                                       null,
                                                                       createProcessingContext())));

        transactionManager.executeInTransaction(
                () -> joinAndUnwrap(tokenStore.fetchToken("concurrent", 0, createProcessingContext())));
        ClockUtils.set(Clock.offset(ClockUtils.get(), Duration.ofHours(1)));
        TrackingToken token = transactionManager.fetchInTransaction(
                () -> joinAndUnwrap(concurrentTokenStore.fetchToken("concurrent", 0, createProcessingContext())));
        assertNull(token);
    }

    @Test
    void stealToken() {
        transactionManager.executeInTransaction(
                () -> joinAndUnwrap(tokenStore.initializeTokenSegments("stealing",
                                                                       1,
                                                                       null,
                                                                       createProcessingContext())));

        TrackingToken token = transactionManager.fetchInTransaction(
                () -> joinAndUnwrap(tokenStore.fetchToken("stealing", 0, createProcessingContext())));
        assertNull(token);

        token = transactionManager.fetchInTransaction(
                () -> joinAndUnwrap(stealingTokenStore.fetchToken("stealing", 0, createProcessingContext())));
        assertNull(token);

        assertThrows(UnableToClaimTokenException.class, () -> transactionManager.executeInTransaction(
                () -> joinAndUnwrap(tokenStore.storeToken(new GlobalSequenceTrackingToken(0),
                                                          "stealing",
                                                          0,
                                                          createProcessingContext()))));

        transactionManager.executeInTransaction(
                () -> tokenStore.releaseClaim("stealing", 0, createProcessingContext()));

        // claim should still be on stealingTokenStore:
        transactionManager.executeInTransaction(
                () -> joinAndUnwrap(stealingTokenStore.storeToken(new GlobalSequenceTrackingToken(1),
                                                                  "stealing",
                                                                  0,
                                                                  createProcessingContext()))
        );
    }

    @Nested
    class ExtendClaim {

        @Test
        void extendsClaimForCurrentOwnerAndUpdatesTimestamp() {
            // given
            Instant claimedAt = Instant.parse("2026-01-01T00:00:00Z");
            Instant extendedAt = Instant.parse("2026-01-01T00:05:00Z");
            ClockUtils.set(Clock.fixed(claimedAt, ZoneOffset.UTC));
            transactionManager.executeInTransaction(() -> {
                joinAndUnwrap(tokenStore.initializeTokenSegments("extend", 1, null, createProcessingContext()));
                joinAndUnwrap(tokenStore.fetchToken("extend", 0, createProcessingContext()));
            });

            // when
            ClockUtils.set(Clock.fixed(extendedAt, ZoneOffset.UTC));
            transactionManager.executeInTransaction(
                    () -> joinAndUnwrap(tokenStore.extendClaim("extend", 0, createProcessingContext()))
            );

            // then
            String storedTimestamp = transactionManager.fetchInTransaction(() -> {
                try (PreparedStatement ps = DataSourceUtils.getConnection(dataSource).prepareStatement(
                        "SELECT timestamp FROM TokenEntry WHERE processorName = ? AND segment = ?"
                )) {
                    ps.setString(1, "extend");
                    ps.setInt(2, 0);
                    try (ResultSet rs = ps.executeQuery()) {
                        assertThat(rs.next()).isTrue();
                        return rs.getString(1);
                    }
                } catch (SQLException e) {
                    throw new RuntimeException(e);
                }
            });
            assertThat(storedTimestamp).isEqualTo(formatInstant(extendedAt));
        }

        @Test
        void failsForExpiredForeignOwnerWithoutTakingOverClaim() {
            // given: stealingTokenStore has a negative claimTimeout so tokenStore's claim is expired to it
            transactionManager.executeInTransaction(() -> {
                joinAndUnwrap(tokenStore.initializeTokenSegments("extend-expired", 1, null, createProcessingContext()));
                joinAndUnwrap(tokenStore.fetchToken("extend-expired", 0, createProcessingContext()));
            });

            // when / then
            assertThatThrownBy(() -> transactionManager.executeInTransaction(
                    () -> joinAndUnwrap(stealingTokenStore.extendClaim("extend-expired", 0, createProcessingContext()))
            )).isInstanceOf(UnableToClaimTokenException.class);

            // original owner can still store its token
            transactionManager.executeInTransaction(
                    () -> joinAndUnwrap(tokenStore.storeToken(new GlobalSequenceTrackingToken(1),
                                                              "extend-expired",
                                                              0,
                                                              createProcessingContext()))
            );
        }

        @Test
        void failsForReleasedTokenWithNullOwner() {
            // given
            transactionManager.executeInTransaction(() -> {
                joinAndUnwrap(tokenStore.initializeTokenSegments("extend-released", 1, null, createProcessingContext()));
                joinAndUnwrap(tokenStore.fetchToken("extend-released", 0, createProcessingContext()));
                joinAndUnwrap(tokenStore.releaseClaim("extend-released", 0, createProcessingContext()));
            });

            // when / then
            assertThatThrownBy(() -> transactionManager.executeInTransaction(
                    () -> joinAndUnwrap(tokenStore.extendClaim("extend-released", 0, createProcessingContext()))
            )).isInstanceOf(UnableToClaimTokenException.class);
        }
    }

    @Test
    void storeAndLoadAcrossTransactions() {
        transactionManager.executeInTransaction(
                () -> joinAndUnwrap(tokenStore.initializeTokenSegments("multi", 1, null, createProcessingContext())));

        transactionManager.executeInTransaction(() -> {
            joinAndUnwrap(tokenStore.fetchToken("multi", 0, createProcessingContext()));
            joinAndUnwrap(tokenStore.storeToken(new GlobalSequenceTrackingToken(1),
                                                "multi",
                                                0,
                                                createProcessingContext()));
        });

        transactionManager.executeInTransaction(() -> {
            TrackingToken actual = joinAndUnwrap(tokenStore.fetchToken("multi", 0, createProcessingContext()));
            assertEquals(new GlobalSequenceTrackingToken(1), actual);
            joinAndUnwrap(tokenStore.storeToken(new GlobalSequenceTrackingToken(2),
                                                "multi",
                                                0,
                                                createProcessingContext()));
        });

        transactionManager.executeInTransaction(() -> {
            TrackingToken actual = joinAndUnwrap(tokenStore.fetchToken("multi", 0, createProcessingContext()));
            assertEquals(new GlobalSequenceTrackingToken(2), actual);
        });
    }

    @Test
    void claimAndDeleteToken() {
        List<Segment> createdSegments = transactionManager.fetchInTransaction(
                () -> joinAndUnwrap(tokenStore.initializeTokenSegments("test1", 2, null, createProcessingContext())));

        // These claim the tokens, despite the method name
        transactionManager.executeInTransaction(
                () -> joinAndUnwrap(tokenStore.fetchToken("test1", 0, createProcessingContext())));
        transactionManager.executeInTransaction(
                () -> joinAndUnwrap(tokenStore.fetchToken("test1", 1, createProcessingContext())));
        transactionManager.executeInTransaction(
                () -> joinAndUnwrap(tokenStore.deleteToken("test1", 1, createProcessingContext())));

        List<Segment> segments = transactionManager.fetchInTransaction(
                () -> joinAndUnwrap(tokenStore.fetchSegments("test1", createProcessingContext())));

        assertThat(segments).containsExactlyInAnyOrder(createdSegments.get(0));
    }

    @Test
    void fetchUnclaimedTokenFails() {
        assertThrows(UnableToClaimTokenException.class,
                     () -> transactionManager.executeInTransaction(
                             () -> joinAndUnwrap(tokenStore.fetchToken("test1", 1, createProcessingContext()))));
    }

    @Test
    void fetchTokenFailsWhenClaimedByOtherNode() {
        assertThrows(UnableToClaimTokenException.class,
                     () -> transactionManager.executeInTransaction(
                             () -> joinAndUnwrap(concurrentTokenStore.fetchToken("test1", 1, createProcessingContext()))));
    }

    @Test
    void identifierInitializedOnDemand() {
        ProcessingContext context = createProcessingContext();
        String id1 = transactionManager.fetchInTransaction(
                () -> joinAndUnwrap(tokenStore.retrieveStorageIdentifier(context)));
        assertNotNull(id1);
        String id2 = transactionManager.fetchInTransaction(
                () -> joinAndUnwrap(tokenStore.retrieveStorageIdentifier(context)));
        assertNotNull(id2);
        assertEquals(id1, id2);
    }

    @Test
    void identifierReadIfAvailable() {
        ConfigToken token = new ConfigToken(Collections.singletonMap("id", "test123"));
        transactionManager.executeInTransaction(
                () -> {
                    try (PreparedStatement ps = dataSource.getConnection()
                                                          .prepareStatement(
                                                                  "INSERT INTO TokenEntry(processorName, segment, mask, tokenType, token) VALUES(?, ?, ?, ?, ?)")) {
                        ps.setString(1, "__config");
                        ps.setInt(2, 0);
                        ps.setInt(3, 0);
                        ps.setString(4, ConfigToken.class.getName());
                        ps.setBytes(5, tokenStore.converter().convert(token, byte[].class));
                        ps.executeUpdate();
                    } catch (SQLException e) {
                        throw new RuntimeException(e);
                    }
                });
        String id1 = transactionManager.fetchInTransaction(
                () -> joinAndUnwrap(tokenStore.retrieveStorageIdentifier(createProcessingContext())));
        assertNotNull(id1);
        String id2 = transactionManager.fetchInTransaction(
                () -> joinAndUnwrap(tokenStore.retrieveStorageIdentifier(createProcessingContext())));
        assertNotNull(id2);
        assertEquals(id1, id2);

        assertEquals("test123", id1);
    }

    @Test
    void rollbackTransaction() {
        ProcessingContext context = createProcessingContext();
        transactionManager.executeInTransaction(
                () -> joinAndUnwrap(tokenStore.initializeTokenSegments("multi", 1, null, context))
        );

        transactionManager.executeInTransaction( () ->  {
            joinAndUnwrap(tokenStore.fetchToken("multi", 0, createProcessingContext()));
            joinAndUnwrap(tokenStore.storeToken(new GlobalSequenceTrackingToken(1), "multi", 0, context));
        });

        {
            Transaction transaction = transactionManager.startTransaction();
            TrackingToken actual = joinAndUnwrap(tokenStore.fetchToken("multi", 0, createProcessingContext()));
            assertEquals(new GlobalSequenceTrackingToken(1), actual);
            joinAndUnwrap(tokenStore.storeToken(new GlobalSequenceTrackingToken(2),
                                                "multi",
                                                0,
                                                context));
            transaction.rollback();
        }

        transactionManager.executeInTransaction( () ->  {
            TrackingToken actual = joinAndUnwrap(tokenStore.fetchToken("multi", 0, createProcessingContext()));
            assertEquals(new GlobalSequenceTrackingToken(1), actual);
        });
    }

    @Nested
    class ConcurrentIdentifierInitialization {

        @Test
        void everyProcessResolvesTheSameIdentifierWhenTheyAskTogether() throws Exception {
            // given four processes about to ask an empty token table for its identifier at the same instant
            int processCount = 4;
            CyclicBarrier release = new CyclicBarrier(processCount);
            CountDownLatch done = new CountDownLatch(processCount);
            List<String> identifiers = Collections.synchronizedList(new ArrayList<>());
            List<Throwable> failures = Collections.synchronizedList(new ArrayList<>());
            for (int process = 0; process < processCount; process++) {
                Thread thread = new Thread(() -> {
                    try {
                        release.await(30, TimeUnit.SECONDS);
                        identifiers.add(transactionManager.fetchInTransaction(
                                () -> joinAndUnwrap(tokenStore.retrieveStorageIdentifier(createProcessingContext()))
                        ));
                    } catch (Throwable failure) {
                        failures.add(failure);
                    } finally {
                        done.countDown();
                    }
                });
                thread.setDaemon(true);
                thread.start();
            }

            // when they have all been released and have all answered
            assertThat(done.await(60, TimeUnit.SECONDS)).isTrue();

            // then none of them failed, and they agree on the single identifier the table now holds
            assertThat(failures).isEmpty();
            assertThat(identifiers).hasSize(processCount);
            assertThat(Set.copyOf(identifiers)).hasSize(1);
        }
    }

    @Test
    void shouldRejectANullProcessingContext() {
        assertThatThrownBy(() -> tokenStore.fetchSegments("test", null))
                .isInstanceOf(NullPointerException.class);
    }

    private ProcessingContext createProcessingContext() {
        return new StubProcessingContext()
                .withResource(JdbcTransactionalExecutorProvider.SUPPLIER_KEY,
                              () -> new ConnectionExecutor(() -> DataSourceUtils.getConnection(dataSource)));
    }

    @Configuration
    public static class Context {

        @SuppressWarnings("Duplicates")
        @Bean
        public DataSource dataSource() {
            JDBCDataSource dataSource = new JDBCDataSource();
            dataSource.setUrl("jdbc:hsqldb:mem:testdb");
            dataSource.setUser("sa");
            dataSource.setPassword("");
            return dataSource;
        }

        @Bean
        public PlatformTransactionManager txManager(DataSource dataSource) {
            return new DataSourceTransactionManager(dataSource);
        }

        @Bean
        public JdbcTokenStore tokenStore(DataSource dataSource) {
            return new JdbcTokenStore(new JdbcTransactionalExecutorProvider(dataSource),
                                      TestConverter.JACKSON.getConverter(),
                                      JdbcTokenStoreConfiguration.DEFAULT);
        }

        @Bean
        public JdbcTokenStore concurrentTokenStore(DataSource dataSource) {
            var config = JdbcTokenStoreConfiguration.DEFAULT
                    .claimTimeout(Duration.ofSeconds(2))
                    .nodeId("concurrent");
            return new JdbcTokenStore(new JdbcTransactionalExecutorProvider(dataSource),
                                      TestConverter.JACKSON.getConverter(),
                                      config);
        }

        @Bean
        public JdbcTokenStore stealingTokenStore(DataSource dataSource) {
            var config = JdbcTokenStoreConfiguration.DEFAULT
                    .claimTimeout(Duration.ofSeconds(-1))
                    .nodeId("stealing");
            return new JdbcTokenStore(new JdbcTransactionalExecutorProvider(dataSource),
                                      TestConverter.JACKSON.getConverter(),
                                      config);
        }

        @Bean
        public TransactionManager transactionManager(PlatformTransactionManager txManager) {
            //noinspection Duplicates
            return () -> {
                TransactionStatus transaction = txManager.getTransaction(new DefaultTransactionDefinition());
                return new Transaction() {
                    @Override
                    public void commit() {
                        txManager.commit(transaction);
                    }

                    @Override
                    public void rollback() {
                        txManager.rollback(transaction);
                    }
                };
            };
        }
    }
}