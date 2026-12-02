package study.hibernate;

import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Function;
import org.hibernate.Session;
import org.hibernate.SessionFactory;
import org.hibernate.cfg.Configuration;

/** Each lab owns one factory and one disposable H2 database. */
public final class Lab implements AutoCloseable {
    private final SessionFactory factory;

    private Lab(SessionFactory factory) {
        this.factory = factory;
    }

    public static Lab open(Class<?>... types) {
        return open(Map.of(), types);
    }

    public static Lab open(Map<String, Object> settings, Class<?>... types) {
        Properties properties = new Properties();
        properties.put("jakarta.persistence.jdbc.url", databaseUrl());
        properties.put("jakarta.persistence.jdbc.user", "sa");
        properties.put("hibernate.hbm2ddl.auto", "create-drop");
        properties.put("hibernate.show_sql", Boolean.getBoolean("lab.sql"));
        properties.put("hibernate.generate_statistics", true);
        properties.put("hibernate.cache.use_second_level_cache", false);
        properties.put("hibernate.cache.use_query_cache", false);
        properties.putAll(settings);

        Configuration configuration = new Configuration().setProperties(properties);
        for (Class<?> type : types) {
            configuration.addAnnotatedClass(type);
        }
        return new Lab(configuration.buildSessionFactory());
    }

    static String databaseUrl() {
        return "jdbc:h2:mem:lab_" + UUID.randomUUID();
    }

    public SessionFactory factory() {
        return factory;
    }

    public void tx(Consumer<Session> work) {
        factory.inTransaction(work);
    }

    public <T> T query(Function<Session, T> work) {
        return factory.fromTransaction(work);
    }

    @Override
    public void close() {
        factory.close();
    }
}
