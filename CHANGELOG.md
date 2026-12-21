# 📋 工作日志（CHANGELOG）

> 按日期倒序；只记录重要功能与对齐改动，细节样式微调不在此列。
> （原 CHANGELOG_2026-08-24/25/26/27.md 已合并至此，2026-08-28 整理）

---
## 🗓️ 2026-12-21

### [2026-12-21-product-code-unique] 货品种类：编号不能被不同货品名共用

- **规则（用户确认）**：同编号 + 同货品名 + 不同单价 = 正常，可多行；同编号 + 不同货品名 = 不允许。
- **问题**：新增 / 改编号时从不检查，线上已出现 DI 0103（KIZAMI NORI / KNORR PRONTO TOMATO 2KG / WHITE GOMA）、
  PI 0031（HIKARI SHIRO MISO P / UNAGI MAKI BOX）共用编号 → 进出货选编号时带出第一个货品（可能带错），停用按编号会牵连。
- **改动**：`StockProductService.create` 和 `update`（仅编号真的变了时）查 `stock_data` 同编号的其它货品名，
  有就拒绝并列出占用的货品。名字比较解码 `&amp;`、折叠空白、忽略大小写；同时改名 + 改编号时旧名的行不算别人。
  只改名不查（改名级联同名所有行，不会造成新的共用）；编号没变的全量保存不查，已共用的老数据照常能改单价/备注。
  新增 `StockProductMapper.namesByCode`。
- **已有数据不动**：DI 0103 的 KNORR / WHITE GOMA 无库存，可在页面直接换编号；PI 0031 等 J1 的 UNAGI 库存出完再改。
- **验证**：javac 编译全部后端源码，5 个测试类 66 个用例全过（新增 6 个）；MyBatis 渲染新 SQL 核对。

### [2026-12-21-stock-minor-fixes] 库存检查遗留的 4 个次要问题

- **改货品编号**：进出货流水按编号对货品，改名会级联、改编号不会 → 旧库存留在旧编号下出不了货。
  现在「货品种类」改编号前查四个系统（中央/J1/J2/J3）里**这个货品名 + 旧编号**还有没有不为 0 的批次，有就拒绝并列出批次；
  只改大小写/空格不算改。新增 `StockProductMapper.nonZeroBatchesByCode`。
- **停用货品**：以前按编号合计净库存（一批 +5、一批 -5 合计 0 也能停用），改为逐批次（货品+规格+显示价），与总库存分行一致。
- **SOT（盘点）**：进出货编辑以前只要新旧任一是 SOT 就整个跳过库存校验 → 「进货改成 SOT」「SOT 改成出货」都不受控。
  现在 SOT 那一侧按「对库存无影响」继续校验，两边都是 SOT 才跳过。
- **碗碟转卖删除**：转卖是成对记录（out + 自动生成的 in），删除以前只删一半；现在配对记录一起删。
- **未改**：碗碟破损/转卖不自动扣数量（待业务决定）；补录早日期导出负数；旧接口 `PUT /stock/records/{id}`
  （前端未使用）改编号同样不级联，未加限制。
- **验证**：javac 编译全部后端源码，库存/货品/碗碟相关 5 个测试类 60 个用例全过（新增 11 个）；MyBatis 渲染新 SQL 核对。

### [2026-12-21-negative-stock-gaps] 堵住剩下的两条倒扣路径：负数数量、空编号/规格口径不一致

- **问题 1：编辑可以填负数**。新增行前端拦负数，编辑行没拦，后端也不拦。库存校验只算 >0 的进/出，
  总库存却是 `SUM(in) - SUM(out)` 原样相加 → 进货改 -5 校验放行、总库存少 5（可变负）；出货改 -5 凭空多 5。
  手机新增「进 -5 + 出 3」同样能存进去。
  **修法**：`StockService.createInout/updateInout`、`MobileStockService.create/update` 统一拒绝负数量；
  前端进出货页编辑保存也加同样提示。
- **问题 2：库存校验和总库存分行口径不一致**（总库存按 产品+编号+规格+单价 分行）。
  - 出货**编号留空**：校验以前把同价所有编号加总放行 → 空编号那行出成负数，真正那批货还显示满的。
    **修法**：`availableStockCentral/Branch` 与手机 `availableAtPrice/hifoTiers/tiersWithSpec/resolveInboundSpecForPrice`
    编号为空时只算「没有编号」的库存；库存不足提示里加「请选择货品编号」。`checkStockOnEdit` 同口径。
  - 出货**规格**和进货规格不一样（如货品种类后来改了规格）→ 总库存拆成 +N / −N 两行。
    **修法**：新增 `StockInoutMapper.batchSpecs`；出货时规格对上 → 不动；这批货只有一种规格 → 自动改成它；
    多种规格都对不上 → 拒绝并列出可选规格。编辑只在换批次/改规格/由进货改出货时才对齐（原样保存的老记录不动）。
- **验证**：本机无 Maven，用 `.m2` 依赖 + javac 编译全部后端源码，跑 `StockServiceStockCheckTest` /
  `MobileStockServiceStockCheckTest` / `StockBatchLockTest` 共 49 个用例全过（新增 11 个）；
  用 MyBatis 解析改过的两个 mapper XML 并渲染动态 SQL 核对。前端未跑 tsc（worktree 无 node_modules）。
- **注意**：已经是负数的历史批次不会自动修正，需按批次人工处理。

## 🗓️ 2026-12-11

### [2026-12-11-dishware-edit-qty] 碗碟「编辑碗碟信息」改库存数量后，表格数量不变

- **现象**：编辑 AG009 把 J1 从 13 改成 12 → 保存提示成功，但表格仍显示 J1 13、总计 24。
- **根因**：`2026-09-30-dishware-stock-by-restaurant` 把列表改为读 `dishware_stock_by_restaurant`，
  但 `DishwareService.updateStock` 仍只写旧聚合表 `dishware_stock` → 读写两张表，改了等于没改
  （新增碗碟填的数量也一样不显示）。
- **修法**：`DishwareStockMapper.upsertStockByRestaurant`（`ON DUPLICATE KEY UPDATE`，依赖唯一键
  `dishware_id + restaurant_id`）；`updateStock` 用与 `listStocks` 同一套「启用店面前 5 个」桶映射写回 by_restaurant，
  `dishware_stock` 照旧同步写。桶映射抽成 `bucketLocations()` 读写共用。
- **未实测**：本机无 Maven、`.m2` 依赖不全，未能编译/启动；需在 VPS `mvn package` 后验证。

## 🗓️ 2026-11-18

### [2026-11-18-add-staff-layout] 「添加新职员」页改整页滚动 + 吸顶标题栏/保存栏

- **问题**：`/staff/add` 在 1440×900 下权限区内容被裁（可视 384px 装 516px）、左卡自带滚动条
  （727px 装 774px）、底部保存栏压住最后一行字段。
- **根因**（三层固定高度叠加，少任何一层都不会被裁）：
  1. `AddEmployee.tsx` 里 `<div className="container" style={{height:'100vh'}}>` —— 内联把整页锁在视口高；
  2. `add.css` 的 `.add-root { overflow: hidden auto }` —— 它自己成了滚动容器，`position:sticky` 的标题栏会跟着内部滚动一起消失；
  3. `Staff.tsx` 的 `PermTree` 内联 `.perm-layout-container { height: 420 }` —— 权限树被压缩。
- **改法**：改整页滚动（`height:auto` + `min-height:100vh`，`.add-root` overflow 改 `visible`），
  标题栏 `sticky top:0`、保存栏 `sticky bottom:0`（sticky 不占流空间，靠滚动区 40px 底部留白兜住）；
  配色走「轻量现代」——橙色从整条色块降为左侧 4px 竖条，权限一级项未选白底灰字 / 已选浅橙底橙字
  （`:has(input:checked)`，只作用于 `.add-root`，员工列表页的权限弹窗不受影响）。
- **钩子提醒**：真正的配色源是 `form-ui.css`（比 `add.css` **后加载**且用同特异性 + `!important` 写死橙色渐变），
  在 `add.css` 里覆盖无效；且它只被 `AddEmployee` 引用，属本页专属。
- **响应式**：<1200px 单列 + 权限树/详情上下排；<768px 保存/取消全宽堆叠。
- **验证**：1440 / 1024 / 390 三档实测 `scrollHeight == clientHeight`（无裁切）、滚动后 `headerTop=0`、
  保存栏不压内容、零 JS 报错；`tsc -b && vite build` 通过。提交 `775c7e2`。
- ⚠️ **`backend/static/` 未重建**（按仓库规则由发布任务统一构建），线上暂未生效。
- **记录**：`docs/tasks/2026-11-18-add-staff-layout.md`。

### [2026-11-18-deps-resync] 本地 node_modules 与 package-lock.json 不同步（vite 5 → 7）

- **发现**：补装 `heic2any` 时 `npm install` 报 `changed 26 packages`，其中 vite 从 **5.4.21 变成 7.3.7**。
  这不是升级依赖，而是本地 `node_modules` 早已偏离 lock：
  `package.json` 声明 `vite: ^7.3.7`、`package-lock.json` 锁 `7.3.7`，而本地实际装的是 `5.4.21`。
- **含义**：这台机器此前的 `npm run dev` / `npm run build` 一直在跑**过期的 vite 5**，
  与其它机器/CI（按 lock 用 7）的构建产物可能不一致。
- **处置**：`npm install` 把 node_modules 同步回 lock 声明，
  **`package.json` 与 `package-lock.json` 一个字节未改**（改前改后 md5 一致已校验）。
- **另一处**：本机 `node_modules/heic2any` 缺失（`package.json` / lock 都已声明 0.0.4），
  导致 vite 的 `import-analysis` 直接报错、dev server 起不来（表现为整页红色 overlay）。
  补齐后 `AddEmployee.tsx` / `imagePrep.ts` / `main.tsx` 均 200，构建产出独立 chunk
  `heic2any-*.js`（动态 `import()`，只在使用者选 HEIC 图片时才加载）。
- **排障建议**：`npm run dev` 起不来时先 `npm ls vite` 看**实际**版本，不要只信 `package.json`。

### [2026-11-18-add-staff-layout] ⚠️ 已整套回退（站长要求）

- **处置**：本节上面两条（布局重构 + 产物同步）已于同日按站长要求**全部撑销**，
  用 `git revert` 生成反向提交（不改写历史），没有 reset / 强推。
- **恢复范围**：`backend/static/` 产物回到旧 hash（`index-D4PmrMB7.js` / `index-Dq1SnKYK.css`），
  `add.css` / `form-ui.css` / `perm-tree.css` / `AddEmployee.tsx` 与 `c5d0711` 逐字节一致（已验证）；
  `/staff/add` 回到原始的橙色实心标题栏 + `height:100vh` 布局（**含原有的裁切问题**）。
- **保留未回退**：本地 `node_modules` 的 heic2any 补齐与 vite 版本对齐（不在版本控制内，且属环境修正）；
  上方 `[2026-11-18-deps-resync]` 的结论仍然有效。
- **注意**：上面两条记录仅作历史留档，**不再反映当前代码**。

---
## 🗓️ 2026-11-03

### [2026-11-03-kilo-whole-code] 手机版 Kilo「整批出完」（Packet 不受影响）

- **需求**：Kilo 类货品常常整批出，手机上却要先手算「剩余量」；测试人员希望能点编号直接整批出。
- **边界**：只有 `specification = Kilo` 显示入口；**Packet 一律隐藏**（34 pkt 出 2 pkt 仍输入剩余 32），避免误点。
- **实现**：
  - 新接口 `/api/stock/remark-code-price-options`：返回编号的**价格层明细**（同一编号可能横跨多个价格）；
  - 手机端点「整批出完」→ 按编号自己的价格层拆行 + 二次确认 → 一次提交；
  - 后端 `batch_save` 增加防超卖：同一编号整批出货合计 ≤ 该编号剩余量（防两台手机同时点）。
- **不受影响**：桌面进出货、部分出货流程、`remark-code-options`、数据库结构（本次无 DDL）、货品备注同步。
- **验证**：`javac` 通过、`tsc -b` 通过、`npm run build` 通过（产物 `index-BUVGGTT4.js`）。

### [2026-11-03-mobile-remark-sync] 上线验证（live 已确认）

- **线上状态**：后端 jar（11-04 10:14）重打并 `active`，含手机出货编号校验；`/var/www/admin` 已发新包
  `index-R2KEts5m.js`；j1/j2/j3 三张手机表已加 `remark_number` / `product_remark_checked`。
- **端到端证据**：手机真实出货 `j3stockedit_data id=22119`（2026-11-04，A5 AWAGYU 0.110，`AA-001`，checked=1，
  receiver=Mobile）→ 桌面「货品备注」同步扣减；测试人员确认无问题。
- **数据一致性复查**：J3「备注净额 > 实际库存」的货品 = **0**，差额 **0.000**（历史补标后全库对齐）。
- **本次三处改动汇总**：① 进货勾选校验（`5bb0a77`）② 业务错误双通知修复（`cb79148`）
  ③ 手机备注编号同步（`140cb3e`）+ 历史补标（`docs/sql/2026-11-03-remark-backfill.sql`，可回滚）。

### [2026-11-03-inout-remark-required] J3 货品备注历史补标（数据修复，已执行）

- **问题**：6 个 J3 货品的「货品备注」数量虚高（SALMON 154.85 / 实际 21.52、KAWAHAGI P 的 KP-001 20 包 / 实际 0 等），
  根因是 2026-03 起手机出货从不写备注编号。
- **处理**：给历史出货行补 `remark_number` + `product_remark_checked=1`（UPDATE 42 行），
  数量不足整行的拆成两行（INSERT 3 行，`out_quantity` 拆分后相加不变）——**库存总量一分没动**。
- **结果**：逐编号净额与真实库存对齐；KAWAHAGI P 在库编号清零（进货不再被要求勾选）；
  SALMON 只剩 `SA-242 21.52`、HIKARI 只剩 `HS-001 34`、HEAD 只剩 `SH-554/557`、BELLY 只剩 `SB-473`、A5 只剩 `AA-001/002`。
- **可回滚**：`docs/sql/2026-11-03-remark-backfill-rollback.sql`；备份 `/opt/inventory/backup/j3stockedit_data_20261103_before_remarkfix.sql`。
- **记录**：`docs/DATA_FIX_2026-11-03-remark-backfill.md`。

### [2026-11-03-mobile-remark-sync] 手机出货接入「货品备注」编号

- **根因**：手机出货走 `/api/stock/mobile/batch-save`，`MobileStockService` 里没有 remark 字段、
  手机台账表 `jXstockeditmobile_data` 也没有这两列 → 手机出的货从来不进「货品备注」，
  J3 六个货品备注虚高（SALMON +133.33、KAWAHAGI P 的 KP-001 20 包等）就是 2026-03-21 起手机出货造成的。
- **改法**：手机台账加 `remark_number` / `product_remark_checked` 两列；批量出货接口带编号并校验
  （货品有编号在库 → 必须选一个在库编号）；手机台账 + 桌面镜像同时写入，HIFO 拆多行时每行同一编号。
- **手机 UI**：编辑某行时先拉该货品在库编号，有就显示「备注编号」下拉（只剩一个自动选中），
  未选或还在加载 → 不允许保存，提示先选编号。
- **部署顺序**：先跑 `add_remark_mobile_20261103.sql` → 再重打后端 → 再发前端（否则手机保存会 500）。
- **验证**：`javac` 通过、`tsc -b` 通过、`npm run build` 通过（产物 `index-R2KEts5m.js`）。
- **遗留**：历史 532 条手机出货仍无编号，需要单独做数据修复（见任务文件）。

### [2026-11-03-toast-dedupe] 修掉「同一个错误弹两条通知」

- **现象**：live 站点进出货保存被拦时，屏幕顶部同时出现两条同样文案（`货品 [SALMON] …备注编号在库…`）。
- **根因（全站旧问题，不是新校验重复触发）**：`api/http.ts` 响应拦截器对业务错误（`code!==0`）弹
  antd `message.error`，页面 `catch` 又用自研 `showMsg` 弹同一条；两者都在顶部中间，看起来像两条。
  出货备注校验、库存不足等**所有**业务错误都会这样。
- **改法**：① 拦截器改用自研 `showToast`（页面没 catch 时仍保留兜底提示）；② `showToast` 增加去重 ——
  同类型 + 同文案的 toast 还在屏幕上时直接复用，不再叠一条。
- **影响**：全站业务错误只弹一条，提示样式/位置统一（顶部中间、带进度条）。
- **验证**：`npm run build` 通过；产物 `dist/assets/index-DNoM_aSd.js`。

### [2026-11-03-inout-remark-required] 进出货：进货必须核对「货品备注」

- **规则①**：某货品在「货品备注」里还有备注编号在库（净库存 > 0）时，进出货页面新增**进货**行若没勾
  「货品备注」→ 拒绝保存，弹出通知提示去勾选，并把该行「货品备注」单元格标红框（勾上后自动消失）；
  勾上后由后端自动生成备注编号（`needGenerateCode`），与该货品已有编号区分开。
- **规则②**：该货品的备注编号全部出完（在库编号 = 0）后，进货不勾选也能直接保存（不再强制）。
- **实现**：前端 `StockInout.tsx` 保存前整批预检（同一货品只查一次 `/stock/remark-codes`，与后端
  `countInStockRemarkNumber` 同口径：按 `remark_number` 分组、净库存 > 0）；后端
  `StockService.createInout` 兜底再校验一次，绕过页面直接调接口同样拦住。
- **不受影响**：出货的「有编号在库必须填编号且编号必须在库」校验保持原样；编辑历史记录不追溯。
- **验证**：`tsc -b` 通过、`javac` 单文件编译 `StockService.java` 通过（本机无 MySQL，未做联调）。

---
## 🗓️ 2026-10-30

### [2026-10-30-joinus-perf] 官网：足迹大图居中/清晰、翻页跟手、发展历史版式、资源瘦身

> 承接 `2026-10-29-joinus-perf`，当天在**真机笔记本**上反馈的 4 个问题，逐个修完并上线。

**① 点照片只看到✕、或照片发虚**
- 根因：旧实现用 `rect.width × 8` 做 **width/height 动画** → 浏览器先按小尺寸光栅化再拉伸（发虚）；
  rect 取到 0 时盒子就是 0×0（只剩关闭键）；英文版 `components/en/join/JoinComphoto.jsx` 是**另一份拷贝**，没同步。
- 改法：尺寸交给 CSS（`max-width:min(92vw,1600px)`、`max-height:82vh`），只做淡入；中英两版同步；
  卡片用 240px 缩略图，**弹窗用原图（`dataset.full`）**，清晰度不降。
- 实测：10 张照片逐张验证，弹窗盒子中心与视口中心 **偏移 0/0**；原图 2560×1707。

**② 大图没避开顶部导航栏**
- 改法：遮罩改 flex 居中，顶部让出 `--kz-header-h`（80/50/56px 三档，与 header.css 对齐），上下留白对称。
- 实测：1560×790 → 图 1041×694、top 88（导航 80）、偏移 **0/0**；1280×718 → 图 978×652、top 58（导航 50）、偏移 0/0。

**③ 笔记本滑动「卡」（FPS 实测 75 / 100，并非掉帧）**
- 根因：防“一下跳两屏”的节流太狠 —— `thresholdTime 650ms` + `speed 650ms` ≈ **1.3s 才响应下一次**。
- 改法：`thresholdTime 250ms`、`thresholdDelta 28`、`speed 450ms`；实测间隔 80/300ms 只走 1 屏（防连跳），
  550ms 以上正常连翻（跟手），响应从 1.3s 降到 ~0.55s。
- 照片漂浮：进屏**立即开始**（60ms）、滑动中暂停、**已对齐则无视残余滚动事件**、离屏/后台不跑、
  `prefers-reduced-motion` 时不跑、限 ~30fps。

**④ 发展历史（About）版式**
- 月份竖线与圆点**圆心精确对齐**：改成「每个 month-item 自己画一段线」，偏差 **0.00px**（原来固定 px 猜位置，差 4px）；
- 非当前卡片缺少 `hidden` 类 → 所有卡片以 opacity:1 叠在一起露出白边（“背后很多 layer”），已修（可见卡片数 = 1）；
- Mission / Vision 两卡：改用父级 `.visible` 统一触发 + 同一延迟，**等翻页结束后左右同时同速进场**（每帧透明度一致）。

**⑤ 资源**
- 首页视频 19.4MB → **11.2MB**（仍 1080p30，SSIM 0.984）；hero 图 926/751KB → **283/265KB**；
  `背景4.webp` 906KB → **9.3KB**；路由懒加载首包 460 → **327KB**；缩略图接口 `?w=240`（406KB → 8KB）。

**回滚**：`/var/www/website.bak.20261030_*`、`/opt/inventory/backup-media-20261030_0919/`、git 历史。


### [2026-10-29-joinus-perf] 官网 joinus 滚动卡顿：照片动画改写 transform + 去掉整屏动画

- **现象**：`/home/joinus` 下划卡顿。审核发现四个叠加原因：
  1. `useComphotoBounce.js` 每帧对 10 张照片写 `left`/`top`（触发布局），CSS 又有 `transition: all .3s`（每帧重开过渡）；
  2. 这个 rAF 循环**从不暂停**（滑出视口/标签页隐藏也跑）；
  3. `.comphoto-section`（100vh）叠了 3 层逐帧动画：渐变 `background-position` + 光晕脉冲 + 粒子浮动 → 每帧整屏重绘；
  4. `.company-job-container`（背景已 97% 不透明）与 `.job-section`（背景图不透明）仍加了 `backdrop-filter` → 看不见但很贵。
- **改法**：照片定位改 `transform: translate3d()`（+`will-change`），去掉 `transition: all`；
  用 `IntersectionObserver` + `document.hidden` 门控；删掉三层整屏动画与上述两处 `backdrop-filter`。
- **A/B 实测**（headless Chrome + CDP `Performance.getMetrics`，10 元素 × 3 秒）：
  布局次数 181 → **0**；样式重算耗时 68.6ms → **10.9ms**；主线程总耗时 171ms → **48.2ms**。
- **P2（2026-10-29 第二轮，已完成）**：
  - **路由懒加载**（`App.jsx`，首页保持同步加载）：首包 **460 → 327 KB**（gzip 135 → 103 KB），
    joinus / about / tokyo / 英文站各自成 chunk（joinus 21 KB，访问时才下载）；
  - **照片缩略图**：后端新增 `/api/comphotos-files/{name}?w=240`（ImageIO 缩放 + `data/cache/thumbs/` 落盘缓存，
    解不了 HEIC/WebP 时回退原图），官网按 `&w=240` 请求。实测 **406 KB → 8 KB（240×160）**；
  - **`public/images/背景4.webp` 906 KB → 9.3 KB**（ffmpeg libwebp q82，肉眼一致；首页/About 全屏背景）；
  - hero 图与福利图标加 `decoding=async` / `fetchPriority=high` / `loading=lazy`。
- **上线注意**：`/api/` 由 nginx 反代到 Spring Boot（8082），所以**缩略图要生效必须发一次后端**；
  只发前端也安全（旧后端忽略 `w`，返回原图）。发后端会同时带上「设备令牌」那套代码，
  需先跑 `add_new_tables_user_devices.sql`（幂等）。
- 详见 `docs/tasks/2026-10-29-joinus-perf.md`。

### [2026-10-29-brand-icons] 成本仪表盘：三个外卖卡片换品牌图标 + 卡片图标风格统一

- **问题**：GrabFood / foodpanda / ShopeeFood 三张成本卡片原来都是通用图标
  （`fa-shuttle-van` / `fa-shopping-bag` / `fa-shopping-bag`），看不出是哪家；
  而且卡片图标字号用的是 `clamp(20px, 1.5vw, 28px)`，不同屏幕宽度下大小会飘。
- **图标来源**：Simple Icons（simpleicons.org，图标数据 CC0，商标归各公司）：`grab` / `foodpanda` / `shopee`。
  ShopeeFood 无独立条目，用母品牌 Shopee（购物袋 + S，即其图标主体）。
- **做法**：新增 `components/BrandIcons.tsx`（`fill=currentColor` + `viewBox 0 0 24 24`），
  **颜色与其它图标完全一致**（继承卡片图标的 `dynamic-color` → `#000`，不用品牌色，用户 2026-10-29 明确要求）：
  Grab 文字标尺寸小时会糊 → 该卡 44，panda 30、Shopee 27（光学微调）。
- **统一风格**：`cost.css` 把图标槽固定 `50×50`、业务图标固定 `24px` / `#111827`，
  业务图标（FA solid）与品牌图标（SVG）共用同一槽位，视觉重量对齐。
- **验证**：`tsc -b`、`npm run build` 通过；用真实 `cost.css` + FontAwesome 本地包搭无头渲染，
  一次看过 10 张卡片：品牌图标与业务图标同为纯黑 solid，视觉重量对齐。
- **注**：趋势图图例/折线仍用品牌色（Grab 绿 / foodpanda 粉 / Shopee 橙），那是有语义的区分，不动。

### [2026-10-29-deps-security] Stage 3：puppeteer-core 25.8 → 25.16（仓库验证脚本）

- **只影响 dev 工具链**，不进 `dist/`（构建产物 grep 0 命中），线上零影响；
  `puppeteer-core` 不下载 Chromium（用本机 Chrome）。
- **版本**：puppeteer-core **25.16.0**、chromium-bidi **157.0.8090-0**、zod **4.6.7**；
  顺带 `npm audit fix` 把 vite→postcss 带进来的 source-map-js 1.2.1 → **1.2.2**。
- **`npm audit`：6 → 2**（只剩 react-router 两个 moderate，需 v7 才能清）。
- **脚本回归（全部真跑）**：
  - `verify-stockrecords-weak-network.cjs` → 全部通过（拦截/延迟/失败/乱序/取消）
  - `verify-inout-year-switch.cjs` → 全部通过（选「今年」+ 反复切店 + 滚动，无 React #185）
  - `verify-remark-picker.cjs` → 5 项 PASS，错误无
  - `sync-live-stock.cjs` 未跑（会连 live 写本地库，属数据同步工具）
- **构建**：`npm ci && npm run build` 通过。
- **遗留**：react-router 6 → 7（唯一剩下的告警，需单独迁移任务）。

### [2026-10-29-deps-security] Stage 2：vite 5 → 7（构建链）

- **只升到 vite 7.3.7，不升 8**：advisory 受影响范围是 `vite <=6.4.3`，7 已修复；
  vite 8 换了 Rolldown 引擎，且只配 plugin-react 6（还拉 oxc/babel peer），风险不成比例。
- **版本**：vite 5.4.21 → **7.3.7**、@vitejs/plugin-react 4.3 → **5.2.0**。
- **`npm audit`**：全量 8 → **6**（vite / esbuild 两条消失）；`--omit=dev` 仍为 2（只刺 react-router）。
- **新增 `build.target: 'es2020'`**（`vite.config.ts`）：vite 6+ 默认 target 抬到
  Chrome 107 / Safari 16，仓库使用者里有旧 iPhone / 旧 Windows 浏览器 →
  显式钉回与 vite 5 默认（`modules`）相当的 es2020，避免升级后老设备白屏。
- **验证**：`npm ci && npm run build` 通过；`vite` dev server 正常（v7.3.7 ready）；
  无头 Chrome 冒烟：登录页/toggles/路由守卫/手机登录页正常，console 错误 0。
- **部署前提**：VPS 的 Node 必须 ≥ 20.19（否则 `Unsupported engine`），详见任务文档。
- **未做**：puppeteer-core 升级（Stage 3，仅仓库脚本）、react-router 6→7（需单独任务）。


### [2026-10-29-deps-security] 生产依赖安全升级（Stage 1）

- **背景**：`npm audit` 长期报 11 个漏洞（生产依赖 5 个，含 1 个 critical），
  之前只登记不动手，因为怕动 `package-lock.json` 影响正在进行的业务改动。
- **本次只做 Stage 1（patch/minor，无破坏性）**：`npm audit fix --omit=dev`
  - axios 1.19.0 → **1.21.0**、follow-redirects 1.16.0 → **1.16.2**（axios 带的）、
    dompurify 3.4.13 → **3.4.17**（jspdf 带的，就是那个 critical）、
    react-router / react-router-dom 6.30.4 → **6.30.6**。
  - `package.json` **未动**（原范围已覆盖），只有 `package-lock.json` 改 21 行。
- **结果**：`npm audit --omit=dev` **5 → 2**。剩 2 个都是 react-router moderate
  （`<Link>/useNavigate` 反斜杠 open redirect + SSR hydration `deserializeErrors`），
  官方修复只能 `react-router-dom@7.18.5`（破坏性大版本）→ 本阶段不动。
  本项目纯 CSR、无 SSR，且登录 `?redirect=` 已限定站内路径，实际不可利用 → 接受为已知风险。
- **验证**：`npm ci && npm run build` 通过；无头 Chrome 冒烟：`/login` 表单完整、
  `/dashboard` 与 `/devices` 均正确回登录页、`/mobile/login` 正常，**console 错误 0 条**。
- **未做**：vite 5→8、puppeteer-core 大版本（Stage 2/3，属构建/脚本依赖，不进线上包）；
  react-router 6→7 迁移（需单独任务）。详见 `docs/tasks/2026-10-29-deps-security.md`。


### [2026-10-29-hide-devices-page] 下线「登录设备」页（老板要求员工不可见）

- **原因**：`/devices` 只是给「记住我」做设备撤销用的内部工具页，不想让员工看到。
- **做法（彻底下线，不是权限隐藏）**：
  - `App.tsx` 删 `/devices` 路由与 import；`AppLayout.tsx` 删侧边栏底部「登录设备」按钮；
  - `pages/Devices.tsx` 整文件删除；`styles/sidebar.css` 删 `.devices-btn` 样式；
  - `api/index.ts` / `types.ts` 删 `getDevices`/`revokeDevice`/`revokeOtherDevices`/`DeviceItem`。
- **不动的部分**：后端 `DeviceTokenService` / `UserDevice` / `/api/auth/devices` 保留 ——
  「记住我 = 90 天免密进入」的核心功能不受影响，接口仍需登录且只返回本人设备；
  以后要恢复管理页，还原前端四个文件即可（git 历史里有）。
- **用户可用的替代手段**：单个设备在该设备上点「登出」即撤销；全部设备走「忘记密码重设」。
- 部署：仅前端变更 → `npm ci && npm run build` → `rsync dist/ /var/www/admin/`，后端不用重启。


