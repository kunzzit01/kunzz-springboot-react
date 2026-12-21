package com.kunzz.inventory.service;

import com.kunzz.inventory.common.BusinessException;
import com.kunzz.inventory.common.TxnDateGuard;
import com.kunzz.inventory.dto.*;
import com.kunzz.inventory.entity.*;
import com.kunzz.inventory.mapper.StockInoutMapper;
import com.kunzz.inventory.mapper.StockMinimumMapper;
import com.kunzz.inventory.repository.*;
import jakarta.persistence.criteria.Expression;
import jakarta.persistence.criteria.Predicate;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 库存核心业务：台账 / 出入库 / 最低库存 / 异常扣除 / 分类
 */
@Service
@RequiredArgsConstructor
public class StockService {

    private final StockDataRepository stockDataRepository;
    private final StockInoutRepository stockInoutRepository;
    private final StockMinimumSettingRepository minimumRepository;
    private final StockSotRepository sotRepository;
    private final CompanyCategoryRepository categoryRepository;
    private final StockInoutMapper stockInoutMapper;
    private final StockMinimumMapper stockMinimumMapper;
    private final MobileStockService mobileStockService;
    /** 进出货按货品加锁，防同时出货（2026-12-11） */
    private final StockBatchLock stockBatchLock;

    /**
     * 编辑中央出货到分店时，被替换掉的旧版分店行用这个 deleted_by 标记软删。
     * StockInoutMapper.xml 的 restoreBranch*ByMainId 靠这个值跳过旧版本（防恢复时重复计算），
     * 改这个值必须同时改 SQL 里的 'System'。
     */
    static final String SYNC_REPLACED_BY = "System";

    // ---------- 库存台账 ----------

    @Transactional(readOnly = true)
    public PageResult<StockData> listRecords(String keyword, String category, String supplier,
                                             LocalDate startDate, LocalDate endDate, int page, int size) {
        Specification<StockData> spec = (root, q, cb) -> {
            List<Predicate> ps = new ArrayList<>();
            if (keyword != null && !keyword.isBlank()) {
                String k = "%" + keyword.trim().toLowerCase() + "%";
                ps.add(cb.or(
                        cb.like(cb.lower(root.get("productName")), k),
                        cb.like(cb.lower(root.get("productCode")), k),
                        cb.like(cb.lower(root.get("supplier")), k)
                ));
            }
            if (category != null && !category.isBlank()) ps.add(cb.equal(root.get("category"), category));
            if (supplier != null && !supplier.isBlank()) ps.add(cb.equal(root.get("supplier"), supplier));
            if (startDate != null) ps.add(cb.greaterThanOrEqualTo(root.get("date"), startDate));
            if (endDate != null) ps.add(cb.lessThanOrEqualTo(root.get("date"), endDate));
            return cb.and(ps.toArray(new Predicate[0]));
        };
        Page<StockData> p = stockDataRepository.findAll(spec,
                PageRequest.of(page, size, Sort.by(Sort.Direction.DESC, "date", "id")));
        return new PageResult<>(p.getTotalElements(), p.getContent());
    }

    @Transactional
    public StockData createRecord(StockDataRequest req) {
        StockData d = new StockData();
        apply(d, req);
        return stockDataRepository.save(d);
    }

    @Transactional
    public StockData updateRecord(Integer id, StockDataRequest req) {
        StockData d = stockDataRepository.findById(id)
                .orElseThrow(() -> new BusinessException(404, "记录不存在"));
        apply(d, req);
        return stockDataRepository.save(d);
    }

    @Transactional
    public void deleteRecord(Integer id) {
        if (!stockDataRepository.existsById(id)) {
            throw new BusinessException(404, "记录不存在");
        }
        stockDataRepository.deleteById(id);
    }

    private void apply(StockData d, StockDataRequest req) {
        d.setDate(req.date());
        d.setTime(req.time());
        d.setProductCode(req.productCode());
        d.setProductName(req.productName());
        d.setSpecification(req.specification());
        d.setCategory(req.category());
        d.setSupplier(req.supplier());
        d.setApplicant(req.applicant());
        d.setApprover(req.approver());
        d.setSystemAssign(req.systemAssign());
        d.setFreezerCategory(req.freezerCategory());
    }

    // ---------- 出入库流水 ----------

    @Transactional(readOnly = true)
    public PageResult<StockInout> listInout(String keyword, String targetSystem, String type,
                                            LocalDate startDate, LocalDate endDate, int page, int size,
                                            boolean exactMatch) {
        // 分店（j1/j2/j3）进出货来自各自 stockedit 表（对齐 stockeditall?system=jX）
        if (targetSystem != null && List.of("j1", "j2", "j3").contains(targetSystem)) {
            String table = targetSystem + "stockedit_data";
            String k = (keyword == null || keyword.isBlank()) ? null : keyword.trim();
            String sd = startDate == null ? null : startDate.toString();
            String ed = endDate == null ? null : endDate.toString();
            long total = stockInoutMapper.countBranch(table, k, sd, ed, exactMatch);
            List<Map<String, Object>> rows = stockInoutMapper.listBranch(table, k, sd, ed, page * size, size, exactMatch);
            List<StockInout> items = new ArrayList<>();
            for (Map<String, Object> r : rows) {
                StockInout s = new StockInout();
                s.setId(toInt(r.get("id")));
                s.setDate(r.get("date") == null ? null : java.time.LocalDate.parse(String.valueOf(r.get("date"))));
                s.setTime(r.get("time") == null ? null : java.time.LocalTime.parse(String.valueOf(r.get("time"))));
                s.setProductName(str(r.get("product_name")));
                s.setCodeNumber(str(r.get("code_number")));
                s.setInQuantity(toDec(r.get("in_quantity")));
                s.setOutQuantity(toDec(r.get("out_quantity")));
                s.setSpecification(str(r.get("specification")));
                s.setPrice(toDec(r.get("price")));
                s.setReceiver(str(r.get("receiver")));
                s.setRemark(str(r.get("remark")));
                s.setRemarkNumber(str(r.get("remark_number")));
                s.setProductRemarkChecked(toBool(r.get("product_remark_checked")));
                s.setType(str(r.get("type")));
                s.setCreatedBy(str(r.get("created_by")));
                s.setUpdatedBy(str(r.get("updated_by")));
                if (r.get("created_at") != null) {
                    try { s.setCreatedAt(java.time.LocalDateTime.parse(String.valueOf(r.get("created_at")).replace(' ', 'T'))); } catch (Exception ignored) {}
                }
                if (r.get("updated_at") != null) {
                    try { s.setUpdatedAt(java.time.LocalDateTime.parse(String.valueOf(r.get("updated_at")).replace(' ', 'T'))); } catch (Exception ignored) {}
                }
                s.setTargetSystem(str(r.get("target_system")));
                items.add(s);
            }
            return new PageResult<>(total, items);
        }

        Specification<StockInout> spec = (root, q, cb) -> {
            List<Predicate> ps = new ArrayList<>();
            ps.add(cb.isNull(root.get("deletedAt"))); // 排除软删除
            if (keyword != null && !keyword.isBlank()) {
                String k = keyword.trim();
                if (exactMatch) {
                    // 精确匹配：产品名 = 关键字（不区分大小写）
                    ps.add(cb.equal(cb.lower(root.get("productName")), k.toLowerCase()));
                } else {
                    // 全列模糊搜索（2026-10-27）：把表格里**所有可见列**拼成一个可搜文本，单次 LIKE。
                    // 为什么要拼成一条而不是写 N 个 OR：
                    //   · 以后加列只改这一处，不会漏；
                    //   · 分店的 SQL 用同一套列清单（见 StockInoutMapper.xml 的 branchSearchHaystack）；
                    //   · NULL 由 CONCAT_WS 自动跳过，不会被 NULL 吞掉整条条件；
                    //   · 数字/日期直接作为 CONCAT_WS 参数交给数据库转字符串（20.000 / 8.30 / 2026-10-27）。
                    // 列清单：货品名 / 编号 / 收货单位 / 规格 / 类型 / 备注 / 备注编号 / 创建人 / 目标系统
                    //          / 日期 / 进货 / 出货 / 单价 / 总价(=|进货-出货|×单价，与界面口径一致)
                    Expression<?> totalExpr = cb.function("ROUND", java.math.BigDecimal.class,
                            cb.prod(
                                    cb.abs(cb.diff(
                                            cb.coalesce(root.get("inQuantity"), cb.literal(java.math.BigDecimal.ZERO)),
                                            cb.coalesce(root.get("outQuantity"), cb.literal(java.math.BigDecimal.ZERO)))),
                                    cb.coalesce(root.get("price"), cb.literal(java.math.BigDecimal.ZERO))),
                            cb.literal(2));
                    Expression<String> haystack = cb.function("CONCAT_WS", String.class, cb.literal("|"),
                            root.get("productName"), root.get("codeNumber"), root.get("receiver"),
                            root.get("specification"), root.get("type"), root.get("remark"),
                            root.get("remarkNumber"), root.get("createdBy"), root.get("targetSystem"),
                            cb.function("DATE_FORMAT", String.class, root.get("date"), cb.literal("%Y-%m-%d")),
                            root.get("inQuantity"), root.get("outQuantity"), root.get("price"), totalExpr);
                    // ESCAPE '!'：用户搜 "50%" / "a_b" 时不能被当成通配符
                    ps.add(cb.like(cb.lower(haystack), "%" + escapeLike(k) + "%", '!'));
                }
            }
            if (targetSystem != null && !targetSystem.isBlank()) ps.add(cb.equal(root.get("targetSystem"), targetSystem));
            if (type != null && !type.isBlank()) ps.add(cb.equal(root.get("type"), type));
            if (startDate != null) ps.add(cb.greaterThanOrEqualTo(root.get("date"), startDate));
            if (endDate != null) ps.add(cb.lessThanOrEqualTo(root.get("date"), endDate));
            return cb.and(ps.toArray(new Predicate[0]));
        };
        // 排序（2026-10-27 定稿）：**完全按实际录入时间 created_at**（方案 B，用户选定）。
        // 不再用业务日期 date / 业务 time 做主键 —— 业务上存在“26 日晚上录 27 号账”的情况，
        // 列表要按人真的录入先后展示；同一秒批量录入的用 id 保序（id 即插入顺序）。
        Page<StockInout> p = stockInoutRepository.findAll(spec,
                PageRequest.of(page, size, Sort.by(Sort.Direction.ASC, "createdAt", "id")));
        // 8/24：中央记录 type 从台账 category 补全（stockinout_data.type 为空；对齐分店显示）
        if (targetSystem == null || targetSystem.isBlank() || !List.of("j1", "j2", "j3").contains(targetSystem)) {
            Map<String, String> catMap = new java.util.HashMap<>();
            for (Object[] row : stockDataRepository.productCategories()) {
                if (row[0] != null && row[1] != null) catMap.put(String.valueOf(row[0]), String.valueOf(row[1]));
            }
            for (StockInout s : p.getContent()) {
                String cat = catMap.get(s.getProductName());
                if (cat != null && !cat.isBlank()) {
                    s.setType("Drinks".equalsIgnoreCase(cat) ? "Service Line" : cat);
                }
            }
        }
        return new PageResult<>(p.getTotalElements(), p.getContent());
    }

