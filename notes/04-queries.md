# 04 · 查询、分页与批量更新

工单列表要返回哪些列？分页单位是一张工单，还是一条工单标签？关闭一组工单后，当前事务读到什么？写查询前先回答这三个问题，再选择 API。

每个实验都重新建库并写入下表。优先级越大越靠前。整章可在项目根目录运行 `mvn "-Dtest=QueryTest" test`。给单个命令加上 `"-Dlab.sql=true"` 可以对照生成的 SQL。[完整测试和模型](../src/test/java/study/hibernate/QueryTest.java)

| 工单 ID | 团队 | 状态 | 优先级 | 标签 |
| --- | --- | --- | --- | --- |
| 10 | API | OPEN | 3 | auth、urgent |
| 20 | OPS | OPEN | 3 | 无 |
| 30 | API | OPEN | 2 | billing |
| 40 | API | DONE | 1 | 无 |

## 1. 用 JPQL 查实体，用参数传值

工单处理接口按团队和状态查询，后面还要修改工单，因此返回类型用 `Ticket.class`。JPQL 使用映射后的实体名 `Ticket` 和 Java 属性 `state`。Hibernate 实现了 JPQL，同时通过 HQL 提供额外语法。此处用标准 `EntityManager.createQuery()` 执行同一条 JPQL。[HQL 与 SQL](https://docs.hibernate.org/orm/7.4/querylanguage/html_single/#and-sqk) · [查询参数](https://docs.hibernate.org/orm/7.4/querylanguage/html_single/#parameters)

```java
var query = em.createQuery("""
        select t from Ticket t
        where t.team = :team and t.state = :state
        order by t.id
        """, Ticket.class);
var open = query.setParameter("team", "API")
        .setParameter("state", "OPEN").getResultList();
```

传入 `API` 与 `OPEN` 得到工单 `[10, 30]`，同一事务中 `em.contains(open.get(0))` 为真。把团队换成含单引号的 `O'Brien`，结果为空，查询仍然正常执行。命名参数承载的是值。如果接口支持切换排序字段，应用代码需把允许的排序选项映射到确定的查询表达式。

```shell
mvn "-Dtest=QueryTest#jpqlBindsParametersAndReturnsManagedEntities" test
```

## 2. 用聚合和 DTO 做队列报表

“至少积压两张未结工单的团队”要经过两次筛选。先用 `where` 留下未结工单，按团队分组，最后用 `having` 筛选组。投影只取团队和数量，接口返回 Java record `TeamLoad(String team, Long openCount)`。这里使用 Hibernate 的结果类推断，构造函数的参数顺序、类型必须与投影对应，`count` 的 Java 结果为 `Long`。标准 JPQL 对应的写法是显式 `select new 包名.类名(...)`。[HQL 结果实例化](https://docs.hibernate.org/orm/7.4/querylanguage/html_single/#select-new) · [分组与筛选](https://docs.hibernate.org/orm/7.4/querylanguage/html_single/#having) · [Jakarta Persistence 构造器表达式](https://jakarta.ee/specifications/persistence/3.2/jakarta-persistence-spec-3.2#a5500)

```sql
select t.team, count(t) from Ticket t
where t.state = :state
group by t.team having count(t) >= :minimum
order by t.team
```

绑定 `OPEN` 和 `2L` 后，只得到 `TeamLoad("API", 2L)`。把阈值改成 `1L` 再预测结果，OPS 的一张未结工单也会进入报表。返回值里的数量是查询当时的统计值。

```shell
mvn "-Dtest=QueryTest#hqlGroupsOpenTicketsIntoARecord" test
```

## 3. 用 Criteria 组合可选条件

搜索页允许团队和最低优先级分别留空。测试里的 `search()` 从 `Root<Ticket>` 出发，将调用方提供的条件加入 `List<Predicate>`，最后一次调用 `where(...)`。多次调用 `where()` 会覆盖前一次设置。本例约定 `null` 表示省略该条件，因此“未填团队”会保留所有团队的记录。结果只选 ID。示例通过字符串找属性，改名时需要同步更新这些路径。[Hibernate Typed Criteria](https://docs.hibernate.org/orm/7.4/userguide/html_single/#criteria-typedquery) · [Jakarta Persistence 条件组合](https://jakarta.ee/specifications/persistence/3.2/jakarta-persistence-spec-3.2#restricting-the-query-result)

| 团队条件 | 最低优先级 | 按 ID 排序的结果 |
| --- | --- | --- |
| 空 | 空 | `[10, 20, 30, 40]` |
| API | 空 | `[10, 30, 40]` |
| 空 | 3 | `[10, 20]` |
| API | 3 | `[10]` |

```shell
mvn "-Dtest=QueryTest#criteriaCombinesOnlySuppliedFilters" test
```

## 4. 用原生 SQL 对照真实表和列

已有 SQL 报表可以通过 `Session.createNativeQuery()` 执行。对照第 1 节，实体名 `Ticket` 对应表名 `support_ticket`，属性 `state` 对应列名 `ticket_state`。下面只取单列 ID，因此声明结果类型为 `Long.class`。这里的原生 SQL 命名参数由 Hibernate 支持。原生查询的函数、列名和返回类型需要在实际数据库上核对。[Hibernate 原生标量查询](https://docs.hibernate.org/orm/7.4/userguide/html_single/#sql-scalar-query)

```java
var ids = session.createNativeQuery("""
        select id from support_ticket where ticket_state = :state order by id
        """, Long.class).setParameter("state", "DONE").getResultList();
```

预期只有工单 `[40]`。在 SQL 日志中可直接看到 `support_ticket`。

```shell
mvn "-Dtest=QueryTest#nativeSqlReadsPhysicalColumns" test
```

## 5. 带集合的列表怎样做到每页两张工单

工单 10 有两条标签，对应两条联接结果。若直接截取两条联接行，第一页可能只有一张工单。示例的 `fetchPage()` 把工单 ID 用作分页单位，并在读取详情时保留无标签的工单。

1. 按 `priority desc, id asc` 查 ID，使用 `setFirstResult(offset)` 和 `setMaxResults(size)`。ID 在相同优先级内提供唯一顺序。第一页是 `[10, 20]`。
2. 对本页 ID 做 `left join fetch t.labels where t.id in :ids`。左联接保留无标签的工单 20，Hibernate 将同一工单的标签装入同一集合。第二条查询重复完整排序，因为 `in` 只约束成员资格。ID 页为空时直接返回空列表。
3. 断言第一页两张工单的集合均已初始化，10 的集合是 `{auth, urgent}`，20 的集合为空。第二页是 `[30, 40]`，第三页为空。

Hibernate 7.4 在支持子查询中使用 limit 和 offset 的数据库上改进了集合 fetch join 的分页。两步查询把父实体的分页边界写在代码中，也适合需要兼顾不同方言的应用。两次读取间若有并发修改，事务隔离级别会影响它们看到的数据，本实验使用固定数据。[HQL 排序与分页，含 7.4 方言说明](https://docs.hibernate.org/orm/7.4/querylanguage/html_single/#limit-offset) · [关联抓取](https://docs.hibernate.org/orm/7.4/querylanguage/html_single/#explicit-fetch-join)

```shell
mvn "-Dtest=QueryTest#pageIdsBeforeFetchingCollections" test
```

## 6. 请求之间插入一张工单，下一页从哪里开始

第一屏按优先级倒序、ID 升序返回 10 和 20。另一个事务插入优先级为 4 的工单 50，它排到了最前面。第二个请求继续用 `offset=2` 时得到 `[20, 30]`，上页的 20 再次出现。唯一排序能解决同优先级的先后问题，跨请求的数据仍然会变化。[HQL 排序](https://docs.hibernate.org/orm/7.4/querylanguage/html_single/#order-by)

游标分页记录上一屏最后一项的整组排序值，本例为 `(priority=3, id=20)`。下一页的谓词照着排序方向写。优先级较小意味着排在后面，同优先级时则轮到 ID 较大的记录。

```sql
where t.priority < :priority
   or (t.priority = :priority and t.id > :id)
order by t.priority desc, t.id asc
```

限制为两条，结果为 `[30, 40]`。这个谓词处理了示例中的队首插入。若已有记录的排序值跨过游标，分页读取仍可能重复或漏读。

```shell
mvn "-Dtest=QueryTest#keysetResumesAfterTheLastSortTuple" test
```

## 7. 批量更新后为何还能读到 OPEN

值班人员一次关闭 API 团队的所有未结工单。批量 HQL 直接修改数据库，当前持久化上下文中已有的对象仍保留旧状态。规范还规定批量更新绕过常规乐观锁检查。依赖逐条版本校验的写入路径，需要单独设计更新条件并检查受影响的行数。[Jakarta Persistence 批量更新和删除](https://jakarta.ee/specifications/persistence/3.2/jakarta-persistence-spec-3.2#a5636) · [HQL 更新语句](https://docs.hibernate.org/orm/7.4/querylanguage/html_single/#update)

| 同一事务内的操作 | 断言或原因 |
| --- | --- |
| `find` 工单 10，把优先级调到 4，调用 `flush()` | 先将当前工作单元的修改写入数据库 |
| `update Ticket t set t.state = :closed where t.team = :team and t.state = :open` | `executeUpdate()` 返回 2，命中 10 和 30 |
| 再次 `find` 工单 10 | 得到原先的 Java 实例，它的状态仍是 `OPEN` |
| `clear()` 后 `find` | 重新装载的工单为 `DONE`，优先级仍是 4 |

把清理上下文的时机放在待写改动完成同步之后。`clear()` 会分离整个上下文中的对象，调用方若只想重新读取其中一个托管实体，可对该对象使用 `refresh()`。

```shell
mvn "-Dtest=QueryTest#bulkUpdateRequiresReloadOfManagedState" test
```

[返回复习目录](../README.md)
