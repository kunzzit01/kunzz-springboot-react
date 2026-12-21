package com.kunzz.inventory.service;

import com.kunzz.inventory.common.BusinessException;
import com.kunzz.inventory.common.ProductName;
import com.kunzz.inventory.common.TxnDateGuard;
import com.kunzz.inventory.dto.MobileBatchSaveRequest;
import com.kunzz.inventory.dto.MobileStockRequest;
import com.kunzz.inventory.mapper.MobileStockMapper;
import com.kunzz.inventory.mapper.StockEditMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 手机版进出货（对齐旧系统 jXstockeditmobile_api.php 的完整数据流）
 *
 * 创建/更新/删除四步（事务内）：
 *   ① jXstockeditmobile_data 主写
 *   ② jXstocklist_total 缓存增减（手机总库存页数据源）
 *   ③ jXstockedit_data 镜像同步（receiver='Mobile' + mobile_ref_id 关联）
 *   ④ 出货 HIFO：按价格从高到低跨价格组拆行（无指定价格时）；指定价格层则单行直写并预检该层可用量
 * 删除/更新经 mobile_ref_id 级联桌面表，保证与 live 双跑期间数据互认。
 */
@Service
@RequiredArgsConstructor
public class MobileStockService {

    private final MobileStockMapper mobileStockMapper;
    private final StockEditMapper stockEditMapper;
    /** 复用桌面同一套「在库备注编号」判定（task 2026-11-03-mobile-remark-sync） */
    private final com.kunzz.inventory.mapper.StockInoutMapper stockInoutMapper;
    private final com.kunzz.inventory.mapper.StockDataSystemMapper stockDataSystemMapper;
    /** 与后台网页共用的货品锁，防同时出货（2026-12-11） */
    private final StockBatchLock stockBatchLock;

    private static final BigDecimal EPS = new BigDecimal("0.0001");

    // ---------- 查询 ----------

    public List<Map<String, Object>> records(String system, LocalDate start, LocalDate end, String productName) {
        String sys = sys(system);
        return mobileStockMapper.listRecords(mobileTable(sys),
                start == null ? null : start.toString(),
                end == null ? null : end.toString(),
                normalizeName(productName), 5000);
    }

    public Map<String, Object> record(String system, Integer id) {
        String sys = sys(system);
        Map<String, Object> r = mobileStockMapper.getRecord(mobileTable(sys), id);
        if (r == null) throw new BusinessException("记录不存在");
        return r;
    }

    /** 出货价格层（含可用量；负数=已超扣；价格从高到低） */
    public List<Map<String, Object>> priceTiers(String system, String productName, String codeNumber) {
        String sys = sys(system);
        return mobileStockMapper.tiersWithSpec(editTable(sys), normalizeName(productName), blankToNull(codeNumber));
    }

    /** 货品下拉（stock_data 主数据：产品名/编号/规格/类型） */
    public List<Map<String, Object>> productOptions() {
        return stockEditMapper.products();
    }

    /**
     * 电话版列表（对齐旧 stocklist_total action：按 product+code+spec 从桌面表实时计算，非缓存表）。
     * 返回 { items, summaryCount }——summaryCount 对齐旧 stats「总记录」口径。
     */
    public Map<String, Object> totals(String system) {
        String sys = sys(system);
        Map<String, Object> out = new LinkedHashMap<>();
        List<Map<String, Object>> items = mobileStockMapper.phoneStockList(editTable(sys), sys);
        // 停用货品不进手机版出货列表（按系统；2026-09-22 起**只认货品编号**，不再带名字）
        java.util.Set<String> inactive = new java.util.HashSet<>();
        for (String code : stockDataSystemMapper.inactiveKeys(sys)) {
            if (code != null && !code.isBlank()) inactive.add(code.trim());
        }
        if (!inactive.isEmpty()) {
            items.removeIf(it -> inactive.contains(keyPart(it.get("code_number"))));
        }
        out.put("items", items);
        out.put("summaryCount", mobileStockMapper.summaryCount(editTable(sys)));
        return out;
    }