    @Transactional(isolation = org.springframework.transaction.annotation.Isolation.READ_COMMITTED) // 配合 StockBatchLock，见该类说明
    public StockInout createInout(StockInoutRequest req, String system) {
        // ====== 日期兜底校验（2026-10-27）：年份 <2000 直接拒绝，防前端把 2026 提交成 0015 ======
        TxnDateGuard.requireSane(req.date());
        requireNonNegativeQty(req);
        // 同时出货防护：先锁货品，再查库存（锁到事务提交后才放）
        stockBatchLock.lock(req.productName());

        boolean isIncoming = req.inQuantity() != null && req.inQuantity().signum() > 0;
        boolean isOutgoing = req.outQuantity() != null && req.outQuantity().signum() > 0;

        // ====== 单价校验（对齐旧系统 saveNewRowRecord：不能为空且不能小于 0；0 合法，RM0 需记录） ======
        if (req.price() == null || req.price().signum() < 0) {
            throw new BusinessException("单价不能为空且不能小于0");
        }

        // ====== 备注编号处理（对齐旧系统 stockeditapi.php） ======
        // 按系统取表：中央/分店各自一套编号（分店 2026-09-18 起支持）
        String rmTable = remarkTable(system);
        String remarkNumber = req.remarkNumber();
        if (remarkNumber != null) remarkNumber = remarkNumber.trim().toUpperCase();
        boolean checked = Boolean.TRUE.equals(req.productRemarkChecked());

        // 进货自动生码：needGenerateCode=true 时由后端生成（前缀 + 下一个可用编号，避让在库）
        if (isIncoming && Boolean.TRUE.equals(req.needGenerateCode())) {
            String prefix = (req.prefix() == null || req.prefix().isBlank())
                    ? computePrefix(req.productName()) : req.prefix().trim().toUpperCase();
            if (prefix.isBlank()) throw new BusinessException("无法计算前缀，请确认货品名称不为空");
            remarkNumber = generateRemarkCode(prefix, rmTable);
            checked = true;
        }

        // ====== 进货备注校验（task 2026-11-03-inout-remark-required）======
        // 该货品在「货品备注」里还有备注编号在库（净库存>0）→ 本次进货必须勾选「货品备注」，
        // 由后端自动生成新编号（每批进货各自可追踪）；未勾选直接拒绝，前端据此弹通知。
        // 反过来：该货品的备注编号全部出完（在库编号 = 0）时不拦，未勾选也能直接保存。
        if (isIncoming && !checked && req.productName() != null && !req.productName().isBlank()
                && stockInoutMapper.countInStockRemarkNumber(rmTable, req.productName()) > 0) {
            throw new BusinessException("货品 [" + req.productName()
                    + "] 在「货品备注」里还有备注编号在库，进货时必须勾选「货品备注」生成备注编号后再保存");
        }

        // 出货备注校验：产品有在库备注编号时，必须填编号且编号必须在库
        if (isOutgoing && stockInoutMapper.countInStockRemarkNumber(rmTable, req.productName()) > 0) {
            if (remarkNumber == null || remarkNumber.isBlank()) {
                throw new BusinessException("货品 [" + req.productName() + "] 有备注编码在库，出货时必须填写备注编号");
            }
            if (stockInoutMapper.countRemarkNumberInStock(rmTable, req.productName(), remarkNumber) == 0) {
                throw new BusinessException("备注编号 [" + remarkNumber + "] 不在库中");
            }
        }
        // ====== 备注编号处理结束 ======

        // ====== 出库库存校验（事务内，对齐旧系统 handlePost/handleBatchSave：8/23 修复后前端不再预检查，由后端统一校验） ======
        // 2026-11-19：出货已取消「手动输入价格」，只能按库存批次价出；RM0 不再放行，
        // 否则可绕过校验把库存出成负数（RM0 批次本身存在时按 0 价正常匹配）
        // 2026-12-11：可用量再按编号过滤（与出货批次下拉同口径），同价不同编号不再互相抵
        if (isOutgoing && req.productName() != null && !req.productName().isBlank()
                && req.price() != null) {
            java.math.BigDecimal avail = availableStock(system, req.productName(), req.codeNumber(), req.price());
            if (req.outQuantity().compareTo(avail) > 0) {
                throw stockShortage(req.productName(), req.codeNumber(), req.price(), avail, req.outQuantity());
            }
            // 2026-12-21：出货规格对齐到这批货的在库规格（防总库存拆成 +N / −N 两行）
            req = resolveOutSpec(system, req, true);
        }
        // ====== 出库库存校验结束 ======

        String sys = normalizeSystem(system);
        String target = req.targetSystem() == null ? "central" : req.targetSystem().trim().toLowerCase();
        boolean isBranch = List.of("j1", "j2", "j3").contains(target);

        // 场景 A：中央出货到分店（来源 central + 目标分店 + 出库）→ 三重保存（对齐旧系统 saveToJ1/J2/J3Table）
        boolean centralToBranch = isOutgoing && (sys == null || "central".equals(sys)) && isBranch;
        if (centralToBranch) {
            // A1. 中央表：出库记录
            StockInout s = new StockInout();
            applyInout(s, req);
            s.setTargetSystem(target);
            s.setRemarkNumber(remarkNumber);
            s.setProductRemarkChecked(checked);
            s = stockInoutRepository.save(s);
            // A2. 分店 jXstockinout_data：入库记录（target_system='from_main'，main_record_id 关联）
            insertBranchInout(target, req, s.getId());
            // A3. 分店 jXstockedit_data：入库记录（target_system=jX，type 用台账 category）
            insertBranchEdit(target, req, s.getId(), remarkNumber, checked, rmTable);
            return s;
        }

        // 场景 B：分店本店操作（来源 j1/j2/j3）→ 只写 jXstockedit_data（对齐 stockeditall?system=jX）
        if (sys != null && List.of("j1", "j2", "j3").contains(sys)) {
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("date", req.date());
            r.put("time", req.time());
            r.put("productName", req.productName());
            r.put("codeNumber", req.codeNumber());
            r.put("inQuantity", req.inQuantity());
            r.put("outQuantity", req.outQuantity());
            r.put("specification", req.specification());
            r.put("price", req.price());
            r.put("receiver", req.receiver());
            r.put("remark", req.remark());
            r.put("type", req.type());
            r.put("createdBy", req.createdBy());
            r.put("targetSystem", sys);
            r.put("remarkNumber", remarkNumber);
            r.put("productRemarkChecked", checked ? 1 : 0);
            stockInoutMapper.insertBranch(sys + "stockedit_data", r);
            StockInout s = new StockInout();
            s.setId(toInt(r.get("id")));
            return s;
        }

        // 场景 C：中央本店进出货 → 只写中央表
        StockInout s = new StockInout();
        applyInout(s, req);
        s.setTargetSystem(isBranch ? target : ("central".equals(target) ? "central" : null));
        s.setRemarkNumber(remarkNumber);
        s.setProductRemarkChecked(checked);
        return stockInoutRepository.save(s);
    }