### [2026-10-28-remember-device] 「记住我」= 记住这台设备（重启电脑免密码进入 + 撤销设备页）

- **原来的问题**：勾选「记住我」只是把 JWT 放 localStorage，而 JWT 只有 24 小时 ——
  第二天（更别说重启电脑后）打开 `kunzzgroup.com/dashboard` 仍会被打回登录页，
  「记住我」实际只记住了一个账号名。
- **做法（WhatsApp 式会话）**：
  - 登录时勾选「记住我」→ 后端额外签发**设备令牌**（32 字节 SecureRandom，库里只存 SHA-256 摘要），
    默认 **90 天滚动**：每次静默续登把到期时间推到 now+90d，所以「90 天没碰过这台设备」才失效。
  - 前端启动门禁 `utils/authSession.ts`：JWT 不存在/已过期 → 用设备令牌 `POST /api/auth/refresh` 换新 JWT，
    用户无感；接口 401 时也会先续登再重放原请求（`api/http.ts`，单飞防并发重复）。
    JWT 生命周期没被拉长（仍 24h），拿到的是「短期凭据 + 长期可撤销的设备凭据」。
  - 新页 `/devices`「登录设备」（侧边栏底部入口）：列出已记住的设备（设备名/IP/最后活跃/有效期至/当前设备），
    可逐个撤销，或一键「撤销其它所有设备」。设备名由 UA 解析（如「Chrome · Windows」「Safari · iPhone」）。
  - **登出 = 撤销本机设备令牌 + 回 `/login`**（原来回官网首页）。不撤销的话下次打开又会被静默登回去，
    用户就换不了账号；其它设备登录态不受影响。手机版 `/mobile/login` 同样支持。
  - 忘记密码重设成功后，该账号**所有记住设备一并撤销**（设备丢失/令牌泄露时的补救路径）。
  - 同一台浏览器重复登录不会越登越多行：登录请求会带上「上一轮设备令牌」，
    服务端先撤销它再发新的（`previousDeviceToken`）。
- **时间列的坑**：`user_devices` 的时间全部用 **epoch 毫秒 BIGINT**，不用 DATETIME ——
  生产 JVM 与数据库时区不一致（DB 存马来西亚 +8，VPS 的 systemd 未设 `-Duser.timezone`），
  用绝对时间戳可以让「到期/续期」不受时区漂移影响，前端按本地时区显示。
- **上线要跑一次 DDL**：`add_new_tables_user_devices.sql`（幂等）。
  未执行也不至于登不进去：签发失败只打 warning 并降级为原来的普通 JWT，
  只是「重启后免密进入」和「登录设备」页不生效。
- **改动范围**：后端 `entity/UserDevice`、`repository/UserDeviceRepository`、`service/DeviceTokenService`、
  `service/AuthService`（login/refresh）、`service/PasswordResetService`（撤销全部设备）、
  `controller/AuthController`（+refresh/logout/devices/revoke）、`security/SecurityConfig`、`application.yml`；
  前端 `utils/authToken`、`utils/authSession`(新)、`api/http`、`api/index`、`types`、`App.tsx`、
  `components/AppLayout`、`pages/Login`、`pages/MobileLogin`、`pages/ChangePassword`、
  `pages/Devices`(新)、`utils/useMobileAccess`、`styles/sidebar.css`。
- **运维副本**：建表可跑 `scripts/apply_ddl_user_devices_2026-10-28.sh`
  （`--remote root@<vps>` 一条命令从本地执行，幂等，自带校验），
  完整上线/验证/回滚步骤见 `docs/DEPLOY_2026-10-28-remember-device.md`。


### [2026-10-29-date-range] KPI / 成本页的「日期范围」弹层收敾到共用组件（视觉与 DateField 统一）

- **问题**：KPI 仪表盘（`/kpi`）与成本页（`/cost`）的日期范围弹层是**各页行内样式手拼**的：
  橙色方块导航按钮（借用 `.btn-secondary`）、范围用浅橙块、底部两个不明所以的「取消 / 确定」
  （确定只是关弹层），与 DateField 的日历完全是两套观感 → 用户反馈“这里的设计跑了”。
- **做法**：新增 `components/DateRangeField.tsx`，直接复用 `.date-cal*` 日历样式：
  - 触发按钮仍用各页已有的 `.date-range-picker`（不动布局），展开时加 `.is-open` 橙色边框 + 焦点环；
  - 弹层 `fixed` 定位 + portal（不会被卡片的 `overflow` 裁掉，底边空间不够自动向上）；
  - 点第一次 = 起点、第二次 = 终点 **自动应用并关闭**（同一天点两次 = 单日）；选起点后鼠标划过实时预览区间；
  - 键盘：←→ 日、↑↓ 周、PgUp/PgDn 月、Enter 选中、Esc 关闭；
  - 底部：**今天 / 本月 / 取消**（取消仅关闭，不再有誤导的「确定」）；
  - CSS 新增 `.is-in-range`（浅橙）`.is-range-start/-end`（实心橙）与 footer 间距修正。
- **改动范围**：`Kpi.tsx`、`Cost.tsx` 各删掉 60+ 行内联日历与 `calOpen/calView/calSelStart/selectDate/calDays/changeCalMonth/inRange`。
- **验证**：`tsc -b`、`npm run build` 通过；无残留 `calSelStart/changeCalMonth`；无头 Chrome 渲染区间样例（1→29）校对高亮与页脚排版。
- **2026-10-29 去掉页脚**：用户反馈「今天 / 本月 / 取消」没多大用（页面右侧本来就有「快速选择」；
  取消只需点外部或按 Esc）—— 区间弹层不再渲染 `.date-cal__foot`，弹层高度减一截；
  单日期 DateField 的「今天 / 清除」保留（那里是真快捷操作）。

### [2026-10-27-date-field] 导出弹窗里 6 个“自由文本日期框”也统一成 DateField

- **问题**：它们不是 `type="date"`，而是 `<input type="text" placeholder="DD/MM/YYYY">` 自由文本，没有日历，
  要手敲日期，而且默认值又是 `YYYY-MM-DD`，两种格式混着。
- **位置（6 处）**：进出货「生成Excel」弹窗（开始/结束/发票日期）、
  手机出货记录「生成PDF发票」弹窗（开始/结束/发票日期）。
- **改法**：全部换 `<DateField>`（固定 `YYYY/MM/DD` + 聚焦选中「日」+ 中文日历），值统一 ISO `YYYY-MM-DD`：
  `StockInout.doExport` 的 `dmy()` 保留兼容旧值；`MobileRecords.parseDMY()` 改为同时接受 ISO 与旧 DD/MM/YYYY，
  弹窗初值由 `dmy(t)` 改成 `fmtDay(t)`。
- **顺带修掉一个潜在 bug**：发票日期若手输成 `DD/MM/YYYY`，会直接把这种字符串传给 `generateInvoiceNumber()`
  （`new Date('29/10/2026T00:00:00')` 非法）→ 发票号退化成 `J1-XXXX-001`；统一 ISO 后不会再发生。
- **验证**：`tsc -b` 通过；全局再查 `placeholder="DD/MM/YYYY"` → 0 处（只剩注释）。
- **未动**：`Jobs.tsx` 的日期**区间**筛选是 flatpickr RangePicker（中文显示已正常），要统一需另做 RangeField。
- **2026-10-29 视觉优化（用户反馈“右侧多出一个空格子、有点难看”）**：原来输入框和白历按钮**各自带一圈边框**，
  叠在一起就成了“双描边 + 多余空格子”。改为**胶囊式**：边框/圆角/焦点环全部收到外层 `.date-field`，
  内部输入 `border:none !important`（页面级 `form-input/table-input/excel-input` 只管字号与内边距），
  右侧按钮改成无边框 + 一条细分隔线，`focus-within` 统一出橙色焦点环；紧凑版（表格内）边框调淡。
  另加一行防御：`.date-field > input[type="date"] { display:none }`，任何遗留原生日期框都不会再占位。

### [2026-10-27-untrack-jar] 后端 jar 退出 git，部署改为 VPS 就地构建

- **事故**：排序（方案 B）+ 全列搜索改好并推了 git，但线上仍是旧逻辑。
  原因：`backend/target/inventory-backend-1.0.0.jar` 之前被 `.gitignore` 特意放行并入库，
  而部署流程是「`git pull` → 拷仓库里的 jar → 重启」。于是 pull 下来的是 `6df568b`（10:05）旧包：
  里面 `ORDER BY date ASC, time ASC`、也没有 `branchSearchHaystack` → 两个修复静默回退。
- **根治（方案 B）**：
  - `git rm --cached backend/target/inventory-backend-1.0.0.jar`（磁盘保留）；
  - `.gitignore` 删掉例外 `!backend/target/*.jar`；
  - 部署固定为 **VPS 上构建**：`git pull` → `mvn -B -DskipTests package` → 校验产物 → 替换 → 重启，
    写进 `docs/OPS.md` 3.1 / 3.1.1；
  - `AGENTS.md` §4 热点表里关于该 jar 的说明同步修正。
- **遗留**：git 历史里仍有旧 jar blob（仓库体积不会自动变小），彻底瘦身需重写历史，本次不做。

### [2026-10-27-inout-search] 进出货搜索框改为「全列模糊搜索」

- **问题**：搜索框看起来像搜整张表，实际后端只匹配 `product_name / code_number / remark` 三列，
  搜收货单位、规格、类型、备注编号、单价、总价、日期、创建人都搜不到。
- **做法**：把表格里**所有可见列**用 `CONCAT_WS('|', …)` 拼成一段可搜文本，再单次 LIKE：
  - 中央（JPA）：`StockService.listInout` 里用 `cb.function("CONCAT_WS", …)` + `cb.like(…, '!')`；
  - 分店（MyBatis）：`StockInoutMapper.xml` 新增 `<sql id="branchSearchHaystack/branchSearchLike/branchSearchWhere">`，
    `listBranch` 与 `countBranch` **共用同一条 where**（之前两处手写，容易改一处漏一处）；
  - 「总价」用 `ROUND(ABS(进货-出货)×单价, 2)`，与界面显示口径一致；日期用 `DATE_FORMAT(date,'%Y-%m-%d')`，
    所以搜 `2026-10` / `10-27` / `27` 都能命中。
- **“稳”的四个关键点**：
  1. **列白名单**（不用 `*`）+ `CONCAT_WS` 自动跳过 NULL，不会被 NULL 吞掉整条条件；
  2. **通配符转义**：用户输入里的 `%` `_` `!` 用 `ESCAPE '!'` 转义（否则搜 `%` 会命中全表）；
  3. 双侧 `LOWER()`，大小写不敏感；前置过滤（`deleted_at`、日期范围、目标系统、类型）仍在 AND 外层；
  4. 分店 list/count 共用 `<sql>` 片段，中央与 XML 的列清单互相注明“要保持一致”。
- **验证**（本地，真实数据）：`shoga`→2、`PS 0015`→2、`cindy`→22、`tub`→25、`37.50`→3、
  `2026-09-17`→47、`CENTRAL`→68，而 `%`→**0**（转义生效）；分店 j2：`salmon`→1128、`kilo`→921、`2026-09`→910、`%`→0。
  性能：15.6k 行全表扫 0.11s；极端情况（单字母 + size=20000）0.35–0.43s。
- **搜索范围（最终形态 2026-10-27，用户否掉第一版提示行）**：搜索仍受日期范围限制，但**不单做提示行**
  （用户：左边日期范围就在眼前，直接改时段就行，不需要多一行小字）——
  改为「快速选择」下拉新增一项 **全时段**；选中后请求不带 `startDate/endDate`（后端不加日期条件），
  日期范围框变橙色 `全时段（不限日期）`；再选具体时段/手选日期即退出全时段。
  搜索框 `title` 悬浮提示“搜索当前日期范围内的所有列（搜全时段用「快速选择 → 全时段」）”。
  后端佐证：同一关键字 `shoga` 限定 9/15–9/18 命中 2 条，全时段 72 条。
- **未变**：`exactMatch=true` 仍是“货品名精确匹配”。
- **2026-10-29 搜索框改为随屏幕伸缩**：原来只有「40px 图标」与「`max(150px,15vw)`」两档，
  宽屏上依然只显示一个放大镜（右边一大片空白），窄屏展开后又抢位。现在：
  - JS：宽屏（≥ 1100px）**默认就展开**；只在「跨过阈值」时自动跟随，不干扰用户手动展开/收起；
  - CSS：展开宽度改 `clamp(180px, 20vw, 340px)`，并加 1400 / 1100 / 720 三档媒体查询逐级收窄。
- 白名单见 `docs/tasks/2026-10-27-inout-search.md`。

#### 2026-10-29 补充：搜索框尺寸全站统一（其他页同修）

- **问题**：除进出货，`总库存 / 库存 / SOT / 碗碟（含破损、调拨）` 的搜索框都把 `.smartSearchWrapper` 写死 `40×38`，
  而按钮是 `clamp(...vw...)` → 换屏/缩放时只有搜索框不动（用户：“其他页面也要修”）。
- **做法（收敛到一条全站规则，不逐页改 CSS）**：在 `src/index.css` 用 `[class$="-root"]` 命中所有页面根容器：
  - `--sf-size: clamp(34px, 3.1vw, 52px)`、`--sf-h: calc(字高胶1.2 + 上下内距胶2)`，宽/高均 `!important` 压过各页旧值；
  - 边框改 `inset box-shadow`（真 border 会比按钮高 2px）；`.btn` 显式 `line-height: 1.2`，高度才能对齐；
  - `.smartSearch-icon` 宽/字号同步跟随，不再钉死 40px / 15px。
- **默认展开**：`StockSot / StockProducts / Dishware / DishwareBreak / DishwareTransfer` 的 `searchExpanded`
  初值改为「宽屏（≥1100px）默认展开」；`StockRecords` 是多面板（j1/j2/j3），用 `searchExpanded[sys] ?? 宽屏判断`。
- **实测（无头量像素）**：1568px 屏 → 搜索框 h=26.81 = 按钮 h=26.81；1280px 屏 → 21.83 vs 21.81（舍入差 0.02）。

### [2026-10-27-inout-order] 进出货列表改为完全按「实际创建时间」排序（方案 B）

- **问题**：列表一直是 `ORDER BY date ASC, time ASC, id ASC`，其中 `time` 是录单时填的**业务时间**，
  `created_at`（真正录入时间）根本没参与排序。结果「昨天 26 日晚上录的 27 号货」
  （`time=17:50`）被排到当天**最下面**，而不是按录入先后排在上面。
- **改法（方案 B，用户选定）**：**完全按 `created_at ASC, id ASC` 排序**，业务日期 `date` 不再参与排序：
  - 中央：`StockService.listInout` → `Sort.by(ASC, "createdAt", "id")`；
  - 分店 mapper：`StockInoutMapper.xml` 的 `listBranch` → `ORDER BY created_at ASC, id ASC`；
  - 导出（StockExcelMapper）、检查弹窗明细（checkInout）保持 `date,time`，方便对账。
- **数据核对**：`stockinout_data` 28,739 行、`j2stockedit_data` 15,889 行，`created_at` 无 NULL，可安全作排序键。
- **验证**（本地）：造 3 条跨业务日期的数据 —— B1（业务 10-27 / 创建 10-26 17:50）、
  B2（业务 10-26 / 创建 10-26 21:00）、B3（业务 10-26 / 创建 10-27 09:00），
  接口返回顺序为 **B1 → B2 → B3**，即完全跟创建时间走，业务日期不再参与排序；测试数据已删除。
- **附带发现（不属本 task 代码）**：本地库 `database/u690174784_kunzz.sql` 是 9 月快照，缺
  `stockinout_data.updated_by` 与 `jXstockedit_data.updated_by/remark_number/product_remark_checked`，
  导致进出货页直接 500（提示“数据库异常…请重启系统”）。已按线上库定义在**本地库**补齐这些列。
- 白名单见 `docs/tasks/2026-10-27-inout-order.md`。

### [2026-10-27-date-field] 新增记录弹窗：日期改成固定的「年/月/日」，聚焦直接选中「日」

- **问题**：弹窗里的日期用的是原生 `<input type="date">`，显式格式由**操作系统/浏览器语言**决定，
  实测中文 Windows 上显示成 `10/27/2026`（月/日/年）；聚焦后光标默认落在「月」，改日期很别扭。
- **做法**：新增可复用组件 `components/DateField.tsx` + `styles/date-field.css`：
  - 纯文本输入（`inputMode=numeric`），**永远显示 `YYYY/MM/DD`**，与系统语言无关；输入数字自动补 `/`；
  - 聚焦（含弹窗自动聚焦 `dateInputRef.focus()`）时 `setSelectionRange(8,10)` → **直接高亮「日」**，敲键盘就是改日；
  - 格式化后把光标恢复到「刚输入的位数之后」，不会跳末尾；
  - 失焦时半截日期（如 `2026/1`）回退为上一个有效值（WYSIWYG，不把半截值带进业务）；
  - 右侧日历图标 → 隐藏的原生 date input + `showPicker()`，保留系统日历但**不暴露它的区域格式**。
- **接入**：`StockInout.tsx` 新增记录弹窗（`#sio-selected-date`）改用 `<DateField ref={dateInputRef} className="form-input">`；
  重复校验、Enter 创建、创建后重置等原有行为不变。
- **验证**：`tsc -b` 通过；`npm run build` 通过（产物含 `date-field__text`）；格式化/合法性/光标位置的边界用例逐个跑过
  （`20261301`、`20260230` 判非法；`00151027` 会原样上送，由后端的年份<2000 兜底拦截）。
- 范围：只改了这个弹窗；其它页面 16 处 `type="date"` 未动（可按需后续统一替换）。
- 白名单见 `docs/tasks/2026-10-27-date-field.md`。

### [2026-10-27-date-guard] 进出货日期兜底校验：年份 <2000 直接拒绝保存

- **起因（线上数据事故）**：2026-10-27 09:01–09:02 一批 15 条中央→j2 出库（RM 2,265.55）的 `date`
  被写成 `0015-10-27`（应 2026-10-27），其余字段全正常、后端照单全收。后果是这 15 条在
  「按日期区间」的报表 / Excel·PDF 导出 / 本月供货额里整批消失；而库存余额（`SUM(in)-SUM(out)`，
  不带日期条件）反而完全正常，属于账平了、报表对不上的隐性事故。
- **数据已修正**：`stockinout_data`(32252–32266)、`j2stockinout_data`(2361–2375)、`j2stockedit_data`(18839–18853)
  三表 date 同改为 2026-10-27（备份在 VPS `/root/db-backup/2026-10-27-fix0015/`）。
- **代码修复**：新增 `common/TxnDateGuard.java`（`MIN_YEAR=2000`），在四条保存路径入口调用
  `TxnDateGuard.requireSane(date)`：`StockService.createInout`、`StockService.updateInout`、
  `MobileStockService.batchSave/create/update`。日期为 null 时放行（保留各处「默认今天」逻辑）。
- **验证**：全量 `javac` 编译 209 个源文件通过；单测式校验确认 `0015-10-27`/`1999-12-31` 抛 400、
  `2026-10-27` 与 null 放行。
- 白名单与说明见 `docs/tasks/2026-10-27-date-guard.md`。

---
## 🗓️ 2026-10-23

### [2026-10-23-keep-login] 「记住我」升级为真正的「保持登录」

- **语义**：勾选 → token 存 localStorage（关浏览器再开仍登录）；未勾选 → token 存 sessionStorage（关浏览器即退出）。
- **实现**：新增 `src/utils/authToken.ts`（`getToken/hasToken/setToken/clearToken`），
  并把 8 处直接读写 `localStorage.inv_token` 的点全部换掉：
  `api/http.ts`（请求头 + 401 清理）、`App.tsx`（两处路由守卫 + 权限守卫）、`AppLayout`（登出）、
  `ChangePassword`、`Login`（写入）、`MobileLogin`（写入 + 切换账号）、`useMobileAccess`（手机登出）。
- **取舍**：sessionStorage 按标签页隔离 —— 未勾选登录后新开标签页仍需重新登录。
- **验证**：`npm run build` 通过（tsc + vite），前端无残留 `inv_token` 直读写。

### [2026-10-23-remember-me] 登录页「记住我」没作用（只写不读）

- **现象**：勾选「记住我」登录后，下次打开登录页账号没有回填、复选框也没勾上。
- **根因**：`pages/Login.tsx` 里只有`写`（`localStorage.setItem('inv_remember', username)`），
  从来没人`读`——用户名初值写死 `''`、复选框初值写死 `false`。
  （手机版 `MobileLogin.tsx` 是读了的，所以手机端正常、桌面端不正常。）
- **修复**：两个初值改成从 `inv_remember` 读。
- **说明**：token 有效期由后端 `jwt.expiration=86400`（24h）决定，所以这个勾选框的含义是
  「记住账号并保持勾选」；token 本身一直存 localStorage（未勾选也不会更早退出）。

### [2026-10-23-remove-build-tag] 去掉左下角 build 标记

- 用户不需要侧边栏底部的 `build xxxxxxxx`（那是 `2026-10-23-build-tag` 加的排查用标记）。
- 只删了 `AppLayout.tsx` 里计算/渲染它的几行 + `sidebar.css` 的 `.build-tag` 样式；
  **保留** `utils/versionWatcher.ts` 的「系统已更新 → 立即刷新」提示条。

### [2026-10-23-clear-site-data] 进登录页时清一次 HTTP 缓存（`Clear-Site-Data: "cache"`）

- **背景**：`2026-10-23-new-version-prompt` 之后仍有残留情况 —— 用户「登出→再进 /media/join2」
  看到旧界面（左下角没有 `build xxxxx` 标记），F5 后才是新的。原因是那个标签页里跑的仍是
  部署前的旧 JS（登录/登出是前端路由，不重新加载页面；bfcache 还会把旧页面原样恢复）。
- **做法**：nginx 在 **`/login` 这份文档**上发 `Clear-Site-Data: "cache"`，
  让浏览器每次进登录页清一次本站 HTTP 缓存；**只清 cache，不动 cookies/localStorage**（token 不丢）。
  - `map $request_uri $kz_clear_cache { default ""; ~^/login$ "cache"; }`（http 级别，变量名全机唯一）
  - `location = /index.html { add_header Clear-Site-Data $kz_clear_cache; }`（值为空时 nginx 不发头）
- **改动**：`nginx-ec2.sh` 的 admin conf 生成上述两段；新增手册 `docs/CLEAR_SITE_DATA_LOGIN_2026-10-23.md`。
- **边界（实话）**：只在 `/login` 作为**整页文档**加载时生效（从官网点「员工登录」、输 URL、F5）；
  在后台里点「登出」（前端路由）不会触发。它只是减少旧缓存窗口，真正兜底的仍是
  「登录后整页跳转」+「系统已更新 → 立即刷新」提示条。

---

### [2026-10-23-new-version-prompt] 部署后「登入再登入还是旧界面，F5 才变新」

- **现象**：新版上线后，用户登出再登录进入 `/media/join2`，看到的还是**旧文案、没有删除按钮**；
  手动 F5 一下就变了。服务器上旧 bundle 已经 404（确认不是后端/nginx 问题）。
- **根因三层**：
  1. 登录走的是前端路由（`navigate`），**不会重新拉 `index.html`** → 标签页里跑的还是内存中的旧 JS；
  2. nginx 对 `/index.html` **没发任何 `Cache-Control`**（只有 ETag/Last-Modified）→ 浏览器按启发式缓存；
     而 `/assets/*.js` 是 `max-age=2592000, immutable` → 旧 bundle 能从磁盘缓存直接跑，根本不打网络；
  3. 没有「有新版本」提示，用户不知道要刷新。
- **改动**：
  - 新增 `src/utils/versionWatcher.ts`：定时（5min）+ 窗口获得焦点时拉 `/index.html`（`cache: no-store`），
    比对入口 bundle hash；发现变化就回调；
  - `AppLayout` + `sidebar.css`：弹底部提示条「系统已更新，刷新后使用最新版本 / 立即刷新」
    （**不自动刷新**，避免打断正在填的表单）；
  - `Login.tsx`：登录成功后改为整页跳转（`window.location.replace`），自然拿到最新 bundle；
  - `nginx-ec2.sh`：两个 server 块加 `location = /index.html { add_header Cache-Control "no-cache, must-revalidate"; expires -1; }`
    （带 hash 的 `/assets/*` 仍可长缓存）。
- **验证**：`npm run build` 通过；用构建产物 `dist/index.html` 验过探测器正则能抓到 `/assets/index-*.js`。
- **线上还需要**：重建前端 + 同步 `/var/www/admin/`；nginx 的 `index.html` no-cache 片段需要手动加。

---

### [2026-10-23-nginx-media-location] `/media/join2` 刷新变 JSON —— nginx `location /media/` 吞了前端页面路由

- **现象**：`/media/join2`、`/media/join3`、`/media/music`、`/media/about4`、`/media/homepage1` …
  从菜单点进去正常，**一刷新就变成 JSON**：`{"code":404,"message":"资源不存在: media/join2"}`
  （之前是「类型不支持」——修了 `MediaServeController` 后换了句报错，但根因没变）。
- **根因**：VPS nginx 后台 server 块里写了 `location /media/ { proxy_pass 后端 }`，
  把所有 `/media/*` 都代理给后端；而后端的 `/media/**` 只认 4 个官网背景 key，
  其余一律 404。前端的页面路由刚好也在 `/media/` 下，所以 `try_files → index.html` 永远轮不到。
  实测对照：`/zzz-nonexistent` → 200 html（走 try_files）；`/media/join2` → 404 JSON（走代理）。
- **改动**：`nginx-ec2.sh` 两个 server 块改成只匹配 4 个 key 的正则 location：
  `location ~ ^/media/(home_background|about_background|joinus_background|tokyo_background)$`。
  正则 location 优先于前缀 location，所以 `/media/join2` 会落回 `location /` → `try_files` → `index.html`。
- **手册**：`docs/NGINX_MEDIA_LOCATION_FIX_2026-10-23.md`（含线上替换脚本：找配置 → 备份 → 替换 → `nginx -t` → `reload`）。
- **备用方案 B（不改 nginx）**：`WebConfig` 的 `app.static-dir` 现在支持**绝对路径**，
  VPS 上只要加一行 `APP_STATIC_DIR=/var/www/admin/` 并重启，后端就能对 `/media/**` 自己做 SPA 回退
  （原理：nginx 把 `/media/*` 反代给后端 → 后端用 admin 的 index.html 兜底）。
  `deploy-ec2.sh` 已默认写入 `APP_STATIC_DIR=$WEB_ADMIN_DIR/`。
- **注意**：只改仓库里的 `nginx-ec2.sh` 不会自动生效——VPS 上要对 `/etc/nginx/sites-available/*` 实际文件动手；
  若不动 nginx，就走方案 B（重建 jar + 一行环境变量 + 重启）。

---

### [2026-10-23-data-dir-outside-repo] 运行期数据目录移出仓库（照片“消失”的根因）

- **现象**：部署后 `/media/join2` 显示「已上传: 0」，之前传的照片不见了；
  `/api/comphotos_api.php` 返回 `{"photos":[]}`，`/api/comphotos-files/1.jpg` 返回「文件不存在」。
- **根因（两条同时存在）**：
  1. 后端所有路径写死 `Paths.get("data")` / `System.getProperty("user.dir") + "/uploads"`，
     **跟着进程工作目录走**。换一个 WorkingDirectory（或换启动方式）就去读另一个空目录，
     与“照片丢了”看起来一模一样。
  2. `backend/data/**` 与 `backend/uploads/**` **被纳入 git**：`data/media_config.json` 的提交版是 `{ }`，
     任何一次 `git reset / checkout / clean / rsync --delete` 都会把线上传的照片和配置回滚掉。
- **改动**：
  - 新增 `common/AppDirs.java`：数据目录 = `APP_DATA_DIR`（或 `-Dapp.data.dir`，默认 `data`），
    上传目录 = `APP_UPLOADS_DIR`（或 `-Dapp.uploads.dir`，默认 `uploads`），启动时打一行
    `[AppDirs] data=..., uploads=...`（排查“已上传 0”先看这行）。
  - 所有硬编码点改造：`ComphotoController`、`MediaController`、`MediaServeController`、`TimelineController`、
    `DishwareController`、`CorporateService`、`JobService`、`WebConfig`（`/uploads/**` 资源映射改绝对路径）。
  - **取消跟踪** `backend/data/**` + `backend/uploads/**`（390 个文件，磁盘文件不动）+ `.gitignore` 固定。
  - `deploy-ec2.sh`：不再无条件用本地 `data/` 覆盖服务器；环境文件写入 `APP_DATA_DIR/APP_UPLOADS_DIR`。
  - 新手册 `docs/DATA_DIR_OUTSIDE_REPO_2026-10-23.md`（VPS 迁移顺序：先搬数据 → 再 `git pull`）。
- **验证**：用 `.m2` 依赖 + `javac` 全量编译通过（213 个 class，无 error；本机没有 mvn）。
- **注意**：VPS 上必须先搬数据再 pull，否则 git 会删掉工作区里那 390 个文件（数据已不在版本控制中）。

---

### [2026-10-23-media-route-fix] `/media/join2` 刷新变成 JSON `{"code":404,"message":"类型不支持"}`

- **现象**：浏览器直接打开或刷新 `https://kunzzgroup.com/media/join2`（join1/join3 同样），
  页面变成一个白底 JSON：`{"code":404,"message":"类型不支持","data":null}`。
  从其它菜单点进去（客户端路由）却正常 —— 所以只有刷新/直链才触发。
- **根因**：`MediaServeController` 没有类级 `@RequestMapping`，方法级写的是
  `@GetMapping("/media/{type}")` → **任何** `/media/xxx` 都被它接走，
  前端的 `/media/join1|join2|join3` 路由根本没机会落到底层 SPA 回退（`WebConfig` 的 index.html 回退）。
  而它只认 4 个官网 key：`home_background / about_background / joinus_background / tokyo_background`，
  其余一律 `BusinessException(404, "类型不支持")`。
- **修复**：改成逐个列举 4 个路径（不用 `/media/{type}`），`type` 从 requestURI 取；
  其余 `/media/**` 回到 SPA 回退，刷新不再 404。
- **注意**：这是后端改动 → **必须重建 jar 并重启 `inventory-backend`** 才生效。

---

### [2026-10-23-image-prep-shared] 图片上传前处理抽成共用函数 `utils/imagePrep.ts`，接到 4 个上传入口