    /**
     * 电话版批量出货（对齐旧 batch_save）：前端改「剩余量」→ 差值 = 出货量 → 已按价格层拆行。
     * 事务内：预检（按 product+price 聚合，不按 spec 过滤，与旧版一致）→ 逐行 mobile 主写 + 桌面镜像直写 + total 缓存增减。
     */
    @Transactional(isolation = org.springframework.transaction.annotation.Isolation.READ_COMMITTED) // 配合 StockBatchLock，见该类说明
    public List<Map<String, Object>> batchSave(MobileBatchSaveRequest req, String operator) {
        String sys = sys(req.system());
        if (req.rows() == null || req.rows().isEmpty()) throw new BusinessException("没有要保存的出货行");
        LocalDate date = req.documentDate() != null ? req.documentDate() : LocalDate.now();
        // 日期兜底校验（2026-10-27）：年份 <2000 直接拒绝
        TxnDateGuard.requireSane(date);
        // 同时出货防护：先锁本单所有货品，再做预检
        stockBatchLock.lock(req.rows().stream().map(r -> normalizeName(r.productName())).toArray(String[]::new));

        // ① 预检：按 (product, code, price) 聚合出货量，跨规格比对可用库存（对齐旧 outSummary 校验）
        Map<String, BigDecimal> summary = new LinkedHashMap<>();
        Map<String, MobileBatchSaveRequest.Row> rowByKey = new LinkedHashMap<>();
        for (MobileBatchSaveRequest.Row row : req.rows()) {
            String pname = normalizeName(row.productName());
            if (pname == null) throw new BusinessException("产品名称不能为空");
            BigDecimal out = nz(row.outQuantity());
            if (out.signum() <= 0) throw new BusinessException("产品 [" + pname + "] 出货数量必须大于 0");
            if (row.price() == null) throw new BusinessException("产品 [" + pname + "] 缺少价格层");
            String key = pname + "|" + blankToNull(row.codeNumber()) + "|" + row.price().stripTrailingZeros().toPlainString();
            summary.merge(key, out, BigDecimal::add);
            rowByKey.putIfAbsent(key, row);
        }
        for (Map.Entry<String, BigDecimal> e : summary.entrySet()) {
            MobileBatchSaveRequest.Row sample = rowByKey.get(e.getKey());
            checkTierStock(sys, normalizeName(sample.productName()), blankToNull(sample.codeNumber()), sample.price(), e.getValue());
        }

        // ② 备注编号校验（task 2026-11-03-mobile-remark-sync）：
        //    货品在「货品备注」里还有编号在库 → 手机出货必须选编号，否则这批货不进/不出货品备注。
        java.util.Map<String, Boolean> remarkRequired = new java.util.HashMap<>();
        for (MobileBatchSaveRequest.Row row : req.rows()) {
            String pname = normalizeName(row.productName());
            boolean need = remarkRequired.computeIfAbsent(pname,
                    n -> stockInoutMapper.countInStockRemarkNumber(editTable(sys), n) > 0);
            if (!need) continue;
            String rn = normalizeRemark(row.remarkNumber());
            if (rn == null) {
                throw new BusinessException("货品 [" + pname + "] 在「货品备注」里还有编号在库，手机出货必须先选择备注编号");
            }
            if (stockInoutMapper.countRemarkNumberInStock(editTable(sys), pname, rn) <= 0) {
                throw new BusinessException("备注编号 [" + rn + "] 不在库中，请重新选择");
            }
        }

        // ②.5 「整批出完」防超卖（task 2026-11-03-kilo-whole-code）：
        //     同一编号在本次请求里的出货合计 ≤ 该编号剩余量（防两个手机同时点整批 / 页面数据过期）。
        java.util.Map<String, BigDecimal> wholeByCode = new java.util.HashMap<>();
        for (MobileBatchSaveRequest.Row row : req.rows()) {
            if (!Boolean.TRUE.equals(row.wholeCode())) continue;
            String rn = normalizeRemark(row.remarkNumber());
            if (rn == null) continue;
            wholeByCode.merge(normalizeName(row.productName()) + "|" + rn, nz(row.outQuantity()), BigDecimal::add);
        }
        for (Map.Entry<String, BigDecimal> e : wholeByCode.entrySet()) {
            String key = e.getKey();
            int sep = key.indexOf('|');
            String pname = key.substring(0, sep);
            String rn = key.substring(sep + 1);
            BigDecimal remain = mobileStockMapper.remarkNumberStock(editTable(sys), pname, rn);
            BigDecimal left = remain == null ? BigDecimal.ZERO : remain;
            if (e.getValue().compareTo(left) > 0) {
                throw new BusinessException("备注编号 [" + rn + "] 剩余 " + left.stripTrailingZeros().toPlainString()
                        + "，本次整批出货 " + e.getValue().stripTrailingZeros().toPlainString()
                        + " 已超过剩余量（可能已被其他手机出掉），请刷新后重试");
            }
        }

        // ③ 逐行写入（mobile 主写 → 桌面镜像直写 → total 缓存）
        List<Map<String, Object>> created = new java.util.ArrayList<>();
        for (MobileBatchSaveRequest.Row row : req.rows()) {
            String pname = normalizeName(row.productName());
            BigDecimal out = nz(row.outQuantity());
            LocalTime time = row.time() != null && !row.time().isBlank()
                    ? LocalTime.parse(row.time().length() > 8 ? row.time().substring(0, 8) : row.time())
                    : LocalTime.now();

            Map<String, Object> r = new LinkedHashMap<>();
            r.put("date", date.toString());
            r.put("time", time.toString());
            r.put("productName", pname);
            r.put("codeNumber", blankToNull(row.codeNumber()));
            r.put("specification", blankToNull(row.specification()));
            r.put("type", blankToNull(row.type()));
            r.put("inQuantity", BigDecimal.ZERO);
            r.put("outQuantity", out);
            r.put("receiver", operator);
            // 备注编号：同一货品拆成多行时，每行都带同一个编号（货品备注按编号聚合净额）
            String remarkNumber = normalizeRemark(row.remarkNumber());
            boolean remarkChecked = remarkNumber != null || Boolean.TRUE.equals(row.productRemarkChecked());
            r.put("remarkNumber", remarkNumber);
            r.put("productRemarkChecked", remarkChecked);
            mobileStockMapper.insertRecord(mobileTable(sys), r);
            Integer refId = toInt(r.get("id"));

            syncToDesktop(sys, pname, blankToNull(row.codeNumber()), blankToNull(row.specification()),
                    blankToNull(row.type()), BigDecimal.ZERO, out, row.price(), date, time, refId,
                    remarkNumber, remarkChecked);
            guardBatches(sys, List.of(), refId);
            applyTotal(sys, pname, blankToNull(row.codeNumber()), blankToNull(row.specification()),
                    BigDecimal.ZERO, out);
            created.add(record(sys, refId));
        }
        return created;
    }