    /** 中央出库 → 分店 jXstockinout_data 入库记录（对齐 saveToJ1Table：out_quantity 作为 in_quantity） */
    private void insertBranchInout(String branch, StockInoutRequest req, Integer mainId) {
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("date", req.date());
        r.put("time", req.time());
        r.put("codeNumber", req.codeNumber());
        r.put("productName", req.productName());
        r.put("inQuantity", req.outQuantity());
        r.put("specification", req.specification());
        r.put("price", req.price());
        r.put("type", categoryOf(req.productName(), req.codeNumber()));
        r.put("receiver", req.receiver());
        r.put("remark", req.remark());
        r.put("mainRecordId", mainId);
        r.put("createdBy", req.createdBy());
        stockInoutMapper.insertBranchInout(branch + "stockinout_data", r);
    }

    /** 中央出库 → 分店 jXstockedit_data 入库记录（对齐 saveToJ1EditTable）。
     *  备注编号一并继承（中央给这家店的这批货，在分店台账里也带上同一个编号） */
    private void insertBranchEdit(String branch, StockInoutRequest req, Integer mainId,
                                  String remarkNumber, boolean checked, String rmTable) {
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("date", req.date());
        r.put("time", req.time());
        r.put("productName", req.productName());
        r.put("codeNumber", req.codeNumber());
        r.put("inQuantity", req.outQuantity());
        r.put("outQuantity", java.math.BigDecimal.ZERO);
        r.put("specification", req.specification());
        r.put("price", req.price());
        r.put("receiver", req.receiver());
        r.put("remark", req.remark());
        r.put("mainRecordId", mainId);
        r.put("type", categoryOf(req.productName(), req.codeNumber()));
        r.put("createdBy", req.createdBy());
        r.put("targetSystem", branch);
        r.put("remarkNumber", remarkNumber);
        r.put("productRemarkChecked", checked ? 1 : 0);
        stockInoutMapper.insertBranch(branch + "stockedit_data", r);
    }

    /** 从台账取 type/category（对齐旧系统 saveToJ1Table 的 category 查询） */
    private String categoryOf(String productName, String codeNumber) {
        if (productName != null && !productName.isBlank()) {
            StockData d = stockDataRepository.findFirstByProductName(productName);
            if (d != null && d.getCategory() != null && !d.getCategory().isBlank()) return d.getCategory();
        }
        if (codeNumber != null && !codeNumber.isBlank()) {
            StockData d = stockDataRepository.findFirstByProductCode(codeNumber);
            if (d != null && d.getCategory() != null && !d.getCategory().isBlank()) return d.getCategory();
        }
        return null;
    }

    /** 备注编号自动生成。
     *  中央（stockinout_data）：MAX+1 循环递增、避让在库（原逻辑不变）。
     *  分店（jXstockedit_data）：从 1 起取「本店表里从未出现过」的最小号 ——
     *  既不接中央调拨继承来的号，也不接本店历史旧号（task 2026-09-30-branch-remark-from-one）。 */
    private String generateRemarkCode(String prefix, String table) {
        java.util.regex.Pattern pat = java.util.regex.Pattern
                .compile("^" + java.util.regex.Pattern.quote(prefix) + "-(\\d{1,3})$");
        List<Map<String, Object>> rows = stockInoutMapper.remarkCodePool(table, prefix);

        java.util.Set<Integer> nums = new java.util.HashSet<>();       // 已出现过的编号
        java.util.Set<Integer> inStockSet = new java.util.HashSet<>(); // 净库存>0 的编号
        for (Map<String, Object> h : rows) {
            String rn = String.valueOf(h.get("remark_number"));
            java.util.regex.Matcher m = pat.matcher(rn == null ? "" : rn);
            if (m.matches()) {
                int num = Integer.parseInt(m.group(1));
                nums.add(num);
                java.math.BigDecimal net = dec2(h.get("total_in")).subtract(dec2(h.get("total_out")));
                if (net.signum() > 0) inStockSet.add(num);
            }
        }

        // 分店：从 1 起取第一个「未出现过」的号
        if (table != null && table.endsWith("stockedit_data")) {
            for (int n = 1; n <= 999; n++) {
                if (!nums.contains(n)) return prefix + "-" + String.format("%03d", n);
            }
            throw new BusinessException("前缀[" + prefix + "]无可用编号（所有999个编号均已存在）");
        }

        // 中央：MAX+1 循环递增，避让在库
        int lastVal = 0;
        for (int n : nums) lastVal = Math.max(lastVal, n);
        int current = lastVal;
        for (int tries = 0; tries < 999; tries++) {
            current = (current % 999) + 1;
            if (!inStockSet.contains(current)) {
                return prefix + "-" + String.format("%03d", current);
            }
        }
        throw new BusinessException("前缀[" + prefix + "]无可用编号（所有999个编号均在库中）");
    }

    /** 货品名称前缀（对齐旧系统 computePrefix：单词取前两个字母数字，多词取各首字母） */
    private String computePrefix(String productName) {
        if (productName == null) return "";
        String clean = productName.trim().toUpperCase();
        String[] words = clean.split("\\s+");
        java.util.function.Function<String, String> alnum = s -> s == null ? "" : s.replaceAll("[^\\p{L}\\p{N}]", "");
        if (words.length <= 1) {
            String letters = alnum.apply(words.length == 1 ? words[0] : clean);
            return letters.substring(0, Math.min(2, letters.length()));
        }
        String first = alnum.apply(words[0]);
        String second = alnum.apply(words[1]);
        return (first.isEmpty() ? "" : first.substring(0, 1)) + (second.isEmpty() ? "" : second.substring(0, 1));
    }

    private java.math.BigDecimal dec2(Object o) {
        if (o == null) return java.math.BigDecimal.ZERO;
        if (o instanceof Number n) return java.math.BigDecimal.valueOf(n.doubleValue());
        try { return new java.math.BigDecimal(String.valueOf(o).trim()); } catch (Exception e) { return java.math.BigDecimal.ZERO; }
    }

    /** 归一化来源系统：null/空串/central → central */
    private String normalizeSystem(String system) {
        if (system == null) return null;
        String s = system.trim().toLowerCase();
        if (s.isEmpty()) return null;
        if ("central".equals(s)) return "central";
        if (List.of("j1", "j2", "j3").contains(s)) return s;
        return null;
    }

    /** 最低库存货品表名（白名单，防 SQL 注入；对齐线上 stockminimumapi.php 的 tableMap） */
    private String minimumTable(String system) {
        String s = system == null ? "central" : system.trim().toLowerCase();
        if ("central".equals(s)) return "stockinout_data";
        if (List.of("j1", "j2", "j3").contains(s)) return s + "stockedit_data";
        throw new BusinessException("无效的系统：" + system);
    }

    /** 备注编号所在台账表（白名单）：中央 stockinout_data / 分店 jXstockedit_data。
     *  2026-09-18 起分店也各自记备注编号，所以编号的生成、在库校验、下拉都必须按系统取表 */
    private String remarkTable(String system) {
        String sys = system == null ? "central" : system.trim().toLowerCase();
        return List.of("j1", "j2", "j3").contains(sys) ? sys + "stockedit_data" : "stockinout_data";
    }

    // ====== 库存校验共用（新增 + 编辑）======

    /**
     * 数量不能是负数（2026-12-21）：库存校验只算 >0 的进/出（负数被当成 0 忽略），
     * 总库存却是 SUM(in) - SUM(out) 原样相加 —— 进货填 -5 校验放行、总库存少 5（可变负数）；
     * 出货填 -5 则总库存凭空多 5。新增行前端有拦，编辑行没有，所以后端统一拦。
     */
    private static void requireNonNegativeQty(StockInoutRequest req) {
        if ((req.inQuantity() != null && req.inQuantity().signum() < 0)
                || (req.outQuantity() != null && req.outQuantity().signum() < 0)) {
            throw new BusinessException("进货/出货数量不能是负数");
        }
    }

