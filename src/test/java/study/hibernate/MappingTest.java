package study.hibernate;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static study.hibernate.MappingModel.*;

class MappingTest {
    private Lab orderLab() {
        return Lab.open(PurchaseOrder.class, OrderLine.class);
    }

    private PurchaseOrder newOrder() {
        return new PurchaseOrder(new Address("杭州", "文一路"));
    }

    @Test
    void generatedIdAndValueMappings() {
        try (var lab = orderLab()) {
            var order = newOrder();
            order.state = OrderState.PAID;
            assertNull(order.id);
            lab.tx(session -> session.persist(order));
            assertNotNull(order.id);

            lab.tx(session -> {
                var loaded = session.find(PurchaseOrder.class, order.id);
                assertEquals("杭州", loaded.deliveryAddress.city);
                assertEquals(OrderState.PAID, loaded.state);
                var columns = session.createNativeQuery("""
                                select ship_city, ship_street, cast(order_state as varchar)
                                from purchase_order where id = :id
                                """, Object[].class)
                        .setParameter("id", order.id).getSingleResult();
                assertArrayEquals(new Object[]{"杭州", "文一路", "PAID"}, columns);
            });
        }
    }

    @Test
    void owningSideWritesForeignKey() {
        try (var lab = orderLab()) {
            var order = newOrder();
            lab.tx(session -> session.persist(order));
            var line = new OrderLine("PEN");
            lab.tx(session -> {
                var loaded = session.find(PurchaseOrder.class, order.id);
                assertTrue(loaded.getLines().isEmpty()); // Initialize the inverse collection first.
                line.order = loaded;                // Deliberately bypass addLine().
                session.persist(line);
                session.flush();
                assertTrue(loaded.getLines().isEmpty());
            });
            lab.tx(session -> {
                var ownerId = session.createNativeQuery(
                                "select order_id from order_line where id = :lineId", Long.class)
                        .setParameter("lineId", line.id).getSingleResult();
                assertEquals(order.id, ownerId);
                assertEquals(1, session.find(PurchaseOrder.class, order.id).getLines().size());
            });
        }
    }

    @Test
    void cascadePersistAndOrphanRemoval() {
        try (var lab = orderLab()) {
            var order = newOrder();
            var pen = new OrderLine("PEN");
            var notebook = new OrderLine("NOTEBOOK");
            order.addLine(pen);
            order.addLine(notebook);
            assertSame(order, pen.order);
            lab.tx(session -> session.persist(order));

            lab.tx(session -> {
                var loaded = session.find(PurchaseOrder.class, order.id);
                assertEquals(2, loaded.getLines().size());
                var line = session.find(OrderLine.class, pen.id);
                loaded.removeLine(line);
                assertNull(line.order);
            });
            lab.tx(session -> {
                assertNull(session.find(OrderLine.class, pen.id));
                assertNotNull(session.find(OrderLine.class, notebook.id));
                assertEquals(1, session.find(PurchaseOrder.class, order.id).getLines().size());
            });
        }
    }

    @Test
    void shippingLabelSharesOrderId() {
        try (var lab = Lab.open(PurchaseOrder.class, OrderLine.class, ShippingLabel.class)) {
            var order = newOrder();
            var label = new ShippingLabel(order, "TRACK-8");
            lab.tx(session -> {
                session.persist(order);
                session.persist(label);
            });
            assertEquals(order.id, label.id);
            lab.tx(session -> {
                var loaded = session.find(ShippingLabel.class, order.id);
                assertEquals("TRACK-8", loaded.trackingNumber);
                var orderId = session.createNativeQuery(
                                "select order_id from shipping_label", Long.class)
                        .getSingleResult();
                assertEquals(order.id, orderId);
            });
        }
    }

    @Test
    void removingOneLinkKeepsSharedTag() {
        try (var lab = Lab.open(Product.class, Tag.class)) {
            var tag = new Tag("NEW");
            var pen = new Product("PEN");
            var notebook = new Product("NOTEBOOK");
            pen.tags.add(tag);
            notebook.tags.add(tag);
            lab.tx(session -> {
                session.persist(tag);
                session.persist(pen);
                session.persist(notebook);
            });
            lab.tx(session -> session.find(Product.class, "PEN").tags.clear());
            lab.tx(session -> {
                var rows = session.createNativeQuery(
                                "select product_sku from product_tag where tag_code = 'NEW'", String.class)
                        .getResultList();
                assertEquals(List.of("NOTEBOOK"), rows);
                assertNotNull(session.find(Tag.class, "NEW"));
            });
        }
    }

    @Test
    void linkEntityUsesCompositeKey() {
        try (var lab = Lab.open(Product.class, Tag.class, Depot.class, Stock.class)) {
            var pen = new Product("PEN");
            var east = new Depot("EAST");
            var west = new Depot("WEST");
            lab.tx(session -> {
                session.persist(pen);
                session.persist(east);
                session.persist(west);
                session.persist(new Stock(pen, east, 12));
                session.persist(new Stock(pen, west, 3));
            });
            lab.tx(session -> session.find(Stock.class, new StockId("PEN", "EAST")).quantity -= 2);
            lab.tx(session -> {
                assertEquals(10, session.find(Stock.class, new StockId("PEN", "EAST")).quantity);
                assertEquals(3, session.find(Stock.class, new StockId("PEN", "WEST")).quantity);
            });
        }
    }

    @Test
    void discriminatorRestoresConcreteType() {
        try (var lab = Lab.open(Payment.class, CardPayment.class, TransferPayment.class)) {
            lab.tx(session -> {
                session.persist(new CardPayment("P1", "1234"));
                session.persist(new TransferPayment("P2", "BANK-7"));
            });
            lab.tx(session -> {
                var payments = session.createSelectionQuery(
                        "from MappingPayment order by reference", Payment.class).getResultList();
                assertEquals(2, payments.size());
                assertEquals("1234", assertInstanceOf(CardPayment.class, payments.get(0)).lastFour);
                assertEquals("BANK-7", assertInstanceOf(TransferPayment.class, payments.get(1)).bankReference);
                var kinds = session.createNativeQuery(
                        "select payment_kind from order_payment order by payment_ref", String.class)
                        .getResultList();
                assertEquals(List.of("CARD", "TRANSFER"), kinds);
            });
        }
    }
}