    // ---------- 创建（对齐 handlePost） ----------

    @Transactional(isolation = org.springframework.transaction.annotation.Isolation.READ_COMMITTED) // 配合 StockBatchLock，见该类说明
    public Map<String, Object> create(MobileStockRequest req) {
        String sys = sys(req.system());
        String name = normalizeName(req.productName());
        if (name == null) throw new BusinessException("产品名称不能为空");
        stockBatchLock.lock(name);
        LocalDate date = req.date() != null ? req.date() : LocalDate.now();
        // 日期兜底校验（2026-10-27）：年份 <2000 直接拒绝
        TxnDateGuard.requireSane(date);
        LocalTime time = req.time() != null ? req.time() : LocalTime.now();
        BigDecimal in = nz(req.inQuantity());
        BigDecimal out = nz(req.outQuantity());
        // 2026-12-21：负数量会被库存校验忽略、却照样进总库存/缓存（进 -5 + 出 3 以前能存进去）
        if (in.signum() < 0 || out.signum() < 0) throw new BusinessException("进货/出货数量不能是负数");
        if (in.signum() <= 0 && out.signum() <= 0) throw new BusinessException("进货/出货数量至少填写一项");
        String code = blankToNull(req.codeNumber());
        String spec = blankToNull(req.specification());
        // 出货指定价格层 → 预检该层可用量（对齐旧 batch 预检口径，超扣直接拒绝）
        if (out.signum() > 0 && req.price() != null) {
            checkTierStock(sys, name, code, req.price(), out);
        }
        // 备注编号（task 2026-11-03-mobile-remark-sync）：出货时货品有编号在库就必须带编号
        String remarkNumber = normalizeRemark(req.remarkNumber());
        boolean remarkChecked = remarkNumber != null || Boolean.TRUE.equals(req.productRemarkChecked());
        if (out.signum() > 0) {
            if (remarkNumber == null
                    && stockInoutMapper.countInStockRemarkNumber(editTable(sys), name) > 0) {
                throw new BusinessException("货品 [" + name + "] 在「货品备注」里还有编号在库，手机出货必须先选择备注编号");
            }
            if (remarkNumber != null
                    && stockInoutMapper.countRemarkNumberInStock(editTable(sys), name, remarkNumber) <= 0) {
                throw new BusinessException("备注编号 [" + remarkNumber + "] 不在库中，请重新选择");
            }
        }

        Map<String, Object> r = new LinkedHashMap<>();
        r.put("date", date.toString());
        r.put("time", time.toString());
        r.put("productName", name);
        r.put("codeNumber", code);
        r.put("specification", spec);
        r.put("type", blankToNull(req.type()));
        r.put("inQuantity", in);
        r.put("outQuantity", out);
        r.put("receiver", blankToNull(req.receiver()));
        r.put("remarkNumber", remarkNumber);
        r.put("productRemarkChecked", remarkChecked);
        mobileStockMapper.insertRecord(mobileTable(sys), r);
        Integer refId = toInt(r.get("id"));

        syncToDesktop(sys, name, code, spec, blankToNull(req.type()), in, out, req.price(), date, time, refId,
                remarkNumber, remarkChecked);
        guardBatches(sys, List.of(), refId);
        applyTotal(sys, name, code, spec, in, out);
        return record(sys, refId);
    }