- **背景**：`2026-10-23-comphoto-upload-fix` 里 HEIC 转换 + 压缩只写在足迹照片页（`JoinComphoto.tsx`）里，
  其它页面仍是原图直传：发展历史（限 10MB）、碗碟照片（只收 jpg/png/gif，iPhone 拍的 HEIC 直接报错）、
  页面背景图、媒体文件。
- **改动**：新增 `inventory-system/frontend/src/utils/imagePrep.ts`，导出：
  - `prepareImage(file, { maxEdge, compressOver, quality, maxRawSize, convertHeic })`
    → `{ file, compressed, originalSize }`；默认长边 2560、>2MB 重编码（JPEG q0.88、透明底补白）、
    原文件 >60MB 报 `ImagePrepError('too-large')`；
  - `isImageFile / isHeicFile / formatMB / ImagePrepError`；
  - GIF、SVG、视频/PDF 一律**原样返回**（canvas 会弄掉 GIF 帧、矢量不能被栅格化）；
  - HEIC 转换仍走 `heic2any` 动态 import（不用它的页面不会加载那个 1.3MB chunk）。
- **接线**：
  | 页面 | 参数 | 效果 |
  |---|---|---|
  | `JoinComphoto.tsx`（我们的足迹） | 默认 2560 / 2MB | 改为调共用函数，成功提示带「已自动压缩 x → y」 |
  | `Timeline.tsx`（发展历史） | 默认 2560 / 2MB | 去掉写死的 10MB 报错，HEIC 可以传了 |
  | `Dishware.tsx`（碗碟照片） | 1600 / q0.85 / 总是重编码 | 后端只收 jpg/png/gif，所以 HEIC/WebP 一律转 JPG 再传 |
  | `PageUpload.tsx`（页面背景） | 1920 / q0.9（仅图片） | 视频不处理；按钮增加「处理中…」防重复点 |
  | `Media.tsx`（媒体文件） | 默认 2560 / 2MB（仅图片） | 视频/PDF 原样上传，压缩后提示大小变化 |
- **实测**（真实 `imagePrep.ts` 用 esbuild 打包后在无头 Chrome 跑）：
  `23.16MB/6000×4000 → 2.58MB`、`7.45MB/4032×3024 → 1.82MB`、透明 PNG → JPEG 且透明处补白 `255,255,255`、
  HEIC（两个样本，含 iPhone 拍摄）→ 1440×960 JPEG 且能正常渲染、30KB JPG / GIF / MP4 原样不动。
- **需要重建**：仅前端 → `npm run build` + 同步 `backend/static/**`。

---

### [2026-10-23-comphoto-upload-fix] 我们的足迹上传报「服务器内部错误」+ HEIC 假转换 + 删除按钮看不见

- **现象**：`/media/join2`（我们的足迹照片）点「点击选择图片」上传，弹出红框
  **「服务器内部错误，请稍后重试（详情见后端日志）」**；页面上也看不到删除照片的按钮。
- **根因（已在线上实测复现）**：
  1. `application.yml` 里**从来没有配 `spring.servlet.multipart`**，Spring Boot 默认
     `max-file-size = 1MB`。手机原图普遍 2-8MB → 请求在进 Controller 前就抛
     `MaxUploadSizeExceededException` → 落到 `GlobalExceptionHandler.handleOther` → 只剩一句「服务器内部错误」。
     实测：往 `/api/applications` 传 2MB 文件返回 `{"code":500,"message":"服务器内部错误…"}`，
     传 100KB 文件返回正常业务提示 → 与「1MB 限制」完全吻合。
  2. 文案写着「HEIC 自动转换」，但**前后端都没有任何转换代码**：HEIC 原样存成 `.heic`、以 `image/heic` 下发，
     Chrome/Edge/Firefox 一律显示不出来。
  3. 删除按钮其实早就有（`JoinComphoto.tsx` 里的小 ✕），但 `.delete-btn` 是**普通文档流**里的元素，
     而 `.image-info` 是绝对定位铺在图片底部 → ✕ 被压在黑色信息条下面，实际看不见也点不到。
- **改动**：
  - 后端 `application.yml`：`spring.servlet.multipart` → `max-file-size: 30MB` / `max-request-size: 35MB`
    （与 nginx `client_max_body_size 30m` 对齐）。
  - 后端 `GlobalExceptionHandler`：单独接住 `MaxUploadSizeExceededException` →「图片太大了：单张请控制在 30MB 以内」；
    另接 `MultipartException` →「上传请求解析失败，请重试」。不再让超大文件变成一句「服务器内部错误」。
  - 前端 `JoinComphoto.tsx`：上传前先 `heic2any` 把 HEIC/HEIF 转成 JPEG（动态 import，普通用户不加载这 1.3MB chunk），
    超过 2MB 或长边 > 2560 再用 canvas 等比压缩（JPEG q0.88，透明底自动补白），实测：
    23MB/6000×4000 → 2.58MB、7.4MB/4032×3024 → 1.82MB（耗时 0.1–0.35s，弱网也能传）；
    原文件 >60MB 才直接拒绝（避免浏览器解码卡死）；状态文字显示「HEIC 转换中…/上传中…」。
    文案改为「支持 JPG, PNG, WebP, HEIC（自动转 JPG）」。
  - 前端 `timeline.css` + `JoinComphoto.tsx`：✕ 改成绝对定位到图片右上角；卡片底部新增显眼的红色
    **「删除照片」**按钮（走 `DELETE /api/comphotos/{n}`，带确认弹窗和「删除中…」状态）。
- **需要重建**：改了后端 → 重建 jar；改了前端 → 重建 dist（`backend/static/**` 一起提交）。

---

## 🗓️ 2026-10-21

### [2026-10-21-hire-resume-pdf] 招聘「预览 PDF」另存为变成 `f` / `.txt`：服务端补对 MIME + 文件名

- **现象**：`/hire` → 点「预览 PDF」（详情弹窗里的「📄 下载/预览简历」一样）→ 简历能在浏览器里渲染出来，
  但按「保存」时 Edge 的另存为对话框给的是：文件名 **`f`**、类型 **TXT File**（内容其实是 PDF）。
- **根因**：`MediaController./files/{name}` 写死了两件事都不对：
  ```java
  @GetMapping(value = "/files/{name}", produces = "application/octet-stream")
  ```
  ① 不管什么文件都发 `application/octet-stream` → PDF 不被当 PDF，浏览器只能「下载」；
  ② **没有 `Content-Disposition` 文件名** → 文件名只能从 URL 最后一段猜，
  老数据的简历路径没有扩展名（`…/f` 这类），于是存成 `f` 并标成 TXT。
  （新系统上传的简历是 `data/uploads/resume_xxxxxxxx.pdf`，URL = `/api/media/files/resume_xxxxxxxx.pdf`，
  同样被这个端点用 octet-stream 下发。）
- **改动**：
  - 后端 `MediaController`：`/api/media/files/**` 改为按扩展名给正确 MIME（pdf/doc/docx/图片/视频/音频）；
    扩展名未知时**嗅探文件头 `%PDF-`**（老数据有不带扩展名的简历）→ 仍按 `application/pdf` 发；
    显式下发 `Content-Disposition: inline; filename="<name>"`（UTF-8）→ 预览进内嵌查看器、
    **Ctrl+S / 另存为 直接落成 .pdf 且带正确文件名**；缓存改为 `private`（简历是可识别到个人的资料）。
  - 前端 `Jobs.tsx`：新增 `openResume()`：带 `.pdf/.doc/.docx` 的新标签直开；
    没有扩展名的老路径 `fetch` 回字节 → `Blob{type:'application/pdf'}` → `blob:` 打开，强制浏览器按 PDF 处理。
- **注意**：后端与前端都改了 → **需要重建 jar + 重建 dist** 才在线上生效。

---
## 🗓️ 2026-10-17

### [2026-10-17-inout-virtual-scroll-185] 进出货：选「今年」后切分店整页崩溃（React #185 无限更新）

- **现象**：`/inout?system=j1` → 快速选择「今年」→ 展示货品 → 切分店 → 整页变成「页面出错了」
  （Minified React error #185 = Maximum update depth exceeded）。
- **根因**：`StockInout.tsx` 中「渲染后实测行高」的 `useLayoutEffect`：
  ① **没写依赖数组** → 每次渲染都执行一次 `setRowH`；
  ② 高度取 `getBoundingClientRect().height`，是**亚像素**值（如 42.375），每次测量有微小抖动；
  ③ 于是「测量 → setRowH（新数组）→ 重渲染 → 再测量」永不收敛。
  这段只在 `rows.length > 80`（虚拟滚动）才跑 → 平时看不出来，选「今年」（实测 2 万行）才触发。
- **修法（两行）**：测量值 `Math.round(...)`（整数像素才稳定）；补依赖 `[rows, useVirtual, tableW, scrollTop]`
  （不再每渲染 dispatch）。
- **验证**：`verify-inout-year-switch.cjs`（vite dev + puppeteer + 真实后端）8 项全 PASS：
  选「今年」不崩；J2→J3→J1→J2 反复切店标题/行数正确；滚到中间仍渲染（domRows≈34，不是 2 万）；
  滚动后再切店不崩；全程无 #185。`npm run build` 通过。
- **未改**：选「今年」返回 20000 行这个 payload 本身很重（后端上限）—— 属独立的大数据量/分页议题。

---
## 🗓️ 2026-10-17

### [2026-10-17-stockrecords-weak-network] 总库存：弱网下查询与切分店优化（先做这一个页面）

- **背景**：用户反馈网线不好时用系统会卡，主要集中在「查询/切分店后数据迟迟不出来」。
- **原问题**：① 进页同时拉中央 + J1/J2/J3 四份库存汇总 + 四套最低库存（只看一店却下四份）；
  ② 快速切店/实时刷新时请求会堆叠，旧响应晚到还可能盖掉新数据；③ 查询失败静默吞掉，
  表格显示「暂无数据」—— 用户分不清是慢、失败还是真的没货。
- **改法**：
  1. **只加载当前分店**：进页/切店只请求当前系统的库存 + 最低库存（不再四店并拉）；权限未返回不盲拉。
  2. **在途请求去重 + 取消**：同一系统的旧请求被 abort，切走时取消上一个分店的在途请求；
     过时响应（序号不匹配）直接丢弃，不写状态。
  3. **状态可见**：首次加载失败显示「加载失败 + 重试」（不再装成「暂无数据」）；
     有旧数据时保留旧数据并标注「更新失败，当前显示的是上次数据 + 重试」；刷新中显示「正在更新…」。
  4. **预警不误报**：保留“进页/每次切店都弹”的规则，但必须本次切店的库存与最低库存**都取成功**
     才判断（旧数据/失败不弹）；判定口径（按货品名汇总 vs 最低库存，diff ≤ 0.001）与行高亮完全未变。
- **未改**：出入库写入、后端、数据库、全局 axios 超时、其他页面。
- **验证**：`verify-stockrecords-weak-network.cjs`（puppeteer + 拦截 /api 模拟延迟/失败/乱序/取消）
  共 21 项全部通过：首屏只请求当前店；慢的分店响应被取消且不覆盖当前店；旧数据保留+提示+重试；
  首次失败不伪装成空数据；切店重新弹预警；最低库存失败不弹；无未捕获异常。
  另用真实后端（demo 登录）冒烟：中央 244 行、J3 298 行且弹出真实 4 条预警，切店只请求对应系统，无报错。
- **已知边界**：其他页面（进出货、备注分析等）未改；实时事件仍会触发一次静默刷新（已节流 3s、会取消在途）；
  未加写操作自动重试（避免重复入账）。
## 🗓️ 2026-10-13

### [2026-10-13-restore-form-pdf] 职员管理「下载面试表」：补回 4 份真表模板（原来一直是占位 stub）

- **现象**：`/staff` → 职员管理 →「下载面试表」→ 选 KUNZZHOLDINGS / TOKYO (J1/J2/J3)，
  下载到的 PDF 只有一行 `KUNZZ Interview Application Form`，**表格、抬头、中文标签全没了**。
- **根因（不是部署事故）**：`/form/*.pdf` 由前端 `public/form/` 提供
  （`Staff.tsx` 里 `KUNZZHOLDINGS: '/form/kh.pdf'` …）。仓库里那 8 个文件
  （`inventory-system/frontend/public/form/` + `backend/static/form/`）
  **从 initial commit 起就是 559 字节的占位 stub**：单页、无嵌入字体，正文只有
  `BT /F1 24 Tf 72 720 Td (KUNZZ Interview Application Form) Tj ET`。
  线上 `https://www.kunzzgroup.com/form/kh.pdf` 的响应体 md5
  （`a3aa52ddb5d03410e9c8e91b35356e3f`）与该 blob **逐字节相同** → 真模板从未进过仓库。
- **修复**：用原始备份把 6 份 PDF 放回 **两处**（构建源 + 提交进仓库的静态副本）：
  `kh.pdf`（KUNZZ HOLDINGS SDN BHD）、`j1.pdf`、`j2.pdf`、`j3.pdf`，
  以及旧站同目录的 `survey.pdf` / `surveyform.pdf`（当前无代码引用，随备份归档）。
  两处都放是必须的——只改 `backend/static/form` 的话，下次 `npm run build` 会把 stub 又推上线。
- **不改**：`Staff.tsx` 路径逻辑、`backend/static/assets/**`、jar —— 纯静态资源替换，
  PDF 不经打包器处理，**不需要重建前端即可生效**（部署时 `dist/form` 拷过去就行）。
- **验证**：12 个文件 md5 与备份逐一相同；`pdftotext` 抽出的是完整四大节
  （A. PERSONAL INFORMATION / B. POSITION APPLIED FOR / C. EMPLOYMENT HISTORY /
  D. EMERGENCY CONTACT）中英双语表；渲染首页预览确认为橙色抬头的真表。

---
## 🗓️ 2026-09-30

### [2026-09-30-lowstock-alert-modal] 总库存：补回旧版的「低库存预警弹窗」

- **现象**：总库存页对低库存货品只有**行高亮**（`tr.low-stock-row`），**没有旧版的预警弹窗**。
- **根因**：重写时 CSS 全搬了（`stocklist.css` 里 `.low-stock-modal` / `.low-stock-modal-content` /
  `.low-stock-table` / `.stock-critical` / `.stock-warning` / `.alert-summary` 都在），**React 组件丢了**。
- **对照旧版**（`backend/js/stocklistall.js`，旧站免登录可读）：`initApp()` → `checkLowStockAlerts()`
  （`apiCall('central','?action=low_stock_alerts')`，**只查中央**）→ `showLowStockModal()`；
  弹窗列出 货品名称 / 货品编号 / 规格 / 当前库存 / 最低库存，当前库存按阈值红/橙着色，
  右上角 × 或点遮罩关闭，另有「跳最低库存设置」。
- **做法**：不改后端 —— 页面已加载四个系统的 `mergedData`（含编号/规格/库存）与 `lowStock`；
  判定与表格行高亮**完全一致**（按货品名汇总总库存 vs 最低库存，`diff ≤ 0.001`）；
  **跟随当前查看的系统**：进页弹一次，且**每次切换分店都重新弹**（该店有预警时）；
  同一分店下的实时刷新不重复弹；弹窗标题带系统名（如「库存预警 - J3」）；底部「设置最低库存」复用 `goMinimum()`。
- **弹窗样式**（`stocklist.css`，只影响该弹窗）：加宽到 `clamp(620px, 55vw, 1040px)`；
  列宽重分配（货品名称 34% 不再挤成多行；编号/规格收窄；数字列右对齐且 `nowrap`）；
  表头改浅橙底 `#fff3e6` + 深橙字 `#9a3412`、偶数行淡橙 `#fffaf5`；行高/字号放大。
- **修掉长清单被裁**（中央实际有 50 条预警时，弹窗超出屏幕、看不到底部且滚不动）：
  `.low-stock-modal-content` 改为纵向 flex（头部/底部 `flex:0 0 auto` 固定），
  `.low-stock-modal-body` 内部滚动（`flex:1 1 auto; min-height:0; overflow-y:auto`）→
  长清单能滚完、底部「设置最低库存」始终可见。（未用吸顶表头：sticky 表头与容器内边距/表格 margin
  叠加会错位，实测有数据行跑到表头上方。）
- **为什么不能“只查中央”（旧版那样）**：旧版只调 `apiCall('central', ...)`，而真实数据里**中央最低库存全是 0**
  → 永远不弹（旧站 `low_stock_alerts` 对 central/j1/j2/j3 全返回 0 条）；
  真正的预警在**分店**：实数据 J2 有 3 条、J3 有 4 条。
- **验证**：J2 → 3 条（COCA COLA 30→21、YQ MANGO SAGO MOCHI PKT 20→6、YQ WHITE PEACH MOCHI PKT 10→7）；
  J3 → 4 条；切系统会重新弹出对应系统的预警。
  （先给中央临时设了 8 个最低库存验证弹窗形态，**验证后已还原**：中央恢复 309 行、非零 0 条。）

### [2026-09-30-phone-page-fixes] 手机版：PDF 成品对齐旧版（字体小/发虚）+ 员工管理加回「编辑」

- **① 下载PDF（字体小、发虚）**：新系统 `downloadPDF` 只是把屏幕上的交互表格截屏再拉伸到 A4 宽
  → 纸上字号 ≈ **6pt**、位图发虚，且把 `<input type=time>`/复选框原样截进去。
  改为**照旧版 `backend/js/phone_manage.js` 的算法复刻**：克隆表格重排版
  （复选框画成 12×12 方框、选中=黑底白 ✓、时间转文本；橙表头 `#f99e00`、隔行 `rgb(255,230,183)`、
  正文 `12px`、`0.3px 黑边`）→ 离屏**200mm** 容器（屏幕 ~1150px vs 200mm≈756px → 同字号纸面上大 ~1.5 倍）
  → `html2canvas({scale:3})` → **纵向 A4** 铺满页宽、超高按页切片 → 文件名 `手机管理_JX_YYYYMMDD.pdf`。
  容器放进 `.ph-root` 内，让列宽规则（`th.no-col` 等）生效。
  （旧版把同一张表复制两份都加进 PDF，属疑似 bug，**未复刻**。）
- **② 员工管理弹窗没有「编辑」入口（回归）**：`setEmpId` 只在「添加新员工」时被置为 `null`，
  那个 `{empId ? '编辑员工' : '添加员工'}` 的编辑模态框**没人能打开**（死代码）。
  旧系统员工管理每行有「编辑/删除」两个钮（见 `CHANGELOG.md:181`）。
  做法：表格「操作」列加回「编辑」按钮（预填 `name/phone/position/workArea` + `setEmpId(e.id)`），
  保存走既有的 `saveScheduleEmployee({ id, ... })`（后端不用改）；`phone.css` 补 `.btn-edit`（对齐 staff.css）。
- **实测**（本地 vite dev 5174 `/phone?restaurant=j1`）：PDF 与页面一致、字体够大清晰；
  员工每行出现「编辑/删除」，编辑预填并可保存。

### [2026-09-30-dishware-stock-by-restaurant] 碗碟页数量几乎全 0：读错了表

- **现象**：碗碟页数量几乎全 0（文化楼 0 / 中央 0 / J1 4 / J2 6 / J3 3，合计 13），实际应约 1 万件。
- **根因**：`DishwareService.listStocks` 读的是 `dishware_stock` —— 旧系统里就没在维护、实测几乎全 0 的聚合表；
  真实数量在 `dishware_stock_by_restaurant`（按店面）。
- **权威对照**：旧版 live PHP `dishware_api.php?action=stock`（实测仍可访问）从 by_restaurant 汇总，
  映射 `restaurants = [17 文华楼, 2 中央, 3 J1, 4 J2, 5 J3]`（= 启用店面按 display_order 前 5）；
  旧站 `action=list` 也读 `dishware_stock` → 同样全 0。
- **修法**：新增 `DishwareStockMapper.stockByRestaurant()`；`listStocks` 改为按启用店面（display_order）前 5
  汇总 by_restaurant，total = 五桶之和。编辑功能本次不动（仍写 `dishware_stock`）。
- **实测**：`GET /api/dishware/stock` 五桶 `[585, 1701, 2520, 2451, 2901]`（与旧站一致）、非零 313 行，
  item 249 → J1 70 / J2 46 / J3 50 / total 166，与旧站逐一相符。

### [2026-09-30-branch-remark-from-one] 进出货/货品备注：分店自动编号改为「从 1 起取最小未出现号」

- **背景/现象**：上一版（`2026-09-30-branch-remark-own-sequence`）只把「中央调拨继承号」排除出分店取号，
  但分店表里还有**分店自己名下的旧号**（修复前用「全表 MAX」生成的，接着中央序列，如 J1 的 `SB-428/430/431`）
  → 取号仍接着 431 往后（实测 J1 → `SB-433`），不是用户要的「从新号码开始」。
- **修法（用户确认）**：分店取号改为 —— 从 `1` 起找第一个**本店表里从未出现过**的号
  （用 `remarkCodePool` 的全部编号集合）；中央保持「同前缀 MAX + 1 循环递增、避让在库」不变。
  上一版不再需要的 `remarkCodePoolOwn` 已移除。
- **实测**：J1 `SALMON BELLY` → `SB-001`、`SB-002`；J1 `SALMON` → `SA-001`；
  中央 `SALMON BELLY` → `SB-455`（接自己 454，不变）。

### [2026-09-30-branch-list-remark-fields] 进出货：分店列表不显示备注编号 / 编辑分店记录把编号清掉

- **现象（用户反馈）**：① 中央勾选生成的编码出货给分店，分店进出货里**看不到货品编码**；
  ② 在 J1 编辑带编码的记录后，该编码**直接被清掉**。
- **根因（两者同一个）**：`StockInoutMapper.xml` 的 `listBranch` 查询**没取** `remark_number` / `product_remark_checked`
  两列（库里有值，如 J1 行 `SH-518`），Service `setRemarkNumber(str(r.get("remark_number")))` 永远得到 null →
  接口返回 `remarkNumber: null` → 前端显示 "-"/未勾选；且编辑草稿因此为空，保存时前端发 `null`/`false`，
  `updateBranch` 无条件写 `remark_number = #{...}` → **NULL 覆盖**。
- **修法**：① `listBranch` 补上这两列（治根因）；② 加固 `StockService.updateInout` 分店分支——
  客户端**两个字段都未提供**时保留原值，防其它客户端误清；前端取消勾选会显式传 `false`，仍可正常清空。
- **实测**：`GET /api/stock/inout?targetSystem=j1` 对该行返回 `remarkNumber=SH-518, checked=true`✓；
  编辑不带备注字段 → 编号保留 ✓；显式传 false/空 → 能清 ✓。

### [2026-09-30-branch-remark-own-sequence] 进出货/货品备注：分店自动生成编号被中央调拨继承号带偏

- **现象（用户反馈）**：中央把货（如 `SA-221`）调拨给 J1 后，J1 的进出货显示「进 SA-221」、货品备注也出现 `SA-221`
  （继承，符合预期）；但 J1 **自己进货**勾选「货品备注」自动生成的编号，却不是 J1 自己的序列 —— 实测（SALMON）
  中央已到 `SA-228`，J1 台账里最大号是继承来的 `SA-203`，于是 J1 下一个生成号是 **`SA-204`**，而不是 J1 自己的 `SA-001`。
- **根因**：2026-09-18（`2026-09-18-branch-remark-codes`）引入「中央调拨把编号继承给分店入库行」后，
  分店台账 `jXstockedit_data` 里混进了中央的编号，而自动生成 `StockService.generateRemarkCode` 对该表
  **不区分来源**、取全表同前缀 MAX，分店自己的序列因此被中央号码带偏。
- **修法**：生成时的「当前最大号」只统计分店**自己 mint 的编号**（`main_record_id IS NULL` 且为入库行 `in_quantity > 0`）；
  中央调拨继承的行（带 `main_record_id`）与消费该号的分店出货行（只有 out）都不计入；
  「避让在库」仍统计全量（避免与继承号撞号）。新增 `StockInoutMapper.remarkCodePoolOwn`，中央逻辑不变。
- **实测**：J1 连续两次进货自动生成 `SA-001` → `SA-002`（独立序列）；中央仍为 `SA-229`（接自己 228，不变）；
  J1 继承来的 `SA-201/202/203` 完好；出货选号/在库校验行为不变。白名单仅 backend 三文件 + 文档。

---
## 🗓️ 2026-09-28

### [2026-09-28-login-ip-ratelimit] 登录限速：IP 键可被伪造的 X-Forwarded-For 绕过 / 计数容器可被灌爆（用户实测「换设备也被拦」）

- **背景（用户实测）**：一台设备连续登录失败被拦后，**换一台设备同样被拦**。排查结论：拦截来自 `AuthController`
  的登录限速（15 分钟内 5 次失败 → 锁定 15 分钟，提示「登录尝试过多，请约 N 分钟后再试」），
  **键是客户端 IP、不是设备**：同一 wifi / 同一 NAT / 同一运营商 CGNAT 下的所有设备共用一个计数桶和一个
  封锁标记；且封锁检查在鉴权之前，锁定期内**正确密码也进不去**。新系统是 JWT 无状态
  （`SecurityConfig` STATELESS），全仓不存在 session/device 维度的门槛。
  **按用户决策保留「按 IP 为准」的封锁语义**（不改成按账号锁定），本次只修下面两个真缺陷。
- **缺陷 1（限速形同虚设 + 可被反向利用）**：`clientIp()` 取 `X-Forwarded-For` 的**第一个元素**，
  而生产 nginx 用 `$proxy_add_x_forwarded_for`（追加语义：客户端自己发的头留在最前面；
  `docs/OPS.md:167` / VPS_DEPLOY:646 / PRODUCTION_AUDIT:490 / nginx-ec2.sh:64），仓库无 real_ip/可信代理配置 →
  攻击者每次请求换一个假 IP 就是新桶，**猜密码次数不受任何限制**；反过来他还能填上受害者 IP，
  把某个人（或整个办公室）定向锁死 15 分钟。
- **缺陷 2（可被灌爆内存）**：`loginFails` / `blockedUntil`（忘记密码的 `ipRequests` 同样是）是裸
  `ConcurrentHashMap`，键由请求方决定、过期条目从不回收 → 轮换假 IP 头就能无限新增键，
  堆内存耗尽 = 整站不可用（比锁定更致命）。
- **修法**：① 客户端 IP 只信 nginx 覆写的 `X-Real-IP`（= `$remote_addr`，客户端给不出假值），
  且仅在直连方是本机/内网代理时才采用，否则退回 socket 对端地址；**不再读 XFF 第一个元素**。
  ② 新增 `security/BoundedExpiryMap`（条数封顶 1 万 + 到期自动回收 + 插入顺序淘汰），
  登录失败计数、封锁标记、忘记密码 IP 计数三处全部换用。③ 锁定/拒绝时打 `log.warn`（哪个 IP、锁多久），
  便于事后定位「全公司被锁」这类运维事件。前端零改动：错误契约不变（HTTP 200 + body `code:429`），
  `api/http.ts` 的拦截器已能展示该 message（改成真 HTTP 429 反而会让登录页静默无提示）。
- **补充（推 VPS 前查链路时发现，同批修掉）**：生产链路是
  `客户端 → Traefik(443) → kunzz-bridge(alpine/socat) → nginx:8080 → 后端`（VPS_DEPLOY 修订版步骤）。
  socat 是纯 TCP 转发、不改请求头，于是 nginx 的 `$remote_addr` 与它写的 `X-Real-IP` 都是**转发容器的私网 IP**；
  只信 X-Real-IP 的话，域名入口会把所有用户算成同一个 IP（= 全公司共用 5 次额度，推上去反而更糟）。
  所以 `clientIp()` 再加一层回落：反代链上取 `X-Forwarded-For` **从右往左第一个公网地址** ——
  真实客户端 IP 由最外层代理（Traefik）追加在最右，左边才是客户端自己发的（可伪造），
  因此既不能取第一个元素、也不能盲取最右一跳；直连入口（对端是公网地址）仍直接用 socket 对端、忽略全部请求头。
  内网/回环/链路本地/ULA 判定先做 IP 字面量正则、再交给 `InetAddress` 判（直接用后者遇主机名会触发 DNS，
  在公网接口上等于一个可被利用的慢查询）；IPv6 回环、ULA、IPv4-mapped 均已覆盖。
- **再补充（线上实测「同事被拦 → 我也被拦」后，按用户决策改分桶维度）**：现象是办公室同事连错密码被锁后，
  用户自己的设备同样被拦（实拍 `登录尝试过多，请约 14 分钟后再试`）。原因是办公室所有设备**共用一条出口 IP**，
  按 IP 分桶时那 5 次额度是**全公司共享**的 —— 这是「按 IP 为主」的固有副作用，与前面两个缺陷无关
  （改造前后行为一致）。用户决策后改为：**① 账号为主**（同一账号 5 次失败/15 分钟 → 锁该账号 15 分钟，
  提示「该账号登录尝试过多」；登录成功即清零）；**② 出口 IP 兜底**（同一 IP 累计 25 次失败/15 分钟才锁整网，
  专拦「拿一堆账号轮着试」的扫号器）。账号键去空白 + 转小写 + 截断 190 字符后再入内存。
  效果：一个人连错密码不再连累同网络的任何人，而「按 IP」的防扫描能力保留在兜底层。
  固有代价（记录在案）：账号锁是硬锁，锁定期内正确密码也被拒 → 知道某人邮箱的人可用 5 次请求把该账号锁 15 分钟，
  换来的是在线猜密码不被放行（Windows AD/银行同样如此）；解锁＝等 15 分钟或重启后端。
  若日后想改成「正确密码始终放行」的软锁，把 `login()` 里账号锁那段判断挪到 `authService.login()` 之后即可。
- **本轮验证 15 项全过**（账号维度）：同事连错 5 次只锁他自己（消息含「该账号」）、**同一出口 IP 我的账号 401 不受影响**、
  账号锁跨 IP 生效、账号名归一（空白/大小写）、成功登录清零计数、同 IP 用 25 个账号轮试才触发 IP 兜底、
  兜底不波及其它 IP、两种入口（直连/域名链）下轮换伪造前缀均无法换桶、把受害者 IP 写进伪造前缀仍能登录、
  边界（空账号名不崩 / v6 回环对端 / 无请求头）。
