package com.kunzz.inventory.service;

import com.kunzz.inventory.common.BusinessException;
import com.kunzz.inventory.dto.MobileStockRequest;
import com.kunzz.inventory.mapper.MobileStockMapper;
import com.kunzz.inventory.mapper.StockDataSystemMapper;
import com.kunzz.inventory.mapper.StockEditMapper;
import com.kunzz.inventory.mapper.StockInoutMapper;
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
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * 手机版进出货库存校验（2026-12-11：手机出货不再允许负库存；删除/编辑手机记录不能把批次变负）。
 * 用内存台账模拟 j1stockedit_data（桌面镜像行）与 j1stockeditmobile_data（手机记录）。
 * 注：异常后的事务回滚由 Spring @Transactional 负责，这里只断言会被拒绝。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class MobileStockServiceStockCheckTest {

    @Mock MobileStockMapper mobileStockMapper;
    @Mock StockEditMapper stockEditMapper;
    @Mock StockInoutMapper stockInoutMapper;
    @Mock StockDataSystemMapper stockDataSystemMapper;

    MobileStockService service;

    final List<Map<String, Object>> desk = new ArrayList<>();          // j1stockedit_data
    final Map<Integer, Map<String, Object>> mobile = new LinkedHashMap<>(); // j1stockeditmobile_data
    int nextId = 100;

    @BeforeEach
    void setUp() {
        service = new MobileStockService(mobileStockMapper, stockEditMapper, stockInoutMapper, stockDataSystemMapper, org.mockito.Mockito.mock(StockBatchLock.class));

        when(mobileStockMapper.insertRecord(eq("j1stockeditmobile_data"), anyMap())).thenAnswer(inv -> {
            Map<String, Object> r = inv.getArgument(1);
            int id = nextId++;
            r.put("id", id);
            Map<String, Object> rec = new HashMap<>();
            rec.put("id", id);
            rec.put("product_name", r.get("productName"));
            rec.put("code_number", r.get("codeNumber"));
            rec.put("specification", r.get("specification"));
            rec.put("in_quantity", r.get("inQuantity"));
            rec.put("out_quantity", r.get("outQuantity"));
            rec.put("date", r.get("date"));
            rec.put("time", r.get("time"));
            mobile.put(id, rec);
            return 1;
        });
        when(mobileStockMapper.getRecord(eq("j1stockeditmobile_data"), anyInt()))
                .thenAnswer(inv -> mobile.get((Integer) inv.getArgument(1)));
        when(mobileStockMapper.updateRecord(anyString(), anyMap())).thenReturn(1);
        when(mobileStockMapper.deleteRecord(anyString(), anyInt()))
                .thenAnswer(inv -> mobile.remove((Integer) inv.getArgument(1)) == null ? 0 : 1);
        when(mobileStockMapper.adjustTotal(anyString(), any(), any(), any(), any(), any())).thenReturn(1);

        when(mobileStockMapper.insertDesktopRow(eq("j1stockedit_data"), anyMap())).thenAnswer(inv -> {
            Map<String, Object> r = inv.getArgument(1);
            desk.add(row((String) r.get("productName"), (String) r.get("codeNumber"), (BigDecimal) r.get("price"),
                    (BigDecimal) r.get("inQuantity"), (BigDecimal) r.get("outQuantity"), (Integer) r.get("mobileRefId")));
            return 1;
        });
        when(mobileStockMapper.desktopRowsByRef(eq("j1stockedit_data"), anyInt(), eq("j1"))).thenAnswer(inv -> {
            Integer ref = inv.getArgument(1);
            return desk.stream().filter(d -> ref.equals(d.get("mobile_ref_id"))).collect(Collectors.toList());
        });
        when(mobileStockMapper.deleteDesktopByRef(eq("j1stockedit_data"), anyInt(), eq("j1"))).thenAnswer(inv -> {
            Integer ref = inv.getArgument(1);
            desk.removeIf(d -> ref.equals(d.get("mobile_ref_id")));
            return 1;
        });
        when(mobileStockMapper.availableAtPrice(eq("j1stockedit_data"), anyString(), any(), any())).thenAnswer(inv -> {
            String p = inv.getArgument(1); String c = inv.getArgument(2); BigDecimal pr = inv.getArgument(3);
            return desk.stream()
                    .filter(d -> d.get("product_name").equals(p)
                            && price2((BigDecimal) d.get("price")).compareTo(price2(pr)) == 0
                            // 编号为空 = 只算没编号的（2026-12-21，与 SQL 一致）
                            && (c == null || c.isBlank()
                                    ? d.get("code_number") == null || ((String) d.get("code_number")).isBlank()
                                    : c.equals(d.get("code_number"))))
                    .map(d -> ((BigDecimal) d.get("in_quantity")).subtract((BigDecimal) d.get("out_quantity")))
                    .reduce(BigDecimal.ZERO, BigDecimal::add);
        });
        when(mobileStockMapper.hifoTiers(eq("j1stockedit_data"), anyString(), any(), any())).thenAnswer(inv -> {
            String p = inv.getArgument(1);
            Map<BigDecimal, BigDecimal> byPrice = new TreeMap<>(Comparator.reverseOrder());
            for (Map<String, Object> d : desk) {
                if (!d.get("product_name").equals(p)) continue;
                byPrice.merge(price2((BigDecimal) d.get("price")),
                        ((BigDecimal) d.get("in_quantity")).subtract((BigDecimal) d.get("out_quantity")), BigDecimal::add);
            }
            List<Map<String, Object>> tiers = new ArrayList<>();
            byPrice.forEach((price, avail) -> {
                if (avail.signum() > 0) {
                    Map<String, Object> t = new HashMap<>();
                    t.put("price", price);
                    t.put("available", avail);
                    t.put("specification", "Pack");
                    tiers.add(t);
                }
            });
            return tiers;
        });
    }

    // ---------------------------------------------------------------- 新增出货

    @Test
    void outboundWithoutPrice_enoughAcrossTiers_splitsRows() {
        desk.add(row("ICE LEMON TEA", "DR 0005", "1.50", "3", "0", null));
        desk.add(row("ICE LEMON TEA", "DR 0005", "1.13", "5", "0", null));

        service.create(out("ICE LEMON TEA", "DR 0005", null, "7"));
        assertThat(balance("ICE LEMON TEA", "1.50")).isEqualByComparingTo("0");
        assertThat(balance("ICE LEMON TEA", "1.13")).isEqualByComparingTo("1");
    }

    @Test
    void outboundWithoutPrice_notEnough_isRejected_noNegativeRow() {
        // 以前：扣完两层后按最低价兜底插一行 → -3；现在拒绝
        desk.add(row("ICE LEMON TEA", "DR 0005", "1.50", "2", "0", null));
        desk.add(row("ICE LEMON TEA", "DR 0005", "1.13", "3", "0", null));

        assertThatThrownBy(() -> service.create(out("ICE LEMON TEA", "DR 0005", null, "8")))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("库存不足！可用库存: 5，请求出库: 8");
        // 旧逻辑会多插一行兜底出货 3 → 1.13 批次 -3；现在没有任何批次为负（已扣的层由事务回滚）
        assertThat(balance("ICE LEMON TEA", "1.13")).isGreaterThanOrEqualTo(BigDecimal.ZERO);
        assertThat(balance("ICE LEMON TEA", "1.50")).isGreaterThanOrEqualTo(BigDecimal.ZERO);
    }

    @Test
    void outboundWithPrice_notEnough_isRejected() {
        desk.add(row("ICE LEMON TEA", "DR 0005", "1.13", "2", "0", null));
        assertThatThrownBy(() -> service.create(out("ICE LEMON TEA", "DR 0005", "1.13", "3")))
                .hasMessageContaining("库存不足");
    }

    @Test
    void outboundBlankCode_cannotBorrowCodedStock() {
        // 2026-12-21：只有 DR 0005 有货，空编号出货以前会借用它 → 总库存空编号那行变负
        desk.add(row("ICE LEMON TEA", "DR 0005", "1.13", "5", "0", null));
        assertThatThrownBy(() -> service.create(out("ICE LEMON TEA", null, "1.13", "3")))
                .hasMessageContaining("库存不足");
    }

    @Test
    void negativeQuantity_isRejected() {
        // 2026-12-21：进 -5 + 出 3 以前能存进去（-5 被库存校验忽略，却进了总库存缓存）
        desk.add(row("TUNA", "FI 0200", "30.00", "10", "0", null));
        MobileStockRequest bad = new MobileStockRequest("j1", LocalDate.of(2026, 12, 21), LocalTime.of(10, 0),
                "TUNA", "FI 0200", "Pack", null, new BigDecimal("-5"), new BigDecimal("3"), "tester",
                new BigDecimal("30.00"), null, null);
        assertThatThrownBy(() -> service.create(bad)).hasMessageContaining("不能是负数");
        assertThat(mobile).isEmpty();
    }

    // ---------------------------------------------------------------- 删除

    @Test
    void deleteConsumedMobileInbound_isRejected() {
        Integer id = createIn("SOMI MISO RAMEN SOUP", "S 0049", "45.00", "2");
        desk.add(row("SOMI MISO RAMEN SOUP", "S 0049", "45.00", "0", "2", null)); // 桌面已出掉

        assertThatThrownBy(() -> service.delete(id, "j1"))
                .hasMessageContaining("从 0 变成 -2");
    }

    @Test
    void deleteUnusedMobileInbound_andMobileOutbound_areAllowed() {
        Integer in = createIn("SOMI MISO RAMEN SOUP", "S 0049", "45.00", "5");
        service.create(out("SOMI MISO RAMEN SOUP", "S 0049", "45.00", "2"));
        Integer outId = nextId - 1;

        service.delete(outId, "j1");   // 删出货：库存变多
        service.delete(in, "j1");      // 进货已没人用：可以删
        assertThat(balance("SOMI MISO RAMEN SOUP", "45.00")).isEqualByComparingTo("0");
    }

    // ---------------------------------------------------------------- 编辑

    @Test
    void editMobileOutbound_upToFullStock_isAllowed() {
        // 以前：预检时旧镜像行还在，可用量只算到 2，改成 10 会被误拦
        desk.add(row("SALMON", "FRI 0034", "40.00", "10", "0", null));
        service.create(out("SALMON", "FRI 0034", "40.00", "8"));
        Integer id = nextId - 1;

        service.update(id, out("SALMON", "FRI 0034", "40.00", "10"));
        assertThat(balance("SALMON", "40.00")).isEqualByComparingTo("0");
    }

    @Test
    void editMobileOutbound_overStock_isRejected() {
        desk.add(row("SALMON", "FRI 0034", "40.00", "10", "0", null));
        service.create(out("SALMON", "FRI 0034", "40.00", "8"));
        Integer id = nextId - 1;

        assertThatThrownBy(() -> service.update(id, out("SALMON", "FRI 0034", "40.00", "11")))
                .hasMessageContaining("从 2 变成 -1");
    }

    @Test
    void reduceConsumedMobileInbound_isRejected() {
        Integer id = createIn("TUNA", "FI 0200", "30.00", "10");
        desk.add(row("TUNA", "FI 0200", "30.00", "0", "8", null));

        assertThatThrownBy(() -> service.update(id, in("TUNA", "FI 0200", "30.00", "5")))
                .hasMessageContaining("从 2 变成 -3");
    }

    // ---------------------------------------------------------------- helpers

    private Integer createIn(String name, String code, String price, String qty) {
        service.create(in(name, code, price, qty));
        return nextId - 1;
    }

    private static MobileStockRequest out(String name, String code, String price, String qty) {
        return new MobileStockRequest("j1", LocalDate.of(2026, 12, 11), LocalTime.of(10, 0), name, code, "Pack", null,
                BigDecimal.ZERO, new BigDecimal(qty), "tester", price == null ? null : new BigDecimal(price), null, null);
    }

    private static MobileStockRequest in(String name, String code, String price, String qty) {
        return new MobileStockRequest("j1", LocalDate.of(2026, 12, 11), LocalTime.of(10, 0), name, code, "Pack", null,
                new BigDecimal(qty), BigDecimal.ZERO, "tester", new BigDecimal(price), null, null);
    }

    private static Map<String, Object> row(String name, String code, String price, String in, String out, Integer ref) {
        return row(name, code, new BigDecimal(price), new BigDecimal(in), new BigDecimal(out), ref);
    }

    private static Map<String, Object> row(String name, String code, BigDecimal price, BigDecimal in, BigDecimal out, Integer ref) {
        Map<String, Object> r = new HashMap<>();
        r.put("product_name", name);
        r.put("code_number", code);
        r.put("price", price);
        r.put("in_quantity", in == null ? BigDecimal.ZERO : in);
        r.put("out_quantity", out == null ? BigDecimal.ZERO : out);
        r.put("mobile_ref_id", ref);
        return r;
    }

    private BigDecimal balance(String name, String price) {
        return desk.stream()
                .filter(d -> d.get("product_name").equals(name)
                        && price2((BigDecimal) d.get("price")).compareTo(new BigDecimal(price)) == 0)
                .map(d -> ((BigDecimal) d.get("in_quantity")).subtract((BigDecimal) d.get("out_quantity")))
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private static BigDecimal price2(BigDecimal p) {
        return (p == null ? BigDecimal.ZERO : p).setScale(2, RoundingMode.HALF_UP);
    }
}