    // ---------- 更新（对齐 handlePut：关键字段变更 → 撤旧加新；否则差值回补；桌面镜像删旧重同步） ----------

    @Transactional(isolation = org.springframework.transaction.annotation.Isolation.READ_COMMITTED) // 配合 StockBatchLock，见该类说明
    public Map<String, Object> update(Integer id, MobileStockRequest req) {
        String sys = sys(req.system());
        String table = mobileTable(sys);
        Map<String, Object> old = mobileStockMapper.getRecord(table, id);
        if (old == null) throw new BusinessException("记录不存在");

        String newName = req.productName() != null ? normalizeName(req.productName())
                : str(old.get("product_name"));
        stockBatchLock.lock(str(old.get("product_name")), newName);
        LocalDate date = req.date() != null ? req.date() : toLocalDate(old.get("date"));
        // 日期兜底校验（2026-10-27）：年份 <2000 直接拒绝（历史脏数据改单时也会被拦下）
        TxnDateGuard.requireSane(date);
        LocalTime time = req.time() != null ? req.time() : toLocalTime(old.get("time"));
        String newCode = req.codeNumber() != null ? blankToNull(req.codeNumber()) : str(old.get("code_number"));
        String newSpec = req.specification() != null ? blankToNull(req.specification()) : str(old.get("specification"));
        String newType = req.type() != null ? blankToNull(req.type()) : str(old.get("type"));
        BigDecimal newIn = req.inQuantity() != null ? req.inQuantity() : bd(old.get("in_quantity"));
        BigDecimal newOut = req.outQuantity() != null ? req.outQuantity() : bd(old.get("out_quantity"));
        String newReceiver = req.receiver() != null ? blankToNull(req.receiver()) : str(old.get("receiver"));
        if (newIn.signum() < 0 || newOut.signum() < 0) throw new BusinessException("进货/出货数量不能是负数");
        if (newIn.signum() <= 0 && newOut.signum() <= 0) throw new BusinessException("进货/出货数量至少填写一项");
        // 库存校验（2026-12-11）：不再在这里预检该层可用量——那时旧镜像行还在，可用量少算了本记录自己的出货，
        // 会把合法的改单误拦。改为写完后由 guardBatches 对比前后（见下方），不够就整笔回滚。
        // 备注编号：请求没传就沿用原值；出货时货品有编号在库则必须带编号（task 2026-11-03-mobile-remark-sync）
        String newRemarkNumber = req.remarkNumber() != null
                ? normalizeRemark(req.remarkNumber()) : normalizeRemark(str(old.get("remark_number")));
        boolean newRemarkChecked = req.productRemarkChecked() != null
                ? Boolean.TRUE.equals(req.productRemarkChecked())
                : (newRemarkNumber != null || isChecked(old.get("product_remark_checked")));
        if (newOut.signum() > 0) {
            if (newRemarkNumber == null
                    && stockInoutMapper.countInStockRemarkNumber(editTable(sys), newName) > 0) {
                throw new BusinessException("货品 [" + newName + "] 在「货品备注」里还有编号在库，手机出货必须先选择备注编号");
            }
            if (newRemarkNumber != null
                    && stockInoutMapper.countRemarkNumberInStock(editTable(sys), newName, newRemarkNumber) <= 0) {
                throw new BusinessException("备注编号 [" + newRemarkNumber + "] 不在库中，请重新选择");
            }
        }

        Map<String, Object> r = new LinkedHashMap<>();
        r.put("id", id);
        r.put("date", date.toString());
        r.put("time", time.toString());
        r.put("productName", newName);
        r.put("codeNumber", newCode);
        r.put("specification", newSpec);
        r.put("type", newType);
        r.put("inQuantity", newIn);
        r.put("outQuantity", newOut);
        r.put("receiver", newReceiver);
        r.put("remarkNumber", newRemarkNumber);
        r.put("productRemarkChecked", newRemarkChecked);
        mobileStockMapper.updateRecord(table, r);

        // 总数缓存：关键字段变更 → 撤旧键加新键；否则同键差值（对齐旧 updateStocklistTotal 调用）
        String oldName = str(old.get("product_name"));
        String oldCode = str(old.get("code_number"));
        String oldSpec = str(old.get("specification"));
        BigDecimal oldIn = bd(old.get("in_quantity"));
        BigDecimal oldOut = bd(old.get("out_quantity"));
        boolean keyChanged = !newName.equals(oldName) || !eq(newCode, oldCode) || !eq(newSpec, oldSpec);
        if (keyChanged) {
            applyTotal(sys, oldName, oldCode, oldSpec, oldIn.negate(), oldOut.negate());
            applyTotal(sys, newName, newCode, newSpec, newIn, newOut);
        } else {
            applyTotal(sys, newName, newCode, newSpec, newIn.subtract(oldIn), newOut.subtract(oldOut));
        }

        // 桌面镜像：删旧拆行 → 按新数据重新同步（对齐旧 PUT）
        List<Map<String, Object>> oldRows = mobileStockMapper.desktopRowsByRef(editTable(sys), id, sys);
        mobileStockMapper.deleteDesktopByRef(editTable(sys), id, sys);
        syncToDesktop(sys, newName, newCode, newSpec, newType, newIn, newOut, req.price(), date, time, id,
                newRemarkNumber, newRemarkChecked);
        guardBatches(sys, oldRows, id);
        return record(sys, id);
    }

