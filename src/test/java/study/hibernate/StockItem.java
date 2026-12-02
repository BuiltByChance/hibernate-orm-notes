package study.hibernate;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

@Entity
@Table(name = "stock_item")
public class StockItem {
    @Id
    private String sku;

    @Column(nullable = false)
    private int available;

    @Version
    private long version;

    protected StockItem() {
    }

    StockItem(String sku, int available) {
        this.sku = sku;
        this.available = available;
    }

    public int available() {
        return available;
    }

    public long version() {
        return version;
    }

    public void reserve(int units) {
        if (units < 1 || units > available) {
            throw new IllegalArgumentException("Cannot reserve " + units + " of " + available);
        }
        available -= units;
    }
}
