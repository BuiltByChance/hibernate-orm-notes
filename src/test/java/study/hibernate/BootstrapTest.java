package study.hibernate;

import jakarta.persistence.EntityManagerFactory;
import jakarta.persistence.PersistenceConfiguration;
import org.hibernate.Session;
import org.hibernate.SessionFactory;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class BootstrapTest {
    @Test
    void jpaWritesAndReadsAcrossTransactions() {
        var unit = new PersistenceConfiguration("stock")
                .managedClass(StockItem.class)
                .property(PersistenceConfiguration.JDBC_URL, Lab.databaseUrl())
                .property(PersistenceConfiguration.JDBC_USER, "sa")
                .property(PersistenceConfiguration.SCHEMAGEN_DATABASE_ACTION, "drop-and-create")
                .property("hibernate.show_sql", Boolean.getBoolean("lab.sql"))
                .property("hibernate.cache.use_second_level_cache", false);
        try (EntityManagerFactory factory = unit.createEntityManagerFactory()) {
            factory.runInTransaction(em -> em.persist(new StockItem("TEA", 12)));
            int available = factory.callInTransaction(em -> em.find(StockItem.class, "TEA").available());
            assertEquals(12, available);
            assertTrue(factory.unwrap(SessionFactory.class).isOpen());
        }
    }

    @Test
    void factoryProvidesIndependentSessions() {
        try (Lab lab = Lab.open(StockItem.class)) {
            lab.tx(session -> session.persist(new StockItem("TEA", 12)));
            try (Session first = lab.factory().openSession();
                 Session second = lab.factory().openSession()) {
                var firstTx = first.beginTransaction();
                var secondTx = second.beginTransaction();
                StockItem a = first.find(StockItem.class, "TEA");
                StockItem b = second.find(StockItem.class, "TEA");
                assertEquals(a.available(), b.available());
                assertNotSame(a, b);
                assertTrue(first.contains(a));
                assertFalse(second.contains(a));
                secondTx.commit();
                firstTx.commit();
            }
        }
    }
}
