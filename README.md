# Hibernate ORM 系统复习笔记

这套笔记写给会 Java、SQL 和数据库事务的后端开发者。七章共 **33 个可独立运行的实验**。你可以从订单、库存、工单这些熟悉的场景出发，先预测 Hibernate 会发出几条 SQL、哪次写入会成功，再运行对应的 JUnit 测试核对答案。

示例固定使用 **Hibernate ORM 7.4.17.Final、Jakarta Persistence 3.2、Java 17、H2 2.4.240**。正文以 Hibernate 7.4 的指南与 Jakarta Persistence 规范为主，章节内的链接指向相关条目。SQL 条数、批执行次数和锁超时结果来自这套项目的具体配置。[Hibernate 7.4 发布说明](https://hibernate.org/orm/releases/7.4/) · [官方文档入口](https://hibernate.org/orm/documentation/) · [Jakarta Persistence 3.2](https://jakarta.ee/specifications/persistence/3.2/)

## 先跑一个能看出差别的例子

准备 JDK 17 和 Maven 3.9，克隆仓库后在项目根目录运行测试。已有源码时可以直接执行下面的 Maven 命令。首次运行需要联网下载依赖。每个实验使用独立的 H2 内存库，无需安装数据库、启动 Spring 或准备测试数据。

```shell
git clone https://github.com/BuiltByChance/hibernate-orm-notes.git
cd hibernate-orm-notes
mvn "-Dtest=PerformanceTest#lazyTraversalProducesNPlusOne" "-Dlab.sql=true" test
```

先找到查询四张订单的那条 `select`，再向下看，访问四个明细集合又触发四次查询，连空订单也占一次。把测试名换成 `PerformanceTest#leftFetchJoinKeepsTheEmptyOrder`，同样四张订单、同样的明细数，只需一次查询。命令里的双引号可以直接保留，适用于 PowerShell 和常见 Unix shell。[对照实验与计数方法](notes/05-performance.md)

运行全部实验：

```shell
mvn clean test
```

预期汇总为 `Tests run: 33, Failures: 0, Errors: 0, Skipped: 0`。输出中的 H2 锁等待超时来自第 06 章刻意制造的竞争，测试会检查异常以及锁释放后的结果。只复习一章时可用 `mvn "-Dtest=MappingTest" test`；每个小节都给出精确到方法的命令。

## 按章节复习

| 章节 | 跑完后能解释的问题 | 实验 |
| --- | --- | ---: |
| [01 · 启动、工厂与 Session](notes/01-bootstrap.md) | 两个请求按同一主键读库存，为什么得到不同 Java 实例？JPA 和 Hibernate 的入口怎样对应？ | 2 |
| [02 · 实体、值与关联映射](notes/02-mapping.md) | 谁写外键？解除关联会删除哪一行？共享主键、复合键、单表继承怎样落到表结构？ | 7 |
| [03 · 生命周期与刷新](notes/03-lifecycle.md) | 修改托管对象为什么能更新数据库？`clear` 和 `merge` 会留下哪份状态？ | 4 |
| [04 · 查询、投影与分页](notes/04-queries.md) | 怎样用 JPQL/HQL、Criteria 或原生 SQL 得到所需结果？跨页插入和批量更新会改变什么？ | 7 |
| [05 · 抓取与批量写入](notes/05-performance.md) | 怎样定位 N+1？同一批数据何时产生 5、1、2 条查询？如何证明 JDBC 真正组了批？ | 6 |
| [06 · 事务、隔离与锁](notes/06-transactions.md) | flush 后还能回滚吗？两人扣同一件库存，冲突发生在读、写还是提交时？ | 4 |
| [07 · 一级、二级与查询缓存](notes/07-cache.md) | 新 Session 为何仍读到旧价格？按 ID 驱逐缓存后，标量报价为什么还要单独失效？ | 3 |

第一次通读可按表中顺序。针对线上问题复习时，可以从症状直接进入：

- **查询行数对，接口却很慢**　先做第 05 章的三种抓取对照，再用第 04 章的两步分页检验列表边界。
- **更新已提交，页面仍显示旧值**　先用第 03 章排除旧的托管对象，再用第 06 章区分隔离级别与持久化上下文，最后对照第 07 章的外部 JDBC 调价实验。
- **单请求扣减正确，并发时丢库存**　从第 06 章的两个写者入手，看清 `@Version` 所保护的更新路径，再对照第 04 章里绕过逐实体脏检查的批量 DML。

## 从断言回到文档

每节先看数据和操作顺序，再找一个能区分两种解释的断言。例如，只有检查新事务中的库存，才能证明此前执行的 `update` 最终回滚；只有记录 `jdbcExecuteBatchEnd()`，才能从本例观察 Hibernate 执行了几次 JDBC 批操作。公共实验类负责建库和事务，测试代码保留了映射、查询及断言，便于修改参数重跑。[公共实验类](src/test/java/study/hibernate/Lab.java) · [测试源码目录](src/test/java/study/hibernate) · [固定依赖版本](pom.xml)

查概念与常用写法先读 [Hibernate Short Guide](https://docs.hibernate.org/orm/7.4/introduction/html_single/)。查映射选项、抓取和缓存转到 [Hibernate User Guide](https://docs.hibernate.org/orm/7.4/userguide/html_single/)。HQL 语法和方言相关的查询能力见 [HQL Guide](https://docs.hibernate.org/orm/7.4/querylanguage/html_single/)。需要判断一个行为能否跨 JPA 实现依赖时，回到 [Jakarta Persistence 3.2 规范正文](https://jakarta.ee/specifications/persistence/3.2/jakarta-persistence-spec-3.2)。