- **验证（不依赖数据库，直接驱动真实 `AuthController`，用代理伪造 HttpServletRequest）15 项全过**：
  入口①直连（对端=公网）：A 轮换伪造 XFF → 仍按对端分桶、第 6 次 429（改造前可无限尝试）；
  B 同出口 IP 第 6 次 429（用户现象语义保持）；B2 换真实出口 IP 不受影响；D 伪造 X-Real-IP 无效。
  入口②域名链（对端/X-Real-IP=172.18.0.5 转发容器）：G 同一真实客户端每次伪造不同前缀 → 不换桶、第 6 次 429；
  H 另一个真实客户端不受影响；I 把受害者 IP 写进伪造前缀 → 锁的是攻击者自己，I2 受害者 IP 仍可正常尝试；
  J nginx 直连反代（X-Real-IP 已是公网）按 X-Real-IP 分桶；K 整条链都是内网时兜底取最右一跳且稳定；
  M 无任何请求头不崩。边界：N/N2 v6 回环（`::1` 与展开写法）走反代分支、N3 非字面量对端不被当公网直连、
  N4 公网 v6 对端按对端分桶。另有界容器行为测试 9 项全过
  （TTL 到期回收 / 条数封顶 / 重写挪位 / 灌入 20 万键被压到上限内）。
- **部署**：只改后端源码。Windows 部署机（跑仓库里的 jar）`更新系统.bat` 后重启后端；
  VPS 是 `git pull` 后自行 `mvn package` 重建（VPS_DEPLOY 第 1101 行；脚本见 `kunzz-vps-update.sh`，
  备份 → 拉取 → 重建后端 → 重启 → 验证）。内存态计数重启即清零——
  被锁 15 分钟时重启后端可立即解锁（改造前后一致）。

---
## 🗓️ 2026-09-27

### [2026-09-27-schedule-pdf-incomplete] 排班导出的 PDF「表格不完整」——粘性表头按滚动位置画进了表格中部

- **背景（用户反馈）**：用户在 `/schedule?restaurant=J1` 导出 10 月 PDF（`schedule_J1_2026_10.pdf`）后
  发现表单不完整：表头「No./名字/手机号码/职位 + 日期」出现在表格中间，压住了 SERVICE LINE 的行，
  前面几行的人名直接看不见。用户判断「员工加多了才这样」——判断正确。
- **根因（读 vendor 源码 + 本机复现确认）**：html2canvas 的 `DocumentCloner` 会把**所有带滚动偏移的元素**
  的 `scrollTop/scrollLeft` 一起复制进克隆文档（vendor 里 `0===A.scrollTop&&0===A.scrollLeft||this.scrolledElements.push(...)`），
  并在克隆里原样还原。于是导出时 `.table-wrapper` 的滚动位置被照搬到克隆文档，
  克隆里的 `position: sticky` 表头 / `No.`+`名字` 字段列**按滚动后的位置绘制**：
  表头落进表格中部（正好盖住滚动前被表头遮住的那几行）、字段列横向平移。
  员工少时表格不满一屏、`scrollTop=0`，所以这个坑一直没暴露；员工一多、必须滚动才看得到全表，就必现。
- **修法（`Schedule.tsx` 的 `downloadPDF`）**：给表格的 html2canvas 调用加 `onclone`，
  在**克隆文档**里把 `#scheduleContainer` 的祖先滚动容器归零。`onclone` 在克隆文档还原滚动**之后**才执行
  （vendor `toIFrame` 里的顺序：`scrolledElements.forEach` → `onclone`），所以这里归零正好抵消，
  导出结果 = 未滚动时的完整表格；页面本身不滚动，用户看不到跳动。
  没改样式、没改 DOM（延续「1:1 截图、不 clone 不改样式」的原设计）。
- **验证（本机 headless Chrome + 仓库里真实前端产物 + 真实 html2canvas-1.4.1）**：
  mock 掉排班接口后加载真实 bundle、滚动表格到右下角再点「下载PDF」，四象限逐像素比对：
  ① 新产物·滚动后 vs 新产物·未滚动 = **0 差异**（修复后与「未滚动」完全一致）；
  ② 旧产物·未滚动 vs 新产物·未滚动 = 0 差异（未滚动时零回归，基准可信）；
  ③ 旧产物·滚动后 vs 新产物·未滚动 = **20.7% 像素不同**，且顶部 60px 表头灰占比 0（表头不在顶部）、
     左侧 500px 纯白占比 73%（字段列被横移）→ 稳定复现用户报的现象；
  ④ 导出前后 `.table-wrapper` 滚动位置全程不变（不跳页）。
  另用真实 schedule.css 单独搭 31 天 × 17 人复现页，确认修复后 SERVICE LINE 6 行（含原先被压住的第 4、5 行）全在。

---
## 🗓️ 2026-09-25

### [2026-09-25-schedule-align-old] 排班页对齐旧 PHP 系统（员工管理分组 / 多选 / 假期底色 / 批量输入 / 班次管理）

- **背景（用户反馈）**：用户把新版排班页与旧 PHP 系统（`kunzzgroup/backend/schedule_manager.php`）逐屏对比，
  指出 5 处没对齐。**排查中发现**：用户当时看的是 `localhost/kunzzgroup/...`（子目录部署），
  旧页面资源全是根路径（`/backend/css/schedule_manager.css`）→ 该 URL 下 CSS 404，
  看到的是"无样式版"旧页面，容易被误判为"旧版就长这样"。按站点根起一份
  （`php -S 127.0.0.1:8082 -t kunzzgroup`）才是旧系统的真实渲染。
- **① 员工管理弹窗**：旧版按部门分组，新版是平铺列表、无 No.、无人数计数、只有删除钮。
  对齐旧版 `displayEmployeesInModal()`：`SERVICE LINE / SUSHI BAR / KITCHEN` 分组标题行 +
  `当前人数/上限` 徽章（9 / 4 / 13，到上限变红）、组内独立编号、每行「编辑 + 删除」、
  工作区域显示为彩色 pill；表格改固定列宽（`tableLayout: fixed` + `colgroup`）让 6 列全部可见。
- **② 选格子跳位 / 取消不掉**：根因是行列换算用了 `cellRefs` 这个**只增不减**的 Map —— 换分店/换月后旧 key
  仍在，索引错位 → Shift 多选选到别的格子；且新版没有"非 Shift 点击清空选择"（旧版 `handleCellClick` 有），
  选上之后只能刷新页面。改为对齐旧版 `getEditableDateCells()`：每次现查现取
  `#scheduleContainer .grid-cell.grid-date`；ref 回调补删除（卸载清 key）；
  新增「非 Shift 点击清空」「Esc 取消」「点击网格外/弹窗外取消」。
- **③ 班次压在公共假期上，假期底色被顶掉**：旧版后端 `save_schedule` 写班次前会查该格是否公共假期，
  是则**保留 holiday 记录、把班次代码写进 notes**（前端据此渲染"假期底色 + 班次代码"）；
  新版后端只是裸 upsert，前端自动保存后又 `applyCellStyle(cell, code)` 清掉底色。
  修：`ScheduleService.upsertRecord` 补同样的假期分支；前端 `autoSaveCell` 改用**后端返回的记录**回填状态与样式。
- **④ 批量输入不落库**：旧版 `applyBatchInput` 对每个选中格都调 `scheduleAutoSave(cell)`；
  新版只 `markModified`，值停在页面上不进库。改为逐格自动保存，并在应用后清空选择。
- **⑤ 班次管理弹窗**：旧版表格为 `序号 / 班次代码 / 餐厅 / 开始时间 / 结束时间 / 操作`，每行「编辑 + 删除」，
  表尾还有**内联新增行**（代码 + 起止时间 + 绿色 ✓）；编辑时**班次代码不可改**，只改起止时间
  （后端 `update_shift` 也只 UPDATE 起止时间）。新版缺餐厅列、缺编辑、新增要走单独弹窗。
  修：前端补餐厅列（橙色）/编辑按钮/内联新增行/编辑时禁用代码输入；
  后端 `saveShift` 支持 update（新增 `updateShiftTime`，只改起止时间）。
- **验证（本机 8081 生产包，浏览器实测）**：
  ① 员工管理：`SERVICE LINE 6/9、SUSHI BAR 3/4、KITCHEN 8/13`，表宽 835 = 容器宽（无横向溢出），17 行各有编辑/删除；
  ② 多选：Shift 拖动 (89/9-22)→(90/9-23) 精确选中 4 格（不再跳位）；普通点击另一格 → 清空；Esc → 清空；
  ③ 在假期格（89 / 2026-09-05，MCPH）打班次 `B` → 自动保存后底色仍是假期色、文字 `B`，
     库里仍是 `holiday/MCPH` 且 `notes='B'`（测完改回 `D`）；
  ④ 批量选 2 格输入 `B` → 两格落库为 `shift/B`（测完改回 `D`）；
  ⑤ 班次管理：内联新增 `ZZ 07:30-15:45` 落库 → 编辑改成 16:20 生效、代码保持 `ZZ`（编辑框禁用）→ 测完已删除。
  **测试写入的数据已全部按原值恢复/清理。**
- **产物**：`backend/static/assets/index-CiTZNG_G.js`（替换 `index-BlCafDrt.js`）、
  `index.es-DuT1tenh.js`（替换 `index.es-DcXpsDe3.js`），CSS 哈希未变；`backend/target/inventory-backend-1.0.0.jar` 已重打包。

### [2026-09-25-name-whitespace-cleanup] 总库存有货、出货却提示「可用库存 0」——货品名里夹了两个空格

- **现象（用户反馈）**：J3 出货 `SK 0045 / OZEKI JUNMAI DAIGINJO JUNDAN JIKOMI 700ML`（价格 RM324）被拒：
  「库存不足！可用库存: 0，请求出库: 1」，但总库存页该货品明明显示 `1.000 / RM 324.00`。
- **根因**：货品名里 `JIKOMI` 与 `700ML` 之间是**两个空格**（HEX `...4D49 2020 3730304D4C`，肉眼与单个空格一样）。
  货品名在本系统里同时是"货品身份"，而 2026-09-24 起写入端会把连续空白折叠成单个空格
  （`common/ProductName.java` 挂在 `StockInoutRequest` 等构造器上），**出货库存校验仍按 product_name 逐字节比对**
  （`availableStockBranch/availableStockCentral`）→ 规范化后的名字匹配不到 1 月录进来的历史行 → 可用库存算成 0。
  总库存页与价格下拉用的是"原样名字"，所以出现「看得到有货、出不了货」。这与 9/19 SURUME IKA 的裂行是同一类，
  区别是那次裂成两行（看得见），这次直接卡住出货（看不见）。
- **为什么只卡这一条**：全库扫描确认，名字带不可见空白的行共 4 个名字 146 行，**只有 OZEKI 这条净库存不为 0**；
  另外 3 个（`EGG  ( FREE )`、`HALF CUT  NORI`、`HALF CUT  NORI FUDO`）净库存为 0，属未爆的雷 ——
  一旦有进货（按规范化名字写入）就会当场裂成两行。9/24 那份 `fix_surume_ika_tab_20260924.sql` 是按货品写死的，没覆盖它们。
- **处理（只清洗数据，不动查询代码）**：查询端做空白兼容会让 `product_name` 索引失效、并掩盖数据漂移，
  而写入端已经规范化，所以按 9/24 既定口径清历史：新增 `fix_name_whitespace_20260925.sql`(仓库根目录)，
  覆盖全部 16 张表（中央/分店流水、分店台账、手机台账、货品主档、改价日志、总库存缓存、最低库存），
  4 个名字统一成单空格版；唯一键表（`jXstocklist_total`、`stock_minimum_settings`）先合并再改名；
  事务包裹、BINARY 精确匹配、不改 `updated_at`/`last_updated`、可重复执行。
- **验证（本机生产副本 `kunzz_deploy` 的完整拷贝上实跑，两遍）**：
  ① 修复前 16 张表异常名字 146 行（stockinout 65 / j1stockinout 13 / j1-3stockedit 11+9+28 / 手机台账 13 /
  主档 2 / 改价日志 1 / 三个缓存各 1 / 最低库存 1）→ 修复后 **全 0**，NBSP/全角空格/零宽空格等更狠的 HEX 扫描也全 0；
  ② 出货校验（规范化名 + RM324）从 **0.000 → 1.000**，价格下拉同样返回 `324.00 / 1.000`，总库存仍是**一行** `1.000 / RM 324.00`；
  ③ 各表行数 before=after（16/16 一致，没有行被吞）；四个系统净库存与总额**分文不变**
  （central 6047.689 / RM 90,821.77、J1 3341.766 / RM 32,040.00、J2 2758.740 / RM 29,788.27、J3 2815.748 / RM 47,172.75）；
  ④ 第二遍执行残留仍为 0（幂等）。
- **上线（2026-09-25 晚，已在生产执行并验证）**：服务器 `curl` 从 GitHub raw 取脚本到 `/opt/backups/`
  （sha256 `b734f5f3…`），`mysqldump` 备份后 `sudo mysql u690174784_kunzz < fix_name_whitespace_20260925.sql`；
  复核 `j3stockedit_data` 该行名字 **42 字节（双空格）→ 41 字节（单空格）**，**用户复测出货成功**。
- **过程中的三个坑（记下来免得再踩）**：
  ① 第一次「跑了脚本却没用」，是脚本根本没上传到服务器（`ls /opt/backups/...` → No such file），
     那份「自检第 5 节全 0」来自别的库。**最快的自检是第 0 节（执行前快照）：全 0 就说明库选错了**（正确的库这里必然非 0）；
  ② 中途一度把「用主档原样名字直接比台账」得到的 1.000 当成通过 —— 那是假阳性：后端会先把请求名规范化
     （`ProductName.normalize`）再比，两边都带双空格时当然"相等"。**验证必须复刻后端的确切口径**（脚本第 5 节 ③）；
  ③ 长 HEX 串在截图里会被 OCR 吃掉字符（把 42 字节看成 41）→ 核对用 `LENGTH()`，不要靠数空格。
- **复发防护**：脚本幂等，**以后每次重新导入旧 dump（如 `database/u690174784_kunzz.sql`）后重跑一遍**即可；
  日常不要手打货品名（从「货品种类」选），改名走「货品种类」编辑（会级联历史）。本机 `u690174784_kunzz`（9/17 旧副本）
  同样带双空格，需要时把库名换掉跑同一条命令。
- **防再犯指引（新增 `docs/PRODUCT_NAME_RULES.md`）**：给一线（一货一名一写法 / 不手打、不从 Excel·发票·微信复制 /
  出不了货先 F5 再报编号，别自己改名删记录）与管理员（**每月+每次导入 dump 后的例行体检 SQL**、
  异常名字的两种修法、出货被拦的三步排查〔名字字节→库在哪张表→请求的 system〕、验证方法论〔必须复刻后端规范化口径，
  端到端用真实 API 打一笔〕、可选加固）两套规矩。体检 SQL 已在事故数据与清洗后数据上双向验证：
  能抓出双空格 4 个名字与制表符版 `SURUME IKA<Tab>P`，清洗后的库返回空。
- **临时自救（不想等脚本时）**：在「货品种类」把该货品**点开保存一次**即可 —— 后端会规范化名字并触发改名级联
  （`ProductRenameService.cascade`，`WHERE product_name = BINARY 旧名`），台账历史一起改成单空格，随后即可正常出货。

---
---
## 🗓️ 2026-09-24

### [2026-09-24-schedule-restaurant-sync] 侧边栏点 J2，页面仍是 J1 的员工（地址栏是 J2）

- **现象（用户反馈）**：在排班页点侧边栏 `J2 (PARADIGM MALL) → 员工排班表`，地址栏变成
  `?restaurant=J2`，但标题还是 `员工排班管理系统 - J1`、右上角选择器是 J1、表格是 J1 的员工。
  员工手机记录页（`/phone`）同样。
- **根因**：两个页面的分店只在**挂载那一刻**读一次 `window.location.href` 的 `?restaurant=`。
  侧边栏走的是 `navigate()` 前端路由跳转（不刷新页面），路径 `pathname` 没变、只有查询串变了，
  React 复用同一个组件实例，`restaurant` state 停在 J1 → 取数也一直按 J1 取。
  （同一类坑仓库里已有记录：`RemarkAnalysis.tsx` 注释「必须用响应式来源」。）
- **修复**：
  - `Schedule.tsx`：`restaurant` 改为从 `useSearchParams()` 派生（URL 是唯一来源），
    改分店走 `setSearchParams(..., { replace: true })`；缺参数/非法值仍补成当前分店。
  - `Phone.tsx`：同上。两处都不再用 `window.history.replaceState`——
    直接改地址栏不会通知路由，下一次侧边栏点击会读到过期 location。
- **验证（本机，浏览器实测）**：mock API(8081) + `npm run dev`(5174) 复现原 bug（URL=J2、内容是 J1）；
  改完同一次点击 → 标题/选择器/员工都变 J2（J2-CAROL NG、J2-DAVID WONG）。
  再用 `cp -rf dist/* backend/static/` 后的**生产包**（`index-BlCafDrt.js`，
  经静态服务 + /api 代理）点一遍，同样正确切到 J2；手机记录页按路由切 J1↔J2 也跟随正常。
- **产物**：`backend/static/assets/index-BlCafDrt.js`（替换 `index-RD6T2QDl.js`）、
  `index.es-DcXpsDe3.js`（替换 `index.es-Dthys-hB.js`），CSS 哈希未变。

### [2026-09-24-product-name-consistency] 总库存-中央 出现两行同一个货品（PI 0034 / SURUME IKA P）

- **现象（用户反馈）**：`/records` 总库存-中央 第 190、191 行都是 `PI 0034 / SURUME IKA P / Packet / RM 18.00`，
  库存分成两行 5.00 与 24.00（真实合计 29）。
- **根因（两层）**：
  1. **名字里夹了制表符**：中央流水 `stockinout_data` 里 184 行是 `'SURUME IKA<Tab>P'`（老 PHP 系统导进来的），
     2026-09-19 起新录入的是 `'SURUME IKA P'`（普通空格）。货品名在本系统里同时是"货品身份"——
     总库存 SQL `GROUP BY product_name`、Java 合并键（name+code+spec）、前端 `mergeSummaryItems`（按名 trim+小写）
     都按原样字符串分组，Tab 与空格分得开，于是同一条货品各自累计库存；
     而 HTML 渲染把 Tab 折叠成空格，页面上肉眼完全一样。
  2. **台账改名没有同步历史**：2026-09-19 09:45 有人在「货品种类」把台账 `stock_data` id=415 的名字
     从 Tab 版改成空格版（`updated_at = 2026-09-19 09:45:43`，与 9/17 的 dump 对照可证），
     流水里那 184 行仍是 Tab 版；57 分钟后第一笔新入库（入库 38）用的就是新名字 → 从此裂成两份库存。
- **数据修复**：`fix_surume_ika_tab_20260924.sql`（12 张表共 1053 行统一成空格版；事务包裹、可重复执行、
  不改 `updated_at`，避免把 1000+ 行历史刷成"今天改的"）。已在生产备份的完整副本上验证：
  中央 2 行 → 1 行 **29.000 / RM 522.00**，各系统总额分文不变（中央 RM 90,821.78）；
  顺带发现 J2、J3 也是双行（J2 9+42、J3 34+24），一并修好。**该脚本待在生产执行。**
- **代码改动（防复发）**：
  - 新增 `common/ProductName.normalize()`：HTML 实体解码 + 所有空白（Tab / 换行 / 不换行空格 / 全角空格 /
    零宽空格）折叠成单个半角空格。挂在写入端：`StockInoutRequest`、`StockDataRequest` 的紧凑构造器，
    `StockProductService` 新建/编辑/改价日志，`MobileStockService.normalizeName`。
  - 新增 `ProductRenameService.cascade()`：改名时把历史一起改（中央流水 / 分店流水 / 分店台账 / 手机台账 /
    手机版总库存缓存 / 最低库存 / 改价日志；带唯一键的表用"先合并数量 → 删旧名行 → 再改名"）。
    挂在「货品种类」编辑（这才是 9/19 那次的触发点）和「维护 → 重命名产品」两处 ——
    后者原来只改中央流水（JPA 全表扫描逐行 save），分店/台账/最低库存/改价日志全没跟上，改完反而多裂出几份。
- **验证（新代码真跑 + 真实接口）**：把测试副本的台账名字还原成 Tab 版（= 事故前状态），
  再用「货品种类」接口改名 → 116 行流水与 8 张关联表全部同步、Tab 残留 0，总库存合并成一行 29.00；
  进出货接口传带 Tab 的名字 → 入库即被规范化成空格；维护页改名 → 流水 + 台账 + 最低库存 + 改价日志一起改。
- **本机跑法**（09-23 那条记录说本机没 Maven、跑不了 `mvn package`）：Maven 在
  `C:\temp\mvn\apache-maven-3.9.9\bin\mvn.cmd`，用 `mvn -o compile` 编译、
  `mvn -o spring-boot:run -Dspring-boot.run.arguments="--server.port=8091 --spring.datasource.url=..."`
  可直接跑起来（不必打包 jar）。

## 🗓️ 2026-09-23

### [2026-09-23-cost-supply-j2j3] 成本仪表盘：J1 的「供应→J2 / 供应→J3」恒为 0.00

- **现象（用户反馈）**：`/cost` 选 J1、范围 2026-09-01～09-23，「供应→J2 (RM)」「供应→J3 (RM)」都显示 RM 0.00；
  这两张卡还参与总成本：`实际总成本 = 上期库存 − 本期库存 + 记录成本 − (供应→J2 + 供应→J3)`，
  所以它们恒为 0 时 J1 的总成本也偏高。
- **根因**：接口 `/kpi/supply` 读的是 `j1_supply` 表（`KpiMapper.listSupplyBetween`），
  而这张表在库里始终是空的（线上 dump 与本地 dump 的 `j1_supply` 段都只有建表语句、**零条 INSERT**），
  且**本仓库没有任何写入方** —— 全仓搜索 `j1_supply` 只有那一处 SELECT + 两份 dump 的建表语句。
  旧系统里这张表同样是空表，真正算供应值的是旧站 `backend/costapi.php` 的 `get_supply`。
- **正确口径（照旧站 `get_supply` 抄）**：从**中央** `stockinout_data` 取 `target_system='j2'/'j3'` 的**出库**记录，
  逐条 `ROUND(out_quantity × price, 2)` 后累加（旧站注释说「与发票导出口径完全一致，用分累加避免浮点误差」）。
  该值与各分店自己 `jXstockinout_data` 的入库额互为镜像（实测 2026-08 中央→J2 出库 23432.77 = J2 入库 23432.77）。
- **改动**：`KpiMapper.xml` 的 `listSupplyBetween` 改为查中央 `stockinout_data`。
  `deleted_at IS NULL` / `out_quantity > 0` 是新系统的统一口径 —— 旧站这个接口漏了 `deleted_at IS NULL`
  （同一份旧代码里 `stocklistapi.php getSupplyTotal` 是有的），新系统照统一口径过滤，
  故与旧站可能存在小数级差异（软删记录，全年 j2 1333.50 / j3 1431.00）。
  `KpiMapper.java` / `KpiService.java` 只改注释（原文写「J1 供应给 J2/J3」，实际是中央供应）。
  前端 `Cost.tsx` 无需改动（本来就调 `/kpi/supply`、按 j1 显示这两张卡）。`j1_supply` 表保留不动，只是不再读它。
- **验证（本地跑打好的 jar + 真实登录调接口）**：`/api/kpi/supply?startDate=2026-09-01&endDate=2026-09-23`
  → `{"supply_to_j2":15497.66,"supply_to_j3":13297.78}`（改前两值恒 0）；2026-08 全月 → `23432.75 / 24429.03`。
- **产物**：本机**既无 Maven 也无 JDK 21**（只有 java/javac 24），跑不了 `mvn package`。
  本次只有 mapper XML 这一个资源变了（Java 改动是纯注释，字节码不变），
  于是把新 `KpiMapper.xml` 直接替换进现有 `inventory-backend-1.0.0.jar`（`BOOT-INF/classes/mapper/KpiMapper.xml`），
  对运行时等价于重新打包，已用该 jar 起服务实测通过。**今后有人装回 Maven 时，建议重新 `mvn -DskipTests package` 复核一次。**

### [2026-09-23-hire-contact-links] 招聘列表：点邮箱去 Gmail、点电话去 WhatsApp

- **需求（用户反馈）**：`/hire` 招聘申请列表的「联系方式」列原本是纯文本，HR 要联系应聘者得手动复制邮箱到 Gmail、
  复制号码到 WhatsApp。改成：点邮箱 → 打开 Gmail 写信页，点电话 → 打开 WhatsApp 会话。
- **改动（只动 `Jobs.tsx` 与 `hire.css`）**：新增两个纯函数 `gmailComposeUrl()` / `whatsappUrl()`：
  - 邮箱 → `https://mail.google.com/mail/?view=cm&fs=1&to=<邮箱>`。**刻意不用 `mailto:`** ——
    `mailto:` 拉起的是系统默认邮件客户端（HR 电脑上多半没配），Gmail 才是实际在用的邮箱。
  - 电话 → `https://wa.me/<区号><本地号>`，两端都只取数字：本地号去掉国内拨号前缀 `0`，
    区号兼容 `+60` / `60` / `0060` 三种写法（去掉 `00` 国际前缀）。于是截图里那条
    `+60 0104381189` → `wa.me/60104381189`，与本仓库官网侧边栏既有的 `wa.me/60135535355` 写法一致。
    号码为空时不渲染成链接、退化为纯文本，不会生成打不开的死链。
  - 列表单元格的链接加 `display:block`（`<a>` 默认 inline，不加这行 `cell-ellipsis` 的省略号会失效）；
    悬停时邮箱变主题橙、电话变 WhatsApp 绿。
  - 顺手统一了**详情弹窗**：弹窗里邮箱原来也是 `mailto:`、电话是纯文本，一并改成同样的 Gmail / WhatsApp 链接 ——
    同一个页面两处口径不一致会让人以为弹窗坏了。
- **验证（真实浏览器跑已提交的 `backend/static` 产物，不是只看代码）**：起静态服务 + mock 掉 `/api` 接口，
  本地注入 token 进 `/hire`，页面渲染出截图里那条真实记录（高雪宁 / kxn1102@gmail.com / +60 0104381189），
  **实际点击**两个链接：邮箱新标签落到 Gmail 写信页（未登录 Google 时跳登录页，`continue=` 里仍是写信 URL），
  电话新标签经 `wa.me` 302 到 `api.whatsapp.com/send/?phone=60104381189`（号码正好正确）。
  共 11 项断言全通过，无运行时错误、无 404。
- **产物**：前端源码改动后重新 `npm run build`，新 hash 资源已同步进 `backend/static`
  （`index-K70lqb3v.js` / `index-BTOT-EGs.css` / `index.es-Bk6oXfqF.js`，旧 hash 文件已删）。
  `backend/target/*.jar` **不需要**重新打包 —— 该 jar 内不含 `static/`（实测 `unzip -l` 命中 0 条），
  后端是 `WebConfig` 从磁盘 `backend/static/` 伺服的。

### [2026-09-23-hire-claim-transfer] 招聘列表：HR 认领应聘者 + 转交（防止两个人重复联系同一位）

- **需求（用户）**：HR 部门 3 个人共用一个应聘者池。谁点开某位应聘者的详情，这条就归谁处理，
  其他人不能介入（只读、联系方式点不了）；接手的人可以把这条转交给另一位 HR，并能查「谁在什么时候转交给了谁」。
- **交互口径（用户拍板）**：打开详情即认领（不是点按钮）；被别人认领后能看全部信息但联系方式不可点；
  本人可释放/转交，老板（`account_type=special`）可强制接管；转交历史写进 `operation_logs` 并在弹窗显示。
  另外**认领不自动改状态** —— 认领发生在「打开详情」这个轻动作上，自动把 0→1 会让「沟通中」失真。
- **为什么不用手工维护 HR 名单**：`users.account_type` 枚举里本来就有 `'hr'`，库中正好 3 个
  （NG E CHING 吴沂芩 / WONG HUI HUI / SOH ZHI ZEEN，职位都是 JUNIOR HR EXECUTIVE）—— 与「HR 三个人」对上。
  转交名单 = `account_type IN ('hr','special')`。
- **数据模型**：`job_applications` 加 `handler_id`（判定「是不是我」的唯一真相，NULL=未认领）、
  `handler_name`（显示名快照，HR 改昵称/离职后仍显示得出人）、`claimed_at`。
  列名用 `handler_name` 而非 `handler`：**`handler` 是 MySQL/MariaDB 关键字，裸用有踩雷风险**。
  老数据三列全 NULL = 全部「未认领」。DDL 追加在 `add_new_tables.sql` 第 13 节（`information_schema` 探针 + `PREPARE`，幂等）。
- **并发安全**：认领/转交/释放走 `SELECT ... FOR UPDATE` 悲观行锁（`JobApplicationRepository.findByIdForUpdate`，
  与 `MobileStockMapper` 的 HIFO 行锁同一套路），在一个事务里读-判断-写。两人同时点开同一条时后到的事务等锁，
  拿到锁后读到「已有处理人」→ 返回 409/`claimed=false`，**不会互相覆盖**。
- **接口**：`POST /applications/{id}/claim|transfer|release|takeover`、`GET /applications/handler-options|{id}/logs`。
  `force`（强制接管/释放）**完全由后端按登录用户 `account_type` 判定，前端传不了**；转交目标必须是 hr/special。
  `updateApplication` 加归属校验：已被别人认领时非处理人改不动（纵深防御，直接调 API 也一样）。
- **顺手堵住一个既有的越权口子**：`PagePermissionInterceptor` 的前缀映射表原本**漏了 `/api/applications/`**，
  也就是任何登录用户都能 `PUT` 招聘申请。已补 `→ "hr"`（GET 不拦；官网投递 `POST /api/applications` 无 principal，仍放行）。
- **顺手修好弹窗里一批「本来就失效」的样式**：antd `Modal` 是 portal 到 `body` 的，不在 `.hr-root` 内，
  而 `--border-color` / `--primary-color` / `--text-muted` 只定义在 `.hr-root` 上 —— 所以弹窗里
  `.hr-section-title` 的分隔线、`.hr-modal-link` 的主题橙、`.hr-modal-label` 的灰色**一直是解析为空、没生效的**。
  给弹窗根节点补了一份同名变量（`.hire-modal`）。
