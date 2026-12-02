# 03 · 实体状态、一级缓存与 flush

库存从 12 扣到 9，代码里只有一次 `reserve(3)`。Hibernate 怎么知道该发 `update`？沿着同一件商品观察三个时刻就能定位问题：对象进入哪个上下文、Hibernate 何时同步 SQL、事务最终如何结束。[库存实体](../src/test/java/study/hibernate/StockItem.java) · [本章实验](../src/test/java/study/hibernate/LifecycleTest.java)

## 1. 从建档到删除，跟踪四种状态

| 时刻 | Jakarta Persistence 状态 | 在本例中做什么 |
| --- | --- | --- |
| `new StockItem("TEA", 12)` | 新建（new/transient） | 已有业务主键，`contains` 仍为 `false` |
| `session.persist(item)` 或在另一个事务中 `find` | 托管（managed） | `contains` 为 `true`，修改字段后 Hibernate 会做脏检查 |
| 关闭 Session 或清除上下文 | 游离（detached） | Java 引用仍能用，后续本地修改要显式传回工作单元 |
| 对托管对象调用 `remove` | 待删除（removed） | `contains` 为 `false`；提交后，新上下文按主键查询返回 `null` |

```shell
mvn "-Dlab.sql=true" "-Dtest=LifecycleTest#persistDirtyCheckAndRemove" test
```

实验先保存 12 件库存，在第二个事务中查出实体并调用 `reserve(3)`，第三个事务实际读到 9，再删除，第四次查询返回 `null`。在 SQL 中依次找出 `insert`、`update`、`delete`。脏检查让托管对象的变更进入待同步的写操作，所以第二个事务没有显式更新调用。要判断对象能否继续被跟踪，需要同时知道对象身份和 Session 的生命周期。[Hibernate Session](https://docs.hibernate.org/orm/7.4/javadocs/org/hibernate/Session.html) · [Jakarta Persistence 实体生命周期](https://jakarta.ee/specifications/persistence/3.2/jakarta-persistence-spec-3.2#a1929)

## 2. 两次 find 只查一次库；clear 可能丢弃待写修改

同一个持久化上下文对同类型、同主键维护一个托管实例。这个身份映射就是常说的一级缓存。实验先清零统计，在同一 Session 中两次 `find("TEA")`。两次得到同一 Java 引用，准备的 SQL 语句数为 **1**。随后扣 2 件，在任何查询或 flush 之前调用 `clear()`。第三次 `find` 得到另一个 Java 对象，语句数增至 **2**，库存仍为 **12**。这一点解释了为什么批量导入要先 `flush` 再 `clear`。[Hibernate 持久化上下文](https://docs.hibernate.org/orm/7.4/userguide/html_single/#pc) · [Hibernate 统计 API](https://docs.hibernate.org/orm/7.4/javadocs/org/hibernate/stat/Statistics.html)

```shell
mvn "-Dtest=LifecycleTest#firstLevelCacheAndClear" test
```

这里统计的是按主键的 `find`。带条件的查询通常仍要执行 SQL 来确定匹配哪些行。第 07 章用标量查询单独验证查询结果缓存。

## 3. merge 之后继续修改哪个对象？

一个已关闭 Session 返回了库存对象。它在内存里从 12 扣到 10。另开事务执行下面的三行，再猜提交后的库存。特别留意两个变量各指向哪个实例。[Hibernate 合并游离状态](https://docs.hibernate.org/orm/7.4/javadocs/org/hibernate/Session.html) · [Jakarta Persistence 规范](https://jakarta.ee/specifications/persistence/3.2/jakarta-persistence-spec-3.2#a1983)

```java
var managed = session.merge(detached);
detached.reserve(5);
managed.reserve(1);
```

```shell
mvn "-Dtest=LifecycleTest#mergeCopiesDetachedState" test
```

`merge` 把当时的库存 10 复制到当前上下文中的托管实例，并返回它。断言显示 `contains(detached) == false`、`contains(managed) == true`。提交后原对象的库存是 **5**，数据库是 **9**。实现局部更新接口时，可以先按 ID 加载当前实体，再有选择地修改允许更新的字段；直接合并由请求拼出的完整实体，会同时复制客户端提供的其他持久化状态。

## 4. 查询为什么可能先发出 UPDATE？

Hibernate 通常先在内存累计修改，`flush` 时把变更同步到数据库事务。默认 `AUTO` 模式会考虑接下来的 HQL 涉及哪些表。本例对 `StockItem` 扣 3 件，接着从同一实体选出标量 `available`。如果数据库仍保存 12，这个投影就无法反映本事务的修改。Hibernate 在执行这条相关查询前完成 flush。[Hibernate 自动刷新](https://docs.hibernate.org/orm/7.4/userguide/html_single/#_auto_flush_on_jpqlhql_query)

```shell
mvn "-Dlab.sql=true" "-Dtest=LifecycleTest#autoFlushPrecedesOverlappingHql" test
```

先看测试的两个计数点：扣减之后、查询之前，实体更新次数是 **0**；查询返回 **9** 时，更新次数是 **1**。打开 SQL 后能看到第一次按主键查询、版本化 `update`、最后的标量 `select`。此时事务仍在执行。要检验 SQL 已发送后能否撤销，运行[第 06 章的整单回滚](06-transactions.md)。

**自测**　库存异常时，先分清你看的数字来自哪个 Java 引用、哪个 Session、哪次 SQL。尝试预测三个变体：在实验 2 的 `clear` 前加 `flush`，第三次会读到 **10**；在实验 3 省去对 `managed` 的第二次扣减，数据库会是 **10**；实验 4 的更新若最终回滚，新事务会重新读到 **12**。
