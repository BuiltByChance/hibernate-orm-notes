package study.hibernate;

import jakarta.persistence.Cacheable;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import org.hibernate.annotations.Cache;
import org.hibernate.annotations.CacheConcurrencyStrategy;
import org.junit.jupiter.api.Test;

import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class CacheTest {
    private static final String PRICE_QUERY_REGION = "price-by-sku";

    @Entity(name = "CachedProduct")
    @Table(name = "cached_product")
    @Cacheable
    @Cache(usage = CacheConcurrencyStrategy.READ_WRITE, region = "product-by-id")
    public static class Product {
        @Id
        String sku;

        @Column(name = "price_cents", nullable = false)
        int priceCents;

        @Version
        @Column(name = "revision")
        int version;

        protected Product() {}

        Product(String sku, int priceCents) {
            this.sku = sku;
            this.priceCents = priceCents;
        }
    }

    private Lab openCacheLab() {
        return Lab.open(Map.of(
                "hibernate.cache.use_second_level_cache", true,
                "hibernate.cache.use_query_cache", true,
                "hibernate.cache.region.factory_class", "jcache",
                "hibernate.javax.cache.provider", "com.github.benmanes.caffeine.jcache.spi.CaffeineCachingProvider",
                "hibernate.javax.cache.missing_cache_strategy", "create"
        ), Product.class);
    }

    private int quotedPrice(Lab lab, String sku) {
        return lab.query(session -> session.createSelectionQuery(
                        "select p.priceCents from CachedProduct p where p.sku = :sku", Integer.class)
                .setParameter("sku", sku)
                .setCacheable(true)
                .setCacheRegion(PRICE_QUERY_REGION)
                .getSingleResult());
    }

    @Test
    void sameSessionIdentityAndCrossSessionCacheHits() {
        try (var lab = openCacheLab()) {
            lab.tx(session -> session.persist(new Product("PEN", 300)));
            var cache = lab.factory().getCache();
            var stats = lab.factory().getStatistics();
            cache.evictEntityData(Product.class, "PEN");
            stats.clear();

            var first = lab.query(session -> {
                var product = session.find(Product.class, "PEN");
                assertSame(product, session.find(Product.class, "PEN"));
                return product;
            });
            assertEquals(1, stats.getSecondLevelCacheMissCount());
            assertEquals(1, stats.getSecondLevelCachePutCount());
            assertEquals(0, stats.getSecondLevelCacheHitCount());
            assertEquals(1, stats.getPrepareStatementCount());

            var second = lab.query(session -> session.find(Product.class, "PEN"));
            assertNotSame(first, second);
            assertEquals(300, second.priceCents);
            assertEquals(1, stats.getSecondLevelCacheHitCount());
            assertEquals(1, stats.getPrepareStatementCount());

            cache.evictEntityData(Product.class, "PEN");
            assertFalse(cache.containsEntity(Product.class, "PEN"));
            lab.tx(session -> assertEquals(300, session.find(Product.class, "PEN").priceCents));
            assertEquals(2, stats.getSecondLevelCacheMissCount());
            assertEquals(2, stats.getPrepareStatementCount());
        }
    }

    @Test
    void managedUpdateInvalidatesCachedPriceQuery() {
        try (var lab = openCacheLab()) {
            lab.tx(session -> {
                session.persist(new Product("PEN", 300));
                session.persist(new Product("INK", 500));
            });
            var stats = lab.factory().getStatistics();
            stats.clear();

            assertEquals(300, quotedPrice(lab, "PEN"));
            assertEquals(1, stats.getQueryCacheMissCount());
            assertEquals(300, quotedPrice(lab, "PEN"));
            assertEquals(1, stats.getQueryCacheHitCount());
            assertEquals(1, stats.getQueryExecutionCount());
            assertEquals(500, quotedPrice(lab, "INK"));
            assertEquals(2, stats.getQueryCacheMissCount());

            lab.tx(session -> session.find(Product.class, "PEN").priceCents = 350);
            assertEquals(350, quotedPrice(lab, "PEN"));
            assertEquals(3, stats.getQueryCacheMissCount());
            assertEquals(3, stats.getQueryExecutionCount());
            assertEquals(350, quotedPrice(lab, "PEN"));
            assertEquals(2, stats.getQueryCacheHitCount());
            lab.tx(session -> assertEquals(350, session.find(Product.class, "PEN").priceCents));
        }
    }

    @Test
    void directJdbcUpdateNeedsExplicitEviction() throws SQLException {
        try (var lab = openCacheLab()) {
            lab.tx(session -> session.persist(new Product("PEN", 300)));
            lab.tx(session -> assertEquals(300, session.find(Product.class, "PEN").priceCents));
            assertEquals(300, quotedPrice(lab, "PEN"));

            String url = lab.query(session -> session.doReturningWork(connection -> connection.getMetaData().getURL()));
            try (var connection = DriverManager.getConnection(url, "sa", "");
                 var update = connection.prepareStatement(
                         "update cached_product set price_cents = ?, revision = revision + 1 where sku = ?")) {
                update.setInt(1, 375);
                update.setString(2, "PEN");
                assertEquals(1, update.executeUpdate());
            }

            lab.tx(session -> assertEquals(300, session.find(Product.class, "PEN").priceCents));
            assertEquals(300, quotedPrice(lab, "PEN"));
            var cache = lab.factory().getCache();
            cache.evictEntityData(Product.class, "PEN");
            lab.tx(session -> assertEquals(375, session.find(Product.class, "PEN").priceCents));
            assertEquals(300, quotedPrice(lab, "PEN"));
            cache.evictQueryRegion(PRICE_QUERY_REGION);
            assertEquals(375, quotedPrice(lab, "PEN"));
        }
    }
}
