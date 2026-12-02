package study.hibernate;

import jakarta.persistence.CollectionTable;
import jakarta.persistence.Column;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Entity;
import jakarta.persistence.EntityManager;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.Table;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.hibernate.Hibernate;
import org.hibernate.Session;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

public class QueryTest {
    private Lab lab;

    @Entity(name = "Ticket")
    @Table(name = "support_ticket")
    public static class Ticket {
        @Id
        Long id;
        String team;
        @Column(name = "ticket_state")
        String state;
        int priority;
        @ElementCollection
        @CollectionTable(name = "ticket_label", joinColumns = @JoinColumn(name = "ticket_id"))
        @Column(name = "label_name")
        Set<String> labels = new HashSet<>();

        protected Ticket() {}

        Ticket(long id, String team, String state, int priority, String... labels) {
            this.id = id;
            this.team = team;
            this.state = state;
            this.priority = priority;
            this.labels.addAll(List.of(labels));
        }
    }

    public record TeamLoad(String team, Long openCount) {}
    public record Position(Integer priority, Long id) {}

    @BeforeEach
    void openLab() {
        lab = Lab.open(Ticket.class);
        lab.tx(session -> {
            session.persist(new Ticket(10, "API", "OPEN", 3, "auth", "urgent"));
            session.persist(new Ticket(20, "OPS", "OPEN", 3));
            session.persist(new Ticket(30, "API", "OPEN", 2, "billing"));
            session.persist(new Ticket(40, "API", "DONE", 1));
        });
    }

    @AfterEach
    void closeLab() {
        lab.close();
    }

    @Test
    void jpqlBindsParametersAndReturnsManagedEntities() {
        lab.tx(session -> {
            EntityManager em = session;
            var query = em.createQuery("""
                    select t from Ticket t where t.team = :team and t.state = :state
                    order by t.id
                    """, Ticket.class);
            var open = query.setParameter("team", "API").setParameter("state", "OPEN").getResultList();
            assertEquals(List.of(10L, 30L), open.stream().map(t -> t.id).toList());
            assertTrue(em.contains(open.get(0)));
            assertTrue(query.setParameter("team", "O'Brien").getResultList().isEmpty());
        });
    }

    @Test
    void hqlGroupsOpenTicketsIntoARecord() {
        var counts = lab.query(session -> session.createSelectionQuery("""
                select t.team, count(t) from Ticket t
                where t.state = :state group by t.team having count(t) >= :minimum
                order by t.team
                """, TeamLoad.class)
                .setParameter("state", "OPEN")
                .setParameter("minimum", 2L)
                .getResultList());
        assertEquals(List.of(new TeamLoad("API", 2L)), counts);
    }

    private static List<Long> search(Session session, String team, Integer minimumPriority) {
        var builder = session.getCriteriaBuilder();
        CriteriaQuery<Long> query = builder.createQuery(Long.class);
        Root<Ticket> ticket = query.from(Ticket.class);
        List<Predicate> filters = new ArrayList<>();
        if (team != null) {
            filters.add(builder.equal(ticket.get("team"), team));
        }
        if (minimumPriority != null) {
            filters.add(builder.ge(ticket.<Integer>get("priority"), minimumPriority));
        }
        query.select(ticket.get("id")).where(filters.toArray(Predicate[]::new))
                .orderBy(builder.asc(ticket.get("id")));
        return session.createQuery(query).getResultList();
    }

    @Test
    void criteriaCombinesOnlySuppliedFilters() {
        lab.tx(session -> {
            assertEquals(List.of(10L, 20L, 30L, 40L), search(session, null, null));
            assertEquals(List.of(10L, 30L, 40L), search(session, "API", null));
            assertEquals(List.of(10L, 20L), search(session, null, 3));
            assertEquals(List.of(10L), search(session, "API", 3));
        });
    }

    @Test
    void nativeSqlReadsPhysicalColumns() {
        var ids = lab.query(session -> session.createNativeQuery("""
                select id from support_ticket
                where ticket_state = :state order by id
                """, Long.class).setParameter("state", "DONE").getResultList());
        assertEquals(List.of(40L), ids);
    }

    private static List<Long> pageIds(Session session, int offset, int size) {
        return session.createSelectionQuery("""
                select t.id from Ticket t order by t.priority desc, t.id asc
                """, Long.class).setFirstResult(offset).setMaxResults(size).getResultList();
    }

    private static List<Ticket> fetchPage(Session session, int offset, int size) {
        List<Long> ids = pageIds(session, offset, size);
        if (ids.isEmpty()) {
            return List.of();
        }
        return session.createSelectionQuery("""
                select t from Ticket t left join fetch t.labels
                where t.id in :ids order by t.priority desc, t.id asc
                """, Ticket.class).setParameterList("ids", ids).getResultList();
    }

    @Test
    void pageIdsBeforeFetchingCollections() {
        lab.tx(session -> {
            var tickets = fetchPage(session, 0, 2);
            assertEquals(List.of(10L, 20L), tickets.stream().map(t -> t.id).toList());
            assertTrue(tickets.stream().allMatch(t -> Hibernate.isInitialized(t.labels)));
            assertEquals(Set.of("auth", "urgent"), tickets.get(0).labels);
            assertEquals(Set.of(), tickets.get(1).labels);
            assertEquals(List.of(30L, 40L), fetchPage(session, 2, 2).stream().map(t -> t.id).toList());
            assertTrue(fetchPage(session, 4, 2).isEmpty());
        });
    }

    @Test
    void keysetResumesAfterTheLastSortTuple() {
        var first = lab.query(session -> session.createSelectionQuery("""
                select t.priority, t.id from Ticket t order by t.priority desc, t.id asc
                """, Position.class).setMaxResults(2).getResultList());
        assertEquals(List.of(new Position(3, 10L), new Position(3, 20L)), first);
        Position last = first.get(first.size() - 1);
        lab.tx(session -> session.persist(new Ticket(50, "OPS", "OPEN", 4)));
        lab.tx(session -> {
            assertEquals(List.of(20L, 30L), pageIds(session, 2, 2));
            var next = session.createSelectionQuery("""
                    select t.id from Ticket t
                    where t.priority < :priority or (t.priority = :priority and t.id > :id)
                    order by t.priority desc, t.id asc
                    """, Long.class).setParameter("priority", last.priority())
                    .setParameter("id", last.id()).setMaxResults(2).getResultList();
            assertEquals(List.of(30L, 40L), next);
        });
    }

    @Test
    void bulkUpdateRequiresReloadOfManagedState() {
        lab.tx(session -> {
            Ticket before = session.find(Ticket.class, 10L);
            before.priority = 4;
            session.flush();
            int changed = session.createMutationQuery("""
                    update Ticket t set t.state = :closed where t.team = :team and t.state = :open
                    """).setParameter("closed", "DONE").setParameter("team", "API")
                    .setParameter("open", "OPEN").executeUpdate();
            assertEquals(2, changed);
            assertSame(before, session.find(Ticket.class, 10L));
            assertEquals("OPEN", before.state);
            session.clear();
            Ticket after = session.find(Ticket.class, 10L);
            assertEquals("DONE", after.state);
            assertEquals(4, after.priority);
        });
    }
}