- **前端**：表格加「处理人」列（未认领 / 我 / 别人）；弹窗顶部三态横幅 + 「转交给…」下拉 + 「释放」/「强制接管」；
  联系方式（列表与弹窗）对非处理人**不可点**；非处理人的状态下拉/备注/保存全部禁用；
  弹窗底部「跟进记录」时间线。实时用 `useRealtime` 新增的可选 `events` 参数订阅 `application_changed`
  （**没有复用 `stock_changed`** —— 那会让 7 个库存页在 HR 认领应聘者时无谓刷新）。
  实时刷新**保留当前页且静默**（原 `fetchData(1)` 会把正在看第 3 页的人踢回第 1 页）。
- **验证（本机真跑，不是只看代码）**：
  ① 让仓库自己的 `deploy-ec2.sh` 期望的路径派上用场，装了 Maven 3.9.9 到 `~/tools`，
     `mvn -DskipTests package` BUILD SUCCESS（203 个源文件），用**新 jar** 起本地服务 + 便携 MariaDB 实测。
  ② **接口层 16 项**：认领幂等、第二个 HR 认领返回 `claimed=false` 且不覆盖、越权改/转/释放全部 409、
     转交后原处理人被拦、转给非 HR 400、转给自己 400、非老板强制接管 403、老板接管/释放成功、
     跟进记录落库正确、转交名单排除自己。
  ③ **并发 8 轮**：两个 HR 同一瞬间认领同一条 → **8/8 轮都只有一个成功且处理人未被覆盖**。
  ④ **真实浏览器两个会话 27 项**：A 打开详情自动认领→横幅「由你处理」；B 看到处理人「阿娃」、
     那条邮箱不可点、弹窗「由 阿娃 跟进中，你只能查看」+ 保存禁用 + 无任何可点联系方式 + 备注只读、
     点别人的状态徽章不弹修改框；A 转交 ELAINE 后 B 刷新即变可编辑。
  ⑤ **实时 10 项**：A 认领后 **B 不刷新**，列表处理人自动变成「阿娃」；弹窗 CSS 变量修复后各项 computed style 正确。
- **产物**：这次真的改了 Java，所以 `backend/target/inventory-backend-1.0.0.jar` **已重新打包**（72M）；
  前端 `npm run build` 后同步进 `backend/static`（`index-BsUHgju6.js` / `index-Cv3r_wL.css` / `index.es-Cg2LfVUQ.js`）。
- **上线注意**：`add_new_tables.sql` **必须在重启后端之前**跑完，否则新代码查不存在的列会直接报错；
  回滚 = 换回 `app.jar.bak` + 重启（新列留着不影响旧代码）。

### [2026-09-23-hire-claim-transfer] 后续调整：转交不再锁死 + 去掉联系方式后的提示词（用户试用后反馈）

- **用户反馈**：① 「任何工作人员都能去点击转交功能，不要锁死」；② 去掉邮箱/电话后面那串「（由他人跟进，不可联系）」。
- **改动 ①：转交对所有登录用户开放。** 原来 `JobService.transfer` 要求「你必须是当前处理人（或老板）」，
  非处理人点转交会被 409 拒绝 —— 处理人休假/转岗时这条就被卡住了。现在移除了这个归属判断，
  任何能看到招聘列表的人都能把一条申请转给别人，谁转的、从谁转给谁都会写进跟进记录
  （`阿娃 转交 转交给 ELAINE（原处理人 SOH ZHI ZEEN）`）。
  前端同步：详情弹窗里「转交给…」下拉不再只在「这条归我」时出现，不是处理人也显示；「释放」仍只给本人（未改动）。
- **保留的三条护栏**（用户没提要放开，且与「防止两个人重复联系」直接相关）：
  转交目标仍必须是 HR/老板（`account_type in (hr,special)`）、不能转给自己、
  以及**编辑权仍只归处理人**（非处理人改状态/备注仍 409）。
  另外新增一条：选中的就是当前处理人 → 直接提示「该申请已经由 X 处理」，不再写一条
  「转交给 X（原处理人 X）」的荒唐记录（这是上一版实测时发现的）。
- **改动 ②：移除「（由他人跟进，不可联系）」文案。** 只去掉了这串后缀，联系方式对非处理人**仍然不可点**
  （保持 `contact-locked` 的淡化样式与列表里的 title 提示），没有改变「别人不能从这里直接联系应聘者」的行为。
- **验证（重建 jar + 重启本地服务后实测）**：ELAINE（非处理人）成功把阿娃名下的申请转交给 SOH；
  阿娃（已不是处理人）再转回给 ELAINE；三条护栏与编辑权 409 均仍然生效。
  浏览器里以非处理人身份登录，确认弹窗顶部确实出现「转交给…」下拉、没有「释放」、
  且邮箱行只显示 `lailai.wong@example.com`、电话行只显示 `+60 0165551234`（旧提示词已从产物中消失）。

---
## 🗓️ 2026-09-18

### [2026-09-18-stockrecords-silent-refresh] 总库存：别人保存后改为静默更新，不再跳回顶部 / 清空筛选

- **需求（用户反馈）**：同事A在做数据时，同事B在总库存检查货品；A 一保存，B 的页面就自动刷新，
  **看到一半被弹回顶部**，搜索关键字和类型筛选也没了。要求的不是「停止更新」，
  而是「数据照常更新、但整个过程没感觉」。
- **根因（三处，都在 `StockRecords.tsx` 的 `load()` 里）**：
  1. **跳顶部的真正原因**：`setLoading[sys]=true` 会把 tbody 换成单行「加载中...」，
     `.table-scroll-container`（`styles/stocklist.css:383` 的 `overflow-y:auto` 滚轮区）内容高度瞬间小于视口，
     浏览器把 `scrollTop` **夹成 0**，数据回来后停在顶部 —— 不是「刷新」本身，是占位把表格高度抽空了
  2. `setFilters[sys]=''` / `setTypeSel[sys]=new Set()`：B 打的搜索关键字、选的类型卡被清空
  3. `openVariants` 存的是后端行号 `no`，刷新后行号整体位移 → 展开的「多个单价」明细挂到别的货品上
- **做法（纯前端，不新增任何 UI）**：`load(sys, opts)` 增加 `resetFilters` / `silent` / `keepScroll` 三个可选项，
  **默认值 = 旧行为**，所以挂载、URL 初始化、`switchSystem`、导出等调用点一行未改；
  只有实时回调改走静默通道：`load(system, { resetFilters:false, silent:true, keepScroll:true })`
  - `silent` 不设 loading（表格不塌陷）—— 主修复；`keepScroll` 另把 `scrollTop` 存进 ref，
    由 `useLayoutEffect([data])` 在渲染后还原（极端情况的补网）
  - 刷新时按**货品名**迁移 `openVariants`（`carryVariantKeys()`），明细跟着货品走
- **踩坑（值得记）**：迁移函数最初写成 `setOpenVariants(prev => carryVariantKeys(rowsRef.current[sys], ...))`，
  updater 要等下一次渲染才执行，那时 `rowsRef` 已被改成**新**数据 → 等价于拿新行做迁移，展开永远被清掉。
  浏览器实测抓到了这个 bug（展开明细在刷新后消失），改为在 setState 之前把旧行存进局部变量后才通过
- **验证（mock 后端 + mock `/ws/realtime`，真实浏览器操作）**：

  | 场景 | 结果 |
  |---|---|
  | 滚到 400 后收广播 | `scrollTop` 400 → 400；无一次滚动事件；MutationObserver 全程 0 次「加载中」；数字 10.000 → 11.000（确认是真更新，不是冻住） |
  | 搜索「MOCK-PRODUCT-00」后收广播 | 关键字保留、仍显示 9 条（筛选未被清） |
  | 选中 Kitchen 类型卡后收广播 | 卡片仍激活、`显示记录 20` 不变、冰箱分类列还在 |
  | 展开「多个单价」+ 行号整体位移（插/删一行） | 明细仍挂在同一货品（MOCK-PRODUCT-019，序号 20 → 19 说明行号**确实**位移了） |
  | 刷新前后给 DOM 打标记 | 标记全部存活 → 表格容器/tbody 没有被重建 |
  | 切换系统（中央 → J1） | 搜索框与类型筛选仍会被清空（原有行为未被改坏） |

  另一处记录：`useRealtime` 的节流/防抖参数未改，仍是最多 3 秒一次 + 1 秒尾部补刷。
- **后端、数据库**：未改动。仍照常广播 `stock_changed`，如何响应由前端决定。
- **已知边界**：A 的操作若真的新增/删除/清零了货品，列表行数与排序位置本来就会变（数据变了，
  不是刷新的锅）；能保证的是不再闪、不再跳顶部、不再清输入。后端广播固定发 `system:"all"`，
  所以看中央时别人写 J1 也会触发一次静默刷新（中央的 J1/J2/J3 供应值本就依赖 J1 数据）。
- **同类页面（本次未改，留待后续）**：`MobileRecords.tsx:124`（电话版-记录）、
  `StockSot.tsx:256`（货品异常）与总库存一样是无保护调用，收到信号就整表重载
- **部署**：只用 `npm run build` 重新构建前端并 rsync 到 `/var/www/admin/`；不用重建后端、不用动数据库

---
## 🗓️ 2026-09-17

### 9. 移除冰箱分类的「停用」功能

- **需求（用户反馈）**：停用功能一并去掉
- **为什么可以直接去掉**：有了「删除 + 级联清除引用」之后，停用是多余的 —— 不想再用某个冰箱，
  真正要做的就是把它从货品上摘掉（删除时会问、并列出影响多少个货品），而不是留一个"看不见但还在"的分类
- **实现**：
  - 前端：面板里每块的「停用/启用」按钮移除；`api/index.ts` 的 `setFreezerCategoryActive` 移除；
    `useFreezerCategories` 不再按 `is_active` 过滤（**能出现在面板上就一定能选**），也不再需要 `includeInactive` 参数
  - 后端：`PUT /{id}/active` 接口与 `FreezerCategoryService.setActive()` 移除；
    `list()` 不再有 `includeInactive` 参数（全部返回）；`create()` 里"同名已停用项则恢复启用"的分支随之简化
  - 面板提示文案同步改为「数字 = 有多少货品在用；🗑 = 删除」
- **数据**：`freezer_categories.is_active` 列保留（无害的遗留列，值恒为 1），未做 drop —— 删列是不可逆操作，
  没必要为一个已经没人读的字段去动表结构
- **移除前核对**：库里 18 个分类全部 `is_active=1`，没有任何分类处于停用状态，
  所以去掉这个功能不会让谁"消失且救不回来"
- **验证**：面板 18 个分类块 / 18 个拖拽手柄、面板内已无「停用/启用」按钮（只剩 🗑 图标按钮）；
  `GET /api/stock/freezer-categories` 去掉 `all` 参数后仍 200、返回 18 项且顺序不变；`PUT /{id}/active` 已 404；
  前端构建通过、后端重新打包并重启、无 JS 报错

### 8. 冰箱分类排序改为拖拽（原「↑↓ 点一下挪一格」太鸡肋）

- **需求（用户反馈）**：调整冰箱分类顺序要用拖拽，别用点上下箭头 —— 18 个分类里把最后一个挪到第一位要点 17 次
- **实现**：
  - 每个分类块左侧加 ⠿ 拖拽手柄，按住拖动；**拖动过程中本地顺序实时跟手**（被拖的块抬起来：琥珀描边 + 阴影 + 轻微放大，
    其余块即时让位，序号也实时重排），**松手才提交**
  - 只以手柄为拖动起点 —— 分类块里有可编辑的名字输入框，整块可拖会和选中文字/输入框抢焦点
  - **踩坑（重要）**：一开始用 `setPointerCapture` 把 move/up 绑在手柄上，实测拖到一半就断、松手也不提交。
    原因是拖动中列表会重排、手柄所在的 DOM 节点被移走，Chrome 这时会释放指针捕获。
    改为**拖动期间把 `pointermove/pointerup/pointercancel` 挂到 `window` 上**（拖动状态放 ref，
    监听只在开始拖时注册一次）后正常
  - 4px 位移阈值：单纯点一下手柄不算拖动，不会误改顺序
  - 拖动期间 `document.body.userSelect = 'none'`，否则鼠标划过其它分类的名字会选中一片文字
  - 手柄加 `touch-action: none`：否则触屏上拖动会被当成页面滚动
  - 用 Pointer 事件而不是 HTML5 drag：鼠标和触屏都支持，也没有原生拖影的锯齿感
  - 键盘兜底：手柄聚焦后 ←→ 挪一格（不占界面，给键盘用户留条路）
  - 「↑↓」两个小按钮已移除；底部提示同步改为「拖动手柄可以调整位置」
  - 后端零改动：`PUT /reorder` 本来就收有序 id 数组
- **验证（puppeteer 真拖，测数据已还原）**：
  - 把第 1 个分类拖到末尾：拖动中序号实时跟手（第 17 位 → 第 18 位）、松手后刷新页面顺序仍然一致（**已落库**）
  - 无 JS 报错；拖拽期间截图确认被拖块高亮、其余块让位

### 7. 冰箱分类按钮重新设计 + 修掉全站按钮 hover「看不见字」的老问题

- **需求**：货品种类页新加的「冰箱分类」按钮不好看，hover 也要优化
- **根因（顺带挖出一个全站性问题）**：`styles/media.css` 里的 `.btn` / `.btn:hover` / `.btn-danger` 等
  **完全没有页面作用域**（其它页面都写成 `.<xx>-root .btn`），而 Vite 会把所有 CSS 打进同一个文件，
  于是这几条全局规则污染了全站按钮。它给 `.btn:hover` 刷上「橙底 `#f98500` + 橙色光晕 + 上浮 2px」，
  再叠加 `index.css` 的 `.btn-default:hover { color: #ff5c00 }`（两者优先级相同、后者只管文字色）
  → **橙字压橙底，hover 时文字几乎看不见**。`btn-default` 在菜单/货品备注/分店/回收站/招聘/媒体等页都在用，
  所以这是全站性问题，不只冰箱按钮
- **实现**：
  - **全站修复**（`index.css`）：`.btn-default:hover` 补上自带背景 + 同色系柔和光晕 + 上浮 1px。
    自带背景是关键 —— 与 media.css 的 `.btn:hover` 优先级相同，靠打包顺序取胜，从而不再被刷成橙底
  - **冰箱按钮专属设计**（`stockproducts.css`，作用域限定 `.sp-root`，不影响其它页面）：
    - 常态 = 淡奶油底 `#fff8ec` + 琥珀描边 `#f6d9a8` + 琥珀雪花图标 + 深棕字 `#92400e`。
      一眼看得出是可点按钮，又用「浅色描边」与相邻两个实底主操作（添加新记录=绿 / 保存所有数据=橙）区分开，不抢视线
    - hover = 暖色浅底 `#fff2d9` + 描边加深到 `#f99e00` + 文字加深到 `#7c3a06` + 柔和琥珀光晕 + 上浮 1px
      （位移量与页内其它按钮一致；不再用刺眼的橙色实底）
    - 新增 `is-open` 状态：面板打开时切实底琥珀 + 白字，等同「按下」，看得出当前面板开着
  - **面板内小按钮**统一为 `.fc-mini`（↑↓ / 停用启用 / 🗑 / ＋加入 / 收起）：
    刻意**不挂 `.btn` 类** —— `.sp-root .btn` 有 `border: none` 会把边框清掉，而这些小按钮靠边框才看得出可点；
    样式全部自带，不再依赖 index.css / media.css 的全局按钮规则。
    hover 统一为奶油底 + 琥珀描边；删除按钮仅在 hover 时转危险色；单字符按钮加 `min-width: 22px` 成方形，点击区域更大
  - 名字输入框 `.fc-name`：hover 提示可编辑、聚焦给琥珀描边，暗示「改这里就能重命名」
- **验证（puppeteer 实拍 + computed style）**：
  - 冰箱按钮三态 computed style 全部符合预期：常态奶油底/深棕字、hover 暖底/更深棕字带柔和光晕、
    is-open 实底琥珀/白字；截图确认三种状态都清晰可读
  - **全站回归检查**：菜单管理 / 货品备注 / 分店 / 回收站 四页的 btn-default，hover 由原来的
    「橙底 #f98500 + 橙字 #ff5c00」变为「浅底 #fff7f0 + 橙字」，亮度对比差 128（修复前接近 0）
- **遗留（未改，供参考）**：`media.css` 里那几条无作用域的 `.btn*` 规则仍在，本次只在 `index.css` 侧做了
  补全式修复。要彻底收口需给媒体/背景音乐/页面上传三个页面加容器类再限定作用域，风险较高，留待单独处理

### 6. 冰箱分类可改名 / 可增删 / 可调顺序（原先 20 个名字写死在前端）

- **需求**：冰箱分类原先固定为 20 个（K1-1…SBDI-2），要能自己输入改名，且不破坏现有结构
- **关键事实**：冰箱分类没有字典表，**名字本身就是数据** —— 只存在 `stock_data.freezer_category` 一个字段
  （varchar(50)，逗号分隔多选，如 `K1-6,S1-2`）。总库存 / 手机版出货页都是从这一列派生的，
  所以改这一列即全局生效，不需要动任何其它表。唯一的真实障碍是**顺序**：
  前端 `FREEZER_OPTIONS` 硬编码数组的下标就是走冰箱的拣货顺序（总库存排序也用它），
  名字一改就掉进「未知分类」被排到最后，打乱拣货顺序
- **实现**：
  - **新表 `freezer_categories`**（`add_new_tables.sql` 第 5 节，纯增量）：只存【名字 + sort_order + 是否启用】，
    种子 = 原 20 项、顺序照搬原数组 → 上线当天界面零变化。种子只在表为空时灌入
    （否则改过名之后再跑本文件会把旧名字插回来）。`stock_data` 表结构与数据格式完全没动
  - **后端** `FreezerCategory{Controller,Service,Repository}` + `FreezerCategory` 实体：
    `GET /api/stock/freezer-categories`（下拉选项）、`POST`（新增）、`PUT {id}/rename`（全局改名）、
    `PUT {id}/active`（停用/启用）、`PUT /reorder`（调顺序）、`DELETE`（仍被货品引用则拒绝，提示改用停用）
  - **改名是最需要小心的一步**（`FreezerCategoryService.rename`）：
    ① 先全量试算，任何一行会超长就整体报错取消 —— 绝不写一半；
    ② **token 级精确替换**（按逗号 split 后比对），不用 SQL `REPLACE` ——
    否则 `REPLACE(...,'K1-1',...)` 会把将来的 `K1-10` 一起改坏；替换后去重（可能撞上串里已有的另一个分类）；
    ③ 只更新 `freezer_category` 单列，不整行覆写；④ 超长（>50）时点名受影响的货品，提示换个短名字
  - **权限**：写操作要求货品种类页的「批准」权限（canApprove），与后端 `assertCanApprove` 一致；
    未配置过 `stock_inventory` 权限记录的老账号按现有约定默认放行
  - **前端**：新增 `utils/useFreezerCategories.ts` 收敛原先散落的硬编码（`FREEZER_OPTIONS`@StockProducts、
    `FIXED_AREAS`@MobileOut）—— 选项与顺序改为从接口取，接口不可用时回落同一份内置清单，页面照常可用；
    货品种类页「冰箱分类」多选下拉加了输入框（可筛选，输入新名字可直接建成新分类），
    工具条新增「冰箱分类」维护面板（改名 / ↑↓ 调顺序 / 停用 / 删除 / 新增，并显示每个分类被多少货品使用）；
    改名前弹确认框告知会影响多少个货品。总库存排序逻辑一行未改，只是顺序表来源换了
- **验证（真跑接口 + 数据对账，测试数据已全部还原）**：
  - 改名级联：`K1-6` → `TESTM` 命中 27 行（与使用量统计一致）；多值行 `K1-6,S1-2` → `TESTM,S1-2`
    （S1-2 分毫未动、顺序不乱）；旧名残留 0；改名前后总量一致
  - 边界：含逗号 / 超 50 字符 / 重名 / 空名 分别被拒；挂两个冰箱的货品（`K1-6,S1-2`）改成 46 字符名字时
    整体拒绝并点名「SOFT SHELL CRAB」，字典未被改动
  - 增删改查与排序：新增排到末尾、重复新增被拒、停用后默认列表不含它、调顺序后 `sort_order` 正确
  - `add_new_tables.sql` 连跑两遍幂等；字典 20 行顺序与原数组完全一致
- **补充（用户反馈后）：删除要真能删掉 + 改名不该打乱排序**
  - **删除支持级联清除引用**（`FreezerCategoryService.delete(id, force)`）：分类还有货品在用时，
    不带 `force` 会拒绝并提示改用停用（安全兜底）；带 `force=true` 则**删除的同时把这些货品上的该分类去掉**
    （多冰箱货品其余分类保持不变），前端弹确认框写明「会让 N 个货品失去这个分类」再执行
  - **修掉一个我引入的真问题**：`freezer_category` 上的 `ON UPDATE CURRENT_TIMESTAMP` 会把被改名货品的
    `updated_at` 顶成当前时间，导致货品种类页整批重排（已批准行按 `updated_at` 升序），
    进货默认单价（`ORDER BY updated_at DESC`）也可能换一条来源。
    现在 `updateFreezerOnly` 用 `updated_at = updated_at` 自赋值抑制自动更新 —— 分类改名属于全局维护，
    不改变货品本身的业务内容，不该动它的「最后修改时间」
  - 实测（只动自建测试分类，不碰真实数据）：不带 force 删除被拒 → 带 force 删除返回 `cleared:1` →
    货品 `K1-6,S1-2,ZZTEST` 精确还原为 `K1-6,S1-2`，且 `updated_at` 保持 `2026-04-07 12:58:33` 未变；
    0 引用时直接删、改名、调顺序均正常；测试分类残留 0
- **上线状态**：已上线。数据库建表灌种子（20 项 + 用户新建的 K1-1A）；前端已构建部署到 `backend/static`；
  后端已重新打包并重启（`mvn -DskipTests package` + `一键启动.bat`，注意 Windows 会锁 jar，必须先停后端）

### 5. 货品种类：多行同时改 + 批量保存（保一行不再冲掉其他行）+ 快捷键

- **需求**：货品种类页要像进出货页那样支持批量修改/批量保存——点其中一行的保存，不能影响其他行已改但没保存的内容；并补上适用的快捷键
- **根因（旧行为）**：`load()` 里无条件 `setEditing(new Set()) + setDrafts({})`。保存单行、批准、删行、刷新都会走 `load()`，
  于是点一行保存＝所有行未保存的修改一起消失（改了几行只能一次全存，中间不能单独存一行）
- **实现（`StockProducts.tsx` + `stockproducts.css`）**：
  - 草稿按行 id 保留：`load()` 不再清空，只丢弃「这一版数据里已经没有的行」（被别人删了 / 切到别的系统）；
    搜索过滤掉的行草稿也留着（清空关键字回来还在），避免边改边搜一下就把输入丢了。
    切系统显式传 `keepMissing=false` —— 否则跨系统草稿会被 `Ctrl+S` 按当前系统写回去，改了别家的货
  - 行内保存拆出 `doSaveEdit/doSaveNewRow`（返回失败原因），成功才摘掉那一行：`delete` 只针对该 id，其他编辑行的草稿原样保留
  - 批量保存「保存所有数据 (N)」逐条保存：单条失败只拦截该条并留在原位（草稿不丢，改完再按 Ctrl+S 重试），
    toast 汇总「已保存 N 条，M 条失败：原因」；旧版是过滤掉不合法的新行、且任一行抛错就整批中断
  - 新增行改用稳定 `_key`（`data-new-key`），删行后下标错位也不会摘错行
  - 批准后同步草稿里的 `approver`：否则这行随后一保存就把刚批准的记录又打回待批准（草稿存的是批准前的值）
  - 工具条新增「取消编辑 (N)」按钮（确认后一次性放弃全部未保存修改；新增行仍用各自的行内删除）
  - 快捷键（对齐进出货页）：**Ctrl+S** 保存全部、**Ctrl+Enter** 保存光标所在行、**Ctrl+A** 新增一行（表格内可连按，不抢输入框全选），
    工具条加键盘提示，按钮 title 同步标注
- **验证（浏览器实测，测试数据已还原）**：
  - 两行同时改供应商 → 点第 2 行「保存」→ 第 2 行入库；**第 3 行仍在编辑态且值没丢**（旧版这里会被清空）
  - 新增行填满后单独保存 → 行入库并从表单消失，同页另外两行编辑中的内容不受影响
  - `Ctrl+Enter` 保存光标所在行 ✅；`Ctrl+S` 一次保存 2 行（toast「已保存 2 条记录」）✅；`Ctrl+A` 加行 ✅；
    只有一条没填完的新行时 `Ctrl+S` 提示「保存失败：请填写完整的货品编号、名称、规格、类型、供应商」且不写库 ✅
  - 收尾：4 行供应商恢复原值（SANSUI/SENRI/WIN FAR）、测试行 811 已删除，货品总数回到 610
- **顺带发现（本次未改）**：总览里 `system_assign` 为空的新行保存后不会出现在列表（`load()` 的总览过滤要求系统分配 ≥ 1 间），
  属既有行为；若要改可让空分配的行也显示或新增时强制选择
- **踩坑（17:30 被并发会话整文件覆盖，已重贴）**：另一个会话在同一份 `StockProducts.tsx` 上做冰箱分类面板，
  整文件重写时把本节改动连同快捷键一起覆盖掉了（部署包 17:31 重建后页面上就没有快捷键了）。
  已在对方最新版本上逐处重贴（冰箱分类面板与工具条按钮保持原样），并重新构建部署、浏览器复测通过。
  **副本备份**：`.zcode/backup-batchsave/`（`StockProducts.tsx` 整文件 + `.vs-HEAD.patch` + `stockproducts.css`）——
  若再次被覆盖，直接从这里取回重贴即可。另：这份改动尚未提交，并发会话仍可能覆盖，建议尽快 commit 固化。

### 10. 进出货：备注编号清单高亮当前选中项

- **反馈**：重新打开清单时看不出自己选的是哪一条
- **处理**：清单项按当前编号做 **active 高亮**（浅橙底 + 左侧橙条 + 加粗），值匹配按「编号后缀」比对
  （输入框只存 `195`，清单项是 `SA-195`，两边归一后比对）；鼠标移开后仍保持高亮
- **验证（浏览器实测）**：选 SA-195 后重新打开 → 该项带 `active`、底色 `rgb(255,244,224)`、字体加粗 ✅

### 9. 进出货：点编号框弹出清单后不再「自动关闭」

- **现象**：点编号框弹出清单，一松手就自己关了（挂不住）
- **根因**：编号框用 `mousedown` 打开清单，紧接着同一次点击的 `click` 事件冒泡到 document，
  命中「点选择器外部就关闭」的逻辑，于是刚开就被关掉
- **修复**：外部点击关闭的判断里排除**编号框自身**（加 `.remark-code-input` 标记）——
  开关由编号框自己负责；点其它地方照旧关闭
- **验证（浏览器实测）**：真实鼠标「按下→抬起」后面板保持打开、11 项在列；点选 SA-195 → 回填 `SA` + `195`，清单收起

### 8. 进出货：备注编号去掉箭头按钮（改为点编号框弹出）+ 修编号框被挤成 8px

- **反馈①**：选了编号后表格里看不到 —— 实际是**编号输入框被挤到 8px 宽**（上次加箭头按钮时改成 `flex:1; minWidth:0`，同排再插按钮就压没了），数值其实写进去了只是看不见
  - 修复：编号框改 `flex: 1 1 44px; minWidth: 30px`（新增行 + 编辑行两处）
- **反馈②**：既然看得见了，箭头按钮影响美观 → **去掉箭头**
  - 改为**点编号输入框本身**弹出「在库编号 + 剩余量」清单（`onMouseDown`，触屏用 `onPointerDown` 兜底）；
    不加 `preventDefault`，所以仍可正常聚焦、手动输入；手动输入时自动收起清单
- **验证（浏览器实测）**：箭头已不存在；编号框 30px；点框弹清单（SA-194…）；选 SA-195 → 回填 `SA` + `195`，清单自动收起

### 7. 进出货：备注编号选择器点选后一定能回填（双通道 + 一次触发守卫）

- **现象**：清单里点了某个编号（如 SA-194），表格里的备注编号没变
- **处理**：清单项同时挂 `onMouseDown` 与 `onClick` 两条路径（浏览器/鼠标操作差异下任一条都能触发），
  用一次性守卫保证一次选择只回填一次；每次重新打开选择器时重置守卫
- **验证（浏览器实测 3 种点击方式）**：元素点击 / 鼠标坐标点击 / 按下停顿再抬起 → 均回填 `SA` + `196`，无重复、无漏填

### 6. 进出货：HIFO 拆行改为「保留用户填的数量 + 一键拆分」（用户反馈填 80 只留 0.84）

- **现象**：出货填 80，行里只剩最高价那层的 0.84，用户填的数量被改写
- **改为**：
  - **用户填多少就保留多少**（80 就是 80），不再擅自把原行改写成单层数量
  - 当这一单跨多个价格层时，单价列出现 **「HIFO 拆 N 行」按钮**（如「HIFO 拆 4 行」），点它才拆：
    第一层留在原行、其余逐层插到其后（0.84@51.70 + 7.70@50.70 + 23.41@50.55 + 48.05@45.50）
  - 出货量/货品/编号变化时，之前拆出的行会自动作废、提示重新计算
- **顺带修**：只点货品名（没点具体编号）时，同名多供应商里如果落到的是一家**没库存**的，
  现在会自动改用「有库存的那一家」——原行为固定取台账第一行，可能正好没货，出货就只能空着
- **验证（浏览器实测）**：先填 80 → 选 SALMON (TAC) → 数量仍为 80、出现「HIFO 拆 4 行」→ 点击后拆出 4 行（价格 51.70/50.70/50.55/45.50）✅

### 5. 进出货：HIFO 自动拆行补齐「先填出货量、后选货品」的场景（用户反馈 SALMON 出 80）

- **现象**：出货 SALMON 填 80，只按最高价那一层扣（51.70 只有 0.84），扣不了其余的量
- **根因**：HIFO 自动拆行只写在 `handleOutQty`（改「出货」输入框时触发）。用户先填出货量 80、再去选货品时，
  走的是 `onPickProduct` 的出货分支——那里只加载价格批次、**不拆行**；而且事件闭包里的 `newRows` 是旧值（读到的 outQty 为空），
  所以拆行条件永远不成立