    /** 可用库存：分店本店操作查 jXstockedit_data，其余（中央本店 / 中央出货到分店）查中央表；
     *  编号为空时只算没有编号的库存（2026-12-21 起，与总库存分行口径一致） */
    private java.math.BigDecimal availableStock(String system, String productName, String codeNumber,
                                                java.math.BigDecimal price) {
        String sys = normalizeSystem(system);
        java.math.BigDecimal v = (sys != null && List.of("j1", "j2", "j3").contains(sys))
                ? stockInoutMapper.availableStockBranch(sys + "stockedit_data", productName, codeNumber, price)
                : stockInoutMapper.availableStockCentral(productName, codeNumber, price);
        return v == null ? java.math.BigDecimal.ZERO : v;
    }

    private BusinessException stockShortage(String productName, String codeNumber, java.math.BigDecimal price,
                                            java.math.BigDecimal avail, java.math.BigDecimal out) {
        String code = (codeNumber == null || codeNumber.isBlank()) ? "" : "编号 " + codeNumber.trim() + "，";
        return new BusinessException("产品 [" + productName + "] (" + code + "价格 RM" + price.stripTrailingZeros().toPlainString()
                + ") 库存不足！可用库存: " + avail.stripTrailingZeros().toPlainString()
                + "，请求出库: " + out.stripTrailingZeros().toPlainString()
                + (code.isEmpty() ? "（没填货品编号时只算没有编号的库存，请选择货品编号）" : ""));
    }

    // ====== 出货规格对齐（2026-12-21）======

    /** 规格比较口径：去空格、不分大小写，null / 空 / none 视为同一个「空规格」 */
    private static String normSpec(Object s) {
        String v = s == null ? "" : String.valueOf(s).trim().toLowerCase();
        return "none".equals(v) ? "" : v;
    }

    private static StockInoutRequest withSpec(StockInoutRequest r, String spec) {
        return new StockInoutRequest(r.date(), r.time(), r.productName(), r.receiver(), r.inQuantity(), r.outQuantity(),
                spec, r.price(), r.codeNumber(), r.remark(), r.targetSystem(), r.type(), r.createdBy(),
                r.remarkNumber(), r.productRemarkChecked(), r.needGenerateCode(), r.prefix());
    }

    /** 编辑出货：只有换了批次 / 改了规格 / 原来不是出货时才重新对齐规格（原样保存的老记录不动） */
    private static boolean outBatchOrSpecChanged(String oldName, Object oldCode, Object oldPrice, Object oldSpec,
                                                 java.math.BigDecimal oldOut, StockInoutRequest req) {
        if (req.outQuantity() == null || req.outQuantity().signum() <= 0) return false;
        return oldOut.signum() <= 0
                || !normName(oldName).equals(normName(req.productName()))
                || !normCode(oldCode).equals(normCode(req.codeNumber()))
                || !samePrice(oldPrice, req.price())
                || !normSpec(oldSpec).equals(normSpec(req.specification()));
    }

    /**
     * 出货规格对齐到这批货（货品 + 编号 + 单价）的规格。总库存按 产品+编号+规格+单价 分行，
     * 出货规格和进货规格不一样（如货品种类后来改了规格）→ 进货那行一直满、出货那行变负数。
     *  - 填的规格就是这批货的规格之一 → 不动
     *  - 这批货只有一种规格 → 自动改成它
     *  - 有多种规格且都对不上 → 拒绝，列出可选规格
     *  - 查不到（没库存 / 盘点）→ 不动，库存不足由前面的校验处理
     * positiveOnly：新增 = 只看还有库存的规格；编辑 = 凡进过货的规格（本记录可能已把它出完）。
     */
    private StockInoutRequest resolveOutSpec(String system, StockInoutRequest req, boolean positiveOnly) {
        if (req.productName() == null || req.productName().isBlank() || req.price() == null) return req;
        if ("SOT".equalsIgnoreCase(normCode(req.targetSystem()))) return req;
        String sys = normalizeSystem(system);
        boolean branch = isBranch(sys);
        String table = branch ? sys + "stockedit_data" : "stockinout_data";
        List<String> specs = stockInoutMapper.batchSpecs(table, req.productName(), normCode(req.codeNumber()),
                req.price(), positiveOnly, !branch);
        if (specs == null || specs.isEmpty()) return req;

        String want = normSpec(req.specification());
        java.util.LinkedHashMap<String, String> distinct = new java.util.LinkedHashMap<>(); // 口径 → 原样
        for (String sp : specs) {
            if (normSpec(sp).equals(want)) return req;
            distinct.putIfAbsent(normSpec(sp), sp);
        }
        if (distinct.size() == 1) return withSpec(req, distinct.values().iterator().next());

        String options = distinct.values().stream()
                .map(v -> v == null || v.isBlank() ? "（空）" : v.trim())
                .collect(java.util.stream.Collectors.joining(" / "));
        String code = normCode(req.codeNumber());
        throw new BusinessException("规格对不上：产品 [" + req.productName() + "] ("
                + (code.isEmpty() ? "" : "编号 " + code + "，") + "价格 RM" + num(req.price())
                + ") 在库的规格是 " + options + "，你填的是「"
                + (req.specification() == null || req.specification().isBlank() ? "（空）" : req.specification().trim())
                + "」。请改成对应的规格再保存");
    }

    private static java.math.BigDecimal qty(Object o) {
        if (o == null) return java.math.BigDecimal.ZERO;
        if (o instanceof java.math.BigDecimal b) return b.signum() > 0 ? b : java.math.BigDecimal.ZERO;
        try {
            java.math.BigDecimal b = new java.math.BigDecimal(String.valueOf(o).trim());
            return b.signum() > 0 ? b : java.math.BigDecimal.ZERO;
        } catch (Exception e) { return java.math.BigDecimal.ZERO; }
    }

    private static String normName(String s) {
        return s == null ? "" : s.replace("&amp;", "&").trim();
    }

    private static String normCode(Object s) {
        return s == null ? "" : String.valueOf(s).trim();
    }

    private static boolean samePrice(Object a, java.math.BigDecimal b) {
        if (a == null || b == null) return false;
        java.math.BigDecimal x = a instanceof java.math.BigDecimal d ? d : new java.math.BigDecimal(String.valueOf(a).trim());
        return x.setScale(2, java.math.RoundingMode.HALF_UP).compareTo(b.setScale(2, java.math.RoundingMode.HALF_UP)) == 0;
    }

    private static java.math.BigDecimal toPrice(Object o) {
        if (o == null) return null;
        if (o instanceof java.math.BigDecimal d) return d;
        try { return new java.math.BigDecimal(String.valueOf(o).trim()); } catch (Exception e) { return null; }
    }

    private static boolean isBranch(String s) {
        return s != null && List.of("j1", "j2", "j3").contains(s.trim().toLowerCase());
    }

    private static String batchLabel(String productName, Object code, java.math.BigDecimal price) {
        String c = normCode(code);
        return "产品 [" + productName + "] (" + (c.isEmpty() ? "" : "编号 " + c + "，")
                + "价格 RM" + price.stripTrailingZeros().toPlainString() + ")";
    }

    /**
     * 删除 / 恢复 / 分店同步 共用：本次操作让批次库存变化 delta（负数 = 减少），
     * 结果 < 0 且比原来更糟 → 拒绝。已是负数的批次允许不变或变好（方便修正）。
     * message 收到 (原库存, 操作后库存) 生成提示文字。
     */
    private void requireBatchNotNegative(String system, String productName, Object code, Object price,
                                         java.math.BigDecimal delta,
                                         java.util.function.BiFunction<java.math.BigDecimal, java.math.BigDecimal, String> message) {
        if (delta.signum() >= 0 || productName == null || productName.isBlank()) return;
        java.math.BigDecimal p = toPrice(price);
        if (p == null) return;
        java.math.BigDecimal before = availableStock(system, productName, normCode(code), p);
        java.math.BigDecimal after = before.add(delta);
        if (after.signum() < 0 && after.compareTo(before) < 0) {
            throw new BusinessException(message.apply(before, after));
        }
    }

    private static String num(java.math.BigDecimal b) {
        return b.stripTrailingZeros().toPlainString();
    }