    // ---------- 删除（对齐 handleDelete：mobile 硬删 + total 反冲 + mobile_ref_id 级联删桌面行） ----------

    @Transactional(isolation = org.springframework.transaction.annotation.Isolation.READ_COMMITTED) // 配合 StockBatchLock，见该类说明
    public void delete(Integer id, String system) {
        String sys = sys(system);
        Map<String, Object> old = mobileStockMapper.getRecord(mobileTable(sys), id);
        if (old == null) throw new BusinessException("记录不存在");
        stockBatchLock.lock(str(old.get("product_name")));
        List<Map<String, Object>> oldRows = mobileStockMapper.desktopRowsByRef(editTable(sys), id, sys);
        mobileStockMapper.deleteRecord(mobileTable(sys), id);
        applyTotal(sys, str(old.get("product_name")), str(old.get("code_number")), str(old.get("specification")),
                bd(old.get("in_quantity")).negate(), bd(old.get("out_quantity")).negate());
        mobileStockMapper.deleteDesktopByRef(editTable(sys), id, sys);
        // 库存校验（2026-12-11）：删除已被出掉的手机进货 → 批次变负数 → 整笔回滚
        guardBatches(sys, oldRows, null);
    }

    /**
     * 桌面删除联动（双向闭环）：桌面进出货删除手机镜像行 → 同步硬删手机台账记录 + 反冲缓存。
     * 手机记录已不存在时静默返回（幂等）。
     */
    @Transactional
    public void deleteByDesktopRef(Integer refId, String system) {
        String sys = sys(system);
        Map<String, Object> old = mobileStockMapper.getRecord(mobileTable(sys), refId);
        if (old == null) return;
        mobileStockMapper.deleteRecord(mobileTable(sys), refId);
        applyTotal(sys, str(old.get("product_name")), str(old.get("code_number")), str(old.get("specification")),
                bd(old.get("in_quantity")).negate(), bd(old.get("out_quantity")).negate());
    }

