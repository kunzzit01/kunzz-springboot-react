package com.kunzz.inventory.service;

import com.kunzz.inventory.common.BusinessException;
import com.kunzz.inventory.mapper.PriceChangeLogMapper;
import com.kunzz.inventory.mapper.StockDataSystemMapper;
import com.kunzz.inventory.mapper.StockProductMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.math.BigDecimal;
import java.util.*;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * 货品种类：改编号 / 停用前的库存检查（2026-12-21，task 2026-12-21-stock-minor-fixes）。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class StockProductServiceCodeGuardTest {

    @Mock StockProductMapper stockProductMapper;
    @Mock StockDataSystemMapper stockDataSystemMapper;
    @Mock PriceChangeLogMapper priceChangeLogMapper;
    @Mock ProductRenameService productRenameService;

    StockProductService service;

    @BeforeEach
    void setUp() {
        service = new StockProductService(stockProductMapper, stockDataSystemMapper, priceChangeLogMapper, productRenameService);
        Map<String, Object> row = new HashMap<>();
        row.put("id", 7);
        row.put("product_code", "FI 0017");
        row.put("product_name", "CHICKEN BONELESS LEG");
        row.put("approver", "BOSS");
        when(stockProductMapper.findById(7)).thenReturn(row);
        when(stockProductMapper.nonZeroBatchesByCode(anyString(), anyString(), any())).thenReturn(List.of());
    }

    // ---------------------------------------------------------------- 改编号

    @Test
    void changeCode_whileOldCodeHasStock_isRejected() {
        when(stockProductMapper.nonZeroBatchesByCode("j1stockedit_data", "FI 0017", "CHICKEN BONELESS LEG"))
                .thenReturn(List.of(batch("Kilo", "18.50", "12")));

        assertThatThrownBy(() -> service.update(7, Map.of("product_code", "FI 0200"), "MJ", true))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("旧编号 FI 0017 下还有库存")
                .hasMessageContaining("J1 Kilo RM18.50 库存 12");
        verify(stockProductMapper, never()).updateRow(anyInt(), anyMap());
    }

    @Test
    void changeCode_checksAllFourSystems_byNameAndOldCode() {
        service.update(7, Map.of("product_code", "FI 0200"), "MJ", true);
        for (String t : List.of("stockinout_data", "j1stockedit_data", "j2stockedit_data", "j3stockedit_data")) {
            verify(stockProductMapper).nonZeroBatchesByCode(t, "FI 0017", "CHICKEN BONELESS LEG");
        }
        verify(stockProductMapper).updateRow(eq(7), anyMap()); // 都没库存 → 正常改
    }

    @Test
    void sameCode_orCaseOnlyChange_isNotChecked() {
        service.update(7, Map.of("product_code", " fi 0017 "), "MJ", true);
        service.update(7, Map.of("product_name", "CHICKEN BONELESS LEG"), "MJ", true);
        verify(stockProductMapper, never()).nonZeroBatchesByCode(anyString(), anyString(), any());
    }

    // ---------------------------------------------------------------- 停用

    @Test
    void deactivate_withOffsettingBatches_isRejected() {
        // 以前按编号合计：+5 和 -5 合计 0 → 放行停用；现在逐批次
        when(stockProductMapper.nonZeroBatchesByCode("j1stockedit_data", "FI 0017", null))
                .thenReturn(List.of(batch("Box", "108.00", "5"), batch("Packet", "108.00", "-5")));

        Map<String, Object> body = new HashMap<>();
        body.put("active", 0);
        body.put("system", "j1");
        assertThatThrownBy(() -> service.update(7, body, "MJ", true))
                .hasMessageContaining("在 J1 还有库存")
                .hasMessageContaining("Packet RM108.00 库存 -5");
    }

    @Test
    void deactivate_withoutStock_isAllowed() {
        Map<String, Object> body = new HashMap<>();
        body.put("active", 0);
        body.put("system", "j1");
        service.update(7, body, "MJ", true);
        verify(stockProductMapper).nonZeroBatchesByCode("j1stockedit_data", "FI 0017", null);
    }

    private static Map<String, Object> batch(String spec, String price, String stock) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("product_name", "CHICKEN BONELESS LEG");
        m.put("specification", spec);
        m.put("price", new BigDecimal(price));
        m.put("stock", new BigDecimal(stock));
        return m;
    }
}
