# 05 · 抓取策略与批量写入

排查慢订单列表时，可以先估算一页请求会读哪些数据，再用实际 SQL 次数核对。相同的四张订单，在本章的三种读法下分别需要 **5、1、2 条查询**。跑完读实验，再看为什么导入八条审计记录会触发三次 JDBC 批执行。

从项目根目录运行整章，或用各节命令只跑一个实验。加入 `"-Dlab.sql=true"` 可以看到 SQL，包括建表、准备数据和清理产生的语句。计数断言只测量目标操作。[完整实验代码](../src/test/java/study/hibernate/PerformanceTest.java)

```shell
mvn "-Dtest=PerformanceTest" test
```

## 1. 复现 N+1，再找出哪一步发出 SQL

`PerfOrder.lines` 是懒加载的一对多集合。测试先提交四张订单，明细数依次为 `[2, 1, 2, 0]`。它清零 `SessionFactory` 的统计，并在新会话执行以下读取。四张订单都在同一会话中，关联抓取批量大小设为 1。

```java
var orders = session.createSelectionQuery(
        "from PerfOrder o order by o.id", PurchaseOrder.class).getResultList();
// 到此只查询了订单，第一张订单的 lines 仍未初始化。
var counts = orders.stream().map(order -> order.lines.size()).toList();
```

```shell
mvn "-Dtest=PerformanceTest#lazyTraversalProducesNPlusOne" test
```

拿到订单时，`getPrepareStatementCount()` 为 1。遍历后变成 5，返回四个正确的数量。即使第 4 张订单没有明细，Hibernate 也要查一次才知道集合为空。业务代码只显式执行了一条 HQL，后续的四次数据库访问来自 `size()`。