    /**
     * 编辑进出货的库存校验（2026-12-11，SABA WHOLE -20 事故：编辑出货改单价/编号/数量不做任何校验，
     * 新增时被拦的出货，先按有货的批次存、再编辑改批次即可把库存出成负数）。
     *
     * 规则：编辑不能让任何一个批次（货品 + 编号 + 单价）变成负数，或让已经是负数的批次更负。
     *  ① 新批次：去掉本记录原来的影响后，再加上新的进/出，结果不能 < 0（已是负数的批次允许不变或变好，方便修正）
     *  ② 换了批次且原记录是进货：原批次少了这笔进货，结果同样不能 < 0
     * 盘点（target_system = SOT）不参与中央库存口径，不校验。
     */
    private void checkStockOnEdit(String system, String oldProduct, Object oldCode, Object oldPrice,
                                  java.math.BigDecimal oldIn, java.math.BigDecimal oldOut, String oldTarget,
                                  StockInoutRequest req) {
        // 盘点（SOT）记录不算中央库存。2026-12-21 之前只要新旧任一是 SOT 就整个跳过校验，
        // 于是「进货改成 SOT」（这笔进货从库存里消失）、「SOT 改成出货」（多出一笔出货）都不受校验。
        // 现在把 SOT 那一侧当作「对库存没有影响」（数量按 0）继续校验；两边都是 SOT 才跳过。
        boolean oldCounts = !"SOT".equalsIgnoreCase(normCode(oldTarget));
        boolean newCounts = !"SOT".equalsIgnoreCase(normCode(req.targetSystem()));
        if (!oldCounts && !newCounts) return;
        if (!oldCounts) { oldIn = java.math.BigDecimal.ZERO; oldOut = java.math.BigDecimal.ZERO; }
        if (req.productName() == null || req.productName().isBlank() || req.price() == null) return;

        java.math.BigDecimal newIn = newCounts ? qty(req.inQuantity()) : java.math.BigDecimal.ZERO;
        java.math.BigDecimal newOut = newCounts ? qty(req.outQuantity()) : java.math.BigDecimal.ZERO;
        String newCode = normCode(req.codeNumber());

        // 新批次查询是否包含本记录：同货品 + 同单价 + 同编号（2026-12-21 起编号为空也只算没编号的，不再通吃）
        boolean oldInNewGroup = normName(oldProduct).equals(normName(req.productName()))
                && samePrice(oldPrice, req.price())
                && newCode.equals(normCode(oldCode));

        // ① 新批次
        java.math.BigDecimal before = availableStock(system, req.productName(), newCode, req.price());
        java.math.BigDecimal excl = oldInNewGroup ? before.subtract(oldIn).add(oldOut) : before;
        java.math.BigDecimal after = excl.add(newIn).subtract(newOut);
        if (after.signum() < 0 && after.compareTo(before) < 0) {
            if (!newCounts) { // 改成盘点：这笔进货从库存里拿掉后批次变负
                throw new BusinessException("这笔进货已经被出掉了，不能改成盘点（SOT）："
                        + batchLabel(req.productName(), newCode, req.price()) + " 改完后库存会从 " + num(before)
                        + " 变成 " + num(after) + "。请先处理对应的出货记录");
            }
            throw stockShortage(req.productName(), newCode, req.price(), excl.add(newIn).max(java.math.BigDecimal.ZERO), newOut);
        }

        // ② 原批次（仅当换了批次且原记录是进货：这笔进货被挪走后原批次可能变负）
        boolean sameGroupExactly = oldInNewGroup && newCode.equals(normCode(oldCode));
        if (!sameGroupExactly && oldIn.signum() > 0 && oldProduct != null && oldPrice != null) {
            java.math.BigDecimal p = oldPrice instanceof java.math.BigDecimal d ? d : new java.math.BigDecimal(String.valueOf(oldPrice).trim());
            String oc = normCode(oldCode);
            java.math.BigDecimal oBefore = availableStock(system, oldProduct, oc, p);
            java.math.BigDecimal oAfter = oBefore.subtract(oldIn).add(oldOut);
            if (oAfter.signum() < 0 && oAfter.compareTo(oBefore) < 0) {
                String code = oc.isEmpty() ? "" : "编号 " + oc + "，";
                throw new BusinessException("这笔进货已经被出掉了，不能改到别的批次：产品 [" + oldProduct + "] (" + code
                        + "价格 RM" + p.stripTrailingZeros().toPlainString() + ") 改完后库存会变成 "
                        + oAfter.stripTrailingZeros().toPlainString() + "。请先处理对应的出货记录");
            }
        }
    }

    /**
     * 中央出货到分店的记录被编辑时，分店那笔进货会被删掉重建（见 updateInout 分店同步）。
     * 分店已经用掉了这批货，再改单价 / 货品 / 编号 / 数量 / 目标分店 → 分店原批次会变负数
     * （2026-12-11，J1 KITCHEN TOWEL 16.63 → 15.63 事故）。只校验分店原批次；新批次只会变多。
     */
    private void checkBranchSyncOnEdit(StockInout old, StockInoutRequest req) {
        java.math.BigDecimal oldOut = qty(old.getOutQuantity());
        if (oldOut.signum() <= 0 || !isBranch(old.getTargetSystem())) return;
        String branch = old.getTargetSystem().trim().toLowerCase();

        java.math.BigDecimal newOut = qty(req.outQuantity());
        boolean sameBranchSameBatch = newOut.signum() > 0
                && branch.equals(normCode(req.targetSystem()).toLowerCase())
                && normName(old.getProductName()).equals(normName(req.productName()))
                && normCode(old.getCodeNumber()).equals(normCode(req.codeNumber()))
                && samePrice(old.getPrice(), req.price());
        java.math.BigDecimal delta = sameBranchSameBatch ? newOut.subtract(oldOut) : oldOut.negate();

        requireBatchNotNegative(branch, old.getProductName(), old.getCodeNumber(), old.getPrice(), delta,
                (b, a) -> "分店 " + branch.toUpperCase() + " 已经用掉了这批货，不能这样改这笔出货："
                        + batchLabel(old.getProductName(), old.getCodeNumber(), old.getPrice())
                        + " 改完后分店库存会从 " + num(b) + " 变成 " + num(a)
                        + "。改单价/货品请先处理分店的出货记录，或只改数量（不少于分店已用量）");
    }

