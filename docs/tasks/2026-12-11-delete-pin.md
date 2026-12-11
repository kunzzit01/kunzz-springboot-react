# 任务 2026-12-11-delete-pin

- 状态：已完成（待合并 main + 部署；需先执行 add_stock_delete_pin_20261211.sql）
- 开始时间：2026-12-11
- 分支：claude/inventory-delete-pin-verification-a46f52（worktree）
- 白名单（只允许改这些）：
  - add_stock_delete_pin_20261211.sql（新增）
  - backend/src/main/java/com/kunzz/inventory/service/StockDeletePinService.java（新增）
  - backend/src/main/java/com/kunzz/inventory/controller/StockController.java
  - backend/src/main/java/com/kunzz/inventory/controller/StaffController.java
  - backend/src/main/java/com/kunzz/inventory/service/StaffService.java
  - inventory-system/frontend/src/api/index.ts
  - inventory-system/frontend/src/pages/Staff.tsx
  - inventory-system/frontend/src/pages/StockInout.tsx
  - inventory-system/frontend/src/components/DeletePinDialog.tsx（新增）
  - inventory-system/frontend/src/components/DeletePinSettings.tsx（新增）
  - docs/tasks/README.md（只在末尾追加一行）
  - docs/tasks/2026-12-11-delete-pin.md
- 明确不碰：backend/static/**（构建产物）、CHANGELOG.md、手机版删除
- 计划推送分支：本 worktree 分支，合并回 main 由用户决定

## 需求

进出货删除要输入 4 位共用 PIN。

- 权限设定 → 库存 → 新增「删除人」勾选（views 里的 `delete`）。没勾的人看不到删除按钮，后端也拒绝。
- 每人单独计错误次数：连续输错 3 次 → 后端自动取消此人的「删除人」勾选，需能进人事管理页面的人重新勾回。
- PIN 由能进人事管理页面（侧边栏 hr 组；special 与从未配置过侧边栏权限的账号同样放行，与 PagePermissionInterceptor 一致）的人
  在人事管理页面设置/修改；需输入自己的登录密码确认。PIN 只存 BCrypt 摘要。
- 未设置 PIN 前所有人都不能删除进出货。

## 实现要点

- 后端 `StockDeletePinService`：PIN 存 `system_settings`（BCrypt）；输错次数存 `stock_delete_pin_fails`；
  验证通过发 3 分钟内存令牌，`DELETE /api/stock/inout/{id}` 需请求头 `X-Delete-Token`，删除人改取登录态。
  撤销删除（restore）需「删除人」权限，不用再输 PIN。
- 接口：`GET/PUT /api/staff/delete-pin`（状态 / 设置，PUT 另受 hr 页面权限拦截）、`POST /api/stock/inout/delete-pin/verify`。
- `/auth/me/stock-perms` 新增 `canDelete`。「删除人」不随「全选」勾上，必须单独勾。
- 前端：权限设定加「删除人 (Deleter)」；人事管理页顶部 PIN 提示条 + 设置/修改弹窗；
  进出货单行删除 / 批量删除（含 Ctrl+D）改为 PIN 弹窗，没勾删除人隐藏删除按钮。

## 验证

- 后端：javac 全量编译通过（本机无 mvn，用 ~/.m2 依赖直接编译）。
- 前端：`tsc --noEmit -p tsconfig.app.json` 通过。
- 未连库实测（本机无数据库）；上线前需执行 SQL，再手工走一遍流程（输对删除 / 连错 3 次被取消 / 人事部勾回）。

## 补充：手机删除接口（第二个提交）

- 手机页面本来没有删除按钮，但 `DELETE /api/stock/mobile/records/{id}` 仍开着，只校验分店，且是硬删、无撤销。
- 已加同一道门：须勾「删除人」+ 请求头 `X-Delete-Token`（PIN 验证令牌）。白名单追加：
  - backend/src/main/java/com/kunzz/inventory/controller/MobileStockController.java
  - inventory-system/frontend/src/api/mobile.ts（`deleteMobileRecord` 增加令牌参数，目前无调用方）

## 定稿变更：锁定开关（取代「删除人」门槛）

用户定稿「懂密码的人才可以正式删除」：
- 删除按钮人人可见，输对 PIN 就能删；不再看「删除人」勾选（旧数据里的 `delete` 值已无作用）。
- 连续输错 3 次 = 锁定（`stock_delete_pin_fails.fail_count ≥ 3`，不再改权限 JSON），无需新 SQL。
- 权限设定「进出货」下显示「🔒 删除已锁定」：取消勾选即解锁、勾上即锁定，立即生效（`GET/PUT /api/staff/{id}/delete-lock`）。
- 共用 PIN 的设置入口在同一处；修改 PIN 会清空所有计数（全部解锁）。