这里统计的是整个工厂取得的预编译语句数。在本实验独占的工厂中，计数窗口内只有读取，没有复用同一条预编译语句执行批量写的情形，因此可用它检验读取时的 SQL 条数。线上工厂的计数还会包含其他请求。[统计 API](https://docs.hibernate.org/orm/7.4/javadocs/org/hibernate/stat/Statistics.html) · [官方用户指南 · 直接加载与实体查询](https://docs.hibernate.org/orm/7.4/userguide/html_single/#fetching-direct-vs-query)

## 2. 明确要读明细时，用 `left join fetch`

```hql
from PerfOrder o left join fetch o.lines order by o.id
```

```shell
mvn "-Dtest=PerformanceTest#leftFetchJoinKeepsTheEmptyOrder" test
```

结果中仍是四张订单，包括没有明细的第 4 张。刚取到结果时，四个集合的 `Hibernate.isInitialized(...)` 均为 `true`。再读 `size()`，得到 `[2, 1, 2, 0]`，总计 1 条 SQL。`left` 保留没有匹配明细的订单。`fetch` 告诉 Hibernate 把本次关联查询的结果装入集合。需要保留空订单时，省略 `left` 会改变接口返回的订单集合。

这四张订单在左连接结果里占 `2 + 1 + 2 + 1 = 6` 行。Hibernate 7 会将重复的根实体引用合并，数据库和驱动仍要处理这六行。若一张表还并列连接多个一对多集合，各集合的匹配行数会相乘。只有需要明细对象的用例才值得承担这份开销。[官方用户指南 · 动态抓取](https://docs.hibernate.org/orm/7.4/userguide/html_single/#fetching-strategies-dynamic-fetching) · [HQL 指南 · 关联抓取](https://docs.hibernate.org/orm/7.4/querylanguage/html_single/#explicit-fetch-join)

## 3. 按需访问集合时，用 batch fetch 合并后续查询

保持第 1 节的 HQL 和 `LAZY` 映射，将 `hibernate.default_batch_fetch_size` 从 1 调为 4。Hibernate 先把订单放入当前会话。第一次访问明细时，它可以收集同一会话中等待初始化的同类集合，用一条 SQL 按一组订单 ID 取回明细。

```shell
mvn "-Dtest=PerformanceTest#batchFetchLoadsFourCollectionsTogether" test
```

调用 `orders.get(0).lines.size()` 前，第一个集合尚未初始化。调用后，四个集合全部初始化，再遍历也只产生 2 条 SQL，分别用于查订单和按多个订单 ID 查明细。这项优化需要待抓取的订单同时出现在会话中。如果每查一张订单就关闭会话，Hibernate 没有同批的其他集合可用。[官方用户指南 · Batch fetching](https://docs.hibernate.org/orm/7.4/userguide/html_single/#fetching-batch)

| 页面需要什么 | 这个实验支持的选择 | 可观察的取舍 |
| --- | --- | --- |
| 每张订单的全部明细 | 第 2 节的左连接抓取 | 1 条查询，订单列会随每条明细重复传输 |
| 已把数张订单载入会话，只按条件访问部分明细 | 第 3 节的批量抓取 | 首次访问会连带初始化同批的其他集合 |
| 只需某张订单的明细数 | 第 4 节的聚合查询 | 数据库返回一个数量，应用无需逐条构造明细对象 |

## 4. 会话关闭后再组装响应，会发生什么

```shell
mvn "-Dtest=PerformanceTest#projectLineCountBeforeClosingSession" test
```

测试用 `find` 读取 1 号订单，返回时事务和会话都已结束。此时 `Hibernate.isInitialized(detached.lines)` 为 `false`。在响应组装阶段调用 `detached.lines.size()`，测试捕获 `LazyInitializationException`。抛错的条件是**集合仍需加载，原会话已关闭**。已经装入内存的字段仍可读取。[LazyInitializationException API](https://docs.hibernate.org/orm/7.4/javadocs/org/hibernate/LazyInitializationException.html)

实验的后半段按这个接口实际需要的字段查询。在事务内执行以下 HQL 并绑定 `id = 1`，把 `Long` 返回给调用方。在事务外断言结果为 2。返回值已包含展示所需信息，序列化时无需再访问数据库。若接口确实需要完整明细，可复用第 2 节的抓取查询，在同一事务内组装返回数据。

```hql
select count(l) from PerfLine l where l.purchaseOrder.id = :id
```

## 5. 导入八条记录，分清三个不同的边界

写入侧要分别控制 JDBC 每批包含多少条同形 SQL、会话持有多少实体，以及事务何时提交。实验使用序列生成 ID，插入同一张审计表，配置 `hibernate.jdbc.batch_size=3`。循环八次，第 6 次和第 8 次持久化后各执行一次 `flush()`、`clear()`，最后只提交一次。

```shell
mvn "-Dtest=PerformanceTest#flushAndClearBoundMemoryWhileJdbcBatchesInserts" test
```

| 观察位置 | 本次 `flush` 处理的记录 | JDBC 批执行的累计次数 | `clear` 前 → 后的托管实体数 |
| --- | ---: | ---: | ---: |
| 写完第 6 条 | 6 | 2，分别处理 3、3 条 | 6 → 0 |
| 写完第 8 条 | 2 | 3，最后一批有 2 条 | 2 → 0 |
| 提交后新事务查询 | 已提交 8 条 | 写入会话总计 3 次 | 使用新会话 |

`flush()` 将当前工作同步到数据库，满批和最后不足一批的语句都得到执行。随后 `clear()` 解除会话对整批实体的管理，让下一段导入从空的持久化上下文开始。在服务中分段提交还会改变失败时可回滚的范围，本实验的两次 `clear()` 都处于同一事务。[官方用户指南 · Session 批量插入](https://docs.hibernate.org/orm/7.4/userguide/html_single/#batch-session-batch-insert) · [SessionStatistics API](https://docs.hibernate.org/orm/7.4/javadocs/org/hibernate/stat/SessionStatistics.html)

**怎么证明 JDBC 真执行了批操作？** 测试给写入会话注册 `SessionEventListener`，在 `jdbcExecuteBatchEnd()` 中计数，同时在提交后另开会话核对行数。这些 3、3、2 的批次针对本例的单表同形 INSERT。SQL 日志中出现八组 INSERT、实体插入计数为八，均不足以判断驱动收到几次批执行。数据库驱动如何发送网络数据还取决于驱动实现。[官方用户指南 · JDBC batching](https://docs.hibernate.org/orm/7.4/userguide/html_single/#batch-jdbcbatch) · [SessionEventListener API](https://docs.hibernate.org/orm/7.4/javadocs/org/hibernate/SessionEventListener.html)

## 6. 主键生成方式为什么会影响批量插入

```shell
mvn "-Dtest=PerformanceTest#identityRequiresAnInsertForEachGeneratedId" test
```

把同样的八条审计记录写入 `@GeneratedValue(strategy = IDENTITY)` 的单表实体，保留 JDBC 批大小 3。每次 `persist` 后测试立即检验已拿到 ID。在这个有活动事务的有状态会话里，Hibernate 要先 INSERT 才能得到数据库生成的标识。测试结束时查到八行，批执行回调恰好为 **0**。与第 5 节对照，`SEQUENCE` 可以预先取得标识，把同形 INSERT 留到刷新时组批。这个差异针对生成 ID 的插入路径。[官方用户指南 · JDBC 批量与标识生成](https://docs.hibernate.org/orm/7.4/userguide/html_single/#batch-session-batch)

## 合上笔记自测

1. 为什么 4 张订单只有 3 张有明细，懒加载基线仍然是 5 条查询？用第 1 节的两个计数找出额外访问发生的时点。
2. 订单详情页要求显示空订单。如果把 `left join fetch` 改为 `join fetch`，第 2 节的哪条断言会失败？
3. 把第 5 节的 `hibernate.jdbc.batch_size` 从 3 改为 2，保持两次刷新。把两次刷新后的计数断言改为你的预测，再运行测试核对。答案是前六条分三批、余下两条分一批，共四批。两次清理后的托管实体数仍为零。