    /**
     * 桌面恢复联动（双向闭环）：桌面进出货恢复手机镜像行 → 重建手机台账记录 + 回补缓存。
     * 手机记录已存在时静默返回（幂等）。
     */
    @Transactional
    public void restoreByDesktopRef(Integer refId, String system, Map<String, Object> desktopRow) {
        String sys = sys(system);
        if (mobileStockMapper.getRecord(mobileTable(sys), refId) != null) return;
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("date", str(desktopRow.get("date")));
        r.put("time", str(desktopRow.get("time")));
        r.put("productName", str(desktopRow.get("product_name")));
        r.put("codeNumber", str(desktopRow.get("code_number")));
        r.put("specification", str(desktopRow.get("specification")));
        r.put("type", str(desktopRow.get("type")));
        r.put("inQuantity", bd(desktopRow.get("in_quantity")));
        r.put("outQuantity", bd(desktopRow.get("out_quantity")));
        r.put("receiver", str(desktopRow.get("receiver")));
        r.put("remarkNumber", normalizeRemark(str(desktopRow.get("remark_number"))));
        r.put("productRemarkChecked", isChecked(desktopRow.get("product_remark_checked")));
        mobileStockMapper.insertRecordWithRef(mobileTable(sys), r);
        // 桌面镜像行回指重建后的手机记录（链接只存在桌面表 mobile_ref_id 列上）
        mobileStockMapper.updateMobileRefId(editTable(sys), ((Number) desktopRow.get("id")).intValue(),
                ((Number) r.get("newId")).intValue());
        applyTotal(sys, str(desktopRow.get("product_name")), str(desktopRow.get("code_number")), str(desktopRow.get("specification")),
                bd(desktopRow.get("in_quantity")), bd(desktopRow.get("out_quantity")));
    }

    // ---------- 桌面镜像同步（对齐 syncToJ1StockEditData 'insert'） ----------

    private void syncToDesktop(String sys, String productName, String codeNumber, String specification, String type,
                               BigDecimal in, BigDecimal out, BigDecimal priceIn, LocalDate date, LocalTime time, Integer refId,
                               String remarkNumber, boolean remarkChecked) {
        String table = editTable(sys);

        // 智能匹配信息：最近一条非 Mobile 来源记录 → 台账主数据兜底
        Map<String, Object> match = mobileStockMapper.latestMatchInfo(table, productName);
        if (match == null) match = mobileStockMapper.masterInfo(productName);
        String type2 = (type != null && !type.isBlank()) ? type
                : (match != null && match.get("type") != null ? str(match.get("type")) : null);
        if ((type2 == null || type2.isBlank())) type2 = mobileStockMapper.masterCategory(productName);
        BigDecimal price2 = priceIn != null ? priceIn
                : (match != null && match.get("price") != null ? bd(match.get("price")) : BigDecimal.ZERO);

        // 入库（或无出货）：单行插入（spec 口径：matchInfo 优先，对齐旧版）
        if (out.signum() <= 0) {
            String spec2 = (match != null && match.get("specification") != null)
                    ? str(match.get("specification")) : specification;
            insertDesktopRow(table, date, time, codeNumber, productName, in, BigDecimal.ZERO, spec2, price2, type2, sys, refId,
                    remarkNumber, remarkChecked);
            return;
        }

        // 出库且已指定价格层（前端选层）：单行直写该层，spec 取该层在库批次规格（对齐 direct 分支）
        if (priceIn != null) {
            String directSpec = mobileStockMapper.resolveInboundSpecForPrice(table, productName, codeNumber, priceIn);
            if (directSpec == null) {
                directSpec = (specification != null && !specification.isBlank()) ? specification
                        : (match != null && match.get("specification") != null ? str(match.get("specification")) : null);
            }
            insertDesktopRow(table, date, time, codeNumber, productName, BigDecimal.ZERO, out, directSpec, priceIn, type2, sys, refId,
                    remarkNumber, remarkChecked);
            return;
        }

        // 出库未指定价格：HIFO 高价先扣、跨价格组拆行（SELECT … FOR UPDATE）
        List<Map<String, Object>> tiers = mobileStockMapper.hifoTiers(table, productName, codeNumber, specification);
        BigDecimal remaining = out;
        for (Map<String, Object> tier : tiers) {
            if (remaining.signum() <= 0) break;
            BigDecimal available = bd(tier.get("available"));
            BigDecimal deduct = available.min(remaining);
            if (deduct.signum() <= 0) continue;
            String tierSpec = str(tier.get("specification"));
            insertDesktopRow(table, date, time, codeNumber, productName, BigDecimal.ZERO, deduct,
                    tierSpec, bd(tier.get("price")),
                    tier.get("type") != null ? str(tier.get("type")) : type2, sys, refId,
                    remarkNumber, remarkChecked);
            remaining = remaining.subtract(deduct);
        }
        // 层扣完仍有剩 → 库存不够，整笔拒绝（事务回滚，手机记录也不会留下）。
        // 2026-12-11 之前这里按最低价层兜底插一行，允许负库存（与旧版一致）；按用户要求改为拒绝。
        if (remaining.compareTo(EPS) > 0) {
            throw new BusinessException("产品 [" + productName + "] 库存不足！可用库存: "
                    + out.subtract(remaining).stripTrailingZeros().toPlainString()
                    + "，请求出库: " + out.stripTrailingZeros().toPlainString() + "。请先补录进货");
        }
    }