    /** 编辑进出货记录；operator = 当前登录用户显示名（只用于记录「编辑人」updated_by） */
    @Transactional(isolation = org.springframework.transaction.annotation.Isolation.READ_COMMITTED) // 配合 StockBatchLock，见该类说明
    public StockInout updateInout(Integer id, StockInoutRequest req, String system, String operator) {
        // ====== 日期兜底校验（2026-10-27）：年份 <2000 直接拒绝，同创建路径 ======
        TxnDateGuard.requireSane(req.date());
        requireNonNegativeQty(req);
        stockBatchLock.lock(req.productName()); // 新货品；原货品读到记录后再锁（见下）

        // ====== 单价校验（对齐旧系统：不能为空且不能小于 0；0 合法） ======
        if (req.price() == null || req.price().signum() < 0) {
            throw new BusinessException("单价不能为空且不能小于0");
        }
        if (system != null && List.of("j1", "j2", "j3").contains(system)) {
            // 库存校验（2026-12-11）：编辑不能把分店批次出成负数
            Map<String, Object> before = stockInoutMapper.findBranchRowById(system + "stockedit_data", id);
            if (before == null) throw new BusinessException(404, "记录不存在");
            stockBatchLock.lock((String) before.get("product_name"));
            checkStockOnEdit(system, (String) before.get("product_name"), before.get("code_number"), before.get("price"),
                    qty(before.get("in_quantity")), qty(before.get("out_quantity")),
                    before.get("target_system") == null ? null : String.valueOf(before.get("target_system")), req);
            if (outBatchOrSpecChanged((String) before.get("product_name"), before.get("code_number"), before.get("price"),
                    before.get("specification"), qty(before.get("out_quantity")), req)) {
                req = resolveOutSpec(system, req, false);
            }

            Map<String, Object> r = new LinkedHashMap<>();
            r.put("date", req.date());
            r.put("time", req.time());
            r.put("productName", req.productName());
            r.put("codeNumber", req.codeNumber());
            r.put("inQuantity", req.inQuantity());
            r.put("outQuantity", req.outQuantity());
            r.put("specification", req.specification());
            r.put("price", req.price());
            r.put("receiver", req.receiver());
            r.put("remark", req.remark());
            r.put("type", req.type());
            // 备注编号/勾选：客户端两个字段都未提供时保留原值，防其它客户端误清编号；
            // 前端取消勾选会显式传 productRemarkChecked=false（非 null），仍可正常清空。
            if (req.remarkNumber() == null && req.productRemarkChecked() == null) {
                r.put("remarkNumber", before.get("remark_number"));
                r.put("productRemarkChecked", before.get("product_remark_checked"));
            } else {
                r.put("remarkNumber", req.remarkNumber() == null ? null : req.remarkNumber().trim().toUpperCase());
                r.put("productRemarkChecked", Boolean.TRUE.equals(req.productRemarkChecked()) ? 1 : 0);
            }
            r.put("updatedBy", operator);
            int n = stockInoutMapper.updateBranch(system + "stockedit_data", id, r);
            if (n == 0) throw new BusinessException(404, "记录不存在");
            return new StockInout();
        }

        StockInout s = stockInoutRepository.findById(id)
                .orElseThrow(() -> new BusinessException(404, "记录不存在"));
        stockBatchLock.lock(s.getProductName());

        // ====== 库存校验（2026-12-11）：编辑不能把批次出成负数（之前编辑完全不校验，SABA WHOLE -20 由此产生） ======
        // 中央出货到分店的记录，来源仍是中央 → 按中央表校验
        checkStockOnEdit("central", s.getProductName(), s.getCodeNumber(), s.getPrice(),
                qty(s.getInQuantity()), qty(s.getOutQuantity()), s.getTargetSystem(), req);
        checkBranchSyncOnEdit(s, req);
        if (outBatchOrSpecChanged(s.getProductName(), s.getCodeNumber(), s.getPrice(), s.getSpecification(),
                qty(s.getOutQuantity()), req)) {
            req = resolveOutSpec("central", req, false);
        }

        // ====== 出货备注校验（对齐 createInout：有在库备注编号时必须填且必须在库） ======
        // 编辑时：保持原备注编号则跳过「在库」校验——该编号可能已被本记录自身消耗（净库存 ≤ 0），
        // 重新校验必然失败导致无法保存编辑（对齐旧系统 PATCH 编辑不做校验）；仅当改动编号时才要求新编号在库。
        boolean isOutgoing = req.outQuantity() != null && req.outQuantity().signum() > 0;
        boolean isIncoming = req.inQuantity() != null && req.inQuantity().signum() > 0;
        String remarkNumber = req.remarkNumber() == null ? null : req.remarkNumber().trim().toUpperCase();
        String oldRemark = s.getRemarkNumber() == null ? null : s.getRemarkNumber().trim().toUpperCase();

        // 编辑补勾选自动生码（对齐 createInout needGenerateCode）：进货记录当初漏勾/漏填备注编号，
        // 事后编辑勾选「货品备注」且编号留空 → 后端自动生成下一个可用编号，无需用户手编
        if (isIncoming && Boolean.TRUE.equals(req.needGenerateCode())) {
            String prefix = (req.prefix() == null || req.prefix().isBlank())
                    ? computePrefix(req.productName()) : req.prefix().trim().toUpperCase();
            if (prefix.isBlank()) throw new BusinessException("无法计算前缀，请确认货品名称不为空");
            remarkNumber = generateRemarkCode(prefix, remarkTable(system));
        }

        if (isOutgoing && stockInoutMapper.countInStockRemarkNumber(remarkTable(system), req.productName()) > 0) {
            if (remarkNumber == null || remarkNumber.isBlank()) {
                if (oldRemark == null || oldRemark.isBlank()) {
                    throw new BusinessException("货品 [" + req.productName() + "] 有备注编码在库，出货时必须填写备注编号");
                }
                // 原记录已有备注编号但本次提交为空 → 保留原编号（避免编辑误清）
                remarkNumber = oldRemark;
            } else if (!remarkNumber.equals(oldRemark)
                    && stockInoutMapper.countRemarkNumberInStock(remarkTable(system), req.productName(), remarkNumber) == 0) {
                throw new BusinessException("备注编号 [" + remarkNumber + "] 不在库中");
            }
        }

        // 记录原值，用于判断是否需同步分店表（对齐旧系统 handlePut）
        String oldTarget = s.getTargetSystem();
        String oldProduct = s.getProductName();
        boolean oldOutgoing = s.getOutQuantity() != null && s.getOutQuantity().signum() > 0;

        applyInout(s, req);
        s.setRemarkNumber(remarkNumber);
        s.setProductRemarkChecked(req.productRemarkChecked());
        s.setUpdatedBy(operator); // 编辑人（登录用户）；创建人不在这里动
        s = stockInoutRepository.save(s);

        // ====== 分店同步：编辑时目标单位/货品/数量变化 → 中央 ↔ 分店保持一致 ======
        // 修复：原目标为 NULL/central 改成出货到分店时，也必须写入分店记录（旧逻辑要求原记录已是分店出货才同步）
        String newTarget = req.targetSystem() == null ? null : req.targetSystem().trim().toLowerCase();
        boolean nowOutgoing = req.outQuantity() != null && req.outQuantity().signum() > 0;
        boolean newIsBranch = newTarget != null && List.of("j1", "j2", "j3").contains(newTarget);
        String oldBranch = (oldOutgoing && oldTarget != null && List.of("j1", "j2", "j3").contains(oldTarget.toLowerCase()))
                ? oldTarget.toLowerCase() : null;
        boolean productChanged = oldProduct != null && !oldProduct.equals(req.productName());

        // 1) 旧分店清理：不再出货 / 目标改了 / 货品改了 → 删除旧分店记录（避免残留）
        if (oldBranch != null && (!nowOutgoing || !newIsBranch || !oldBranch.equals(newTarget) || productChanged)) {
            stockInoutMapper.softDeleteBranchInoutByMainId(oldBranch + "stockinout_data", id, SYNC_REPLACED_BY);
            stockInoutMapper.softDeleteBranchEditByMainId(oldBranch + "stockedit_data", id, oldBranch, SYNC_REPLACED_BY);
        }

        // 2) 新分店写入：出货到分店 → 软删该分店旧记录后重建（保证数量/价格/目标一致）
        if (nowOutgoing && newIsBranch) {
            stockInoutMapper.softDeleteBranchInoutByMainId(newTarget + "stockinout_data", id, SYNC_REPLACED_BY);
            stockInoutMapper.softDeleteBranchEditByMainId(newTarget + "stockedit_data", id, newTarget, SYNC_REPLACED_BY);
            insertBranchInout(newTarget, req, id);
            insertBranchEdit(newTarget, req, id, s.getRemarkNumber(), Boolean.TRUE.equals(s.getProductRemarkChecked()),
                    remarkTable(newTarget));
        }
        return s;
    }

    /** 软删除 */
    @Transactional(isolation = org.springframework.transaction.annotation.Isolation.READ_COMMITTED) // 配合 StockBatchLock，见该类说明
    public void deleteInout(Integer id, String deletedBy, String system) {
        if (system != null && List.of("j1", "j2", "j3").contains(system)) {
            // 库存校验（2026-12-11，J2 SOMI MISO RAMEN SOUP -2 事故：进货被出掉后再删除进货）
            Map<String, Object> row = stockInoutMapper.findBranchRowById(system + "stockedit_data", id);
            if (row != null) stockBatchLock.lock((String) row.get("product_name"));
            if (row != null && row.get("deleted_at") == null && qty(row.get("in_quantity")).signum() > 0) {
                String name = (String) row.get("product_name");
                requireBatchNotNegative(system, name, row.get("code_number"), row.get("price"),
                        qty(row.get("out_quantity")).subtract(qty(row.get("in_quantity"))),
                        (b, a) -> "这笔进货已经被出掉了，不能删除：" + batchLabel(name, row.get("code_number"), toPrice(row.get("price")))
                                + " 删除后库存会从 " + num(b) + " 变成 " + num(a) + "。请先删除对应的出货记录");
            }

            // 分店删除：若有中央关联（中央出货生成）→ 联动软删除中央记录（对齐旧系统双向删除）
            Integer mainId = stockInoutMapper.findBranchMainId(system + "stockedit_data", id);
            // 手机来源镜像行（mobile_ref_id）→ 联动硬删手机台账记录 + 反冲缓存（桌面删 → 手机记录连删）
            Integer mobileRefId = stockInoutMapper.findMobileRefId(system + "stockedit_data", id);
            stockInoutMapper.softDeleteBranch(system + "stockedit_data", id, deletedBy);
            if (mainId != null) {
                StockInout main = stockInoutRepository.findById(mainId).orElse(null);
                if (main != null && main.getDeletedAt() == null) {
                    main.setDeletedAt(LocalDateTime.now());
                    main.setDeletedBy(deletedBy);
                    stockInoutRepository.save(main);
                }
            }
            if (mobileRefId != null) {
                mobileStockService.deleteByDesktopRef(mobileRefId, system);
            }
            return;
        }
        StockInout s = stockInoutRepository.findById(id)
                .orElseThrow(() -> new BusinessException(404, "记录不存在"));
        stockBatchLock.lock(s.getProductName());

        // ====== 库存校验（2026-12-11）：删除不能把批次变成负数 ======
        if (s.getDeletedAt() == null && !"SOT".equalsIgnoreCase(normCode(s.getTargetSystem()))) {
            // ① 删除中央进货：这批货已经出掉就不能删
            if (qty(s.getInQuantity()).signum() > 0) {
                requireBatchNotNegative("central", s.getProductName(), s.getCodeNumber(), s.getPrice(),
                        qty(s.getOutQuantity()).subtract(qty(s.getInQuantity())),
                        (b, a) -> "这笔进货已经被出掉了，不能删除：" + batchLabel(s.getProductName(), s.getCodeNumber(), s.getPrice())
                                + " 删除后库存会从 " + num(b) + " 变成 " + num(a) + "。请先删除对应的出货记录");
            }
            // ② 删除中央出货到分店：会连带删掉分店的那笔进货，分店已经用掉就不能删
            if (qty(s.getOutQuantity()).signum() > 0 && isBranch(s.getTargetSystem())) {
                String b0 = s.getTargetSystem().trim().toLowerCase();
                requireBatchNotNegative(b0, s.getProductName(), s.getCodeNumber(), s.getPrice(),
                        qty(s.getOutQuantity()).negate(),
                        (b, a) -> "分店 " + b0.toUpperCase() + " 已经用掉了这批货，不能删除这笔出货："
                                + batchLabel(s.getProductName(), s.getCodeNumber(), s.getPrice())
                                + " 分店库存会从 " + num(b) + " 变成 " + num(a) + "。请先处理分店的出货记录");
            }
        }

        // 原记录为中央出库到分店 → 同步软删除分店入库记录（对齐旧系统 recycle 双向恢复）
        if (s.getOutQuantity() != null && s.getOutQuantity().signum() > 0
                && s.getTargetSystem() != null && List.of("j1", "j2", "j3").contains(s.getTargetSystem().toLowerCase())) {
            String branch = s.getTargetSystem().toLowerCase();
            stockInoutMapper.softDeleteBranchInoutByMainId(branch + "stockinout_data", id, deletedBy);
            // 8/23 修复：按 main_record_id 精确删除分店 edit 记录，避免误删同品名历史记录
            stockInoutMapper.softDeleteBranchEditByMainId(branch + "stockedit_data", id, branch, deletedBy);
        }
        s.setDeletedAt(LocalDateTime.now());
        s.setDeletedBy(deletedBy);
        stockInoutRepository.save(s);
    }

