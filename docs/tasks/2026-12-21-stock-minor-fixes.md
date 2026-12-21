# 任务 2026-12-21-stock-minor-fixes

- 状态：已完成
- 问题（2026-12-21 库存检查遗留的次要项）：
  1. 货品种类改编号不级联旧流水 → 旧库存留在旧编号下出不了货。改为：该编号还有库存时不允许改编号
  2. 停用货品按编号合计判库存（+5 / −5 合计 0 也能停用）→ 改为逐批次（货品+编号+规格+单价）检查
  3. 进出货编辑改成 / 改离 SOT（盘点）时完全跳过库存校验
  4. 碗碟删除转卖记录只删一半，配对的 in/out 记录残留
- 白名单（只允许改这些）：
  - backend/src/main/java/com/kunzz/inventory/service/StockService.java
  - backend/src/main/java/com/kunzz/inventory/service/StockProductService.java
  - backend/src/main/java/com/kunzz/inventory/mapper/StockProductMapper.java
  - backend/src/main/resources/mapper/StockProductMapper.xml
  - backend/src/main/java/com/kunzz/inventory/service/DishwareService.java
  - backend/src/test/java/com/kunzz/inventory/service/StockServiceStockCheckTest.java
  - backend/src/test/java/com/kunzz/inventory/service/StockProductServiceCodeGuardTest.java（新建）
  - backend/src/test/java/com/kunzz/inventory/service/DishwareServiceTransferTest.java（新建）
  - CHANGELOG.md
  - docs/tasks/2026-12-21-stock-minor-fixes.md
- 明确不碰：前端、backend/static/**、碗碟破损/转卖自动扣数量（待业务决定）、补录早日期导出负数
- 计划推送分支：main
