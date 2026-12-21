# 任务 2026-12-21-product-code-unique

- 状态：已完成
- 问题：货品种类新增/改编号时不检查编号是否已被「另一个货品名」占用，线上已出现 DI 0103（3 个货品）、PI 0031（2 个货品）共用编号。
  规则（用户确认）：同编号 + 同名字 + 不同单价 = 正常；同编号 + 不同名字 = 不允许。
- 做法：新增、改编号时查 stock_data 里同编号的其它货品名，有就拒绝。只改名不查（改名会级联同名所有行，不会造成新的共用）。
  已有的 DI 0103 / PI 0031 不动（PI 0031 等 J1 库存出完再由用户改）。
- 白名单（只允许改这些）：
  - backend/src/main/java/com/kunzz/inventory/service/StockProductService.java
  - backend/src/main/java/com/kunzz/inventory/mapper/StockProductMapper.java
  - backend/src/main/resources/mapper/StockProductMapper.xml
  - backend/src/test/java/com/kunzz/inventory/service/StockProductServiceCodeGuardTest.java
  - CHANGELOG.md
  - docs/tasks/2026-12-21-product-code-unique.md
- 明确不碰：前端、backend/static/**、其它服务
- 计划推送分支：main