    // ---------- 批次库存校验（2026-12-11） ----------

    /**
     * 手机写入（新增 / 批量出货 / 编辑 / 删除）完成后，对比本记录镜像行涉及的每个批次（货品 + 编号 + 单价）：
     * 库存减少的批次，结果不能 < 0，已是负数的批次不能更负。不满足就抛异常，整个事务回滚。
     * oldRows = 改动前本记录的镜像行（新增时为空）；refId = 改动后仍存在的手机记录（删除时为 null）。
     */
    private void guardBatches(String sys, List<Map<String, Object>> oldRows, Integer refId) {
        List<Map<String, Object>> newRows = refId == null ? List.of()
                : mobileStockMapper.desktopRowsByRef(editTable(sys), refId, sys);
        Map<String, Object[]> batches = new LinkedHashMap<>(); // key → {name, code, price, delta}
        java.util.function.BiConsumer<Map<String, Object>, Integer> add = (row, sign) -> {
            String name = str(row.get("product_name"));
            String code = blankToNull(str(row.get("code_number")));
            BigDecimal price = row.get("price") == null ? BigDecimal.ZERO
                    : bd(row.get("price")).setScale(2, java.math.RoundingMode.HALF_UP);
            BigDecimal net = bd(row.get("in_quantity")).max(BigDecimal.ZERO)
                    .subtract(bd(row.get("out_quantity")).max(BigDecimal.ZERO));
            String key = keyPart(name) + "|" + keyPart(code) + "|" + price.toPlainString();
            Object[] b = batches.computeIfAbsent(key, k -> new Object[]{name, code, price, BigDecimal.ZERO});
            b[3] = ((BigDecimal) b[3]).add(sign > 0 ? net : net.negate());
        };
        for (Map<String, Object> r : oldRows) add.accept(r, -1);
        for (Map<String, Object> r : newRows) add.accept(r, +1);

        for (Object[] b : batches.values()) {
            BigDecimal delta = (BigDecimal) b[3];
            if (delta.signum() >= 0) continue;
            BigDecimal after = nz(mobileStockMapper.availableAtPrice(editTable(sys), (String) b[0], (String) b[1], (BigDecimal) b[2]));
            BigDecimal before = after.subtract(delta);
            if (after.signum() < 0 && after.compareTo(before) < 0) {
                String code = b[1] == null ? "" : "编号 " + b[1] + "，";
                throw new BusinessException("库存不足：产品 [" + b[0] + "] (" + code + "价格 RM"
                        + ((BigDecimal) b[2]).stripTrailingZeros().toPlainString() + ") 操作后库存会从 "
                        + before.stripTrailingZeros().toPlainString() + " 变成 "
                        + after.stripTrailingZeros().toPlainString() + "。进货已被出掉的请先删出货，出货不够的请先补录进货");
            }
        }
    }

    private void insertDesktopRow(String table, LocalDate date, LocalTime time, String codeNumber, String productName,
                                  BigDecimal in, BigDecimal out, String spec, BigDecimal price, String type, String sys, Integer refId,
                                  String remarkNumber, boolean remarkChecked) {
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("date", date.toString());
        r.put("time", time.toString());
        r.put("codeNumber", codeNumber);
        r.put("productName", productName);
        r.put("inQuantity", in);
        r.put("outQuantity", out);
        r.put("specification", spec);
        r.put("price", price);
        r.put("targetSystem", sys);
        r.put("type", type);
        r.put("mobileRefId", refId);
        r.put("remarkNumber", remarkNumber);
        r.put("productRemarkChecked", remarkChecked);
        mobileStockMapper.insertDesktopRow(table, r);
    }

    // ---------- 库存总数缓存 ----------

