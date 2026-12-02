# 01 · 从一次库存写入认识 Hibernate

库存服务接到两次请求。第一次为 `TEA` 建档，库存为 12。第二次按 SKU 查询。要证明建档成功，应该在第一次事务提交后，换一个持久化上下文再读一次。下面两个实验使用同一个库存模型，分别走 Jakarta Persistence 的标准入口和 Hibernate 的原生入口。[库存实体](../src/test/java/study/hibernate/StockItem.java) · [完整实验](../src/test/java/study/hibernate/BootstrapTest.java)

## 1. 用标准 API 完成一次往返

Jakarta Persistence（常简称 JPA）定义实体注解、`EntityManager` 和事务语义。Hibernate ORM 实现这些接口，根据映射和当前数据库的方言生成 SQL。JDBC 驱动把 SQL 送到数据库。本例中的 `@Id` 放在 `sku` 字段上，Hibernate 按字段读取状态。应用为 SKU 赋值，因此建档不需要向数据库申请 ID。[Hibernate 与 JPA](https://docs.hibernate.org/orm/7.4/introduction/html_single/) · [Jakarta Persistence 3.2](https://jakarta.ee/specifications/persistence/3.2/)

```java
factory.runInTransaction(em -> em.persist(new StockItem("TEA", 12)));
int available = factory.callInTransaction(em ->
        em.find(StockItem.class, "TEA").available());
```

`factory` 是通过 `PersistenceConfiguration` 建立的 `EntityManagerFactory`。测试显式登记 `StockItem.class`，传入内存库地址，再调用 `createEntityManagerFactory()`。两个事务回调各自获得一个 `EntityManager`。第二次读取触发按主键查询，断言 `available == 12`。测试还通过 `factory.unwrap(SessionFactory.class)` 取出 Hibernate 扩展接口。[标准启动 API](https://jakarta.ee/specifications/persistence/3.2/apidocs/jakarta.persistence/jakarta/persistence/PersistenceConfiguration.html) · [Hibernate SessionFactory](https://docs.hibernate.org/orm/7.4/javadocs/org/hibernate/SessionFactory.html)

```shell
mvn "-Dlab.sql=true" "-Dtest=BootstrapTest#jpaWritesAndReadsAcrossTransactions" test
```

观察输出时先跳过建表语句，在 `stock_item` 上找到一条 `insert` 和随后的一条 `select ... where ...sku=?`。问号是 JDBC 参数占位符。回到测试里可以看到绑定的主键是 `TEA`。

## 2. 判断哪些对象可以共享

| 对象 | 后端服务中的职责 | 本例如何看见它 |
| --- | --- | --- |
| `EntityManagerFactory` / `SessionFactory` | 持有映射元数据等共享服务，线程安全；通常每个持久化单元建一个 | 一个工厂连续打开两个 Session |
| `EntityManager` / `Session` | 跟踪当前工作单元里的实体和修改；使用时限于一个线程 | 两个 Session 分别查同一行 |
| 数据库事务 | 定义一组读写的提交与回滚边界 | 每个 Session 显式开启、提交自己的事务 |

在 Hibernate 中 `SessionFactory` 扩展 `EntityManagerFactory`，`Session` 扩展 `EntityManager`。本例刻意让两个 Session 同时打开。预测 `first.contains(a)`、`second.contains(a)` 以及 `a == b` 的值，再运行实验。结果依次为 `true`、`false`、`false`，两个实例的库存都等于 12。因而请求之间可以复用工厂，把一个请求加载的托管实体传给另一个线程却无法共享同一份跟踪状态。[SessionFactory 生命周期](https://docs.hibernate.org/orm/7.4/javadocs/org/hibernate/SessionFactory.html) · [Session 与持久化上下文](https://docs.hibernate.org/orm/7.4/javadocs/org/hibernate/Session.html)

```shell
mvn "-Dtest=BootstrapTest#factoryProvidesIndependentSessions" test
```

后续实验通过 `Lab.open(StockItem.class)` 创建工厂。`lab.tx(...)` 包装 `SessionFactory.inTransaction`；需要返回值时用 `lab.query(...)`，它包装 `fromTransaction`。两者每次都新开 Session 和事务，回调正常返回后提交，抛出运行时异常则回滚，最后关闭 Session。`Lab` 为每个实验生成独立的 H2 地址，`create-drop` 在工厂启动时创建实验表、关闭时清理。项目中出现的内置连接池也用于本地演示。接入业务库时，应由服务的数据源管理连接，由版本化迁移管理已有表结构。[实验配置](../src/test/java/study/hibernate/Lab.java) · [Hibernate 配置与启动](https://docs.hibernate.org/orm/7.4/introduction/html_single/#configuration)

**复习问题**　一次 `find` 返回了预期库存。怎样区分「刚刚读到数据库」和「上下文交回了之前加载的对象」？先写下验证方法，再做[第 03 章的一级缓存实验](03-lifecycle.md)。
