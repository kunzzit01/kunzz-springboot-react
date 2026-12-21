# 任务 2026-12-21-negative-stock-gaps

- 状态：已完成（待部署）
- 问题：
  1. 编辑进出货 / 手机新增可以填负数量（总库存 SUM 会算进去，库存校验却忽略负数）→ 批次变负或凭空多出库存
  2. 出货编号留空时库存校验把同价所有编号加总，总库存按「货品+编号+规格+单价」分行 → 空编号行出负数；
     出货规格与在库批次规格不一致 → 总库存拆成 +N / −N 两行
- 白名单（只允许改这些）：
  - backend/src/main/java/com/kunzz/inventory/service/StockService.java
  - backend/src/main/java/com/kunzz/inventory/service/MobileStockService.java
  - backend/src/main/java/com/kunzz/inventory/mapper/StockInoutMapper.java
  - backend/src/main/java/com/kunzz/inventory/mapper/MobileStockMapper.java
  - backend/src/main/resources/mapper/StockInoutMapper.xml
  - backend/src/main/resources/mapper/MobileStockMapper.xml
  - backend/src/test/java/com/kunzz/inventory/service/StockServiceStockCheckTest.java
  - backend/src/test/java/com/kunzz/inventory/service/MobileStockServiceStockCheckTest.java
  - inventory-system/frontend/src/pages/StockInout.tsx
  - CHANGELOG.md
  - docs/tasks/2026-12-21-negative-stock-gaps.md
- 明确不碰：backend/static/**、backend/target/**、其它页面
- 计划推送分支：claude/inventory-negative-stock-issue-2d6b74