    /** 批量恢复软删除记录（撤销删除，与 deleteInout 双向联动镜像） */
    @Transactional(isolation = org.springframework.transaction.annotation.Isolation.READ_COMMITTED) // 配合 StockBatchLock，见该类说明
    public void restoreInout(List<Integer> ids, String system) {
        if (ids == null || ids.isEmpty()) return;
        boolean branch = system != null && List.of("j1", "j2", "j3").contains(system);
        for (Integer id : ids) {
            if (branch) {
                // 库存校验（2026-12-11）：恢复出货不能把批次变成负数（恢复进货只会变多，不拦）
                Map<String, Object> deletedRow = stockInoutMapper.findBranchRowById(system + "stockedit_data", id);
                if (deletedRow != null) stockBatchLock.lock((String) deletedRow.get("product_name"));
                if (deletedRow != null && deletedRow.get("deleted_at") != null) {
                    String name = (String) deletedRow.get("product_name");
                    requireBatchNotNegative(system, name, deletedRow.get("code_number"), deletedRow.get("price"),
                            qty(deletedRow.get("in_quantity")).subtract(qty(deletedRow.get("out_quantity"))),
                            (b, a) -> "恢复这笔出货后库存不够：" + batchLabel(name, deletedRow.get("code_number"), toPrice(deletedRow.get("price")))
                                    + " 库存会从 " + num(b) + " 变成 " + num(a) + "。请先补录进货");
                }

                // 分店恢复：先恢复本行，若有中央关联（中央出货生成）→ 同步恢复中央记录（对齐旧系统 restore 双向恢复）
                Integer mainId = stockInoutMapper.findBranchMainId(system + "stockedit_data", id);
                StockInout main = mainId == null ? null : stockInoutRepository.findById(mainId).orElse(null);
                if (main != null && main.getDeletedAt() != null) {
                    // 连带恢复中央那笔出货 → 中央批次会减少，也要够
                    requireBatchNotNegative("central", main.getProductName(), main.getCodeNumber(), main.getPrice(),
                            qty(main.getInQuantity()).subtract(qty(main.getOutQuantity())),
                            (b, a) -> "恢复后中央库存不够：" + batchLabel(main.getProductName(), main.getCodeNumber(), main.getPrice())
                                    + " 中央库存会从 " + num(b) + " 变成 " + num(a) + "。请先补录中央进货");
                }
                stockInoutMapper.restoreBranch(system + "stockedit_data", id);
                if (main != null && main.getDeletedAt() != null) {
                    main.setDeletedAt(null);
                    main.setDeletedBy(null);
                    stockInoutRepository.saveAndFlush(main); // 立即写库：同批恢复下一条的校验要看到这条
                }
                // 手机来源镜像行 → 联动重建手机台账记录（与删除级联对称）
                Integer mobileRefId = stockInoutMapper.findMobileRefId(system + "stockedit_data", id);
                if (mobileRefId != null) {
                    Map<String, Object> row = stockInoutMapper.findBranchRowById(system + "stockedit_data", id);
                    if (row != null) mobileStockService.restoreByDesktopRef(mobileRefId, system, row);
                }
                continue;
            }
            StockInout s = stockInoutRepository.findById(id).orElse(null);
            if (s == null) continue;
            stockBatchLock.lock(s.getProductName());
            // 库存校验（2026-12-11）：恢复中央出货不能把中央批次变成负数
            if (s.getDeletedAt() != null && !"SOT".equalsIgnoreCase(normCode(s.getTargetSystem()))) {
                requireBatchNotNegative("central", s.getProductName(), s.getCodeNumber(), s.getPrice(),
                        qty(s.getInQuantity()).subtract(qty(s.getOutQuantity())),
                        (b, a) -> "恢复这笔出货后库存不够：" + batchLabel(s.getProductName(), s.getCodeNumber(), s.getPrice())
                                + " 库存会从 " + num(b) + " 变成 " + num(a) + "。请先补录进货");
            }
            // 中央记录为出库到分店 → 同步恢复分店入库 + 分店 edit 记录（对齐旧系统 restore 双向恢复）
            if (s.getOutQuantity() != null && s.getOutQuantity().signum() > 0
                    && s.getTargetSystem() != null && List.of("j1", "j2", "j3").contains(s.getTargetSystem().toLowerCase())) {
                String b = s.getTargetSystem().toLowerCase();
                stockInoutMapper.restoreBranchInoutByMainId(b + "stockinout_data", id);
                stockInoutMapper.restoreBranchEditByMainId(b + "stockedit_data", id, b);
            }
            s.setDeletedAt(null);
            s.setDeletedBy(null);
            stockInoutRepository.saveAndFlush(s); // 立即写库：同批恢复下一条的校验要看到这条
        }
    }

    private void applyInout(StockInout s, StockInoutRequest req) {
        s.setDate(req.date());
        s.setTime(req.time());
        s.setProductName(req.productName());
        s.setReceiver(req.receiver());
        s.setInQuantity(req.inQuantity());
        s.setOutQuantity(req.outQuantity());
        s.setSpecification(req.specification());
        s.setPrice(req.price());
        s.setCodeNumber(req.codeNumber());
        s.setRemark(req.remark());
        s.setTargetSystem(req.targetSystem());
        s.setType(req.type());
        // 创建人只在新增时写：编辑请求不带 createdBy，无条件覆盖会把创建人清空（用户反馈的 bug：
        // 编辑保存后创建人名字不见了）。编辑人另记 updated_by，由 updateInout 写入。
        if (req.createdBy() != null && !req.createdBy().isBlank()) s.setCreatedBy(req.createdBy());
    }

    // ---------- 最低库存 ----------

