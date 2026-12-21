package com.kunzz.inventory.service;

import com.kunzz.inventory.common.BusinessException;
import com.kunzz.inventory.dto.StockInoutRequest;
import com.kunzz.inventory.entity.StockInout;
import com.kunzz.inventory.mapper.StockInoutMapper;
import com.kunzz.inventory.mapper.StockMinimumMapper;
import com.kunzz.inventory.repository.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.*;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * 进出货库存校验（2026-12-11，SABA WHOLE -20 事故）。
 * 用内存台账代替数据库：可用量 = 同货品 + 同单价(2位) + (编号非空时)同编号 的 SUM(in) - SUM(out)。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class StockServiceStockCheckTest {

    @Mock StockDataRepository stockDataRepository;
    @Mock StockInoutRepository stockInoutRepository;
    @Mock StockMinimumSettingRepository minimumRepository;
    @Mock StockSotRepository sotRepository;
    @Mock CompanyCategoryRepository categoryRepository;
    @Mock StockInoutMapper stockInoutMapper;
    @Mock StockMinimumMapper stockMinimumMapper;
    @Mock MobileStockService mobileStockService;

    StockService service;

    /** 内存台账：中央 / 分店 j1 */
    final Map<Integer, StockInout> central = new LinkedHashMap<>();
    final Map<Integer, Map<String, Object>> j1 = new LinkedHashMap<>();

    @BeforeEach
    void setUp() {
        service = new StockService(stockDataRepository, stockInoutRepository, minimumRepository, sotRepository,
                categoryRepository, stockInoutMapper, stockMinimumMapper, mobileStockService, mock(StockBatchLock.class));

        when(stockInoutMapper.availableStockCentral(anyString(), any(), any())).thenAnswer(inv -> {
            String p = inv.getArgument(0); String c = inv.getArgument(1); BigDecimal pr = inv.getArgument(2);
            BigDecimal sum = BigDecimal.ZERO;
            for (StockInout s : central.values()) {
                if ("SOT".equals(s.getTargetSystem()) || s.getDeletedAt() != null) continue;
                if (matches(s.getProductName(), s.getCodeNumber(), s.getPrice(), p, c, pr)) {
                    sum = sum.add(nz(s.getInQuantity())).subtract(nz(s.getOutQuantity()));
                }
            }
            return sum;
        });
        when(stockInoutMapper.availableStockBranch(eq("j1stockedit_data"), anyString(), any(), any())).thenAnswer(inv -> {
            String p = inv.getArgument(1); String c = inv.getArgument(2); BigDecimal pr = inv.getArgument(3);
            BigDecimal sum = BigDecimal.ZERO;
            for (Map<String, Object> r : j1.values()) {
                if (r.get("deleted_at") != null) continue;
                if (matches((String) r.get("product_name"), (String) r.get("code_number"), (BigDecimal) r.get("price"), p, c, pr)) {
                    sum = sum.add(nz((BigDecimal) r.get("in_quantity"))).subtract(nz((BigDecimal) r.get("out_quantity")));
                }
            }
            return sum;
        });
        when(stockInoutMapper.findBranchRowById(eq("j1stockedit_data"), anyInt()))
                .thenAnswer(inv -> j1.get((Integer) inv.getArgument(1)));
        when(stockInoutMapper.updateBranch(anyString(), anyInt(), anyMap())).thenReturn(1);
        when(stockInoutRepository.findById(anyInt())).thenAnswer(inv -> Optional.ofNullable(central.get((Integer) inv.getArgument(0))));
        when(stockInoutRepository.save(any(StockInout.class))).thenAnswer(inv -> inv.getArgument(0));
        when(stockInoutRepository.saveAndFlush(any(StockInout.class))).thenAnswer(inv -> inv.getArgument(0));
        when(stockInoutMapper.findBranchMainId(eq("j1stockedit_data"), anyInt()))
                .thenAnswer(inv -> { Map<String, Object> r = j1.get((Integer) inv.getArgument(1)); return r == null ? null : r.get("main_record_id"); });
        when(stockInoutMapper.softDeleteBranch(eq("j1stockedit_data"), anyInt(), any()))
                .thenAnswer(inv -> { j1.get((Integer) inv.getArgument(1)).put("deleted_at", "now"); return 1; });
        when(stockInoutMapper.restoreBranch(eq("j1stockedit_data"), anyInt()))
                .thenAnswer(inv -> { j1.get((Integer) inv.getArgument(1)).put("deleted_at", null); return 1; });
    }

    // ---------------------------------------------------------------- 编辑（中央）

    @Test
    void sabaCase_editOutboundToEmptyBatch_isRejected() {
        // 12/01 实况：FI 0076 / 27.00 有 20，先按它出 20（新增能过），再编辑改成没货的 FI 0120 / 27.50
        central(1, "SABA WHOLE", "FI 0076", "27.00", "20", null);
        central(2, "SABA WHOLE", "FI 0076", "27.00", null, "20");
        central(3, "SABA WHOLE", "FI 0120", "27.50", "1100", "1100");

        assertThatThrownBy(() -> service.updateInout(2, out("SABA WHOLE", "FI 0120", "27.50", "20"), null, "MJ"))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("库存不足")
                .hasMessageContaining("FI 0120")
                .hasMessageContaining("可用库存: 0");
        verify(stockInoutRepository, never()).save(any());
    }

    @Test
    void editOutbound_sameBatch_withinStock_isAllowed() {
        central(1, "SALMON", "FRI 0034", "40.00", "30", null);
        central(2, "SALMON", "FRI 0034", "40.00", null, "20");

        service.updateInout(2, out("SALMON", "FRI 0034", "40.00", "30"), null, "MJ"); // 正好用完
        assertThat(central.get(2).getOutQuantity()).isEqualByComparingTo("30");
    }

    @Test
    void editOutbound_sameBatch_overStock_isRejected() {
        central(1, "SALMON", "FRI 0034", "40.00", "30", null);
        central(2, "SALMON", "FRI 0034", "40.00", null, "20");

        assertThatThrownBy(() -> service.updateInout(2, out("SALMON", "FRI 0034", "40.00", "31"), null, "MJ"))
                .hasMessageContaining("可用库存: 30")
                .hasMessageContaining("请求出库: 31");
    }

    @Test
    void alreadyNegativeBatch_canStillBeCorrected() {
        // 批次已经 -20：改少（变好）或保持不变（只改备注/日期）都要能保存，方便修正
        central(1, "SABA WHOLE", "FI 0120", "27.50", null, "20");

        service.updateInout(1, out("SABA WHOLE", "FI 0120", "27.50", "20"), null, "MJ");
        service.updateInout(1, out("SABA WHOLE", "FI 0120", "27.50", "10"), null, "MJ");
        assertThat(central.get(1).getOutQuantity()).isEqualByComparingTo("10");

        assertThatThrownBy(() -> service.updateInout(1, out("SABA WHOLE", "FI 0120", "27.50", "11"), null, "MJ"))
                .hasMessageContaining("库存不足");
    }

    @Test
    void moveConsumedInbound_toAnotherBatch_isRejected() {
        // 进货 20 已被出掉，再把这笔进货改单价 → 原批次会变 -20
        central(1, "SABA WHOLE", "FI 0120", "27.50", "20", null);
        central(2, "SABA WHOLE", "FI 0120", "27.50", null, "20");

        assertThatThrownBy(() -> service.updateInout(1, in("SABA WHOLE", "FI 0120", "27.00", "20"), null, "MJ"))
                .hasMessageContaining("已经被出掉")
                .hasMessageContaining("-20");
    }

    @Test
    void reduceConsumedInbound_isRejected_butMovingUnusedInbound_isAllowed() {
        central(1, "TUNA", "FI 0200", "30.00", "20", null);
        central(2, "TUNA", "FI 0200", "30.00", null, "15");
        assertThatThrownBy(() -> service.updateInout(1, in("TUNA", "FI 0200", "30.00", "10"), null, "MJ"))
                .hasMessageContaining("库存不足");
        service.updateInout(1, in("TUNA", "FI 0200", "30.00", "15"), null, "MJ"); // 刚好够

        central(3, "EEL", "FI 0300", "50.00", "5", null); // 没被出过，可以改批次
        service.updateInout(3, in("EEL", "FI 0300", "55.00", "5"), null, "MJ");
        assertThat(central.get(3).getPrice()).isEqualByComparingTo("55.00");
    }

    @Test
    void sotRecords_areNotChecked() {
        central(1, "RICE", "D 0001", "5.00", null, "100");
        central.get(1).setTargetSystem("SOT");
        StockInoutRequest r = req("RICE", "D 0001", "5.00", null, "200", "SOT");
        service.updateInout(1, r, null, "MJ");
        assertThat(central.get(1).getOutQuantity()).isEqualByComparingTo("200");
    }

    @Test
    void consumedInbound_changedToSot_isRejected_unusedInbound_isAllowed() {
        // 2026-12-21：以前只要新旧任一是 SOT 就跳过校验 → 进货改成 SOT 等于把它从库存里拿掉
        central(1, "RICE", "D 0001", "5.00", "100", null);
        central(2, "RICE", "D 0001", "5.00", null, "60");
        assertThatThrownBy(() -> service.updateInout(1, req("RICE", "D 0001", "5.00", "100", null, "SOT"), null, "MJ"))
                .hasMessageContaining("不能改成盘点")
                .hasMessageContaining("从 40 变成 -60");
        assertThat(central.get(1).getTargetSystem()).isEqualTo("central");

        central(3, "RICE", "D 0001", "5.00", "30", null); // 多进了 30（库存 70），把这笔改成 SOT 后还剩 40
        service.updateInout(3, req("RICE", "D 0001", "5.00", "30", null, "SOT"), null, "MJ");
        assertThat(central.get(3).getTargetSystem()).isEqualTo("SOT");
    }

    @Test
    void sotOutbound_changedToRealOutbound_isChecked() {
        // SOT 出货本来不算库存，改成正常出货 = 新增一笔出货，要够才行
        central(1, "RICE", "D 0001", "5.00", "10", null);
        central(2, "RICE", "D 0001", "5.00", null, "50");
        central.get(2).setTargetSystem("SOT");
        assertThatThrownBy(() -> service.updateInout(2, out("RICE", "D 0001", "5.00", "50"), null, "MJ"))
                .hasMessageContaining("可用库存: 10");
        service.updateInout(2, out("RICE", "D 0001", "5.00", "10"), null, "MJ");
        assertThat(central.get(2).getOutQuantity()).isEqualByComparingTo("10");
    }

    // ---------------------------------------------------------------- 编辑（分店）

    @Test
    void branchEdit_overStock_isRejected_andNotWritten() {
        j1(10, "SALMON", "FRI 0034", "40.00", "5", "0");
        j1(11, "SALMON", "FRI 0034", "40.00", "0", "3");

        assertThatThrownBy(() -> service.updateInout(11, out("SALMON", "FRI 0034", "40.00", "6"), "j1", "MJ"))
                .hasMessageContaining("可用库存: 5");
        verify(stockInoutMapper, never()).updateBranch(anyString(), anyInt(), anyMap());

        service.updateInout(11, out("SALMON", "FRI 0034", "40.00", "5"), "j1", "MJ");
        verify(stockInoutMapper).updateBranch(eq("j1stockedit_data"), eq(11), anyMap());
    }

    // ---------------------------------------------------------------- 新增：按编号过滤

    @Test
    void create_samePriceDifferentCode_noLongerOffsets() {
        // FI 0199 有 27.50 的货，但出 FI 0120 / 27.50 → 以前只看单价会放行，现在按编号拦
        central(1, "SABA WHOLE", "FI 0199", "27.50", "20", null);

        assertThatThrownBy(() -> service.createInout(out("SABA WHOLE", "FI 0120", "27.50", "20"), null))
                .hasMessageContaining("库存不足");

        service.createInout(out("SABA WHOLE", "FI 0199", "27.50", "20"), null);
        verify(stockInoutRepository).save(any());
    }

    @Test
    void create_blankCode_onlyUsesUncodedStock() {
        // 2026-12-21：没填编号以前按单价通吃 → 总库存「空编号」那行出成 -20，FI 0199 那行还显示 20
        central(1, "SABA WHOLE", "FI 0199", "27.50", "20", null);
        assertThatThrownBy(() -> service.createInout(out("SABA WHOLE", "", "27.50", "20"), null))
                .hasMessageContaining("可用库存: 0")
                .hasMessageContaining("请选择货品编号");
        verify(stockInoutRepository, never()).save(any());

        central(2, "SABA WHOLE", null, "27.50", "5", null); // 真有没编号的货 → 照常能出
        service.createInout(out("SABA WHOLE", "", "27.50", "5"), null);
        verify(stockInoutRepository).save(any());
    }

    @Test
    void editBlankCode_cannotBorrowCodedStock() {
        central(1, "SABA WHOLE", "FI 0199", "27.50", "20", null);
        central(2, "SABA WHOLE", "FI 0199", "27.50", null, "5");
        // 把编号清空 → 新批次（空编号）没货
        assertThatThrownBy(() -> service.updateInout(2, out("SABA WHOLE", "", "27.50", "5"), null, "MJ"))
                .hasMessageContaining("库存不足");
    }

    // ---------------------------------------------------------------- 负数数量（2026-12-21）

    @Test
    void negativeQuantity_isRejected_onCreateAndEdit() {
        central(1, "SALMON", "FRI 0034", "40.00", "30", null);
        central(2, "SALMON", "FRI 0034", "40.00", null, "10");

        assertThatThrownBy(() -> service.createInout(in("SALMON", "FRI 0034", "40.00", "-5"), null))
                .hasMessageContaining("不能是负数");
        // 进货改成 -5：以前库存校验当 0 放行，总库存却少 5
        assertThatThrownBy(() -> service.updateInout(1, in("SALMON", "FRI 0034", "40.00", "-5"), null, "MJ"))
                .hasMessageContaining("不能是负数");
        // 出货改成 -5：以前总库存凭空多 5
        assertThatThrownBy(() -> service.updateInout(2, out("SALMON", "FRI 0034", "40.00", "-5"), null, "MJ"))
                .hasMessageContaining("不能是负数");
        // 分店编辑同样拦
        j1(10, "SALMON", "FRI 0034", "40.00", "5", "0");
        assertThatThrownBy(() -> service.updateInout(10, in("SALMON", "FRI 0034", "40.00", "-1"), "j1", "MJ"))
                .hasMessageContaining("不能是负数");
        verify(stockInoutRepository, never()).save(any());
        verify(stockInoutMapper, never()).updateBranch(anyString(), anyInt(), anyMap());
    }

    // ---------------------------------------------------------------- 出货规格对齐（2026-12-21）

    @Test
    void createOut_wrongSpec_singleSpecBatch_isAutoCorrected() {
        central(1, "SALMON", "FRI 0034", "40.00", "30", null);
        when(stockInoutMapper.batchSpecs(eq("stockinout_data"), eq("SALMON"), eq("FRI 0034"), any(), eq(true), eq(true)))
                .thenReturn(List.of("Kilo"));

        StockInout saved = service.createInout(reqSpec("SALMON", "FRI 0034", "40.00", null, "5", "central", "PKT"), null);
        assertThat(saved.getSpecification()).isEqualTo("Kilo");
    }

    @Test
    void createOut_matchingSpec_isKept_caseAndSpaceInsensitive() {
        central(1, "SALMON", "FRI 0034", "40.00", "30", null);
        when(stockInoutMapper.batchSpecs(anyString(), anyString(), any(), any(), anyBoolean(), anyBoolean()))
                .thenReturn(List.of("Kilo", "PKT"));

        StockInout saved = service.createInout(reqSpec("SALMON", "FRI 0034", "40.00", null, "5", "central", " pkt "), null);
        assertThat(saved.getSpecification()).isEqualTo(" pkt ");
    }

    @Test
    void createOut_wrongSpec_multiSpecBatch_isRejected() {
        central(1, "SALMON", "FRI 0034", "40.00", "30", null);
        when(stockInoutMapper.batchSpecs(anyString(), anyString(), any(), any(), anyBoolean(), anyBoolean()))
                .thenReturn(Arrays.asList("Kilo", null, "PKT"));

        assertThatThrownBy(() -> service.createInout(reqSpec("SALMON", "FRI 0034", "40.00", null, "5", "central", "BOX"), null))
                .hasMessageContaining("规格对不上")
                .hasMessageContaining("Kilo / （空） / PKT");
        verify(stockInoutRepository, never()).save(any());
    }

    @Test
    void createBranchOut_usesBranchTable_andAutoCorrects() {
        j1(10, "SALMON", "FRI 0034", "40.00", "5", "0");
        when(stockInoutMapper.batchSpecs(eq("j1stockedit_data"), eq("SALMON"), eq("FRI 0034"), any(), eq(true), eq(false)))
                .thenReturn(List.of("Kilo"));
        service.createInout(reqSpec("SALMON", "FRI 0034", "40.00", null, "2", "j1", "PKT"), "j1");
        verify(stockInoutMapper).insertBranch(eq("j1stockedit_data"), argThat(m -> "Kilo".equals(m.get("specification"))));
    }

    @Test
    void editOut_unchangedBatchAndSpec_doesNotTouchSpec() {
        // 老记录原样保存（只改数量）不重新对齐规格，避免把历史记录改来改去
        central(1, "SALMON", "FRI 0034", "40.00", "30", null);
        central(2, "SALMON", "FRI 0034", "40.00", null, "5");
        central.get(2).setSpecification("Kilo");
        service.updateInout(2, out("SALMON", "FRI 0034", "40.00", "6"), null, "MJ");
        verify(stockInoutMapper, never()).batchSpecs(anyString(), anyString(), any(), any(), anyBoolean(), anyBoolean());
    }

    @Test
    void editOut_changedSpec_isAlignedUsingAllInboundSpecs() {
        central(1, "SALMON", "FRI 0034", "40.00", "30", null);
        central(2, "SALMON", "FRI 0034", "40.00", null, "5");
        central.get(2).setSpecification("Kilo");
        when(stockInoutMapper.batchSpecs(eq("stockinout_data"), eq("SALMON"), eq("FRI 0034"), any(), eq(false), eq(true)))
                .thenReturn(List.of("Kilo"));
        service.updateInout(2, reqSpec("SALMON", "FRI 0034", "40.00", null, "5", "central", "PKT"), null, "MJ");
        assertThat(central.get(2).getSpecification()).isEqualTo("Kilo");
    }

    // ---------------------------------------------------------------- 删除

    @Test
    void deleteConsumedInbound_isRejected_unusedInbound_isAllowed() {
        central(1, "SOMI", "S 0049", "45.00", "2", null);
        central(2, "SOMI", "S 0049", "45.00", null, "2");
        assertThatThrownBy(() -> service.deleteInout(1, "demo", null))
                .hasMessageContaining("已经被出掉")
                .hasMessageContaining("从 0 变成 -2");
        assertThat(central.get(1).getDeletedAt()).isNull();

        central(3, "SOMI", "S 0049", "45.00", "5", null); // 多进了 5，删其中一笔 2 还够
        service.deleteInout(1, "demo", null);
        assertThat(central.get(1).getDeletedAt()).isNotNull();
    }

    @Test
    void deleteOutbound_isAlwaysAllowed() {
        central(1, "SABA WHOLE", "FI 0120", "27.50", null, "20"); // 已经 -20，删除出货是修正
        service.deleteInout(1, "MJ", null);
        assertThat(central.get(1).getDeletedAt()).isNotNull();
    }

    @Test
    void deleteBranchConsumedInbound_isRejected() {
        // J2 SOMI MISO RAMEN SOUP 实况（用 j1 表模拟）：进 2 → 出 1 → 出 1 → 删进货
        j1(20, "SOMI MISO RAMEN SOUP", "S 0049", "45.00", "2", "0");
        j1(21, "SOMI MISO RAMEN SOUP", "S 0049", "45.00", "0", "1");
        j1(22, "SOMI MISO RAMEN SOUP", "S 0049", "45.00", "0", "1");
        assertThatThrownBy(() -> service.deleteInout(20, "demo", "j1"))
                .hasMessageContaining("已经被出掉");
        verify(stockInoutMapper, never()).softDeleteBranch(anyString(), anyInt(), any());

        service.deleteInout(22, "demo", "j1"); // 先删出货
        service.deleteInout(21, "demo", "j1");
        service.deleteInout(20, "demo", "j1"); // 再删进货就可以
        assertThat(j1.get(20).get("deleted_at")).isNotNull();
    }

    @Test
    void deleteCentralOutboundToBranch_whenBranchUsedIt_isRejected() {
        central(1, "KITCHEN TOWEL", "US 0017", "16.63", "10", null);
        central(2, "KITCHEN TOWEL", "US 0017", "16.63", null, "5");
        central.get(2).setTargetSystem("j1");
        j1(30, "KITCHEN TOWEL", "US 0017", "16.63", "5", "0").put("main_record_id", 2);
        j1(31, "KITCHEN TOWEL", "US 0017", "16.63", "0", "1"); // 分店用了 1

        assertThatThrownBy(() -> service.deleteInout(2, "HY", null))
                .hasMessageContaining("分店 J1 已经用掉")
                .hasMessageContaining("从 4 变成 -1");
        assertThat(central.get(2).getDeletedAt()).isNull();
    }

    // ---------------------------------------------------------------- 恢复

    @Test
    void restoreOutbound_withoutStock_isRejected() {
        central(1, "SALMON", "FRI 0034", "40.00", "10", null);
        central(2, "SALMON", "FRI 0034", "40.00", null, "10");
        central(3, "SALMON", "FRI 0034", "40.00", null, "5");
        central.get(3).setDeletedAt(java.time.LocalDateTime.now());

        assertThatThrownBy(() -> service.restoreInout(List.of(3), null))
                .hasMessageContaining("恢复这笔出货后库存不够")
                .hasMessageContaining("从 0 变成 -5");
        assertThat(central.get(3).getDeletedAt()).isNotNull();
    }

    @Test
    void restoreSeveralOutbounds_onlyFirstFits_secondIsRejected() {
        central(1, "SALMON", "FRI 0034", "40.00", "10", null);
        central(2, "SALMON", "FRI 0034", "40.00", null, "6");
        central(3, "SALMON", "FRI 0034", "40.00", null, "6");
        central.get(2).setDeletedAt(java.time.LocalDateTime.now());
        central.get(3).setDeletedAt(java.time.LocalDateTime.now());

        assertThatThrownBy(() -> service.restoreInout(List.of(2, 3), null))
                .hasMessageContaining("从 4 变成 -2"); // 第一条恢复后只剩 4，第二条 6 不够
    }

    @Test
    void restoreInbound_isAlwaysAllowed() {
        central(1, "SALMON", "FRI 0034", "40.00", "10", null);
        central.get(1).setDeletedAt(java.time.LocalDateTime.now());
        service.restoreInout(List.of(1), null);
        assertThat(central.get(1).getDeletedAt()).isNull();
    }

    @Test
    void restoreBranchOutbound_withoutStock_isRejected() {
        j1(40, "ICE LEMON TEA", "DR 0005", "1.13", "2", "0");
        j1(41, "ICE LEMON TEA", "DR 0005", "1.13", "0", "3").put("deleted_at", "x");
        assertThatThrownBy(() -> service.restoreInout(List.of(41), "j1"))
                .hasMessageContaining("从 2 变成 -1");
        verify(stockInoutMapper, never()).restoreBranch(anyString(), anyInt());
    }

    @Test
    void recycleBinRestore_usesSameCheck() {
        central(1, "SALMON", "FRI 0034", "40.00", null, "5");
        central.get(1).setDeletedAt(java.time.LocalDateTime.now());
        StockEnhanceService enhance = new StockEnhanceService(stockInoutRepository, stockInoutMapper,
                mock(com.kunzz.inventory.mapper.StockProductMapper.class), mock(ProductRenameService.class), service);
        assertThatThrownBy(() -> enhance.restore(1)).hasMessageContaining("恢复这笔出货后库存不够");
    }

    // ---------------------------------------------------------------- 中央出货到分店：编辑同步

    @Test
    void editCentralOutboundToBranch_priceChange_whenBranchUsedIt_isRejected() {
        // J1 KITCHEN TOWEL 实况：中央出 5 到 J1 (16.63)，J1 用了 1，再把中央这笔改成 15.63
        central(1, "KITCHEN TOWEL", "US 0017", "16.63", "10", null);
        central(2, "KITCHEN TOWEL", "US 0017", "15.63", "10", null);
        central(3, "KITCHEN TOWEL", "US 0017", "16.63", null, "5");
        central.get(3).setTargetSystem("j1");
        j1(50, "KITCHEN TOWEL", "US 0017", "16.63", "5", "0").put("main_record_id", 3);
        j1(51, "KITCHEN TOWEL", "US 0017", "16.63", "0", "1");

        assertThatThrownBy(() -> service.updateInout(3, req("KITCHEN TOWEL", "US 0017", "15.63", null, "5", "j1"), null, "HY"))
                .hasMessageContaining("分店 J1 已经用掉")
                .hasMessageContaining("从 4 变成 -1");

        // 只改数量：减到 1（= 分店已用量）可以，减到 0.5 不行
        service.updateInout(3, req("KITCHEN TOWEL", "US 0017", "16.63", null, "1", "j1"), null, "HY");
        assertThat(central.get(3).getOutQuantity()).isEqualByComparingTo("1");
    }

    @Test
    void editCentralOutboundToBranch_reduceBelowBranchUsage_isRejected() {
        central(1, "KITCHEN TOWEL", "US 0017", "16.63", "10", null);
        central(3, "KITCHEN TOWEL", "US 0017", "16.63", null, "5");
        central.get(3).setTargetSystem("j1");
        j1(50, "KITCHEN TOWEL", "US 0017", "16.63", "5", "0").put("main_record_id", 3);
        j1(51, "KITCHEN TOWEL", "US 0017", "16.63", "0", "2");

        assertThatThrownBy(() -> service.updateInout(3, req("KITCHEN TOWEL", "US 0017", "16.63", null, "1", "j1"), null, "HY"))
                .hasMessageContaining("从 3 变成 -1");
    }

    // ---------------------------------------------------------------- 删除又恢复：不重复计算（2026-12-11）

    @Test
    void editSync_marksReplacedBranchRows_withSyncMarker_butUserDeleteUsesUserName() {
        central(1, "KITCHEN TOWEL", "US 0017", "16.63", "10", null);
        central(3, "KITCHEN TOWEL", "US 0017", "16.63", null, "5");
        central.get(3).setTargetSystem("j1");
        j1(50, "KITCHEN TOWEL", "US 0017", "16.63", "5", "0").put("main_record_id", 3);

        // 编辑：旧版分店行用 SYNC_REPLACED_BY 软删（恢复时会跳过）
        service.updateInout(3, req("KITCHEN TOWEL", "US 0017", "16.63", null, "4", "j1"), null, "HY");
        verify(stockInoutMapper).softDeleteBranchEditByMainId("j1stockedit_data", 3, "j1", StockService.SYNC_REPLACED_BY);
        verify(stockInoutMapper).softDeleteBranchInoutByMainId("j1stockinout_data", 3, StockService.SYNC_REPLACED_BY);

        // 删除：分店行用操作人名字软删（恢复时会恢复这一版）
        service.deleteInout(3, "HY", null);
        verify(stockInoutMapper).softDeleteBranchEditByMainId("j1stockedit_data", 3, "j1", "HY");
        assertThat("HY").isNotEqualTo(StockService.SYNC_REPLACED_BY);
    }

    @Test
    void restoreSql_skipsRowsReplacedByEditSync() throws Exception {
        String xml;
        try (var in = getClass().getClassLoader().getResourceAsStream("mapper/StockInoutMapper.xml")) {
            xml = new String(Objects.requireNonNull(in).readAllBytes(), java.nio.charset.StandardCharsets.UTF_8)
                    .replace("&lt;", "<").replace("&gt;", ">");
        }
        String skip = "(deleted_by IS NULL OR deleted_by <> '" + StockService.SYNC_REPLACED_BY + "')";
        for (String id : List.of("restoreBranchInoutByMainId", "restoreBranchEditByMainId")) {
            int start = xml.indexOf("<update id=\"" + id + "\">");
            int end = xml.indexOf("</update>", start);
            assertThat(start).as(id + " exists").isGreaterThanOrEqualTo(0);
            assertThat(xml.substring(start, end)).as(id + " skips sync-replaced rows").contains(skip);
        }
    }

    // ---------------------------------------------------------------- helpers

    private void central(int id, String name, String code, String price, String in, String out) {
        StockInout s = new StockInout();
        s.setId(id);
        s.setProductName(name);
        s.setCodeNumber(code);
        s.setPrice(new BigDecimal(price));
        s.setInQuantity(in == null ? null : new BigDecimal(in));
        s.setOutQuantity(out == null ? null : new BigDecimal(out));
        s.setTargetSystem("central");
        central.put(id, s);
    }

    private Map<String, Object> j1(int id, String name, String code, String price, String in, String out) {
        Map<String, Object> r = new HashMap<>();
        r.put("id", id);
        r.put("product_name", name);
        r.put("code_number", code);
        r.put("price", new BigDecimal(price));
        r.put("in_quantity", new BigDecimal(in));
        r.put("out_quantity", new BigDecimal(out));
        r.put("target_system", "j1");
        j1.put(id, r);
        return r;
    }

    private static StockInoutRequest out(String name, String code, String price, String qty) {
        return req(name, code, price, null, qty, "central");
    }

    private static StockInoutRequest in(String name, String code, String price, String qty) {
        return req(name, code, price, qty, null, "central");
    }

    private static StockInoutRequest req(String name, String code, String price, String in, String out, String target) {
        return reqSpec(name, code, price, in, out, target, "Kilo");
    }

    private static StockInoutRequest reqSpec(String name, String code, String price, String in, String out, String target,
                                             String spec) {
        return new StockInoutRequest(LocalDate.of(2026, 12, 1), LocalTime.of(18, 49), name, null,
                in == null ? null : new BigDecimal(in), out == null ? null : new BigDecimal(out),
                spec, new BigDecimal(price), code, "CENTRAL", target, null, null, null, null, null, null);
    }

    private static boolean matches(String name, String code, BigDecimal price, String qName, String qCode, BigDecimal qPrice) {
        if (!Objects.equals(name, qName)) return false;
        if (qPrice != null && price.setScale(2, RoundingMode.HALF_UP).compareTo(qPrice.setScale(2, RoundingMode.HALF_UP)) != 0) return false;
        // 2026-12-21：编号为空 = 只算没编号的（与 SQL availableStockCentral/Branch 一致）
        if (qCode == null || qCode.isBlank()) return code == null || code.isBlank();
        return Objects.equals(code == null ? null : code.trim(), qCode.trim());
    }

    private static BigDecimal nz(BigDecimal b) {
        return b == null ? BigDecimal.ZERO : b;
    }
}