- **修复**：
  - 拆行逻辑抽成 `applyHifoSplit(key, outQty, productName, codeNumber)`，`handleOutQty` / `onPickProduct` / `onPickCode` 三处共用
  - 新增 `newRowsRef`（最新行快照）+ `pickRowOutQty()`（优先读该行「出货」输入框的 DOM 值）：绕开 React 状态滞后
  - 出货输入框加 `out-qty` class、行加 `data-key`，供上面的 DOM 读取定位
- **验证（浏览器实测，SALMON 出 80）**：
  - **先填 80 再选货品** → 拆 4 行：0.84@51.70 + 7.70@50.70 + 23.41@50.55 + 48.05@45.50（编号 FRI 0034）✅
  - **先选货品再填 80**（原有路径，防退化）→ 同样拆 4 行 ✅
  - 未选编号（按货品全量批次）→ 同样正确拆行 ✅

### 4. 进出货出货：备注编号可选（列出在库编号 + 各自剩余量），不必再跑「货品备注」页

- **需求**：出货填备注编号时，直接给出可用的编号和数量/Kilo 让用户选，省掉先去货品备注页查看/核对再回来手输的步骤
- **实现**：
  - 后端 `GET /api/stock/remark-code-options?productName=`：按货品返回在库备注编号 + 剩余量 + 单位
    （`StockEditMapper.remarkCodeOptions`：净库存 > 0，与既有的 `remark-codes` 校验查询同口径；单位取该编号最近一条流水的 specification；
    `StockEditService` 做自然排序 SA-9 < SA-10）
  - 前端（`StockInout.tsx` + `stockinout.css`）：出货行（勾了货品备注且有出货数量）的备注编号框右侧多一个下拉钮，
    点开列出 `SA-194  剩余 22.740 Kilo` 形式的清单，点一条即回填前缀与编号（新增行拆成前缀/编号两个输入框、编辑行回填完整编号）
- **不改动的**：编号仍可手输、保存校验（编号必须在库）与后端写库口径完全不变；没有备注编号的货品该按钮不出现（点开也会提示"该货品当前没有在库备注编号"）
- **验证（浏览器实测）**：SALMON 出货 → 选择器列出 11 个编号（SA-194…，含各自的剩余 Kilo）；点 SA-196 → 回填 `SA`/`196`；
  再点开改选 SA-194 → 回填随之更新；未勾备注时不出现按钮；无 JS 错误
  （回归脚本 `inventory-system/frontend/verify-remark-picker.cjs`）
- **踩坑（已修）**：首版用 `position:absolute` 挂在单元格里，被 `td { overflow:hidden }` 裁掉——用户点了按钮只看到箭头变色、看不到清单。
  改为与其他下拉一致的做法：**portal 到 body + fixed 定位**，上下空间不足时自动向上展开并限高（沿用 Combobox 的同一套算法）

### 3. 进出货：同名多供应商货品，改选后编号/供应商/收货单位不跟着变（用户反馈）

- **现象**：库里有多个供应商的货品（台账一个供应商一行），在下拉的货品列表里点另一家的那条，编号还是老的、供应商也不变；输入数量后换货品，收货单位同样不变
- **根因**：
  1. **回填取台账第一行**：`onPickProduct` / `onEditPickProduct` 只按 `product_name` 找台账行，命中台账里的第一行（编号最小的那家供应商）——点谁都套用别人的编号与供应商。实测 CHICKEN FEET 在流水里 `FI 0164`(KCX JAYA) 用了 112 次，前端却固定回填 `FI 0020`(STANDARD COLD STORAGE)
  2. **换货品后收货单位不同步**：`onPickProduct` 的进货分支只更新 supplier，没同步 receiver（`onPickCode` 本来就有），所以先输数量再换货品时，收货单位停留在上一家
  3. **实体未解码**：进出口下拉接口返回的 supplier 是 `L&amp;L FROZEN` / `MST IMPORT &amp; EXPORT`（货品种类页同字段是解码后的），同一供应商两套写法对不上
- **影响面（实测）**：台账 610 行 / 485 个货品名 → **92 个名字有多个供应商编号**（217 行）；CHICKEN FEET 5 家、ASARI 4 家
- **修复（只改数据一致性，不动任何显示）**：
  - 后端进出货下拉（`StockEditService.products()/codeNumbers()`）解码 HTML 实体（新增 `common/HtmlText.java`，对齐货品种类页口径）
  - 前端下拉选项内部带 `code`；点选后按**所点那条的编号**定位台账行（`onPickProduct`/`onEditPickProduct`），编号与供应商（收货单位）随之回填
  - 进货分支补 `receiver` 同步：与 `onPickCode` 一致，换供应商时收货单位跟着换
  - 显示维持原样（货品框只显示货品名、编号框只显示编号，下拉里仍是「货品名 (供应商)」）；保存/校验/写库口径不变
- **验证（端到端，实测后清理测试数据）**：
  - 新增行：进货 3 + 点 `AKA EBI (SENRI)` → 编号 `FRI 0001`、收货单位 `SENRI`；改点 `(TAC)` → `FRI 0002` / `TAC` ✅
  - 编辑行：CHICKEN GYOZA `FI 0023`(SENRI) → 改点 `CHICKEN GYOZA (TAC)` → 编号 `FI 0161`、收货人 `TAC` → **保存后查库为 `FI 0161 / TAC`** ✅
- **jar**：`backend/target/inventory-backend-1.0.0.jar` 已重编译（含实体解码）；前端产物同步 `backend/static/`

### 1. 导入 live 最新数据库（9/17 09:40 dump (11)，分发包更新）

- **dump**：`u690174784_kunzz (11).sql`（25.0MB，Generation Time Sep 17 01:40 UTC = 马来 09:40，Hostinger MariaDB 11.8.9）
- **流程**（照 docs/DB_IMPORT.md + OPS.md 清洗清单）：uca1400×3 → sed 修复副本；备份 `backup_before_import_20260917_095351.sql`（66 表）；
  DROP/重建（本次无残留，一次通过）→ 导入退出码 0（58s）→ add_new_tables.sql → sync_cleanup.sql
- **验证（三重）**：① 63 表逐表行数与 dump 原文一致（仅 users +1 demo 账号 = 后端启动自动重建、stock_minimum_settings −5 行 0 值编码重复 = 清洗规定，均属预期）；
  ② 独立第二遍导入 + 全库 66 表逐字节比对：除 demo 行与清洗时间戳外完全相同；③ CHECK TABLE 全 OK、时区 +08:00、HTML 实体残留 0
- **数据量**：j1 23704 / j2 15889 / j3 18683 / 中央流水 28739 / 台账 610；业务日期含 9/17 上午（j1 +25、j3 +22、流水 +48）
- **分发包**：`database/u690174784_kunzz.sql` 更新为本次 70 表全量（回测导入 70 表、关键表行数全对）

### 2. 修复：总库存总额与老 live 相差 1 分钱（J2/J3，逐行舍入口径）

- **现象**：总库存-J2 老 live RM 28,377.72 vs 新系统 28,377.73；J3 同样差 0.01（类型卡金额两边一致）
- **根因**：老 live PHP 是**每个分组先 `round(净库存×显示单价, 2)` 再逐行求和**；新系统是精确十进制求和后只在最后四舍五入。
  Kilo 类三位小数数量产生半厘：J2 精确 28377.725（A5 AWAGYU 162.322 / SALMON 31.293）→ 新 .73、live .72；
  J3 精确 44004.773（A5 AWAGYU 183.928 / SMOKED DUCK 132.655）→ 新 .77、live .78
- **修复**：`StockSummaryMapper.xml` summaryRows 的 total_price 改为 `ROUND(SUM((in-out)×ROUND(price,2)), 2)`（分组先舍入再求和）
- **实测**（抓 live 真实 summary JSON 逐行对账）：J1 31907.19 / J2 28377.72 / J3 44004.78 全部一致；
  逐行 275/218/317 行金额零差异（仅 J3 4 行名称差异 = 本地已清洗 HTML 实体，金额相同）；类型卡逐项一致
- **jar**：重新构建 `backend/target/inventory-backend-1.0.0.jar` 随本次提交推送（GitHub Release v1.0.1 资产未更新，走 repo zip 下载的用户可拿到新 jar）

### [2026-09-17-anti-collision] 多任务并行防撞：规则 + 钩子 + 更新脚本闸门

- **背景**：同一台机器同时跑多个 task，各自改代码、各自推 `main`，出现互相覆盖。查明两条真实机制：
  ① 多 task 共用**同一个 git 索引**，`git add -A` 会把别人的改动一起打包进自己的提交；
  ② `git-update.ps1` 的 `reset --hard origin/main` 会抹掉整个工作区，**并把本地已提交但未推送的
  提交从分支上摘掉**（只剩 reflog 能捞）——看起来就像"代码被别的 task 覆盖了"
- **根因（已实测定性）**：真正吃掉代码的是**并发会话整文件重写**。17:30 一个会话整文件重写
  `StockProducts.tsx`，把另一个会话尚未提交的批量保存 + 快捷键一起覆盖掉（见上面 #5 那条记录）。
  这类覆盖**没有冲突提示、没有备份、git 也帮不了忙**——文件内容是"合法"的，只是少了别人的改动
- **规则**（`AGENTS.md`，五条铁律）：显式路径暂存、只快进推送、冲突涉及白名单外文件就停下报告、
  一个文件同一时刻只属于一个 task、**并行期间禁止运行 `Git更新.bat` / `git-update.ps1`**。
  新增 1.1 节「整文件重写 = 最危险的覆盖」：动手前用 `git status --porcelain -- <文件>` 看它脏不脏
  （脏 = 已有人在改，此刻不属于你）、禁止整文件重写不属于自己的文件、
  大范围重写前先整份复制到 `.zcode/backup-<任务ID>/`
- **强制措施**（`.githooks/`，用 `git config core.hooksPath .githooks` 启用）：`pre-commit` 按
  `docs/tasks/<任务ID>.md` 的白名单拦下白名单外的暂存文件并告知 `git restore --staged`；
  `pre-push` 拦强推 / 非快进推送 main。四场景实测：非快进拒绝、快进放行、
  自己的 `task/*` 分支强推放行、删除 main 拒绝
- **更新脚本闸门**：`git-update.ps1` 在重置前判断本地 `main` 是否领先 `origin/main`，领先则中止并
  提示 `git pull --rebase`；检查位于**任何 reset 之前**，中止时索引与工作区均未被改动。
  三态实测：领先 1 个提交→中止；本地 == origin→放行；落后于 origin（部署机正常更新）→放行
- **顺带修复**：本地改动备份的排除规则由 `*.sql` 收窄为 `database/*.sql`——原先
  `add_new_tables.sql` 等手写 SQL 的改动不会被备份，现已照常备份（仍排除 22MB 数据包）
- **加固**：`.gitattributes` 给 `CHANGELOG.md` 开 `merge=union`（冲突时两边日志都保留，不再整篇被
  一侧覆盖）；钩子脚本固定 LF 换行，否则 Git for Windows 下会报 `cannot run`
- **排查副产物（与本仓库所有操作相关）**：`git status` 在本仓库会大量误报——
  `backend/static/**` 等约 113 个文件是 **OneDrive「仅在线」占位文件**（ReparsePoint），
  git 每次 stat 都对不上索引缓存，于是永远报「已修改」，**实际内容与 HEAD 逐字节相同**
  （`git hash-object` 与 `git rev-parse HEAD:<文件>` 比对可自证）。
  实测 `git status` 报 125 个、`git diff` 只有 12 个真实改动，**差 10 倍**。
  所以本仓库里 `git add -A` 格外危险（会强制 OneDrive 下载一百多个占位文件并搅乱索引）。
  判断真实改动一律看 `git diff`；根治办法：把仓库移出 OneDrive，或对该文件夹选「始终保留在此设备上」

---
## 🗓️ 2026-09-03

### 6. 导入 live 最新数据库（9/3 10:37 dump，67 表）

- **dump**：`u690174784_kunzz (5).sql`（23.9MB，Generation Time Sep 3 02:37 UTC = 马来 10:37，Hostinger MariaDB 11.8.8）
- **流程**（照 docs/DB_IMPORT.md）：uca1400×3 → sed 修复副本（utf8mb4_unicode_ci）；本地备份 `backup_before_import_20260903_103806.sql`（66 表）；
  重建库（踩坑 #2 重现：DROP 报 errno 13 → 字典已空后清残留目录 C:\kunzz-mariadb-data\u690174784_kunzz）；导入退出码 0
- **验证全过**：67 表 = dump 数；4 视图全在；行数 j1 22400 / j2 15014 / j3 17966 / 中央流水 27607 / 台账 609 / 用户 22；
  业务日期 9/3（当天）；CHECK TABLE 6 表全 OK；时区 +08:00
- **结构补丁**：add_new_tables.sql（operation_logs/phone_records/price_change_log + **freezer_position 列**，
  live 无此列重建后自动补上，位次数据从零开始属预期）+ sync_cleanup.sql；70 表
- **后端重启后抽查**：总库存 central 258 货品 RM92,388.61 / j1 259 / j3 287，freezer 列正常带出；前端两页无 JS 错误

### 11. 再导入 live 更新 dump（9/3 11:28 dump (6)，j3 +21 条新录入）

- 同标准流程：备份 `backup_before_import_20260903_113042.sql`（66 表）→ DROP/重建（这次 DROP 正常无残留）→ 导入退出码 0 →
  验证 67 表/4 视图全过（行数对比上份：j3 17966→17987 其余持平，与 51 分钟间隔增长吻合）→ CHECK 5 表 OK →
  结构补丁 + 清洗 → 70 表含 freezer_position → 后端重启 → 总库存抽查 j3 货品 287→294 ✅；
  分发包 `database/u690174784_kunzz.sql` 同步更新

### 12. 修复：分店类型统计与旧 live 对不上（type 归属规则）

- **现象**（用户对账 J1）：总库存-J1 总额一致（33,671.71 vs 33,671.70，舍入），但类型卡差异大：
  Kitchen 新多 754.30 / Sushi Bar 新少 701.80 / Service Line 新少 52.50
- **根因**：合并 key 内 type 归属规则不同——旧 live 用 `MAX(type)`（字典序最大），
  新系统当时用 GROUP_CONCAT 取 price 最小一条的 type（当时注释称“对齐旧系统”实为误判，3fe8283 引入）
- **修复**：`StockSummaryMapper.xml` summaryRows 的 type 改回 `MAX(COALESCE(type,''))`；
  实测 J1 四类型与旧 live 完全一致（6,117.89 / 1,827.30 / 15,526.11 / 10,200.40）；j2/j3 正常
- **防再犯**：docs/OPS.md 二.5 新增第 6 条实战案例与规范——对账口径修改必须先用 live 真实页面对账验证

### 8. 同步最新数据包到 git（9/3 导入含结构补丁后的全量 70 表）

- `database/u690174784_kunzz.sql` 重新导出：live 9/3 10:37 数据 + 新系统结构（operation_logs/phone_records/
  price_change_log + stock_data.freezer_position），无 uca1400；旧换行噪声顺带消除；
  配合 update.ps1 可选导入（询问式 Y/N）即为用户交付最新系统

### 7. 修复：改价日志从未写入（用户问“功能有在生效吗”实测发现）

- **根因**：`StockProductService.update` 里 `logPriceChange` 在 `updateRow` **之后**才 `findById`——拿到的是已更新的新价，
  与 body 新价相等 → “价格未变不记录” 直接 return；自 9/1 功能上线（61ae8e2）起日志表一直是空
- **修复**：update 前先 `findById` 取旧值，`logPriceChange(before, body)` 用旧价判断/记录；价格未变仍不记录，首次维护价（旧价 NULL）也记一条
- **实测全链路**：改 A5 AWAGYU 600→555 → price_change_log 写入 (old 600/new 555/changedBy Soon) →
  总库存页 🕘 图标出现 + 悬停“最近改价：03/09/2026 RM555.00” + 点击弹窗“RM600.00(划线)→RM555.00 共 1 条”三件套全过；
  jar 重编译重启

### 2. 总库存「冰箱分类 + 位次」显示与排序（Kitchen 等全类型通用）

- **需求**：选中货品类型后，总库存显示「冰箱分类」列、按 冰箱分类→位次 排序；**位次（Position）只作后台排序，绝不出现在 UI**
- **数据链路（先分析后实施，真实字段非假设）**：
  - 冰箱分类 = 台账 `stock_data.freezer_category`（多选逗号分隔，真实值 K1-1..K1-7/C-1/KDI-1..4/S1-1..4/SBS-1/2/SBDI-1/2；中央/分店总库存通用）
  - 位次 = **新增** `stock_data.freezer_position` INT NULL（全系统原本无此字段）→ Migration + `add_new_tables.sql` 幂等补丁（information_schema 检查防重复执行）
  - 业务排序顺序 = 前端既有 `FREEZER_OPTIONS` 数组（字母序会把 C-1 排到 K1 前，故不用 ORDER BY 字符串）；后端不分页（全量返回）→ 排序在前端过滤后执行，无跨页错序风险
- **后端**（`StockData` entity + `StockDataRepository.productFreezerInfo()` + `StockSummaryService.productFreezerMap()`，仿 productTypeMap 先例）：summary 每 item 带出 freezer_category（多值原样）/ freezer_position；聚合 SQL 零改动，库存/价格计算不变
- **总库存前端**（`StockRecords.tsx`）：仅选中具体类型时 ① 表头/行新增「冰箱分类」列（货品后，多值显示原值）② 排序 冰箱分类(FREEZER_OPTIONS 序) → 位次(数字，NULL/空/0 排该冰箱最后) → 货品名兜底（重复位次稳定）；未选类型（全部）保持原布局原排序；UI 序号仍是排序后动态 idx+1（与位次完全分离）；colSpan 条件 8/9 同步；**无 Position/Rank/Order 任何栏位**；导出 PDF/搜索/审核逻辑不动
- **货品种类（数据入口）**：`StockProductMapper.xml` list/insert/update + `StockProductService`（parsePos：空/非法→0=未设置）+ `StockProducts.tsx` 新增「位次」数字编辑列（对齐现有 excel 编辑风格）
- **验证**（真实货品 K1-6 设 pos 1,1,2,3,5,10 + 大量 NULL，测后还原）：
  - 145 行 Kitchen：冰箱分组单调（K1-1→K1-2→…→SBDI）✅；K1-6 组内 = AWAGYU(1)→KANI CREAM KOROKE(1重复名称兜底)→CURRY(2)→EGG(3)→STICK(5)→FRANKFURTHER(**10 数字序不在 2 前**)→NULL 位次货品名称序 ✅
  - 未选类型无冰箱分类列；表头无 Position/Rank/Order；序号 1..N 连续；搜索 AWAGYU → 1 行 K1-6 ✅；无 JS 错误
  - 货品种类 API 写入/清空（""→0）实测通过；tsc+vite 构建通过，jar 重编译重启正常
- **Approval 不受影响**：总库存数据源为已入账流水，货品种类审批统计（approver 非空=approved）逻辑未动

### 3. 两个表格列宽微调（加列后 fixed 布局跑偏修复）

- **根因**：两张表均 `table-layout: fixed`，列宽靠 nth-child 百分比/min-width——插入新列后全部错位（fixed 下 min-width 无效、nth-child 指向错列）
- **总库存**（`stocklist.css` + `StockRecords.tsx`）：选中类型时 table 加 `has-fridge` class，
  新增 9 列宽度规则（6/9/16/9/11/12/9/14/14=100%）；未选类型 8 列走原规则零回归
- **货品种类**（`stockproducts.css` + `StockProducts.tsx`）：
  ① 新增 13 列 width 百分比（4/8.5/13.5/7/7/8/10.5/7/9.5/9.5/4.5/5.5/6=100%），th 冗余 minWidth 移除；
  ② 状态列色背景 nth-child 11→12（原高亮错打到位次列，已验证批准绿/待批准黄回归正确位置）
- **验证**：浏览器实测两页列宽（总库存 9 列序号 93/货品 212/冰箱分类 119…；货品种类 13 列序号 47/名字 210/位次 93…）
  与截图目视均对齐原设计密度；未选类型 8 列截图与改动前一致

### 4. 货品种类列宽二改：总览回原 12 列设计、位次列仅中央/分店显示（用户反馈）

- **反馈**：① 货品种类 table 设计很糟糕；② 总览不需要位次
- **发现**：stockproducts.css 本就存在原 12 列 nth-child 定宽规则（4/10/18/8/8/8/13/7/8/9/8/90px）——上一轮 13 列规则覆盖了它才是跑偏主因
- **修复**：① 表格 class 按视图切换（overview = 原 excel-table 12 列原规则，完全恢复原样；中央/J1/J2/J3 = has-pos）
  ② has-pos 只补 3 条：位次(第 11 列 4.5%)+状态(12 列 8%)+操作(13 列 90px)，前 10 列沿用原比例——中央视图与总览设计一致只多窄位次列
  ③ 状态高亮双选择器：总览 nth-child(11) / has-pos nth-child(12) ④ 位次 th/td 仅 system!==‘overview’ 渲染（数据仍随行保存，切换无损）
- **验证**：总览 12 列宽 49/124/223/99/99/99/161/87/99/111/99/90 = 原设计；中央 13 列前 10 列同比例 + 位次 53px + 状态 95/操作 90；截图目视两页均正常

### 9. 上 live 准备：本地清理 + GO_LIVE 部署清单

- **本地清理**（约 100MB，均 gitignored 无引用）：runtime 9/2 事故残留（quarantine/repair SQL/fixed_dump/
  backup_before_sync/live_j*_mobile 缓存/旧日志）删除；旧备份归档 database/backup/；
  **保留** runtime/mariadb（程序本体）+ jre21 + ollama（AI 助手）
- **新增 docs/GO_LIVE.md**：EC2 + DBeaver（现有 live 库）上线上线清单——
  ① DBeaver 跑 add_new_tables.sql（幂等补丁，对旧 PHP 零影响）+ 建 inventory_app 专用账号 + Remote MySQL 白名单
  ② EC2 装 JRE21/Nginx ③ deploy-ec2.sh / nginx-ec2.sh 配置运行 ④ 上线验证清单（含旧 PHP 并行验证）
  ⑤ 安全：**SMTP 应用密码已泄露进 git 历史，必须轮换**（deploy-ec2.sh 已改占位符）⑥ 回滚方案（结构无需回滚，旧系统不读新列）

### 5. 货品种类搜索修复：全能多字段 + 精准切换（用户反馈）

- **原问题**：① 后端只搜货品名字（编号/规格/类型/供应商/冰箱分类全搜不到）；② 无精准模式；③ **搜索慢一拍**——
  防抖回调持旧渲染闭包的 load（旧 kw），要多打一个字符才生效
- **修复**：
  - 后端（`StockProductMapper.xml/.java` + `StockProductService` + `StockEnhanceController`）：listRows 加 exact 参数——
    false = 全能模糊（名字/编号/规格/类型/供应商/冰箱分类 任一 LIKE）；true = LOWER(product_name) 完全等于
  - 前端（`StockProducts.tsx` + `api/index.ts`）：搜索框左侧图标改为模式切换（对齐总库存 smartSearch：
    放大镜=全能 / 等号=精准橙色高亮，title 提示，placeholder 随模式变化）；`load(kwArg?, exactArg?)` 直传最新值修慢一拍；
    smartSearch-icon 解除 pointer-events:none 改为可点击（对齐 stocklist.css）
- **验证**（API + 浏览器）：供应商 SENRI→57 条、分类 K1-6→27 条、编号片段 0001→11 条（编号真实格式带空格如 "DI 0001"）；
  精准 ASARI→4 条（同名多记录正常）、ASAR→0 条、完整名 A5 AWAGYU→1 条；截图确认等号橙色激活态

### 13. 权限加强：URL 直达也能拦住（用户反馈：关闭权限后用户仍能通过 URL 浏览）

- **根因**：侧边栏按 `user_sidebar_permissions` 过滤了菜单，但**路由层只有登录守卫**（无页面权限判断）→
  URL 直达 /records 等照样渲染；后端数据接口也无页面权限校验（API 直调同样畅通）
- **双层修复**：
  - **前端**：新增 `utils/pagePerms.ts`（路由→权限映射 + canAccess 判定，语义对齐 AppLayout：
    sections 一级组 + submenu 二级；**无 sidebar 记录 = 从未配置 → 全放行**；special 老板恒放行）+
    `App.tsx` 新增 `RequirePage` 守卫包住 AppLayout 全部子路由——无权限 → “无权限访问此页面”拦截页（可返回首页）；
    登出时重置权限缓存
  - **后端**：新增 `PagePermissionInterceptor`（纵深防御）——拦**非 GET** 写操作：
    /api/stock/** → resource、/api/kpi/** → analytics、/api/staff/** → hr、/api/media/** → visual、
    /api/schedule|phone/** → brand；无权限返回 403 JSON。principal 兼容 User 实体与 Authentication 包装两种形态；
    手机端 /api/mobile/** 不在此拦（已有 assertBranch 专属双层校验，避免双体系冲突）
- **实测**（临时将测试账号 105 resource 组移除）：① URL 直达 /records → “无权限访问此页面” ✅；
  ② API 直调 POST /stock/inout → 403 拦截 ✅；③ 恢复权限后 URL 浏览与 API 写入均正常 ✅；special 恒放行
- **备案**：拦截器解析 Immutable List set 的坑（ UnsupportedOperationException→500）已修

### 14. 安全加固（对齐 Web security basics 清单：XSS/SQLi/密码/限速/安全头）

- **审计结果**：SQL 注入（MyBatis #{} 参数化、${table} 均为 switch 白名单）✅；密码 BCrypt（+argon2 兼容老账号）✅；
  CSRF 天然免疫（JWT Bearer 非 cookie）；错误信息已友好化（9/2）✅；缺：限速、安全响应头、XSS 转义、bcrypt 强度
- **新增**：
  - `SecurityHeadersFilter`：全局安全响应头——nosniff/DENY/Referrer-Policy/Permissions-Policy/HSTS/
    CSP（default-src 'self'；放行 cdnjs+jquery+Google Fonts 域名；ws/wss 实时推送；实测零违规零页面错误）
  - `AuthController` 登录限速：同 IP **15 分钟内 5 次失败 → 429 锁定 15 分钟**；成功登录清零（skipSuccessfulRequests 语义）；
    内存态，重启清零
  - `Schedule.tsx`：排班表格 contentEditable 单元格 DB 来源内容 escapeHtml 后渲染（XSS 转义，对齐第 1 节）
  - `SecurityConfig`：BCrypt 强度 10→12（新密码；旧哈希验证兼容不受影响）
- **实测**：安全头 6 项全输出；第 6 次错密码 → 429；CSP 零违规零页面错误、图标/字体正常、249 行正常渲染
- **备忘**：JWT_SECRET 默认值仅供本地，生产必须环境变量注入（OPS.md/GO_LIVE.md 已写）；JWT Bearer + localStorage 
  无会话 cookie，CSRF 不适用；Cookie 方案如有改动需补 HttpOnly/Secure/SameSite

### 10. 全站实时推送审核：补 3 处漏广播 + 修 batch-save 广播时序 + 双端实测

- **静态审计**（后端 14 处写操作 vs 前端 5 页订阅）：桌面总库存/进出货/货品种类、手机出货/记录均已订阅 useRealtime（
  节流+尾部补刷+编辑中暂停）；发现缺口：① `/stock/minimum` 单条增删改（Settings 页在用，影响总库存最低库存列）无广播；
  ② `/stock/sot` 增删改（货品异常页）无广播；③ **batch-save 先广播后写入**（时序 bug：前端刷到旧数据）；
  ④ StockSot 页未订阅实时刷新；⑤ `/stock/records` 与 `/categories` 写接口无 UI 调用方（遗留，不补）
- **修复**：StockController minimum/sot 6 个端点补 `notifyStockChanged("all")`；MobileStockController batch-save 改为
  写入成功后广播；StockSot.tsx 加 `useRealtime('*')`；总库存切页签已确认总是重载（无缺口）
- **端到端实测**（headless 四页面同账号）：手机出货 batch-save（ASARI 扣 0.5）写入成功后 →
  桌面总库存/桌面进出货/手机出货/手机记录 **四页全部自动刷新** ✅；桌面 POST /stock/inout → 总库存/进出货自动刷 ✅；
  测试数据已全部清理（出货记录删/物理清 RT-TEST 残留）

### 1. 总库存导出支持类型多选（用户需求：只导出 Sake 类型）

- **需求**：总库存「导出数据」只想要某个/某几个类型（如今天只要 Sake），不需要每次导全量
- **实现**（`StockRecords.tsx` 导出弹窗，仅前端改动）：
  - 导出弹窗新增「导出类型（可多选，默认全选）」chips 行（Service Line / Sake / Kitchen / Sushi Bar），
    右上「全选」一键复位；全不选确认 → 拦截提示
  - **选项按实际数据过滤**（用户反馈补充）：选项 = 该系统 typeCards show 项 ∩ summary 里实际有有库存行的类型
    （对齐页面类型卡隐藏规则）——中央无 Sake 数据 → 中央导出弹窗不出现 Sake 选项；J1/J3 有 Sake → 正常显示
  - `confirmExport` 两条路径（页面数据直出 / 指定日期拉接口）都传入选中集合；`exportPDF` 用 `normalizeItemType`
    （Drinks→Service Line 兜底）过滤；过滤后无数据 → 提示「所选类型没有数据可导出」
  - PDF 头部：仅选部分类型时右上角标注 `Types: Sake`（全选不标注，对齐原样式）；默认全选 = 与原导出完全一致（零回归）
- **验证**（puppeteer + Chrome 有头窗口，CDP 下载落盘）：
  - J3 全类型 → Records: 282（= API 全量）且无 Types 标注 ✅
  - J3 仅 Sake → **Records: 51（= API Sake 恰好 51 条）** + `Types: Sake` 标注 + 无 Kitchen/Sushi 货品混入 ✅
  - chips 默认全选/单选切换/全不选拦截、tsc + vite 构建通过；backend/static 已同步（免重启）
  - 选项实测：central/j2 = 3 项（无 Sake），j3 = 4 项（含 Sake）；全选默认 ON 与原导出一致
  - 备注：无头模式下首次导出的「下载不落地/鼠标事件不派发」均为 headless 环境限制，有头（真实用户）一切正常

---
---
## 🗓️ 2026-09-02

### 0. 事故修复 + 根治：OneDrive 损坏数据库 → 数据目录迁出至 C:\kunzz-mariadb-data

- **事故**：电话版 J2/J3 报 `Got error 1877 from storage engine InnoDB` → CHECK 发现 `j2/j3stockedit_data` 表空间损坏（j1 在处理期间也被 OneDrive 回写损坏）。
  根因：`runtime/mariadb-data/` 在 OneDrive 同步范围内（同步运行中的 InnoDB 文件 = 页撕裂；实测删掉的坏文件几秒内被云端同步回）
- **修复**：MariaDB 10.4 字典级修复流程（暂停 OneDrive → 隔离坏文件 → 放回 .frm 让服务层重新认表 → 真正的 DROP 清 InnoDB 字典 →
  从 09-01 dump 重建 + 非严格模式导入）——j1/j2/j3 三张表全部 CHECK OK，全库 mysqlcheck 无其他隐患，数据零损失（仅差 1 行已清理的测试残留），详见 docs/OPS.md 四
- **根治**：datadir 迁出 OneDrive → `C:\kunzz-mariadb-data`；start.ps1 的 `$MDB_DATA` 改指新路径，旧目录存在时首次运行自动迁移；
  README 注明换新电脑时数据不跟项目文件夹走（拷 `C:\kunzz-mariadb-data` 或用备份数据包）

### 1. 权限双层化 + 手机出货记录页 + /mobile/out 改名 + 手机专用登录

- **用户反馈**：① 旧桌面「手机版」按钮指向 `jXstockeditmobile`（手机出货记录-JX），新系统没有这个页面；
  ② 在职员管理关闭全部中央/J1/J2/J3 权限后，桌面和手机仍能浏览；③ mobile 只出货应叫 /mobile/out；④ 需要手机用户专用登录入口
- **手机出货记录页 `/mobile/records?system=jX`**（新 `MobileRecords.tsx`，**1:1 对齐旧 /jX/jXstockeditmobile.php**）：
  CSS 整块机械移植（styles/mobile-records.css，加 .mobrec-root 前缀防污染）——头部（手机出货记录 - JX + 「返回上一页」灰钮 → 桌面进出货）、
  unified-header-row（日期范围[真日历弹窗：月/年切换+两击选范围+今日/起止/区间高亮，对齐旧 selectDate] + 快速选择「时段」8 档 +
  搜索 + 导出数据钮 + 总记录数）、5 列表格（日期「02 Sep」/货品编号/货品/出货[红字三位小数]/出货人，暂无数据态，滚动区）、
  **生成 PDF 发票弹窗**（DD/MM/YYYY 起止 + 店面 j1/j2/j3 + 发票日期 + 后三位 → 复用 getInvoiceData + generateInvoicePdf）；桌面「手机版」按钮改指此页
  （对齐旧 mobile-selector → jXstockeditmobile）。注：旧页的「新增记录」弹窗/「新增库存记录」表单无任何打开入口（孤儿代码），不实现
- **路由改名**：/mobile/inout → **/mobile/out**（旧路径 /mobile/inout、/m/inout、/m/out 均带参重定向）
- **手机专用登录 `/mobile/login`**（新 `MobileLogin.tsx` + `styles/mobile-login.css`，**1:1 对齐旧 /mobile/ch/login.html + css/login.css**）：
  phoneBG 背景图（已拷入 backend/static/images/bg/）+ 玻璃卡片（半透明白+blur+白边框）+ 登入 40px + 账号/密码（眼睛明暗切换）+
  记住我蓝色开关（inv_remember）+ 忘记密码？ + 橙金渐变登入钮 + 渐变分隔线；中文字符过滤对齐旧版；
  登录后按 branch ∩ 权限树解析可用分店——单店直达 /mobile/out、多店玻璃风大按钮选择、无权限提示；支持 ?redirect= 回跳（对齐旧 login.php）；
  手机页未登录自动跳 /mobile/login（带 redirect，不再跳桌面登录页）
