package study.hibernate;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class LifecycleTest {
    @Test
    void persistDirtyCheckAndRemove() {
        try (Lab lab = Lab.open(StockItem.class)) {
            StockItem item = new StockItem("TEA", 12);
            lab.tx(session -> {
                assertFalse(session.contains(item));
                session.persist(item);
                assertTrue(session.contains(item));
            });
            lab.tx(session -> session.find(StockItem.class, "TEA").reserve(3));
            lab.tx(session -> {
                var saved = session.find(StockItem.class, "TEA");
                assertEquals(9, saved.available());
                session.remove(saved);
                assertFalse(session.contains(saved));
            });
            assertNull(lab.query(session -> session.find(StockItem.class, "TEA")));
        }
    }

    @Test
    void firstLevelCacheAndClear() {
        try (Lab lab = Lab.open(StockItem.class)) {
            lab.tx(session -> session.persist(new StockItem("TEA", 12)));
            var stats = lab.factory().getStatistics();
            stats.clear();
            lab.tx(session -> {
                var first = session.find(StockItem.class, "TEA");
                assertSame(first, session.find(StockItem.class, "TEA"));
                assertEquals(1L, stats.getPrepareStatementCount());
                first.reserve(2);
                session.clear();
                var reloaded = session.find(StockItem.class, "TEA");
                assertNotSame(first, reloaded);
                assertEquals(12, reloaded.available());
                assertEquals(2L, stats.getPrepareStatementCount());
            });
        }
    }

    @Test
    void mergeCopiesDetachedState() {
        try (Lab lab = Lab.open(StockItem.class)) {
            lab.tx(session -> session.persist(new StockItem("TEA", 12)));
            var detached = lab.query(session -> session.find(StockItem.class, "TEA"));
            detached.reserve(2);
            lab.tx(session -> {
                var managed = session.merge(detached);
                assertNotSame(detached, managed);
                assertFalse(session.contains(detached));
                assertTrue(session.contains(managed));
                detached.reserve(5);
                managed.reserve(1);
            });
            int available = lab.query(session -> session.find(StockItem.class, "TEA").available());
            assertEquals(5, detached.available());
            assertEquals(9, available);
        }
    }

    @Test
    void autoFlushPrecedesOverlappingHql() {
        try (Lab lab = Lab.open(StockItem.class)) {
            lab.tx(session -> session.persist(new StockItem("TEA", 12)));
            var stats = lab.factory().getStatistics();
            stats.clear();
            lab.tx(session -> {
                session.find(StockItem.class, "TEA").reserve(3);
                assertEquals(0L, stats.getEntityUpdateCount());
                int available = session.createSelectionQuery(
                        "select i.available from StockItem i where i.sku = :sku", Integer.class)
                        .setParameter("sku", "TEA").getSingleResult();
                assertEquals(9, available);
                assertEquals(1L, stats.getEntityUpdateCount());
            });
        }
    }
}
