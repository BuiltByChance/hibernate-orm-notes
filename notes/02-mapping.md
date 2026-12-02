# 02 · 从外键反推 Java 对象映射

如果订单行留在内存的集合里，数据库中的外键一定正确吗？如果两个商品都贴了「新品」标签，取消其中一个商品的标签应该删哪一行？回答这两类问题，需要判断**哪张表保存关系、哪个 Java 属性负责写它、解除关系后哪条记录还应该存在**。

在项目根目录运行 `mvn "-Dtest=MappingTest" test` 可执行全章。下面每个实验也有单独的命令。每次 `lab.tx(...)` 都使用新的事务和 Session，因此第二次读取可以检验上一次提交的实际结果。阅读时可对照[映射定义](../src/test/java/study/hibernate/MappingModel.java) · [可执行断言](../src/test/java/study/hibernate/MappingTest.java)。

## 1. 一个订单 ID，三个值列

订单拥有独立身份。地址随订单保存，两者的数据位于同一条记录中。本例把映射注解放在字段上，Hibernate 按字段访问实体。下面的表概括了 `PurchaseOrder` 中几种不同的决定。[Hibernate 字段访问](https://docs.hibernate.org/orm/7.4/userguide/html_single/#field-based-access) · [Jakarta Persistence 默认访问方式](https://jakarta.ee/specifications/persistence/3.2/jakarta-persistence-spec-3.2#default-access-type)

| Java 映射 | 订单表中的结果 | 设计时要决定什么 |
| --- | --- | --- |
| `@Id`、`@GeneratedValue(strategy = GenerationType.SEQUENCE, generator = "orderSeq")` | `id` 由 `purchase_order_seq` 分配 | 本例让 H2 提供序列。业务代码在创建订单时可把 ID 留空 |
| `@Embedded Address deliveryAddress` | `ship_city`、`ship_street` | `@Embeddable` 让两个字段组成一个值，地址随所属订单读写 |
| `@Enumerated(EnumType.STRING) OrderState state` | 已支付时列值为 `PAID` | 调整枚举顺序保留原有名字。改名时要处理历史行 |

构造寄到「杭州／文一路」的订单，设置为 `PAID`，保存，然后分别通过对象和原生 SQL 读取。保存前 `id == null`，保存后有主键。SQL 查到的三个值依次为 `杭州`、`文一路`、`PAID`。主键的具体数值无需猜测。[Hibernate 序列主键](https://docs.hibernate.org/orm/7.4/userguide/html_single/#identifiers-generators-sequence) · [嵌入值](https://docs.hibernate.org/orm/7.4/userguide/html_single/#_component_embedded) · [枚举映射](https://docs.hibernate.org/orm/7.4/userguide/html_single/#basic-enums)

```shell
mvn "-Dtest=MappingTest#generatedIdAndValueMappings" test
```

## 2. 双向关联里，谁写入外键？

`order_line.order_id` 指向 `purchase_order.id`。订单行上的 `@ManyToOne @JoinColumn(name = "order_id")` 负责写外键。订单上的 `@OneToMany(mappedBy = "order")` 通过订单行的 Java 属性 `order` 找到这段映射。把列名 `order_id` 写进 `mappedBy` 会让 Hibernate 去寻找一个同名 Java 属性。业务方法可以在一个地方维护两个方向。[Hibernate 多对一](https://docs.hibernate.org/orm/7.4/userguide/html_single/#associations-many-to-one) · [Jakarta Persistence 双向多对一／一对多](https://jakarta.ee/specifications/persistence/3.2/jakarta-persistence-spec-3.2#bidirectional-manytoone-onetomany-relationships)

```java
public void addLine(OrderLine line) {
    lines.add(line);
    line.order = this;
}
```

先读取空订单的 `lines`，使集合完成初始化。故意绕过 `addLine`，只设置 `line.order` 并显式保存订单行。比较两次读取的集合大小，当前 Session 刷新后仍为 **0**，新 Session 重读订单后为 **1**。用 SQL 读到的 `order_id` 等于订单 ID。维护端已正确写库，而先前初始化的 Java 集合需要应用同步。

```shell
mvn "-Dtest=MappingTest#owningSideWritesForeignKey" test
```

## 3. 订单行跟随订单创建，移出时删除

前一节的维护端规则决定外键值。这里的两个选项回答生命周期问题。父集合配置 `cascade = PERSIST`，因此 `persist(order)` 会沿集合保存两条新订单行。`orphanRemoval = true` 表达订单行由所属订单独占。对托管订单调用 `removeLine` 解除现有关联后，Hibernate 在 flush 时删除那条订单行。这个例子没有显式调用 `persist(line)` 或 `remove(line)`。[Hibernate 一对多](https://docs.hibernate.org/orm/7.4/userguide/html_single/#associations-one-to-many) · [Jakarta Persistence 实体关系与孤儿删除](https://jakarta.ee/specifications/persistence/3.2/jakarta-persistence-spec-3.2#a516)

将 `PEN` 和 `NOTEBOOK` 加入新订单，单独保存订单。新 Session 能看到两条明细。从托管集合移除 `PEN` 并清除其反向引用后，再次开启 Session，按主键找 `PEN` 得到 `null`，`NOTEBOOK` 仍可查到，订单还剩一行。

最后一步先读取保留的订单行，延迟关联可能已在当前 Session 中生成订单代理。实验通过订单的 `getLines()` 读取集合，让代理把方法调用委派给实体。若改成直接读取代理的 `lines` 字段，这里可能误读到构造代理时初始化的空集合。[Hibernate Session 对代理的说明](https://docs.hibernate.org/orm/7.4/javadocs/org/hibernate/Session.html)

```shell
mvn "-Dtest=MappingTest#cascadePersistAndOrphanRemoval" test
```

## 4. 用共享主键限制一个订单至多一张面单

面单需要独立存在于 `shipping_label` 表中。把 `order_id` 同时作为主键和指向订单的外键，就能让数据库约束每个订单最多对应一张面单。`ShippingLabel.order` 标注 `@OneToOne`、`@JoinColumn(name = "order_id")` 和无参数的 `@MapsId`，表示整份标识来自关联的订单。创建面单时只需提供订单和运单号。[Hibernate 一对一](https://docs.hibernate.org/orm/7.4/userguide/html_single/#associations-one-to-one) · [Jakarta Persistence 派生标识](https://jakarta.ee/specifications/persistence/3.2/jakarta-persistence-spec-3.2#a149)

保存订单及运单号为 `TRACK-8` 的面单。两个对象获得相同的 ID。关闭 Session 后，直接用订单 ID 调用 `find(ShippingLabel.class, order.id)` 得到原运单号。面单表上的 `order_id` 也等于这个 ID。

```shell
mvn "-Dtest=MappingTest#shippingLabelSharesOrderId" test
```

## 5. 商品共享标签时，解除关联要动哪张表？

商品和标签各有主键。例子中的单向 `@ManyToMany` 使用中间表 `product_tag(product_sku, tag_code)`。业务只需要从商品导航到标签。`PEN` 和 `NOTEBOOK` 共同使用标签 `NEW`，所以分别保存商品、标签，让每个商品的集合维护自己的关联行。[Hibernate 多对多](https://docs.hibernate.org/orm/7.4/userguide/html_single/#associations-many-to-many)

给两件商品贴上 `NEW`，再清空 `PEN.tags`。重开 Session，用 SQL 过滤 `tag_code = 'NEW'`，得到的商品只有 `NOTEBOOK`。按主键查 `Tag("NEW")` 仍有结果。这是区分独占明细与共享数据的一个直接检验。

```shell
mvn "-Dtest=MappingTest#removingOneLinkKeepsSharedTag" test
```

## 6. 用关联实体表示商品的分仓库存

库存数量依赖「商品 × 仓库」这个组合。把库存建模为关联实体 `Stock`，它拥有两段 `@ManyToOne` 关联、数量和复合主键。这样可以直接查找、更新某个仓库里的某件商品。

| 列 | Java 属性 | 映射含义 |
| --- | --- | --- |
| `product_sku` | `Stock.id.sku` 和 `Stock.product` | `@MapsId("sku")` 把商品主键写入库存键 |
| `depot_code` | `Stock.id.depotCode` 和 `Stock.depot` | `@MapsId("depotCode")` 把仓库主键写入库存键 |
| `quantity` | `Stock.quantity` | 当前这对商品和仓库的库存数量 |

`@EmbeddedId` 让 `StockId` 成为可传给 `find` 的键对象。它按两部分的值实现 `equals` 和 `hashCode`，因此两个分别构造的 `StockId("PEN", "EAST")` 表示同一个键。与面单的一对一比较，这里每个 `@MapsId` 只提供主键的一部分。[Jakarta Persistence 复合主键](https://jakarta.ee/specifications/persistence/3.2/jakarta-persistence-spec-3.2#composite-primary-keys) · [派生标识的映射](https://jakarta.ee/specifications/persistence/3.2/jakarta-persistence-spec-3.2#mapping-of-derived-identities)

东仓有 12 支笔，西仓有 3 支。从 `("PEN", "EAST")` 扣减 2，重开 Session 分别用两个复合键读取，断言库存为 **10** 和 **3**。

```shell
mvn "-Dtest=MappingTest#linkEntityUsesCompositeKey" test
```

## 7. 一张支付表，如何还原具体子类？

抽象实体 `Payment` 使用 `@Inheritance(strategy = InheritanceType.SINGLE_TABLE)`。刷卡支付和银行转账共用 `order_payment`，公共部分是支付流水号。子类字段分别为卡号末四位和银行流水号。鉴别列 `payment_kind` 保存显式配置的 `CARD` 或 `TRANSFER`。单表支持一次读取多种支付方式，代价是每一行都要容纳其他子类用不到的列，设计非空约束时要考虑这一点。[Hibernate 单表继承](https://docs.hibernate.org/orm/7.4/userguide/html_single/#entity-inheritance-single-table) · [Jakarta Persistence 单表策略](https://jakarta.ee/specifications/persistence/3.2/jakarta-persistence-spec-3.2#single-table-per-class-hierarchy-strategy)

写入流水号 `P1`、`P2` 对应的刷卡、转账记录，用父实体名查询并按流水号排序。结果依次为 `CardPayment` 与 `TransferPayment`，可读到 `1234` 和 `BANK-7`。SQL 在同一张表查到鉴别值 `CARD` 和 `TRANSFER`。

```shell
mvn "-Dtest=MappingTest#discriminatorRestoresConcreteType" test
```

## 合上代码自测

1. 订单行的外键正确，当前订单集合却少了一行，先检查哪两行 Java 代码？回看实验 2 的 `addLine`，再预测新 Session 会读到什么。
2. 删除订单行与取消商品标签，数据库各应少哪条记录？用实验 3 和 5 的两次主键查询检验自己的回答。
3. 运单号、订单 ID、商品 SKU、仓库代码中，哪些组成了面单和库存的主键？分别写出两个 `find` 的第二个参数，再与实验 4 和 6 对照。