    /** 库存总数缓存：total_qty += inDelta − outDelta */
    private void applyTotal(String sys, String productName, String codeNumber, String specification,
                            BigDecimal inDelta, BigDecimal outDelta) {
        if (productName == null || productName.isBlank()) return;
        String table = totalTable(sys);
        int n = mobileStockMapper.adjustTotal(table, productName, codeNumber, blankToNull(specification), inDelta, outDelta);
        if (n == 0) {
            mobileStockMapper.insertTotal(table, productName, codeNumber, blankToNull(specification),
                    nz(inDelta).subtract(nz(outDelta)));
        }
    }

    private void checkTierStock(String sys, String productName, String codeNumber, BigDecimal price, BigDecimal outQty) {
        BigDecimal avail = mobileStockMapper.availableAtPrice(editTable(sys), productName, codeNumber, price);
        BigDecimal a = avail == null ? BigDecimal.ZERO : avail;
        if (outQty.compareTo(a) > 0) {
            throw new BusinessException("产品 [" + productName + "] (价格 RM" + price.stripTrailingZeros().toPlainString()
                    + ") 库存不足！可用库存: " + a.stripTrailingZeros().toPlainString()
                    + "，请求出库: " + outQty.stripTrailingZeros().toPlainString());
        }
    }

    // ---------- 工具 ----------

    private String sys(String system) {
        String s = system == null ? "" : system.trim().toLowerCase();
        if (!List.of("j1", "j2", "j3").contains(s)) throw new BusinessException("无效的系统参数: " + system);
        return s;
    }

    private String mobileTable(String sys) { return sys + "stockeditmobile_data"; }
    private String editTable(String sys) { return sys + "stockedit_data"; }
    private String totalTable(String sys) { return sys + "stocklist_total"; }

    /** 产品名统一：HTML 实体解码 + 空白规范化（对齐旧 API Normalize &amp; to &amp;）
     *  2026-09-24：并入 ProductName.normalize —— 顺带把制表符/连续空格折叠成单个空格，
     *  否则手机端录入的名字会和桌面端/历史流水对不上，同一条货品裂成两行 */
    private String normalizeName(String name) {
        String s = ProductName.normalize(name);
        return (s == null || s.isBlank()) ? null : s;
    }

    private String blankToNull(String s) { return (s == null || s.isBlank()) ? null : s.trim(); }

    /** 备注编号规范：去空白 + 大写（与桌面 remarkNumber 口径一致） */
    private String normalizeRemark(String rn) {
        String s = blankToNull(rn);
        return s == null ? null : s.toUpperCase();
    }

    /** 数据库/JSON 里的勾选值兼容判读（0/1、true/false、'1'/'0'） */
    private boolean isChecked(Object v) {
        if (v == null) return false;
        if (v instanceof Boolean b) return b;
        if (v instanceof Number n) return n.intValue() != 0;
        String t = String.valueOf(v).trim();
        return "1".equals(t) || "true".equalsIgnoreCase(t);
    }

    private BigDecimal nz(BigDecimal v) { return v == null ? BigDecimal.ZERO : v; }

    private BigDecimal bd(Object v) {
        if (v == null) return BigDecimal.ZERO;
        if (v instanceof BigDecimal b) return b;
        return new BigDecimal(String.valueOf(v));
    }

    private String str(Object v) { return v == null ? null : String.valueOf(v); }

    /** 停用名单 key 用：null/空白 → 空串（两侧口径一致，避免 "null" 与 "" 对不上） */
    private String keyPart(Object v) { String s = str(v); return s == null ? "" : s.trim(); }

    private Integer toInt(Object v) {
        if (v == null) return null;
        if (v instanceof Number n) return n.intValue();
        return Integer.parseInt(String.valueOf(v));
    }

    private boolean eq(String a, String b) {
        String x = a == null ? null : a.trim();
        String y = b == null ? null : b.trim();
        return x == null ? y == null : x.equals(y);
    }

    private LocalDate toLocalDate(Object v) {
        if (v == null) return LocalDate.now();
        String s = String.valueOf(v);
        return LocalDate.parse(s.length() > 10 ? s.substring(0, 10) : s);
    }

    private LocalTime toLocalTime(Object v) {
        if (v == null) return LocalTime.now();
        String s = String.valueOf(v);
        return LocalTime.parse(s.length() > 8 ? s.substring(0, 8) : s);
    }
}
