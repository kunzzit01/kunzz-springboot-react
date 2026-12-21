package com.kunzz.inventory.service;

import com.kunzz.inventory.common.BusinessException;
import com.kunzz.inventory.entity.DishwareTransferRecord;
import com.kunzz.inventory.mapper.DishwareBreakMapper;
import com.kunzz.inventory.mapper.DishwareStockMapper;
import com.kunzz.inventory.mapper.DishwareTransferMapper;
import com.kunzz.inventory.repository.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.util.*;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** 碗碟转卖删除：成对的 out / in 一起删（2026-12-21，task 2026-12-21-stock-minor-fixes） */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class DishwareServiceTransferTest {

    @Mock DishwareInfoRepository infoRepo;
    @Mock DishwareStockRepository stockRepo;
    @Mock DishwareSetRepository setRepo;
    @Mock DishwareSetItemRepository setItemRepo;
    @Mock DishwareBreakRecordRepository breakRepo;
    @Mock DishwareBreakMapper dishwareBreakMapper;
    @Mock DishwareSetBreakRecordRepository setBreakRepo;
    @Mock DishwareTransferRecordRepository transferRepo;
    @Mock DishwareTransferMapper dishwareTransferMapper;
    @Mock DishwareSetStockRepository setStockRepo;
    @Mock DishwareLocationRepository locationRepo;
    @Mock DishwareStockMapper dishwareStockMapper;

    DishwareService service;
    final Map<Integer, DishwareTransferRecord> db = new HashMap<>();

    @BeforeEach
    void setUp() {
        service = new DishwareService(infoRepo, stockRepo, setRepo, setItemRepo, breakRepo, dishwareBreakMapper,
                setBreakRepo, transferRepo, dishwareTransferMapper, setStockRepo, locationRepo, dishwareStockMapper);
        when(transferRepo.findById(anyInt())).thenAnswer(inv -> Optional.ofNullable(db.get((Integer) inv.getArgument(0))));
        when(transferRepo.findByRelatedRecordId(anyInt())).thenAnswer(inv -> db.values().stream()
                .filter(r -> inv.getArgument(0).equals(r.getRelatedRecordId())).findFirst().orElse(null));
        doAnswer(inv -> { db.remove(((DishwareTransferRecord) inv.getArgument(0)).getId()); return null; })
                .when(transferRepo).delete(any(DishwareTransferRecord.class));

        rec(1, "out", null);
        rec(2, "in", 1);   // 自动生成的配对进货
        rec(3, "out", null); // 另一笔，不能被误删
        rec(4, "in", 3);
    }

    @Test
    void deleteOut_alsoDeletesPairedIn() {
        service.deleteTransfer(1);
        assertThat(db.keySet()).containsExactlyInAnyOrder(3, 4);
    }

    @Test
    void deleteIn_alsoDeletesPairedOut() {
        service.deleteTransfer(4);
        assertThat(db.keySet()).containsExactlyInAnyOrder(1, 2);
    }

    @Test
    void deleteUnpairedRecord_deletesOnlyItself() {
        rec(9, "out", null);
        service.deleteTransfer(9);
        assertThat(db.keySet()).containsExactlyInAnyOrder(1, 2, 3, 4);
    }

    @Test
    void deleteMissing_is404() {
        assertThatThrownBy(() -> service.deleteTransfer(99)).isInstanceOf(BusinessException.class)
                .hasMessageContaining("记录不存在");
    }

    private void rec(int id, String type, Integer related) {
        DishwareTransferRecord r = new DishwareTransferRecord();
        r.setId(id);
        r.setRecordType(type);
        r.setRelatedRecordId(related);
        db.put(id, r);
    }
}
