# 07 · 从三次商品报价看 Hibernate 缓存

同一支笔报价 300 分。第二次读到 300 分，可能是 Session 里的同一个对象，也可能是另一个 Session 从共享缓存中重建了对象，还可能是查询直接复用了上次算出的价格。区分它们，需要知道调用了什么 API、是否换过 Session，以及哪个计数器发生了变化。

| 观察对象 | 如何定位 | 命中时发生什么 | 本章怎样验证 |
| --- | --- | --- | --- |
| 一级缓存，即持久化上下文 | 当前 Session 内的实体类型和主键 | 返回当前托管实例 | 同一事务中两次 `find` 通过 `assertSame`，二级命中数保持 0 |
| 二级缓存中的实体区域 | 同一个 SessionFactory 下的实体类型和主键 | 新 Session 用缓存的实体状态建立自己的实例 | `getSecondLevelCacheHitCount()` 增加，预编译语句数保持不变 |
| 查询结果缓存 | 可缓存查询及其参数等条件 | 标量投影可以直接返回缓存的值 | `getQueryCacheHitCount()` 增加，`getQueryExecutionCount()` 保持不变 |

查询结果缓存也使用二级缓存基础设施。这里单列查询结果，是因为按主键读取商品与按查询取价格使用不同的缓存区域和统计。Hibernate 7.4 中，查询选择实体时，缓存内容还取决于查询缓存布局。本章选择标量投影 `Integer`，使「缓存的究竟是什么」只有一个答案。[Hibernate Cache API](https://docs.hibernate.org/orm/7.4/javadocs/org/hibernate/Cache.html) · [查询缓存布局](https://docs.hibernate.org/orm/7.4/userguide/html_single/#caching-query-cache-layout)

## 实验配置

在项目根目录运行 `mvn "-Dtest=CacheTest" test` 可执行全章。每个实验使用独立的 H2 数据库。本章在公共配置上启用 `hibernate.cache.use_second_level_cache` 和 `hibernate.cache.use_query_cache`，由 `hibernate-jcache` 的 `jcache` 区域工厂接入 Caffeine JCache。测试允许按需创建区域。映射指定商品所在的 `product-by-id` 区域，标量查询另用 `price-by-sku`。完整设置和断言见 [CacheTest.java](../src/test/java/study/hibernate/CacheTest.java)。[Hibernate 的 JCache 配置](https://docs.hibernate.org/orm/7.4/userguide/html_single/#caching-provider-jcache) · [Caffeine 的 JCache 实现](https://github.com/ben-manes/caffeine/wiki/JCache)

## 1. 在三个 Session 中读取相同主键，只执行两次 SELECT

实体标记为 `@Cacheable` 和 `@Cache(usage = READ_WRITE, region = "product-by-id")`。这里选 `READ_WRITE`，因为商品价格会通过 ORM 修改。该策略使用软锁协调缓存读写，数据库行上的并发修改仍由事务和本例中的 `@Version` 处理。[Hibernate 缓存并发策略](https://docs.hibernate.org/orm/7.4/javadocs/org/hibernate/annotations/CacheConcurrencyStrategy.html)

先插入商品，再驱逐 `PEN` 的缓存条目并调用 `stats.clear()`。前者建立冷缓存，后者把计数归零。下面是整个实验的**累计**计数。统计属于 SessionFactory；运行其他工作负载时要注意它们也会计入。[Hibernate Statistics API](https://docs.hibernate.org/orm/7.4/javadocs/org/hibernate/stat/Statistics.html)

| 操作 | 二级未命中 | 二级命中 | 预编译语句 |
| --- | ---: | ---: | ---: |
| Session A 第一次 `find(PEN)`，随后在 A 中再读一次 | 1 | 0 | 1 |
| Session B 读取 `PEN` | 1 | 1 | 1 |
| 显式驱逐 `PEN`，Session C 再读取 | 2 | 1 | 2 |

留意两处断言。A 中两次读取得到同一个 Java 引用，且首次读取向二级缓存写入一次。B 中的 Java 引用与 A 中的不同，但价格相同，查询数据库的次数也没有增加。打开 Session C 之前执行的是 `lab.factory().getCache().evictEntityData(Product.class, "PEN")`；按主键的二级缓存条目随之失效。[实体缓存](https://docs.hibernate.org/orm/7.4/userguide/html_single/#caching-entity) · [驱逐缓存条目](https://docs.hibernate.org/orm/7.4/userguide/html_single/#caching-management-evict)

```shell
mvn "-Dtest=CacheTest#sameSessionIdentityAndCrossSessionCacheHits" test
```

## 2. 按 SKU 报价，两次相同查询只执行一次

工厂启用查询缓存之后，具体查询还要调用 `setCacheable(true)`。本例读取单个整数，每次调用都在新 Session 中完成。

```java
session.createSelectionQuery(
        "select p.priceCents from CachedProduct p where p.sku = :sku", Integer.class)
    .setParameter("sku", sku)
    .setCacheable(true)
    .setCacheRegion("price-by-sku")
    .getSingleResult();
```

1. 连读两次 `PEN`，都得到 300。统计显示查询结果缓存未命中 1 次、命中 1 次，查询执行 1 次。
2. 把参数改为 `INK`，得到 500。未命中累计为 2，说明相同 HQL 的不同参数可以产生不同缓存结果。
3. 通过 Hibernate 把 `PEN` 从 300 改为 350 并提交。下一次查询得到 350，未命中累计为 3，查询执行累计为 3。再读一次依旧是 350，查询缓存命中累计为 2。按主键读取的商品也已经是 350。

Hibernate 根据查询所依赖表的更新时间戳判断缓存的结果是否仍可用。因此，频繁修改的表即使反复执行同一条查询，也可能很少命中。该机制的失效粒度涉及查询所依赖的表。[Hibernate 查询缓存及时间戳区域](https://docs.hibernate.org/orm/7.4/userguide/html_single/#caching-query-region)

```shell
mvn "-Dtest=CacheTest#managedUpdateInvalidatesCachedPriceQuery" test
```

## 3. 外部 JDBC 已把价格改为 375，API 为什么还返回 300？

仓储系统与后台任务可能共享同一张表。本例打开独立 JDBC 连接，直接更新 `cached_product`，同时将版本号加一。数据库确认更新了一行。此操作绕过 Hibernate，本工厂也就没有收到更新商品缓存和查询时间戳所需的信息。比较接下来每一步的两个读数。[Hibernate Cache API 对外部更新的说明](https://docs.hibernate.org/orm/7.4/javadocs/org/hibernate/Cache.html)

| JDBC 提交后的处理 | 新 Session 按主键查商品 | 新 Session 查询标量价格 |
| --- | ---: | ---: |
| 保留预热好的两个区域 | 300 | 300 |
| 仅执行 `evictEntityData(Product.class, "PEN")` | 375 | 300 |
| 再执行 `evictQueryRegion("price-by-sku")` | 商品已重读为 375 | 375 |

第一步揭示「换一个 Session」只能排除旧持久化上下文。第二步说明按 ID 驱逐实体不会同时驱逐一个单独缓存的标量查询。第三步在外部事务提交之后驱逐查询区域，下一次查询即可回数据库取新价格。如果生产系统还有其他写入方，要让失效通知覆盖相关工厂和区域，并决定业务能否接受通知到达前的旧值。[Hibernate 缓存管理](https://docs.hibernate.org/orm/7.4/userguide/html_single/#caching-management-evict)

```shell
mvn "-Dtest=CacheTest#directJdbcUpdateNeedsExplicitEviction" test
```

## 合上代码自测

1. 同一 Session 连续两次按主键读商品，为什么第二次可能没有 SQL，二级缓存命中计数也没有增加？对照实验 1 中 Session A 的两个断言。
2. 刚执行完两次 `PEN` 的价格查询，把参数改为 `INK` 后，哪个计数器会增加？先写出预期，再运行实验 2。
3. 后台 JDBC 调价后，商品详情已经更新，报价接口仍返回旧价格。只看这两个读数，你会检查哪个缓存区域？用实验 3 的中间一行验证判断。
