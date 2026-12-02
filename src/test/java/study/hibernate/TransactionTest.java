package study.hibernate;

import jakarta.persistence.LockModeType;
import jakarta.persistence.OptimisticLockException;
import jakarta.persistence.PersistenceException;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class TransactionTest {
    @Test
    void readCommittedAndManagedStateCanDisagree() {
        try (Lab lab = Lab.open(Map.of("hibernate.connection.isolation",
                Connection.TRANSACTION_READ_COMMITTED), StockItem.class)) {
            lab.tx(session -> session.persist(new StockItem("TEA", 12)));
            lab.tx(reader -> {
                var first = reader.find(StockItem.class, "TEA");
                assertEquals(12, first.available());
                lab.tx(writer -> writer.find(StockItem.class, "TEA").reserve(3));
                assertSame(first, reader.find(StockItem.class, "TEA"));
                assertEquals(12, first.available());
                int databaseValue = reader.createSelectionQuery(
                        "select i.available from StockItem i where i.sku = :sku", Integer.class)
                        .setParameter("sku", "TEA").getSingleResult();
                assertEquals(9, databaseValue);
                reader.refresh(first);
                assertEquals(9, first.available());
            });
        }
    }

    @Test
    void flushedReservationRollsBackWithOrder() {
        try (Lab lab = Lab.open(StockItem.class)) {
            lab.tx(session -> {
                session.persist(new StockItem("TEA", 12));
                session.persist(new StockItem("CUP", 1));
            });
            var stats = lab.factory().getStatistics();
            stats.clear();
            assertThrows(IllegalArgumentException.class, () -> lab.tx(session -> {
                session.find(StockItem.class, "TEA").reserve(3);
                session.flush();
                assertEquals(1L, stats.getEntityUpdateCount());
                session.find(StockItem.class, "CUP").reserve(2);
            }));
            lab.tx(session -> {
                assertEquals(12, session.find(StockItem.class, "TEA").available());
                assertEquals(1, session.find(StockItem.class, "CUP").available());
            });
        }
    }

    @Test
    void staleReservationFailsAndFreshRetryUsesLatestStock() {
        try (Lab lab = Lab.open(StockItem.class)) {
            lab.tx(session -> session.persist(new StockItem("TEA", 12)));
            assertThrows(OptimisticLockException.class, () -> lab.tx(lateWriter -> {
                var stale = lateWriter.find(StockItem.class, "TEA");
                long originalVersion = stale.version();
                lab.tx(earlyWriter -> {
                    var fresh = earlyWriter.find(StockItem.class, "TEA");
                    assertEquals(originalVersion, fresh.version());
                    fresh.reserve(3);
                });
                stale.reserve(4);
                lateWriter.flush();
            }));
            lab.tx(session -> {
                var current = session.find(StockItem.class, "TEA");
                assertEquals(9, current.available());
                current.reserve(4);
            });
            int remaining = lab.query(session -> session.find(StockItem.class, "TEA").available());
            assertEquals(5, remaining);
        }
    }

    @Test
    void competingWriterTimesOutUntilLockReleased() {
        var url = Lab.databaseUrl() + ";LOCK_TIMEOUT=250";
        try (Lab lab = Lab.open(Map.of("jakarta.persistence.jdbc.url", url), StockItem.class)) {
            lab.tx(session -> session.persist(new StockItem("TEA", 12)));
            lab.tx(holder -> {
                var held = holder.find(StockItem.class, "TEA", LockModeType.PESSIMISTIC_WRITE);
                var conflict = assertThrows(PersistenceException.class, () -> lab.tx(contender ->
                        contender.find(StockItem.class, "TEA", LockModeType.PESSIMISTIC_WRITE)));
                assertTrue(isH2LockTimeout(conflict), conflict::toString);
                held.reserve(3);
            });
            lab.tx(next -> {
                var acquired = next.find(StockItem.class, "TEA", LockModeType.PESSIMISTIC_WRITE);
                assertEquals(9, acquired.available());
            });
        }
    }

    private static boolean isH2LockTimeout(Throwable error) {
        for (Throwable cause = error; cause != null; cause = cause.getCause()) {
            if (cause instanceof SQLException sql && sql.getErrorCode() == 50200) {
                return true;
            }
        }
        return false;
    }
}
