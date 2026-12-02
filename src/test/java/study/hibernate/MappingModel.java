package study.hibernate;

import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.DiscriminatorColumn;
import jakarta.persistence.DiscriminatorValue;
import jakarta.persistence.Embeddable;
import jakarta.persistence.Embedded;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Inheritance;
import jakarta.persistence.InheritanceType;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.JoinTable;
import jakarta.persistence.ManyToMany;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.MapsId;
import jakarta.persistence.OneToMany;
import jakarta.persistence.OneToOne;
import jakarta.persistence.SequenceGenerator;
import jakarta.persistence.Table;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

public final class MappingModel {
    private MappingModel() {}

    public enum OrderState { DRAFT, PAID }

    @Embeddable
    public static class Address {
        @Column(name = "ship_city")
        String city;

        @Column(name = "ship_street")
        String street;

        protected Address() {}

        public Address(String city, String street) {
            this.city = city;
            this.street = street;
        }
    }

    @Entity(name = "MappingOrder")
    @Table(name = "purchase_order")
    public static class PurchaseOrder {
        @Id
        @GeneratedValue(strategy = GenerationType.SEQUENCE, generator = "orderSeq")
        @SequenceGenerator(name = "orderSeq", sequenceName = "purchase_order_seq", allocationSize = 1)
        Long id;

        @Embedded
        Address deliveryAddress;

        @Enumerated(EnumType.STRING)
        @Column(name = "order_state", nullable = false)
        OrderState state = OrderState.DRAFT;

        @OneToMany(mappedBy = "order", cascade = CascadeType.PERSIST, orphanRemoval = true)
        List<OrderLine> lines = new ArrayList<>();

        protected PurchaseOrder() {}

        public PurchaseOrder(Address deliveryAddress) {
            this.deliveryAddress = deliveryAddress;
        }

        public List<OrderLine> getLines() {
            return lines;
        }

        public void addLine(OrderLine line) {
            lines.add(line);
            line.order = this;
        }

        public void removeLine(OrderLine line) {
            if (lines.remove(line)) {
                line.order = null;
            }
        }
    }

    @Entity(name = "MappingOrderLine")
    @Table(name = "order_line")
    public static class OrderLine {
        @Id
        @GeneratedValue(strategy = GenerationType.SEQUENCE, generator = "lineSeq")
        @SequenceGenerator(name = "lineSeq", sequenceName = "order_line_seq", allocationSize = 1)
        Long id;

        @ManyToOne(fetch = FetchType.LAZY, optional = false)
        @JoinColumn(name = "order_id", nullable = false)
        PurchaseOrder order;

        @Column(nullable = false)
        String sku;

        protected OrderLine() {}

        public OrderLine(String sku) {
            this.sku = sku;
        }
    }

    @Entity(name = "MappingShippingLabel")
    @Table(name = "shipping_label")
    public static class ShippingLabel {
        @Id
        Long id;

        @MapsId
        @OneToOne(fetch = FetchType.LAZY, optional = false)
        @JoinColumn(name = "order_id")
        PurchaseOrder order;

        @Column(name = "tracking_number", nullable = false)
        String trackingNumber;

        protected ShippingLabel() {}

        public ShippingLabel(PurchaseOrder order, String trackingNumber) {
            this.order = order;
            this.trackingNumber = trackingNumber;
        }
    }

    @Entity(name = "MappingProduct")
    @Table(name = "catalog_product")
    public static class Product {
        @Id
        String sku;

        @ManyToMany
        @JoinTable(name = "product_tag",
                joinColumns = @JoinColumn(name = "product_sku"),
                inverseJoinColumns = @JoinColumn(name = "tag_code"))
        Set<Tag> tags = new HashSet<>();

        protected Product() {}

        public Product(String sku) {
            this.sku = sku;
        }
    }

    @Entity(name = "MappingTag")
    @Table(name = "catalog_tag")
    public static class Tag {
        @Id
        String code;

        protected Tag() {}

        public Tag(String code) {
            this.code = code;
        }
    }

    @Entity(name = "MappingDepot")
    @Table(name = "depot")
    public static class Depot {
        @Id
        String code;

        protected Depot() {}

        public Depot(String code) {
            this.code = code;
        }
    }

    @Embeddable
    public static class StockId implements Serializable {
        @Column(name = "product_sku")
        String sku;

        @Column(name = "depot_code")
        String depotCode;

        protected StockId() {}

        public StockId(String sku, String depotCode) {
            this.sku = sku;
            this.depotCode = depotCode;
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof StockId key
                    && Objects.equals(sku, key.sku)
                    && Objects.equals(depotCode, key.depotCode);
        }

        @Override
        public int hashCode() {
            return Objects.hash(sku, depotCode);
        }
    }

    @Entity(name = "MappingStock")
    @Table(name = "stock_level")
    public static class Stock {
        @EmbeddedId
        StockId id;

        @MapsId("sku")
        @ManyToOne(fetch = FetchType.LAZY, optional = false)
        @JoinColumn(name = "product_sku")
        Product product;

        @MapsId("depotCode")
        @ManyToOne(fetch = FetchType.LAZY, optional = false)
        @JoinColumn(name = "depot_code")
        Depot depot;

        @Column(nullable = false)
        int quantity;

        protected Stock() {}

        public Stock(Product product, Depot depot, int quantity) {
            this.id = new StockId();
            this.product = product;
            this.depot = depot;
            this.quantity = quantity;
        }
    }

    @Entity(name = "MappingPayment")
    @Table(name = "order_payment")
    @Inheritance(strategy = InheritanceType.SINGLE_TABLE)
    @DiscriminatorColumn(name = "payment_kind")
    public abstract static class Payment {
        @Id
        @Column(name = "payment_ref")
        String reference;

        protected Payment() {}

        protected Payment(String reference) {
            this.reference = reference;
        }
    }

    @Entity(name = "MappingCardPayment")
    @DiscriminatorValue("CARD")
    public static class CardPayment extends Payment {
        @Column(name = "card_last_four")
        String lastFour;

        protected CardPayment() {}

        public CardPayment(String reference, String lastFour) {
            super(reference);
            this.lastFour = lastFour;
        }
    }

    @Entity(name = "MappingTransferPayment")
    @DiscriminatorValue("TRANSFER")
    public static class TransferPayment extends Payment {
        @Column(name = "bank_reference")
        String bankReference;

        protected TransferPayment() {}

        public TransferPayment(String reference, String bankReference) {
            super(reference);
            this.bankReference = bankReference;
        }
    }
}