- **权限双层化（branch + 权限树）**：
  - 后端 `stockPerms` 新增 `configured`（存在 stock_inventory 记录 = 管理员显式配置过；全空 = 明确关闭，区别于无记录=默认放行）
  - 后端 `MobileStockController.assertBranch` 双层校验：branch + 权限树（配置过且不含该店 → 403）
  - 前端共享 `utils/useMobileAccess`（branch ∩ 权限树 → allowedSystems）+ `MobileDenied` 403 卡片（对齐旧 branch_check.php 样式）
  - 桌面进出货（StockInout）/总库存（StockRecords）系统选项按权限树过滤（无记录 = 全部可用，兼容 demo）；全空 → 整页锁定横幅；
  - 货品种类（StockProducts）修正：以前「记录全空」被当未配置放行（正是用户遇到的 bug），改用 configured 判定
- **验证**：tsc + vite 构建通过；jar 重编译重启；demo（无记录）回归 totals/stock-perms 正常；ELAINE/JASON/ZHI ZEEN（全空权限记录）将被桌面锁定 + 手机 403

### 2. 电话版实测反馈重做：紧凑列表（一屏 8-10+ 货品）+ 去分店切换/返回桌面 + 功能补齐

- **用户实测反馈**：① 首版大卡片太占空间，一屏展示不到 8 个货品；② 分店用户经 URL 直达本店（权限限定），
  不应有分店切换 Tab 和「返回桌面版」按钮；③ 功能与设计未完全对齐旧版
- **设计 1:1 重做**（对照旧源码 `mobile/ch/css/stocklist.css` 逐条移植 → `src/styles/mobile-stocklist.css`，msl- 前缀防冲突）：
  紧凑卡片行（padding 12px 14px、radius 14、行距 10px，390×844 一屏 8-10 个，旧版同密度）+ **吸顶筛选区**（48px 双下拉/搜索、
  滚动常驻，旧版 form-section 行为）+ 页头改为「退出登录」橙钮（清 inv_token 回 /login，对齐旧 logout-button）+ 360px 小屏适配；
  移除分店 Tab 与返回桌面按钮（旧版本就一店一页、无此二者）
- **功能补齐**（对齐旧 stocklistjX.php 脚本）：工作日期按分店持久化 `jX_stock_edit_date`（localStorage+sessionStorage，对齐 workDateManager）；
  保存到非今天日期 → confirm（confirmWorkDateBeforeSave 原文）；分类 Drinks→Service Line 映射；区域下拉未选分类时 = 固定 20 项
  （K1-1…SBDI-2，对齐 allFreezerCategories），选分类 = 涉及区域子集；筛选结果按名称排序；库存不足 → 提示并把输入纠正为最大可用（保持编辑态）；
  成功提示带各价格层明细（RM 单价: 数量）；编辑钮对齐旧版 ✎→绿底白笔单按钮切换（旧版无取消钮，数量未变保存=取消）；日历弹窗文案「选择日期/取消/确定」
- **验证**：tsc+vite 构建通过；puppeteer-core+Edge 390×844 视口 mock 数据截图核对（首屏密度/吸顶/编辑态/绿色保存钮）
- **登录跳转对齐**（分店用户 URL 直达的闭环）：Login 保留被拦截页完整路径+查询（原来丢 `?system=jX` 会回错分店）；
  支持 `/login?redirect=/mobile/inout?system=j2`（对齐旧手机版 login.php?redirect=stocklistjX.php）；新版已同步 backend/static（磁盘伺服免重启）

### 3. 手机登录页 + 手机出货记录页 1:1 视觉重做（用户反馈「与旧系统不一样」）

- **登录页 `/mobile/login`**：login.css + phoneBG 背景图（已拷 backend/static/images/bg/）1:1 移植——
  phoneBG 整幅背景 + 玻璃卡片（半透明白+blur+白边框+radius20）+ 登入 40px + 账号/密码（眼睛明暗切换）+ 记住我蓝色开关 +
  忘记密码？ + 橙金渐变登入钮 + 深蓝渐变分隔线；中文字符过滤；登录后按 branch ∩ 权限树解析分店（单店直达/多店大按钮/无权限提示）
- **手机出货记录页**：旧页 jXstockeditmobile.php 的 `<style>` 块整段机械移植（`styles/mobile-records.css`，脚本加 .mobrec-root 前缀防污染）——
  头部「手机出货记录 - JX」+ 灰色「← 返回上一页」钮（回桌面进出货）+ unified-header-row（日期范围**真日历弹窗**：月/年切换 +
  两击选范围自动交换 + 今日/起止/区间/悬停预览高亮，对齐旧 selectDate + 快速选择「时段」8 档 + 搜索 + 导出数据钮 + 总记录数）+
  **5 列表格**（日期「02 Sep」/货品编号/货品/出货[红字三位小数]/出货人）+ **生成 PDF 发票弹窗**（DD/MM/YYYY 起止 + 店面 j1/j2/j3 +
  发票日期 + 号码后三位，复用 getInvoiceData + generateInvoicePdf）+ 回到顶部
- **实证**：旧页的「新增记录」弹窗/「新增库存记录」表单无任何打开入口（孤儿代码），故不实现；puppeteer 截图逐项比对

### 4. 桌面进出货对齐旧版样式 + 滚动修复

- **头部三按钮 1:1 对齐旧 stockeditall.css**：selector-button 固定宽 clamp(80px,6.77vw,130px) + justify-content space-between（文字左箭头右）+
  手机版钮居中自适应宽 + 右距 16px + 下拉菜单 top96%/margin-top4px；三按钮显式高度 clamp(30px,2.2vw,42px) + 字体继承
  （修复 `<a>`/`<button>` 行高漂移导致大小不一）
- **货品名过长自动换行**（非虚拟滚动模式；虚拟模式 >80 行保持省略号避免滚动定位错位）
- **权限锁定实现修正**：撤销早前插入的 DOM 包裹层（破坏 container flex 链导致表格无法滚动/设计跑位），改为全部 hooks 后提前返回；
  货品种类（StockProducts）同步改用 configured 判定（「记录全空」不再被当未配置放行）

### 5. 电话版两个严重 bug 修复（用户实测发现）

- **编辑全行同步 + 保存错行**：后端分组列表不返回 id → 所有行 `r.id` 均为 undefined → 点任一行 ✎ 全部行进入编辑态、共用输入值，
  且保存命中第一行（100 PLUS 排最前）。修复：每行生成「货品|编号|规格」复合行键，编辑/保存按键定位
- **负价格层多扣货**：100 PLUS 有 -4 的负价格层（历史超发遗留），保存时 totalStock = 各层之和但**负层截 0**（照搬旧 live 算法）→
  计算口径 78 ≠ 列表显示 74 → 输 73 实扣 5。修复：totalStock 改含负层真实净值（与列表口径一致，有意偏离旧版）；
  HIFO 扣货仍只从正数层扣（avail≤0 跳过），不会把负层扣得更深；bug 期间的误扣记录已软删清理，100 PLUS 还原 74

### 6. 手机出货双向闭环 + 全站实时推送

- **桌面删除 → 手机记录连删**：桌面进出货删除手机来源镜像行（mobile_ref_id）→ 联动硬删手机台账记录 + 反冲 jXstocklist_total 缓存
  （幂等，已删静默）；**桌面恢复 → 联动重建手机记录**（按桌面行数据重插，桌面行 mobile_ref_id 回指新 id + 缓存回补）
- **全站实时推送**：手机端创建/更新/删除/batch-save 后广播 stock_changed（对齐桌面写操作模式）→ 桌面页面自动刷新；
  手机版页/手机出货记录页订阅实时推送（编辑/保存中暂停刷新不打断输入，节流+尾部补刷）
- **端到端验证**：手机出 1 件 → 手机台账+桌面镜像出现 → 桌面删除 → 手机记录消失+镜像进回收站 → 桌面恢复 → 手机记录重建+回链 → 全链路清理
- **数据对齐**：live 已删的 3 条手机记录（j1 id587 + j3 id12947/12948）本地软删对齐（live 列表口径 344/1331/4500 完全一致）

### 7. 总库存报错排查 + 根治（用户反馈「打开总库存报错」）

- **排查**：本机全链路验证均正常——70 张表 mysqlcheck 全 OK；总库存接口中央/J1/J2/J3 与各员工权限类型实测正常；headless 浏览器真实打开总库存页 994 行无报错。
  复现报错机制：总库存依赖的 4 张核心表（stockinout_data + j1/j2/j3stockedit_data）任一缺失/损坏时，后端返回错误信息被前端整段弹出为红色报错
- **根因**：更新系统脚本的导入流程存在竞态——MariaDB 重启后只固定等 8 秒即备份/导入，本机 14:02 运行时已实际产生 0 字节备份
  （pre_update_20260902_140243.sql）；用户机器同流程会导致数据库被清空/导入残缺 → 打开总库存必然报错
- **修复 update.ps1 导入流程**：① MariaDB 就绪改为 mysqladmin ping 轮询（最多 120 秒）；② 备份为空但当前库有表时直接取消导入（不再可能毁掉唯一好数据）；
  ③ 每步导入检查退出码，失败立即中止并提示回滚命令；④ 改用 mysql source 导入（避免 PowerShell 管道逐行重编码）；⑤ 导入后额外验证总库存 4 张核心表可读
- **后端报错提示友好化**（GlobalExceptionHandler）：数据库异常不再把原始 SQL 弹给用户，改为可操作提示（重启系统重试/重新导入数据包），完整细节保留在后端日志；
  jar 重编译并重启，正常/报错两条路径均实测通过

### 8. 进出货长货品名自动换行（不再省略号截断）+ 本周/上周改周一起算

- **问题**：进出货表格记录数 >80 时启用虚拟滚动，此前虚拟模式为对齐固定 37px 行高，货品名强制 nowrap+省略号，长名（如 sushi…）展示不完整
- **变高行虚拟滚动（估算种子 + DOM 实测校正）**：货品名 CSS 自然换行（两种模式均生效，不截断不裁剪）；
  行高先用 canvas 按真实字体/列宽逐行估算做种子（参数与 CSS clamp() 完全一致），渲染后用真实 DOM 高度实测校正，虚拟画布前缀和随之修正——
  估算偏差只触发一次重算，不产生累积漂移；批量保存后回跳定位改用前缀和
  （第一版曾用估算高度强制限高导致个别行文字被裁剪，同日重做为自然换行+实测校正，无任何裁剪）
- **实测**（今年范围 18445 条虚拟模式）：横向截断 0、纵向裁剪 0、滚动中部/深处渲染带与上下留白接缝偏差 0px、滚到底正常、无 JS 报错；非虚拟模式（29 条）同样 0 截断
- **本周/上周周一起算**（用户反馈本周应为 31/8-2/9）：原为周日(getDay)起算（30/8-2/9），改 (getDay+6)%7 周一起算——本周 31/8-今天，上周一 24/8-日 30/8

### 9. 系统整体体检（晚间）

- 后端 8081 / MariaDB 3306 运行中；70 张表 mysqlcheck 全部 OK；
  总库存/进出货/最低库存/改价日志/仪表盘/碗碟/权限等 10 个核心接口全部 200；
  前端静态资源与最新构建一致（index-0TiVnUs1.js）；后端日志无真实故障（仅浏览器中途断开的常规噪音）

---
---
## 🗓️ 2026-09-01

### 1. 总库存「改价记录」（新表 price_change_log）

- **货品种类**每次更改单价 → 自动记录一条 log（旧价 → 新价、当天日期、操作人；价格未变不记录，只改名字不记录）
- **总库存页**展示：有改价记录的货品名旁显示 🕘 图标（无记录完全零痕迹）；悬停货品名提示最近一次改价；**点击货品名弹窗展示从旧到最新的完整历史**（旧价划线 → 新价，含日期与条数）
- 后端：新增 `PriceChangeLogMapper`（insertLog / listByProduct / latestAll）+ XML；`StockProductMapper.findById`（取旧价）；`StockProductService.update` 改价挂钩（decodeHtml 与流水/总库存货品名口径一致）；`StockEnhanceController` 新增 `GET /products/price-log`、`GET /products/price-log-latest`
- 建表 SQL 已追加 `add_new_tables.sql`（幂等；老库导入后执行一次即可）

### 2. 进出货：编辑补勾选「货品备注 / 备注编号」（当初漏勾漏填可补救）

- 编辑**进货**记录补勾选备注、编号留空 → 后端**自动生成下一个可用编号**（`StockService.updateInout` 支持 needGenerateCode，对齐创建路径；避让在库编号）
- 编辑行备注编号展示**对齐新增行**：前缀-编号组合框（纯进货编号框禁用显示「自动」；出货可手填且校验在库）；只填前缀（如 "AB-"）视为待自动生成，不会被当成编号入库；格式不完整拦截保存
- 分店 jXstockedit_data 无备注编号列，不受影响

### 3. 最低库存设置：清空输入 = 0

- 删除数值后失焦 / Ctrl+S 批量保存 / 行内保存 → 一律**视为 0**（取消最低库存限制），不再弹回原值逼用户手输 0；真正非法字符（abc 等）仍恢复原值
- 行内保存优先读最新待保存值，修复闭包旧值边缘错误

### 4. 货品备注卡片统计：根据货品判断展示

- "N PCS" 判断从硬编码 2 个货品（SALMON BELLY/HEAD 10PCS）推广为**通用规则**（名称/规格正则提取件数，任意 5/10/20PCS 自动匹配：📦 总件数 = 编号数 × N）
- 标签人性化：`总量: 345.57` → **`总重量: 345.57 Kilo`** / **`总件数: 160 PCS`**，新用户一眼看懂数字含义
- 数值统一 toFixed(2)，规避 BigDecimal stripTrailingZeros 的科学计数法显示隐患

### 5. 全站滚动条统一改版（index.css）

- 14px 加粗、圆角胶囊 + 悬空留边、hover/active 三态变色、轨道透明；横向滚动条同步
- `!important` 全局压制各页面散落的 6px 细条定义（add/corporate/cost/kpi/phone/qna/schedule/sidebar/staff 等），Firefox scrollbar-color 同步配色

### 6. 全站 Toast 改版（utils/toast.ts + styles/toast.css）

- 位置：右下角 → **顶部居中**（与报错提示位置一致；手机端贴顶全宽）
- 入场：顶部下滑弹性落位；退场向上收回
- 设计：毛玻璃白底 + 彩色圆形图标底衬（绿✓ 红✕ 黄！ 蓝ⓘ）+ 柔和大投影 + 底部进度条；关闭按钮悬停放大
- API 完全不变（showToast/showAlert/closeToast），全部调用点零改动自动套用

### 7. KPI 数据上传着色对齐（KpiEdit.tsx）

- `inputCls` 对齐 CostEdit / 旧系统 updateInputColors：**非编辑行也按数据状态着色**——有值(含 0)→浅蓝、未填→浅红；折扣列维持"关键字段 ≥4 项"规则
- 整月数据完整度打开页面即可扫视，不再只有编辑行变色

### 8. 侧边栏收起态悬浮 flyout（AppLayout.tsx + sidebar.css）

- 收起后悬浮分组图标 → 弹出白色手风琴面板；点击品牌/分店**在面板内逐级展开**（grid 平滑动画、箭头旋转、缩进+圆点层级），点击页面**直达**（例：集团架构 → tokyo Japanese cuisine → J1 Midvalley → 员工排班表）
- 当前所在页橙色高亮、hire 待审徽章保留、长名称省略号、导航后自动收起全部面板
- 旧「组名+页面列表」只读 tooltip 彻底移除（JSX/state/CSS 全清）

### 9. 侧边栏收起态 Flyout 与 Active 修复（AppLayout.tsx + sidebar.css）

- 收起侧栏后悬浮分组图标 → 白色手风琴面板：点击品牌/分店**面板内逐级展开**（grid 平滑动画、箭头旋转、缩进+圆点），点击页面直达（集团架构 → tokyo → J1 Midvalley → 员工排班表）
- 旧「组名+页面列表」只读 tooltip 移除（JSX/state/CSS 全清）
- **双 Active 修复**：组标题 active 由"点开过哪个组"（openGroups 残留）改为**跟随当前页面所在组**——点其他页面旧高亮自动消失；go() 导航清 openGroups/flyout 定时器；汉堡切换清 flyout，展开态侧栏与 flyout 不再并存
- 收起态下当前页所在组图标橙色反白，一眼可见当前位置

### 10. 部署脚本与静态资源治理

- 修复 `backend/static/assets` 孤儿构建产物堆积（index.es-* 系列从未被清理）；部署时以 `dist/assets` 为基准镜像同步，并同步复制 `index.html`

### 11. 总库存导出：日期范围选择（对齐旧 live 系统）

- 点击「导出数据」→ 弹出日期范围弹窗（默认本月；快捷 今天/本月/上月/全部；日期上限=今天；结束必填、开始≤结束校验）
- 语义对齐旧 stocklistapi.php：库存累积计算，**结束日期 = 截至该日的库存余额**（SQL `date <= endDate`）；开始日期不参与计算、仅用于 PDF 标注
- 「全部」（无开始且结束=今天）→ 用页面当前数据（对齐旧 usePageData）；指定范围 → `GET /stock/summary?endDate=` 拉取后导出
- PDF 日期行：有开始 → `Date Range: MM/DD/YYYY - MM/DD/YYYY`；否则 `As of Date`；J2 排除 Sake / 最低库存列 / 总计行等原有行为保留
- 后端：`StockSummaryMapper.summaryRows` 加可选 endDate 参数 + XML 条件；`StockSummaryService.summary(system, endDate)` 重载；`StockController` 加 endDate 入参

### 12. 总库存与 live「对不上」排查结论 + 文档沉淀（虚惊一场实录）

- **现象**：本地 `/records?system=j1` 总库存和 live `stocklistall?system=j1` 看起来对不上
- **排查**：`sync-live-stock.cjs --full` 全量流水对账（2025 至今三店 0 差异）→ 抓 live `stocklistapi.php?action=summary` JSON vs 本地同口径 SQL 逐行对账（行数/每行数量/库存合计/库存总值全部相等）
- **结论**：数据 100% 对齐，纯属**显示口径差异**：live 同货品不同进价拆多行（幽灵组，如 100 PLUS = 51@1.14 + 31@1.45 两行），新系统 `StockSummaryService`/前端 `mergeSummaryItems` 合并成一行（82，变体价存 `price_variants`）——总数一致，别当数据缺失去"补"
- 顺带确认两个非错误差异：live 名字里的 HTML 实体（`&#039;`）本地已按文档清洗；`SURUME IKA` 名字里有 live 带来的制表符
- **文档沉淀**：OPS.md 第二节新增「本机环境状态」（XAMPP 已弃用，改用内置库 runtime/mariadb，
  sync 脚本需设 `MYSQL_CMD`/`MYSQLDUMP_CMD`）+「总库存与 live 对不上标准排查流程」三步法；DB_IMPORT.md 验证清单加提醒 + 踩坑 #6
- 当天附带修复：XAMPP 数据目录损坏导致 MariaDB 起不来（孤儿表空间 + Aria 系统表损坏），改用内置库全新导入最新 dump (3).sql，全量验证通过后由 start.ps1 接管

### 13. 手机版进出货对齐旧 live（新模块：/m/inout + /api/stock/mobile/*）

- **后端** `MobileStockController`/`MobileStockService`/`MobileStockMapper`：完整复刻旧四步数据流（事务内）——
  ① jXstockeditmobile_data 主写 ② jXstocklist_total 缓存增减 ③ jXstockedit_data 镜像同步（receiver='Mobile' + mobile_ref_id）
  ④ 出货 HIFO 跨价格组拆行（FOR UPDATE）；指定价格层则单行直写并预检该层可用量
- 更新=关键字段变更撤旧加新/否则差值回补 + 桌面镜像删旧重同步；删除=mobile 硬删 + total 反冲 + mobile_ref_id 级联删桌面行
- 端点：records(CRUD) / price-tiers / options / totals；动态表名由 service 白名单映射
- **前端** `MobileInout.tsx`（路由 /m/inout?system=jX，独立布局无侧边栏）：日视图记录 + 前后翻日/今天、
  新增/编辑底部抽屉（类型分段、货品搜索下拉、出货价格层选择带可用量提示）、删除确认、总库存视图（读缓存表，带搜索）；桌面进出货页「手机版」按钮接通（原占位提示移除）
- 冒烟验证：创建进货→镜像+缓存 ✓；出货指定层→单行 @层价 ✓；PUT→镜像重写 ✓；DELETE→级联还原 ✓（测试数据已清理）

### 14. 电话版出货上线 + 数据源修正 + UI 对齐旧 live 手机应用

- **第一版后修正**：列表数量原读 `jXstocklist_total` 缓存表（已漂移：100 PLUS 缓存 1010，实际 82）；
  实测旧版 `stocklist_total` action 是**从 jXstockedit_data 实时计算**（按 product+code+spec 分组，注释「避免双重计算」）——已改同口径，
  截图对比验证：显示记录 255 / 总记录 262、各货品数量与 live 逐行一致
- **UI 像素级对齐旧 /mobile/ch/ 手机应用**（截取 live 页面实测）：白头区（返回/标题/日期/日历钮）、
  库存分类+区域双下拉（区域选项随分类联动）、搜索钮、stats（显示记录/总记录）、大圆角卡片 + 奶油编辑块、数量三位小数
- **电话版业务**：点 ✎ 改「剩余量」→ 保存时差值=出货量 → 实时按价格层预检 → HIFO 拆行 → batch-save 原子提交（receiver=当前用户名）
- **权限**：users.branch 校验（kh 全通/否则须含分店）覆盖全部 /api/stock/mobile/* 端点；分店 Tab 按 branch 过滤
- 路由定为 **/mobile/inout?system=j1|j2|j3**（/m/inout 重定向）；桌面进出货「手机版」按钮接通
- 明日续作清单已写入 docs/LEGACY_MOBILE.md 第六节（真机实测 / 出货记录 log 页 / 路径清理）

---

## 🗓️ 2026-08-29

## 1. 本地 AI 助手（Ollama + Qwen3-4B）：库存问答 / 进出货草稿 / 订单秒级解析

**背景**：进出货页面需要一个零费用 AI 助手帮用户查库存、录入出货单。选型本地 Ollama + Qwen3-4B Q4_K_M（GTX 1650 4GB 可装下）。安全设计：**AI 只生成草稿，用户确认后才写库**（走原有验证/HIFO/备注码流程）。

**后端**：
- 新增 `AiController`（POST `/api/ai/chat`、`/api/ai/parse-order`，受全局 JWT 保护）与 `AiService`（RestClient 调 Ollama `/api/chat`，think=false，工具循环 ≤6 轮）
- 6 个工具：`search_products` / `get_stock_summary` / `get_stock_records` / `get_minimum_alerts`（只读查询）；`draft_stock_inout`（单条草稿）/ `draft_order_batch`（批量草稿）
- **StockSummaryMapper 新增两条货品匹配查询**（草稿自动补全编号/规格/单价用）：
  - `latestProductInfo(table, words, full)`：最新一笔流水的货品信息（**取最新真实单价**，避免历史异常价；分词 AND 模糊 + 精确名优先；零库存/已售罄也能查到）
  - `stockDataProductInfo(words, full)`：台账 stock_data 兜底（从无流水的新品；无价时 AI 向用户追问）
  - 货品匹配三级兑底链：库存汇总（有净库存）→ 最新流水价 → 台账主表；**分词 AND 匹配**解决词序差异（"tanaka sake" → TANAKA VIET SAKE）
- 订单确定性解析 `/api/ai/parse-order`：正则解析 "udon-2 / nama panko -2 / 1. 2 kg XX"（单行多行通吃），跳过 Date/Kitchen 等表头，识别订单日期（D/M/Y）与送达分店（J1/J2/J3），**不走模型 → 11 条订单 1.5 秒全匹配**（纯模型路径曾需 89~234 秒且漏配）
- `application.yml` 新增 `ollama.base-url` / `ollama.model`（环境变量 OLLAMA_BASE_URL / OLLAMA_MODEL 可覆盖）

**前端**：
- 新增 `components/AiAssistant.tsx`：进出货页右下角聊天球（问答 / 单条草稿卡 / 批量订单草稿卡 + 送往分店下拉可改 / 对话内发「确认执行」直接触发批量执行）；`api/ai.ts`
- 多行或分段订单自动走确定性解析；确认后逐条调用原有 `createStockInout` 并汇总成功/失败，页面自动刷新

**性能调优**：模型上下文 8192→3072 + KV 缓存 q8_0（GPU 占比 70%→87%）；工具结果只回喂摘要给模型（大 JSON 直走内存给前端）

**数据修复**：执行 `sync_cleanup.sql` 清洗 HTML 实体货品名（F&amp;N→F&N、&#039;→' 等），流水/台账残留 0，总库存重复行合并（F&N SWEET CREAMER 净库存 12、S&B CURRY KO 6）

**升级路径**：无表结构变更；拉取后重跑 `一键启动.bat` 即可（后端 jar 已内置仓库）

---

## 2. 一键启动集成 AI 服务（新用户开箱即用）

- `start.ps1` 新增 `Ensure-Ollama` / `Ensure-AiModel` / `Download-Parallel`（8 线程分块 + 断点续传 + 校验重试）：Ollama(1.4GB, GitHub) 与 Qwen3-4B(2.4GB, HuggingFace) 缺失时自动下载、解压、`ollama create kunzz-ai` 导入后删除 gguf 释放空间
- 首次运行可选跳过（Y/S）；环境变量 `KUNZZ_SKIP_AI=1` 永久跳过；退出时自动停止 AI 服务
- 修复：8081 被自家旧后端进程占用时误报"端口被占" → 现自动终止旧实例重启
- README 新增「🤖 本地 AI 助手」章节；`backend/target/inventory-backend-1.0.0.jar`（含 AI 接口）首次纳入仓库，新克隆/下载 zip 的用户开箱即用

---
## 🗓️ 2026-08-27

## 1. 最低库存设置：从「全局唯一」改为「分系统独立」

**背景**：旧实现 `stock_minimum_settings` 只按 `product_name` 全局唯一，中央设置的某个货品最低库存会同时作用于 J1/J2/J3 分店的低库存预警（同一货品在不同分店库存被当成一致处理）。

**改动**：
- **表结构**：`stock_minimum_settings` 新增 `stock_system` 列（central/j1/j2/j3，默认 central），唯一键从 `(product_name)` 改为 `(stock_system, product_name)`
- **实体/仓储**：`StockMinimumSetting` 增加 `stockSystem` 字段；仓储改为 `findByStockSystemOrderByProductNameAsc`
- **Mapper**：`productsWithMinimum` 的 LEFT JOIN 增加 `m.stock_system = #{system}` 条件；`upsert` 改为按 系统+产品名（INSERT ... ON DUPLICATE KEY UPDATE）
- **服务层**：`listMinimumProducts` / `saveMinimum` / `saveMinimumBatch` / `listMinimum` 全部按系统读写（保存时校验系统合法性）
- **Dashboard 低库存预警**：每个系统只读取**自己的**最低库存设置，中央设置不再影响分店、分店之间互不影响
- **前端**：无需改动（Settings 页本就按系统 Tab 保存/展示，Dashboard 本就按系统分组显示预警）

