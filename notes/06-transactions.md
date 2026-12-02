# 06 · 事务边界、隔离与并发扣库存

同一件商品还有 12 件。一个订单要 3 件，另一个要 4 件。两个请求都成功时库存应该是 5。如果最后变成 8，就有一次扣减被覆盖了。本章用两个独立 Session 和数据库连接，固定读写的先后顺序来复现并发；这些实验可以在一个线程中稳定重跑。[库存实体](../src/test/java/study/hibernate/StockItem.java) · [本章实验](../src/test/java/study/hibernate/TransactionTest.java)

## 1. 第一条 UPDATE 已发送，整张订单还能撤销吗？

一个订单需要 3 份茶和 2 个杯子，现有库存分别为 12 和 1。把整单扣减放进一个事务：先扣茶，显式 `flush()`，再扣杯子。第二次扣减因数量不足抛出业务异常，异常传出事务回调。新开事务查两种库存。[Hibernate 事务 API](https://docs.hibernate.org/orm/7.4/userguide/html_single/#transactions-api) · [Jakarta Persistence 数据库同步](https://jakarta.ee/specifications/persistence/3.2/jakarta-persistence-spec-3.2#a1955)

```shell
mvn "-Dlab.sql=true" "-Dtest=TransactionTest#flushedReservationRollsBackWithOrder" test
```

实验在 `flush` 之后断言实体更新次数为 **1**，整单失败后读到茶 **12**、杯子 **1**。SQL 已交给数据库执行，事务回滚仍能撤销其效果。如果每个商品单独提交，第二个失败时第一笔扣减已经生效。事务边界应覆盖需要一起成功的业务操作。

## 2. 读已提交的事务，为什么还能看到旧库存？

实验显式把 JDBC 隔离级别设为 `READ_COMMITTED`。事务 A 用 `find` 读取到 12；事务 B 扣 3 并提交。A 中没有待写修改。现在在 A 中依次读取三个值，先猜哪个会看到 B 的提交。[H2 事务隔离](https://h2database.github.io/html/advanced.html#transaction_isolation) · [Jakarta Persistence 的 refresh](https://jakarta.ee/specifications/persistence/3.2/jakarta-persistence-spec-3.2#refreshing-an-entity-instance)

| A 接下来的操作 | 本实验的结果 | 原因 |
| --- | --- | --- |
| 再 `find` 相同主键 | 12，还是原引用 | 当前持久化上下文已有托管实例 |
| 查询标量 `select i.available ...` | 9 | 这次查询实际读库，读已提交允许看到 B 已提交的新值 |
| `refresh(first)` 再读字段 | 9，仍是原引用 | Hibernate 将数据库中的状态重新装入同一对象 |

```shell
mvn "-Dtest=TransactionTest#readCommittedAndManagedStateCanDisagree" test
```

因此，在生产排查「我明明已经更新，为什么读到旧值」时，先确认取值是否执行了新的 SQL，再看数据库隔离级别。`refresh` 会用数据库状态覆盖当前托管对象的字段；调用前要确认是否有尚需保留的本地修改。

## 3. 乐观锁在哪一步发现冲突？

`StockItem.version` 标有 `@Version`。Hibernate 更新库存时，把读取时的版本放入更新条件，并写入新版本。可把这条 SQL 理解为 `update stock_item set available=?, version=? where sku=? and version=?`。在并发较少的写入场景，业务可以先算好变更，等同步时再检查数据是否已被别人改过。[Hibernate 乐观锁](https://docs.hibernate.org/orm/7.4/userguide/html_single/#locking-optimistic) · [Jakarta Persistence 实体版本](https://jakarta.ee/specifications/persistence/3.2/jakarta-persistence-spec-3.2#a2059)

| 顺序 | 较晚提交的请求 A | 较早提交的请求 B |
| --- | --- | --- |
| 1 | 读 12 件，版本为 v | |
| 2 | 保持原事务打开 | 也读到 v，扣 3，提交为 9 件 |
| 3 | 按旧版本 v 扣 4，`flush` 时更新匹配 0 行，抛出 `OptimisticLockException` | |
| 4 | 在新事务里重读 9，重新验证能否扣 4，成功提交 | |

```shell
mvn "-Dlab.sql=true" "-Dtest=TransactionTest#staleReservationFailsAndFreshRetryUsesLatestStock" test
```

断言确认旧写入失败，重新执行业务后的库存为 **5**。如果业务要求「按用户看到的版本修改」，冲突应交给调用方处理。本例的「扣固定数量」可以在新事务重新判断是否还有足够库存。异常在哪一行暴露取决于 flush 时机，本例显式 `flush` 以固定观察点。[乐观锁异常与事务语义](https://jakarta.ee/specifications/persistence/3.2/jakarta-persistence-spec-3.2#optimisticlockexception)

## 4. 悲观写锁会让另一个写者在哪里等待？

事务 A 先调用 `find(StockItem.class, "TEA", PESSIMISTIC_WRITE)`。A 保持锁的同时，事务 B 用同样方式申请同一行的锁。实验在 H2 的 JDBC URL 中设置 `LOCK_TIMEOUT=250`，以毫秒为单位。B 等待超时并回滚。A 继续扣 3 后提交，新的事务 C 可以取得同一行的写锁，读到 **9**。[Hibernate 悲观锁](https://docs.hibernate.org/orm/7.4/userguide/html_single/#locking-pessimistic) · [H2 锁超时](https://h2database.github.io/html/commands.html#set_lock_timeout)

```shell
mvn "-Dlab.sql=true" "-Dtest=TransactionTest#competingWriterTimesOutUntilLockReleased" test
```

在本例的 H2 日志里能看到 `for update` 和错误码 `50200`。测试专门断言异常链包含这个锁超时，再验证锁在提交后释放。这个错误码、等待设置和生成的 SQL 属于 H2；应用在其他数据库上要用相应驱动和方言验证。悲观锁会占用连接并让竞争者等待，把远程支付调用放进持锁事务会延长所有竞争者的等待时间。[Jakarta Persistence 悲观锁模式与异常](https://jakarta.ee/specifications/persistence/3.2/jakarta-persistence-spec-3.2#a2113)

**合上代码自测**　当接口报告「扣库存失败」时，你能区分三个完全不同的时点吗？实验 1 的第二个商品触发业务校验，实验 3 的旧版本在写入时被发现，实验 4 的竞争者在读取并申请锁时就已超时。