    /** 进出货检查（进出货页面弹窗）：货品名 100% 精确匹配，返回 IN/OUT 数量与金额汇总 + 明细 */
    @Transactional(readOnly = true)
    public Map<String, Object> checkInout(String system, String productName, LocalDate startDate, LocalDate endDate) {
        String name = productName == null ? "" : productName.trim();
        if (name.isEmpty()) throw new BusinessException("请输入货品名称");
        String table = minimumTable(system); // stockinout_data / jXstockedit_data
        List<Map<String, Object>> rows = stockInoutMapper.checkInout(table, name,
                startDate == null ? null : startDate.toString(),
                endDate == null ? null : endDate.toString());

        java.math.BigDecimal inTotal = java.math.BigDecimal.ZERO;
        java.math.BigDecimal outTotal = java.math.BigDecimal.ZERO;
        java.math.BigDecimal inValue = java.math.BigDecimal.ZERO;
        java.math.BigDecimal outValue = java.math.BigDecimal.ZERO;
        java.util.List<Map<String, Object>> records = new java.util.ArrayList<>();
        for (Map<String, Object> r : rows) {
            java.math.BigDecimal in = dec2(r.get("in_quantity"));
            java.math.BigDecimal out = dec2(r.get("out_quantity"));
            java.math.BigDecimal price = dec2(r.get("price"));
            inTotal = inTotal.add(in);
            outTotal = outTotal.add(out);
            inValue = inValue.add(in.multiply(price));
            outValue = outValue.add(out.multiply(price));
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("date", r.get("date"));
            item.put("time", r.get("time"));
            item.put("type", r.get("type") == null ? "" : String.valueOf(r.get("type")));
            item.put("in_quantity", in);
            item.put("out_quantity", out);
            item.put("price", price);
            item.put("receiver", r.get("receiver") == null ? "" : String.valueOf(r.get("receiver")));
            item.put("remark", r.get("remark") == null ? "" : String.valueOf(r.get("remark")));
            item.put("target_system", r.get("target_system") == null ? "" : String.valueOf(r.get("target_system")));
            records.add(item);
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("product_name", name);
        out.put("in_total", inTotal);
        out.put("out_total", outTotal);
        out.put("total", inTotal.subtract(outTotal)); // 净进出货 = IN - OUT（对齐旧系统货品统计）
        out.put("in_value", inValue);
        out.put("out_value", outValue);
        out.put("record_count", records.size());
        out.put("records", records);
        return out;
    }

    /** 某系统全部在库货品 + 该系统最低库存设置（对齐线上 stockminimumapi.php?action=list）
     *  current_stock 按产品名汇总（名字不管价格；检测口径与低库存通知一致）
     *  最低库存设置分系统独立（stock_system 列：中央设置不影响分店通知） */
    @Transactional(readOnly = true)
    public List<Map<String, Object>> listMinimumProducts(String system) {
        String sys = normalizeSystem(system);
        String table = minimumTable(sys);
        boolean central = "central".equals(table);
        List<Map<String, Object>> rows = stockMinimumMapper.productsWithMinimum(table, sys);
        // 产品名汇总库存（覆盖价格行库存，检测按名字统一数量）
        Map<String, java.math.BigDecimal> totals = new java.util.HashMap<>();
        for (Map<String, Object> r : stockMinimumMapper.totalStockByName(table, central)) {
            totals.put(String.valueOf(r.get("product_name")), dec2(r.get("total_stock")));
        }
        for (Map<String, Object> r : rows) {
            String name = String.valueOf(r.get("product_name"));
            r.put("current_stock", totals.getOrDefault(name, java.math.BigDecimal.ZERO));
        }
        return rows;
    }

    /** 按 系统+产品名 UPSERT 单条最低库存（对齐线上 saveSingleSetting；各系统独立） */
    @Transactional
    public void saveMinimum(String system, String productName, java.math.BigDecimal quantity) {
        String sys = normalizeSystem(system);
        if (sys == null) throw new BusinessException("无效的系统：" + system);
        String name = productName == null ? "" : productName.trim();
        if (name.isEmpty()) throw new BusinessException("产品名称不能为空");
        stockMinimumMapper.upsert(sys, name, quantity == null ? java.math.BigDecimal.ZERO : quantity);
    }

    /** 批量 UPSERT 最低库存（事务内，对齐线上 saveBatchSettings；各系统独立） */
    @Transactional
    public void saveMinimumBatch(String system, List<Map<String, Object>> products) {
        String sys = normalizeSystem(system);
        if (sys == null) throw new BusinessException("无效的系统：" + system);
        if (products == null || products.isEmpty()) throw new BusinessException("没有要保存的数据");
        for (Map<String, Object> p : products) {
            String name = p.get("product_name") == null ? "" : String.valueOf(p.get("product_name")).trim();
            if (name.isEmpty()) throw new BusinessException("货品名称不能为空");
            stockMinimumMapper.upsert(sys, name, dec2(p.get("minimum_quantity")));
        }
    }

    @Transactional(readOnly = true)
    public List<StockMinimumSetting> listMinimum(String system) {
        // 最低库存分系统独立（stock_system 列）
        String sys = normalizeSystem(system);
        if (sys == null) sys = "central";
        return minimumRepository.findByStockSystemOrderByProductNameAsc(sys);
    }

    @Transactional
    public StockMinimumSetting createMinimum(StockMinimumRequest req) {
        StockMinimumSetting m = new StockMinimumSetting();
        m.setProductName(req.productName());
        m.setMinimumQuantity(req.minimumQuantity());
        return minimumRepository.save(m);
    }

    @Transactional
    public StockMinimumSetting updateMinimum(Integer id, StockMinimumRequest req) {
        StockMinimumSetting m = minimumRepository.findById(id)
                .orElseThrow(() -> new BusinessException(404, "设置不存在"));
        m.setProductName(req.productName());
        m.setMinimumQuantity(req.minimumQuantity());
        return minimumRepository.save(m);
    }

    @Transactional
    public void deleteMinimum(Integer id) {
        if (!minimumRepository.existsById(id)) {
            throw new BusinessException(404, "设置不存在");
        }
        minimumRepository.deleteById(id);
    }

    // ---------- 异常扣除 ----------

    @Transactional(readOnly = true)
    public List<StockSot> listSot() {
        return sotRepository.findAllByOrderByDateDescIdDesc();
    }

    @Transactional
    public StockSot createSot(StockSotRequest req) {
        StockSot s = new StockSot();
        applySot(s, req);
        return sotRepository.save(s);
    }

    @Transactional
    public StockSot updateSot(Integer id, StockSotRequest req) {
        StockSot s = sotRepository.findById(id)
                .orElseThrow(() -> new BusinessException(404, "记录不存在"));
        applySot(s, req);
        return sotRepository.save(s);
    }

    @Transactional
    public void deleteSot(Integer id) {
        if (!sotRepository.existsById(id)) {
            throw new BusinessException(404, "记录不存在");
        }
        sotRepository.deleteById(id);
    }

    private void applySot(StockSot s, StockSotRequest req) {
        s.setDate(req.date());
        s.setProductCode(req.productCode());
        s.setProductName(req.productName());
        s.setQuantity(req.quantity());
        s.setSpecification(req.specification());
        s.setPrice(req.price());
        s.setTotalPrice(req.totalPrice());
        s.setCategory(req.category());
    }

    // ---------- 分类 ----------

    @Transactional(readOnly = true)
    public List<CompanyCategory> listCategories() {
        return categoryRepository.findAllByOrderByIdAsc();
    }

    @Transactional
    public CompanyCategory createCategory(CategoryRequest req) {
        CompanyCategory c = new CompanyCategory();
        c.setCategoryName(req.categoryName());
        return categoryRepository.save(c);
    }

    @Transactional
    public CompanyCategory updateCategory(Integer id, CategoryRequest req) {
        CompanyCategory c = categoryRepository.findById(id)
                .orElseThrow(() -> new BusinessException(404, "分类不存在"));
        c.setCategoryName(req.categoryName());
        return categoryRepository.save(c);
    }

    @Transactional
    public void deleteCategory(Integer id) {
        if (!categoryRepository.existsById(id)) {
            throw new BusinessException(404, "分类不存在");
        }
        categoryRepository.deleteById(id);
    }

    // ---------- 分店表映射辅助 ----------

    private Integer toInt(Object o) {
        if (o == null) return null;
        if (o instanceof Number n) return n.intValue();
        try { return Integer.parseInt(String.valueOf(o).trim()); } catch (Exception e) { return null; }
    }

    private java.math.BigDecimal toDec(Object o) {
        if (o == null) return null;
        if (o instanceof Number n) return java.math.BigDecimal.valueOf(n.doubleValue());
        try { return new java.math.BigDecimal(String.valueOf(o).trim()); } catch (Exception e) { return null; }
    }

    private Boolean toBool(Object o) {
        if (o == null) return null;
        if (o instanceof Boolean b) return b;
        try { return Integer.parseInt(String.valueOf(o).trim()) != 0; } catch (Exception e) { return null; }
    }

    private String str(Object o) {
        return o == null ? null : String.valueOf(o);
    }

    /**
     * 把用户输入里的 LIKE 通配符转义（配合 SQL 里的 {@code ESCAPE '!'}）。
     *
     * <p>不转义的话：搜 {@code %} 会变成「匹配所有」，搜 {@code a_b} 里的 {@code _} 会变“任意一个字符”，
     * 结果就是“搜了反而多出来一堆不相关数据”。
     * 顺序很重要：先转义逃生符自身（{@code ! → !!}），再转 {@code %} 和 {@code _}。
     * 分店 XML 侧的等价实现见 {@code StockInoutMapper.xml} 的 branchSearchLike（用 SQL REPLACE 链做同样的事）。
     */
    private static String escapeLike(String s) {
        return s.toLowerCase()
                .replace("!", "!!")
                .replace("%", "!%")
                .replace("_", "!_");
    }
}