**数据迁移**：现有全局设置默认归入 central（原 309 条，仅 HOT & SPICY DRESSING=1.00 有值）。

**升级路径**：
- 新用户：`database/u690174784_kunzz.sql` 已带新结构（外科手术式更新该表 CREATE/INSERT）
- 老用户：`start.ps1` `Ensure-NewTables` 自动补 `stock_system` 列 + 换唯一键；`add_new_tables.sql` 第 4 步同款幂等 SQL 可手动执行

---

## 2. 安装包修复：v1.0.1 源码 zip 的 jar 下载地址回退问题

**问题**：v1.0.1 Release 发布（17:41:22）早于「start.ps1 下载地址改为 v1.0.1」的提交（17:41:55），导致新用户下载的源码 zip 里 start.ps1 仍指向 **v1.0.0** 旧 jar → 新前端 + 旧后端，模糊/精确搜索切换不生效。

**修复**：将 v1.0.1 tag 强制移到最新提交 `79a5a23`，GitHub 按新 commit 重新生成源码 zip（已验证 zip 内 start.ps1 已指向 v1.0.1、前端/数据库包/碗碟照片均在包内）。

---

## 3. 全局 Toast 通知：1:1 对齐旧 live 系统

**背景**：新系统 18 个页面各自维护本地 toast 实现（右上角色块 / alert 样式 / 自绘进度条），视觉不统一，也与旧 live 系统不一致。

**改动**：
- **共享模块**：新增 `frontend/src/utils/toast.ts`（1:1 移植旧系统 `backend/js/toast.js`：`showToast(message, type, duration)` / `showAlert` / `closeToast`；MAX_TOASTS=5、默认 4000ms、右下角、白底彩色左边框 + 图标 + 关闭按钮 + 进度条 + 弹性滑入动画）和 `frontend/src/styles/toast.css`（逐字复制旧系统 `backend/css/toast.css`），在 `main.tsx` 全局引入
- **页面迁移**：18 个页面删除各自的 toast 状态/定时器/JSX，`showMsg` 统一改调全局 `showToast(msg, type)`（type: success/error/warning/info，语义对齐旧系统）
- **进出货补齐旧系统 toast 行为**：编辑保存「勾选货品备注但编号为空」→ error；新增记录弹窗创建 N 行 → `成功创建 N 行记录`；批量保存成功 → `成功保存 N 条记录`、编辑成功 → `记录更新成功`（对齐旧文案）

---

## 4. 进出货校验逻辑：对齐旧系统 batchSaveNewRows / saveRecord

**背景**：新系统保存只校验单价和备注码，旧系统一批校验缺失；且后端 createInout/updateInout 均不校验数量合法性，负数/双 0 数量可入库。

**批量保存新增行（saveNewRows）补齐**：
- 完全空行跳过；有内容的行校验：货品/规格/收货人必填（`请确保所有行都填写了货品名称、规格单位和收货人`）
- 数量非负（`行记录中存在负数数量`）、至少一项>0（`每行记录必须至少填入一项进货或出货数量`）
- 货品/编号存在性（`货品名称不存在，请从下拉列表中选择有效的货品` 等，防手输）
- 中央出货必须选目标单位（`当有出库数量时，请选择目标系统（J1、J2或J3）`）
- 无可存行 → info `没有需要保存的新记录`；成功 → `成功保存 N 条记录`

**编辑保存（saveEdit）补齐**：
- 负数数量、进货/出货不能同时为 0、货品/编号存在性、中央出货必须选目标单位
- **编辑出货库存校验**（旧系统 saveRecord 有、新系统完全缺失）：可用库存 = 现有库存 + 原出库数量（仅货品名和价格都未变时归还；RM0 跳过）；J 系统报 `库存显示不足`
- 货品备注勾选但备注编号为空 → error
- 成功文案对齐 `记录更新成功`

**说明**：后端 updateInout 仍无库存兜底校验（与旧 live 后端一致，校验在前端 saveRecord 层）；如需后端兜底可后续加。

---

## 5. 进出货表格：支持多行同时编辑

**背景**：原实现 `editingId` 单值，同一时间只能编辑一行；逐条修改效率低。

**改动**（`StockInout.tsx`）：
- 状态重构：`editingId: number | null` → `editingIds: Set<number>`；`editDraft` → `editDrafts: Record<id, draft>`（每行独立草稿）；新增 `editPriceOptions: Record<id, priceOptions[]>`（每行独立的出货价格批次下拉，替代原全局 `priceStock`——原状态已删除，新增行本就用每行独立的 `stockOptions`）
- 交互：点编辑按钮可连续打开多行，互不干扰；每行独立保存（✓）/取消（×）；Ctrl+S 保存全部编辑中行（逐行保存，某行校验失败只拦截该行）
- 自动回填/校验逻辑全部按行隔离：选货品/编号自动回填（编号/规格/类型/供应商/默认单价/价格批次）、数量互斥、改出货数量按行重载价格选项
- 实时刷新暂停条件：`editingId !== null` → `editingIds.size > 0`

---

## 6. 货品种类总览：全部展示 + 按员工系统权限过滤打码

**演进**（一天内三轮调整，最终形态如下；演进过程：≥2 间过滤 → 全部展示）：
1. 初版按用户建议做「≥2 间才显示」，发现 J2+J3 员工总览为空（库里没有纯 J2,J3 分配的货品）且 admin 无法管理系统分配，逐步修正
2. 最终按用户要求：**总览 = 完整货品总目录，全部展示**（607 条），不再按 ≥2 间过滤

**最终规则**：
- **无权限配置**（admin/demo）：显示全部货品、**真实**系统分配，可新增/编辑/删除/批准
- **有权限配置**（如只勾 J2,J3）：
  - 只显示「系统分配与自己权限**交集 ≥1 间**」的货品（`Central` 单间的看不到）
  - 系统分配列**只展示交集**（打码：`Central,J1,J2,J3` → 显示 `J2,J3`）
  - **打码行只读**（`_assignMasked` 标记，隐藏该行编辑/删除，保留批准）——防止用打码值保存覆盖真实分配
  - 分配完全在权限内的行：显示真实值，可正常编辑
  - 新增/编辑时「系统分配」多选框只能勾**自己有权限的系统**
- 各分店页面（中央/J1/J2/J3）过滤逻辑不变（FIND_IN_SET）
- 权限是异步加载的：`permsLoaded` state 触发重刷，避免首屏短暂显示未过滤列表

**总览入口权限**：对齐旧系统——总览**始终可见**，不受分店权限限制（旧系统权限面板本就无总览选项，且 `rebuildProductSystemDropdown` 强制保留总览）：
- `Staff.tsx`：库存权限面板系统选项移除「总览」；默认权限模板去掉 `'overview'`
- `StockProducts.tsx`：allowedKeys 自动切换逻辑 + 页面右上角系统选择下拉，两处都加 `s.key === 'overview' ||` 例外（初版漏了下拉，导致勾了权限的用户在下拉里看不到总览）
- 数据库无需迁移（无人勾过 overview）

**Mapper**：`StockProductMapper.xml` listRows 总览分支**不过滤**（曾短暂加过 ≥2 条件，随规则改回），返回全部；权限交集过滤/打码由前端按登录人做（后端 API 无用户上下文）

**数据参考**：全库 607 货品 = 单一间 493（Central 428 / J3 61 / J1 4）+ 多间 114（Central,J1,J2,J3 66 / J1,J2,J3 22 / Central,J3 13 / J1,J3 12 / Central,J1 1）

---

## 验证

- 中央设 SALMON=500 → 仅中央预警；J1 设 SALMON=50 → 仅 J1 预警；J2/J3 无设置不受影响 ✓
- 单条/批量保存、listMinimum、Settings 页列表均按系统独立 ✓
- 修改后的 dump 导入全新库验证：69 表导入成功、309 行数据、联合唯一键正确 ✓
- Toast：18 页面统一右下角旧系统样式；进出货保存/编辑/创建行/备注校验文案对齐旧系统 ✓
- 进出货：多行同时编辑、Ctrl+S 全存、编辑出货库存校验、货品/编号存在性校验 ✓
- 总览：admin 看全部 607 条真实分配可编辑；J2+J3 员工看 149 条（交集打码只读）；四间全勾看全部且行行可编辑 ✓
## 🗓️ 2026-08-26

## 1. 数据库更新至最新线上 dump

- 导入 `u690174784_kunzz (6).sql`（8/26 06:15 导出）：备份 → 修复排序规则（3 处 `utf8mb4_uca1400_ai_ci` → `utf8mb4_unicode_ci`）→ 重建导入 67 表 → 补 `operation_logs` + `phone_records` → 数据清洗（HTML 编码产品名、gender 空串、负数检查）→ 重启后端
- **结构补丁固化**：`add_new_tables.sql` 升级为「新系统结构补丁」（幂等），新增 `stock_data.price` 列（货品种类默认单价）；
  `DATA_SYNC_CHECKLIST.md` 新增「第 0.6 步：补建新系统结构（每次导入后必做）」；`start.ps1` `Ensure-NewTables` 自动补列

## 2. 进出货：新增记录弹窗对齐旧版 + Enter 创建

- 弹窗改回旧版设计：白底黑标题 `h3.modal-title`、2px 黑边 400px、灰色圆形关闭、`btn-modal` 绿色创建按钮
- 弹窗内按 **Enter 直接创建记录**（非 button 上，防双触发）；打开自动聚焦日期框、关闭清空备注、输入验证（对齐旧版 `saveNewRowRecord`）

## 3. 进出货：进/出数量互斥禁用（对齐旧版 enforceQuantityMutex）

- 填「进」→ 禁用「出」输入框；填「出」→ 禁用「进」输入框；两边为 0 都可输入（新增行 + 编辑行）

## 4. 进货单价自动抓取（货品种类单价优先）

- 货品种类新增 `stock_data.price` 列 + 「单价 (RM)」列维护（新行/编辑/只读）
- 进货输入数量 → 优先抓**货品种类单价**，无则显示 0.00；用户仍可手动改
- 后端接口 `GET /api/stock/products/default-price`（按货品名+编号取最新维护价）

## 5. 单价校验与 RM0 特殊出库

- **空单价拦截**：新增/编辑保存时单价为空或 < 0 拦截「单价不能为空且不能小于0」（前端 + 后端 `createInout`/`updateInout` 双重校验）；**0 合法**（RM0 需记录）
- **RM0 出货跳过库存校验**：`price <= 0` 不校验库存（赠品/损耗类特殊出库），正价照常校验
- 出货无库存：价格列显示「暂无库存价格」+「手动输入价格」选项（对齐旧版），手动输入时显示红色「无库存」提示

## 6. 进出货：搜索优化 + 精确搜索

- 搜索 300ms 防抖（对齐旧版 `setupRealTimeSearch`）+ 搜索后回第一页
- **模糊/精确切换**（隐蔽式：搜索框左侧图标，放大镜=模糊 / 等号=精确，点击图标切换+展开+聚焦）
- 后端 `exactMatch` 参数（中央 JPA + 分店 MyBatis 双链路，精确 = 产品名完全相等不区分大小写）

## 7. 货品下拉 Combobox 修复

- 点开下拉按**当前已选值过滤**（原来直接展示全部）；删除文字才展示所有；清空按钮显示全部

## 8. 小屏响应式全面修复

- 弹窗改 flex 纵向布局：`modal-content` 宽度 `min(460px, 100%)`、header/footer `flex-shrink:0` 常驻、`modal-body` 超高内部滚动（修复导出弹窗 footer 被遮挡）
- 日历弹窗 `max-width` + 定位防溢出；顶部按钮组 `flex-wrap` 换行

## 9. 货品种类：单价列 + 布局修正 + 权限

- 「规格」列右侧新增「单价 (RM)」列；表格列宽重排 12 列（原 nth-child 11 列错位）、状态列背景索引修正
- 新增行增加**保存按钮**（原只有删除）
- 权限新增「**总览**」系统选项；无总览权限用户首次进入自动落到第一个有权限的分店
- **系统分配仅总览可编辑**，其他分店锁死当前分店（保存时强制当前系统）
- 批准后**按批准时间排序**（最新批准的排最后，`updated_at` 升序）

## 10. 实时刷新（WebSocket）

- 后端：货品种类**新增/更新/删除/批准**后广播 `stock_changed(all)`（原只有进出货推送）
- 前端：货品种类页面接入 `useRealtime('*', ...)` 订阅所有系统变更自动刷新（编辑/保存/批准中不打断，结束后补刷）

## 11. 总库存：多单价合并展示

- 后端 `StockSummaryService`：按 产品+编号+规格 合并（SQL 仍按价格分组保留明细），输出 `price_count` + `price_variants`（各单价×库存×小计）
- 前端：单价列「多个单价 (N) ▾」→ 表格内嵌展开行显示各单价明细（单价×库存=小计）；合并总价 = Σ各单价×库存
- UI 多轮简化：按钮朴素文字居中、无边框装饰、展开行无提示无合计

---

## 附：Git 提交与当前状态

- 工作区改动涉及：`backend/`（Controller/Service/Mapper）+ `inventory-system/frontend/`（StockInout/StockProducts/StockRecords/Staff + api + styles）+ 数据库文档（add_new_tables.sql / DATA_SYNC_CHECKLIST.md / LIVE_OPS.md / README.md / start.ps1）
- 数据库：XAMPP MariaDB `u690174784_kunzz`（127.0.0.1:3306，root 无密码）；demo/demo123
- **注意**：`stock_data.price` 列是结构补丁（dump 不含），重新导库后必须执行 `add_new_tables.sql`（第 0.6 步）

## 附：部署速查

- **前端**：`cd inventory-system/frontend && npm run build` → `cp -rf dist/* backend/static/` → 清旧哈希文件
- **后端**：停 8081 进程 → `mvn -DskipTests package`（JAVA_HOME 用 Adoptium JDK 21）→ `java -Duser.timezone=GMT+8 -jar backend/target/inventory-backend-1.0.0.jar`（WorkingDirectory=backend/）
- **Maven**：`C:\Users\kunzz\.m2\wrapper\dists\apache-maven-3.9.16\<hash>\bin\mvn.cmd`
## 🗓️ 2026-08-25

## 1. 问卷（/qna）提交后可重新填写

- 后端 `QnaService.create()`：重复提交改为**覆盖更新**（upsert，保留原 id）
- 前端 `Qna.tsx`：刷新后回到可编辑状态（预填上次答案）；查看模式新增「重新填写」按钮

## 2. 进出货：快捷键 + 删除撤销（对齐 stockeditall.js）

- 快捷键：`Ctrl+S` 保存 / `Ctrl+Shift+Z` 撤销删除 / `Ctrl+D` 批量删除 / `Ctrl+A` 快速加行 / `Ctrl+Shift+A` 新增记录弹窗
- 删除后底部撤销条（10 秒可撤销）；新增 `PUT /api/stock/inout/restore` 批量恢复，中央↔分店**双向联动**（含回收站 restore 升级）

## 3. 进出货：下拉选单全面对齐 live

- Combobox 重构：portal 渲染到 body 防滚动容器裁剪、底部空间不足自动向上翻转、宽度内容自适应不换行
- 货品显示 `名称 (供应商)`（无供应商回退编号）、编号显示 `编号 (名称)`；**显示全部价格**，库存不足标注「(库存:X, 不足)」
- 选择编号自动回填货品名/规格/类型/供应商（新增行 + 编辑行）
- 手动输入价格后保持输入框显示（不再被切回下拉显示「请选择价格」）
- 后端 `COALESCE(SUM(...))` 修复：**全新进货价**（出库列全 NULL）不再被净库存计算吞掉——此前新价不出现在「单价与库存」下拉、HIFO 拆行、总库存、备注编号"在库"判断

## 4. 收货单位规则（对齐旧系统）

- 新增行：输入**进货数量即锁死「中央」**；出货时才可选 J1/J2/J3/中央
- 编辑模式：收货单位改为**可下拉修改**；修改目标单位后**自动同步分店记录**（生成/清理 `jXstockedit_data` + `jXstockinout_data`，修复"改了出货单位分店却无记录"）

## 5. 后端：编辑出货记录备注校验修复

- 编辑时**保持原备注编号**则跳过「在库」校验（该编号可能已被本记录自身消耗）——前端 `saveEdit` 同逻辑，修复"编辑保存不了"

## 6. 全页面保存防连点（对齐 batchSaveNewRows）

- 进出货 + 全部有保存操作的页面（Suppliers/Price/Menu/Jobs/Staff/Schedule/Dishware/DishwareBreak/DishwareTransfer/Phone/Evaluation/Timeline/JobPositions）
- 保存中按钮禁用 + 转圈，`if (saving) return` 挡重复提交/双击

## 7. 快速选择（时段）下拉统一 KPI/Cost 设计

- 橙色按钮 + 2px 黑边菜单 + 600 权重选项（对齐全站统一设计）

---

## 附：Git 提交与当前状态

- 提交 `9d81d4c`（57 文件，+2673/-734）已推送 origin/main；工作区干净、本地=远端
- **安全**：`live-credentials.json`（live 同步凭证）已被 `.gitignore` 排除未推送；`sync-live-stock.cjs` 无硬编码凭证
- 后端 jar 于 16:58 重建运行在 8081；前端最新 bundle `index-CtewFiZ3.js` + `index-BfWkcJtf.css`
- 新增文件：`CHANGELOG_2026-08-25.md` / `LIVE_OPS.md` / `sync-live-stock.cjs` / 数据库主包更新

## 附：部署速查

- **前端**：`cd inventory-system/frontend && npm run build` → `cp -rf dist/* backend/static/` → 清旧哈希文件（静态免重启；注意 CSS 哈希可能不变、勿误删）
- **后端**：停 8081 进程 → `mvn -DskipTests package`（JAVA_HOME 用 Adoptium JDK 21，`runtime/jre21` 是 JRE 无 javac）→ `java -Duser.timezone=GMT+8 -jar backend/target/inventory-backend-1.0.0.jar`（WorkingDirectory=backend/）
- **Maven**：`C:\Users\kunzz\.m2\wrapper\dists\apache-maven-3.9.16\<hash>\bin\mvn.cmd`（旧 `~/tools/apache-maven-3.9.9` 也可用）
- **数据库**：XAMPP MariaDB `u690174784_kunzz`（127.0.0.1:3306，root 无密码）；demo/demo123
## 🗓️ 2026-08-24

## 1. 全站实时更新（Realtime）

**需求**：任意窗口做库存写入 → 其他窗口自动刷新，高峰期不被打爆。

### 改动
| 文件 | 内容 |
|---|---|
| `backend/.../controller/StockController.java` | 所有库存写操作（出入库增改删、最低库存保存）广播 `{"type":"stock_changed","system":"all"}`——从「按系统广播」改为**无条件广播 all**，解决中央→分店跨系统不刷新的问题 |
| `frontend/src/utils/useRealtime.ts` | hook 升级：**节流 3s**（高峰期最多每 3s 刷一次）+ **尾部补刷**（写完停 1s 内补最后一次）+ **忙时暂停**（编辑行/弹窗开着跳过，结束后自动补刷）+ 支持 `'*'` 通配订阅 |
| `frontend/src/utils/RealtimeStatus.tsx`（新建）| 侧边栏左下角连接状态灯：绿=已连接 / 黄=连接中 / 红=离线重连 |
| `frontend/src/components/AppLayout.tsx` | 挂载 RealtimeStatus |
| `frontend/src/pages/StockInout.tsx` | `useRealtime(system, load, 1000, 3000, isBusy)`——busy = editingId/viewOpen/checkOpen/rowsModal/exportOpen/sysOpen |
| `frontend/src/pages/StockRecords.tsx` | 只刷当前查看的系统；切换系统时 `switchSystem` 总是重新拉取（原只在未加载时拉，会看到旧数据） |

### 验证
- 端到端实测：登录 → WS 连接 → 触发写 → 收到 `{"system":"all"}` 广播 ✅

### 设计要点（为什么）
- 广播只发信号不发数据（安全，前端自行调已认证 API 拉取）
- 节流在**前端**做，后端 GET 压力有上限（每页 ≤ 20 次/分），与写入频率无关
- 台账页只刷当前视图（1 GET/3s），比全量刷 4 系统省 75%

---

## 2. 邮件系统：新成员欢迎邮件 + 首次登录强制改密

**需求**：admin 添加成员填邮箱 → 邮箱收临时密码 → 首次登录强制重设自己的密码。

### 关键发现
- 旧系统 SMTP 配置在 `kunzzgroup-main/backend/mailer_config.php`：Gmail `kunzzsup@gmail.com` + 应用密码（`pobc jkvr yygb dhyk`）
- 旧欢迎邮件模板：`kunzzgroup-main/backend/generatecodeapi.php` 的 `sendWelcomeEmail()`
- 新后端原本是**空壳**（写死 `emailSent=false`），无 SMTP、无改密流程

### 改动
| 文件 | 内容 |
|---|---|
| `backend/pom.xml` | 加 `spring-boot-starter-mail` |
| `backend/src/main/resources/application.yml` | `spring.mail.*` SMTP 配置（环境变量可覆盖 SMTP_HOST/PORT/USER/PASS）+ `app.base-url`（欢迎邮件登录按钮地址） |
| `backend/.../service/MailService.java`（新建）| 发送欢迎邮件（复用旧模板：橙色调 + 临时密码高亮 + 登录按钮），失败记日志不阻塞建账号 |
| `backend/.../service/StaffService.java` | `createUser` 真实发邮件，`emailSent` 反映结果 |
| `backend/.../dto/LoginResponse.java` | 加 `mustChangePassword` |
| `backend/.../dto/UserVO.java` | 加 `isFirstLogin` |
| `backend/.../service/AuthService.java` | login 返回 `mustChangePassword`；新增 `changePassword()`（校验旧密码→设新→清 is_first_login，新密码 ≥6 位且不能与旧相同） |
| `backend/.../dto/ChangePasswordRequest.java`（新建）| 校验 |
| `backend/.../controller/AuthController.java` | `POST /api/auth/change-password`（需登录态） |
| `frontend/src/pages/ChangePassword.tsx`（新建）| 首次登录重设密码页（复用登录页视觉） |
| `frontend/src/pages/Login.tsx` | 登录后 `mustChangePassword` → 跳转 /change-password |
| `frontend/src/App.tsx` | 加 `/change-password` 路由（RequireAuth 包裹） |
| `frontend/src/components/AppLayout.tsx` | 兜底：`getMe` 发现 isFirstLogin 且不在改密页 → 强制跳转 |
| `frontend/src/types.ts` / `api/index.ts` | 类型 + `changePassword` API |
| `frontend/src/pages/AddEmployee.tsx` | 提示文案：emailSent → 「临时密码已发送到邮箱（首次登录需重设）」；否则显示临时密码手动告知 |
| `deploy-ec2.sh` | 环境文件加 SMTP_HOST/PORT/USER/PASS + APP_BASE_URL |

### 验证（全链路实测）
1. admin 建成员 → `emailSent=true`（真实邮件发到 kunzzsup 邮箱）✅
2. 临时密码登录 → `mustChangePassword=true` ✅
3. 改密成功 → is_first_login 清除 ✅
4. 新密码登录 → 正常进入 ✅
5. 旧临时密码再登录 → 401 拒绝 ✅

---

## 3. gender 枚举修复（`Data truncated for column 'gender'`）

**症状**：编辑职员保存报 `Data truncated for column 'gender'`。

### 根因
`users.gender` 是 `enum('male','female','other')`，MySQL 严格模式（STRICT_TRANS_TABLES）**不接受空串 `''`**。性别为空的成员编辑保存时表单回填 `''` → 写库报错。

### 改动（`backend/.../service/StaffService.java` + `StaffMapper`）
- `normalizeGender()`：空串/非法值 → NULL，大小写统一（`" Female "` → `female`）
- `createUser` / `updateUser` 都走规范化
- 新增 `StaffMapper.clearGender`：显式把性别清为 NULL（enum 不接受 `''` 且动态 UPDATE 跳过 null，必须单独语句）
- 验证：NULL 用户存空性别不报错 ✅；male→清空真正清为 NULL ✅；非法值 XX → NULL ✅

---

## 4. HTML 实体产品名清洗（负数库存 / 幽灵产品）

**症状**：总库存出现负数（如 `HOT &amp; SPICY DRESSING -1.00 / RM -22.60`）。

### 根因
旧系统/手机端把 `&` 存成 `&amp;`（还有 `&#039;` 撇号）。汇总按产品名分组时编码名被当成**不同产品**，且这些行多为**出库**（无对应入库）→ 幽灵负数组。

### 处理（2026-08-24 本地库）
清洗范围：`stockinout_data`(中央 10)、`j1stockedit_data`(52)、`j2stockedit_data`(24)、`j3stockedit_data`(47)、`j1stockinout_data`(1)、`stock_data`(7)、`stock_minimum_settings`(5，需先合并重复再删)。
`users.gender` 空串 2 条 → NULL。

### 两个坑（已写进清单文档）
1. **检查要逐个表查**——UNION 查询在部分工具里输出被截断，曾漏掉中央表
2. **撇号实体 `&#039;` 用 `CHAR(39)`**——SQL 字符串里写字面 `'` 会把语句打断
3. `stock_minimum_settings` 是 **product_name 唯一键**，编码行+正常行并存时先合并非零值再删编码行

### 产物
- `DATA_SYNC_CHECKLIST.md`（数据同步检查清单：第 0 步备份 / 0.5 导入 / 1 HTML实体 / 2 enum / 3 负数甄别 / 4 验证 + 速查表）
- 注意 `users.account_type` 枚举里有**合法的 `r&d`**，清洗时不要动它

---

## 5. 供应值算法对齐（J1/J2/J3供应）

**症状**：本地供应值和线上差好几倍（J1 32,055 vs 线上 96,568）。

### 根因（已用旧代码实锤）
- **线上**：J1/J2/J3供应 = **本月进货总额**——`stocklistapi.php getSupplyTotal`：`jXstockinout_data` 表，`SUM(in_quantity × price)`，只统计**当月**
- **本地原来**：当前库存总价值——`jXstockedit_data` 全历史净库存×单价

### 改动
- `StockSummaryMapper` + `.xml`：新增 `supplyValue(table, start, end)`（本月入库额）
- `StockSummaryService.summary()`：中央时对 j1/j2/j3 用新算法
- 验证：J2/J3 与线上**完全一致**（19,154.55 / 18,816.45），J1 差 119 为数据新旧

---

## 6. 导入最新线上数据 + 表结构变更适配

### 导入过程（用户提供 `u690174784_kunzz (3).sql`，phpMyAdmin dump）
1. 备份旧库（`backup_before_import_20260824.sql`）
2. **collation 不兼容**：dump 是 MariaDB 11.8 的 `utf8mb4_uca1400_ai_ci`，本地 XAMPP 是 MariaDB 10.4 不认 → `sed` 替换为 `utf8mb4_unicode_ci`
3. **必须删库重建**：dump 的 CREATE TABLE 无 IF NOT EXISTS，直接导入撞「表已存在」
4. 导入 67 表成功 → 跑清洗清单

### ⚠️ 表结构变更：最低库存设置改为全局
线上 `stock_minimum_settings` **删掉了 `stock_system` 列**（原为分店独立设置，现 product_name 全局唯一，对齐线上 `getLowStockAlerts` 的按产品名 JOIN）。
后端适配：
- `StockMinimumSetting` 实体：删 stockSystem 字段
- `StockMinimumSettingRepository`：删 findByStockSystemOrderByProductNameAsc
- `StockMinimumMapper.java/.xml`：productsWithMinimum 去掉 stock_system 条件；upsert 只按 product_name
- `StockService`：listMinimum/saveMinimum/saveMinimumBatch 去 system（system 参数保留但忽略）
- `DashboardService`：低库存 = 全局设置 × 各系统库存（任一系统低于全局最低即预警）

### 验证
- 总库存 RM 79,597.94（线上 79,597.95，1 分舍入差）
- J1 96,567.85 / J2 19,154.55 / J3 18,816.45 —— 与线上一致
- Dashboard / 最低库存接口全部正常
- 低库存预警 1 项 = j2 HOT & SPICY（库存 0 < 全局最低 1，真实数据）

---

## 7. 一键同步脚本（下次直接用）

| 文件 | 用途 |
|---|---|
| `sync-live-data.bat` | 拖入线上 dump → 自动：备份 → 修复 collation → 停后端 → 重建库导入 → 清洗 → 验证 → 重启后端 |
| `sync_cleanup.sql` | 清洗 SQL（HTML 实体 / 最低库存合并去重 / gender），幂等可重复执行 |
| `docs/OPS.md`（原 DATA_SYNC_CHECKLIST.md，已合并） | 手动执行/排错参考（含第 0.5 步导入流程） |

### 实测
脚本完整跑通：备份 ✅ → fixed_dump ✅ → 67 表 ✅ → 清洗 ✅ → 后端重启 ✅ → 数字与线上一致 ✅

### 两个脚本坑（已修）
1. **bat 文件必须 CRLF 行尾**（LF 会乱解析）
2. **bat 里 `%` 字面量要写 `%%`**（如 LIKE `'%%&amp;%%'`），否则被当变量展开为空

---

## 附：常用信息速查

- **本地栈**：XAMPP MariaDB 10.4（root 无密码）/ Spring Boot 8081 / Vite 5174（React）/ 官网 5175
- **Maven**：`~/tools/apache-maven-3.9.9/bin/mvn.cmd`
- **demo 账号**：`demo@kunzz.local` / `demo123`（后端 DataInitializer 自动重建）
- **SMTP**：Gmail `kunzzsup@gmail.com`（旧系统应用密码，生产可换企业邮箱）
- **线上参考**：`https://www.kunzzgroup.com/backend/stocklistapi.php?action=summary&system=central`
- **数据库 67 张表**，库存表：`stockinout_data`(中央)、`j1/j2/j3stockedit_data`(分店)、`jXstockinout_data`(分店流水)、`stock_data`(台账)、`stock_minimum_settings`(最低库存，全局)
