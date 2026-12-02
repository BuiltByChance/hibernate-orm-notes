package study.hibernate;

import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.OneToMany;
import jakarta.persistence.SequenceGenerator;
import jakarta.persistence.Table;
import org.hibernate.Hibernate;
import org.hibernate.LazyInitializationException;
import org.hibernate.SessionEventListener;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class PerformanceTest {
    private static final String ORDERS = "from PerfOrder o order by o.id";
    private static final List<Integer> LINE_COUNTS = List.of(2, 1, 2, 0);

    @Test
    void lazyTraversalProducesNPlusOne() {
        try (var lab = orderLab(1)) {
            seedOrders(lab);
            var stats = lab.factory().getStatistics();
            lab.tx(session -> {
                var orders = session.createSelectionQuery(ORDERS, PurchaseOrder.class).getResultList();
                assertEquals(1L, stats.getPrepareStatementCount());
                assertFalse(Hibernate.isInitialized(orders.get(0).lines));
                assertEquals(LINE_COUNTS, lineCounts(orders));
                assertEquals(5L, stats.getPrepareStatementCount());
            });
        }
    }

    @Test
    void leftFetchJoinKeepsTheEmptyOrder() {
        try (var lab = orderLab(1)) {
            seedOrders(lab);
            lab.tx(session -> {
                var orders = session.createSelectionQuery(
                        "from PerfOrder o left join fetch o.lines order by o.id",
                        PurchaseOrder.class).getResultList();
                assertTrue(orders.stream().allMatch(order -> Hibernate.isInitialized(order.lines)));
                assertEquals(LINE_COUNTS, lineCounts(orders));
                assertEquals(1L, lab.factory().getStatistics().getPrepareStatementCount());
            });
        }
    }

    @Test
    void batchFetchLoadsFourCollectionsTogether() {
        try (var lab = orderLab(4)) {
            seedOrders(lab);
            lab.tx(session -> {
                var orders = session.createSelectionQuery(ORDERS, PurchaseOrder.class).getResultList();
                assertFalse(Hibernate.isInitialized(orders.get(0).lines));
                assertEquals(2, orders.get(0).lines.size());
                assertTrue(orders.stream().allMatch(order -> Hibernate.isInitialized(order.lines)));
                assertEquals(LINE_COUNTS, lineCounts(orders));
                assertEquals(2L, lab.factory().getStatistics().getPrepareStatementCount());
            });
        }
    }

    @Test
    void projectLineCountBeforeClosingSession() {
        try (var lab = orderLab(1)) {
            seedOrders(lab);
            var detached = lab.query(session -> session.find(PurchaseOrder.class, 1L));
            assertFalse(Hibernate.isInitialized(detached.lines));
            assertThrows(LazyInitializationException.class, detached.lines::size);

            long count = lab.query(session -> session.createSelectionQuery(
                    "select count(l) from PerfLine l where l.purchaseOrder.id = :id", Long.class)
                    .setParameter("id", 1L).getSingleResult());
            assertEquals(2L, count);
        }
    }

    @Test
    void flushAndClearBoundMemoryWhileJdbcBatchesInserts() {
        try (var lab = Lab.open(Map.of("hibernate.jdbc.batch_size", 3), SequenceEntry.class)) {
            var counter = new BatchCounter();
            lab.tx(session -> {
                session.addEventListeners(counter);
                for (int i = 1; i <= 8; i++) {
                    session.persist(new SequenceEntry("event-" + i));
                    if (i == 6 || i == 8) {
                        assertEquals(i == 6 ? 6 : 2, session.getStatistics().getEntityCount());
                        session.flush();
                        assertEquals(i == 6 ? 2 : 3, counter.executions);
                        session.clear();
                        assertEquals(0, session.getStatistics().getEntityCount());
                    }
                }
            });
            long rows = lab.query(session -> session.createSelectionQuery(
                    "select count(e) from PerfSequenceEntry e", Long.class).getSingleResult());
            assertEquals(8L, rows);
            assertEquals(3, counter.executions);
        }
    }

    @Test
    void identityRequiresAnInsertForEachGeneratedId() {
        try (var lab = Lab.open(Map.of("hibernate.jdbc.batch_size", 3), IdentityEntry.class)) {
            var counter = new BatchCounter();
            lab.tx(session -> {
                session.addEventListeners(counter);
                for (int i = 1; i <= 8; i++) {
                    var entry = new IdentityEntry("event-" + i);
                    session.persist(entry);
                    assertNotNull(entry.id);
                }
            });
            long rows = lab.query(session -> session.createSelectionQuery(
                    "select count(e) from PerfIdentityEntry e", Long.class).getSingleResult());
            assertEquals(8L, rows);
            assertEquals(0, counter.executions);
        }
    }

    private static Lab orderLab(int batchFetchSize) {
        return Lab.open(Map.of("hibernate.generate_statistics", true,
                        "hibernate.default_batch_fetch_size", batchFetchSize),
                PurchaseOrder.class, OrderLine.class);
    }

    private static void seedOrders(Lab lab) {
        lab.tx(session -> {
            long lineId = 100;
            for (int i = 0; i < LINE_COUNTS.size(); i++) {
                var order = new PurchaseOrder(i + 1L);
                session.persist(order);
                for (int j = 0; j < LINE_COUNTS.get(i); j++) {
                    var line = new OrderLine(++lineId, order);
                    order.lines.add(line);
                    session.persist(line);
                }
            }
        });
        lab.factory().getStatistics().clear();
    }

    private static List<Integer> lineCounts(List<PurchaseOrder> orders) {
        return orders.stream().map(order -> order.lines.size()).toList();
    }

    static class BatchCounter implements SessionEventListener {
        int executions;

        @Override
        public void jdbcExecuteBatchEnd() {
            executions++;
        }
    }

    @Entity(name = "PerfOrder")
    @Table(name = "perf_order")
    public static class PurchaseOrder {
        @Id
        private Long id;

        @OneToMany(mappedBy = "purchaseOrder", fetch = FetchType.LAZY)
        private List<OrderLine> lines = new ArrayList<>();

        protected PurchaseOrder() {}

        PurchaseOrder(long id) {
            this.id = id;
        }
    }

    @Entity(name = "PerfLine")
    @Table(name = "perf_line")
    public static class OrderLine {
        @Id
        private Long id;

        @ManyToOne(fetch = FetchType.LAZY, optional = false)
        @JoinColumn(name = "order_id")
        private PurchaseOrder purchaseOrder;

        protected OrderLine() {}

        OrderLine(long id, PurchaseOrder order) {
            this.id = id;
            this.purchaseOrder = order;
        }
    }

    @Entity(name = "PerfSequenceEntry")
    @Table(name = "perf_sequence_entry")
    public static class SequenceEntry {
        @Id
        @SequenceGenerator(name = "perf_event_gen", sequenceName = "perf_event_seq", allocationSize = 8)
        @GeneratedValue(strategy = GenerationType.SEQUENCE, generator = "perf_event_gen")
        private Long id;
        private String label;

        protected SequenceEntry() {}

        SequenceEntry(String label) {
            this.label = label;
        }
    }

    @Entity(name = "PerfIdentityEntry")
    @Table(name = "perf_identity_entry")
    public static class IdentityEntry {
        @Id
        @GeneratedValue(strategy = GenerationType.IDENTITY)
        private Long id;
        private String label;

        protected IdentityEntry() {}

        IdentityEntry(String label) {
            this.label = label;
        }
    }
}
