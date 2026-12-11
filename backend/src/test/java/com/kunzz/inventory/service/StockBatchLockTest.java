package com.kunzz.inventory.service;

import com.kunzz.inventory.common.BusinessException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.*;

/**
 * 同时出货的并发测试（2026-12-11）。
 * 每个线程模拟一次请求：开启事务同步 → 加锁 → 查库存 → 停顿（模拟 SQL 往返）→ 够就写入出货 → 提交（触发 afterCompletion 放锁）。
 */
class StockBatchLockTest {

    @AfterEach
    void cleanup() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    /** 模拟库存：中央有 10 个，两人同时各出 10 个 */
    static final class Ledger {
        final AtomicInteger stock = new AtomicInteger(10);
        final AtomicInteger accepted = new AtomicInteger();
        final AtomicInteger rejected = new AtomicInteger();
    }

    /** 一次出货请求，withLock=false 即修复前的写法 */
    private static Runnable shipOut(StockBatchLock lock, boolean withLock, Ledger ledger, int qty,
                                    CountDownLatch start) {
        return () -> {
            TransactionSynchronizationManager.initSynchronization();
            int status = TransactionSynchronization.STATUS_COMMITTED;
            try {
                start.await();
                if (withLock) lock.lock("SABA WHOLE");
                int available = ledger.stock.get();          // 库存校验（读）
                Thread.sleep(50);                            // 校验与写入之间的空档
                if (available >= qty) {
                    ledger.stock.addAndGet(-qty);            // 写入出货
                    ledger.accepted.incrementAndGet();
                } else {
                    ledger.rejected.incrementAndGet();
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                status = TransactionSynchronization.STATUS_ROLLED_BACK;
            } finally {
                completeTransaction(status);
            }
        };
    }

    /** 模拟 Spring 事务结束：依次回调 afterCompletion，再清掉同步 */
    private static void completeTransaction(int status) {
        List<TransactionSynchronization> syncs = TransactionSynchronizationManager.getSynchronizations();
        TransactionSynchronizationManager.clearSynchronization();
        for (TransactionSynchronization s : syncs) s.afterCompletion(status);
    }

    private static Ledger race(boolean withLock) throws Exception {
        StockBatchLock lock = new StockBatchLock();
        Ledger ledger = new Ledger();
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        Future<?> a = pool.submit(shipOut(lock, withLock, ledger, 10, start));
        Future<?> b = pool.submit(shipOut(lock, withLock, ledger, 10, start));
        start.countDown();
        a.get(10, TimeUnit.SECONDS);
        b.get(10, TimeUnit.SECONDS);
        pool.shutdown();
        return ledger;
    }

    @Test
    void withoutLock_bothPassCheck_stockGoesNegative() throws Exception {
        // 修复前：两人同时查到 10，都放行，库存变 -10（证明这个测试真的能复现问题）
        Ledger ledger = race(false);
        assertThat(ledger.accepted.get()).isEqualTo(2);
        assertThat(ledger.stock.get()).isEqualTo(-10);
    }

    @Test
    void withLock_secondWaitsAndIsRejected_stockNeverNegative() throws Exception {
        for (int round = 0; round < 20; round++) {
            Ledger ledger = race(true);
            assertThat(ledger.accepted.get()).as("round " + round).isEqualTo(1);
            assertThat(ledger.rejected.get()).as("round " + round).isEqualTo(1);
            assertThat(ledger.stock.get()).as("round " + round).isZero();
        }
    }

    @Test
    void lockIsHeldUntilTransactionCompletes_thenReleased() throws Exception {
        StockBatchLock lock = new StockBatchLock();
        TransactionSynchronizationManager.initSynchronization();
        lock.lock("SABA WHOLE");

        // 事务未结束：别的线程（不同写法的同一货品名）拿不到
        assertThat(tryLockInOtherThread(lock, "  saba whole ")).isFalse();

        completeTransaction(TransactionSynchronization.STATUS_COMMITTED);
        assertThat(tryLockInOtherThread(lock, "SABA WHOLE")).isTrue();
    }

    @Test
    void lockIsReleasedOnRollbackToo() throws Exception {
        StockBatchLock lock = new StockBatchLock();
        TransactionSynchronizationManager.initSynchronization();
        lock.lock("SABA WHOLE");
        completeTransaction(TransactionSynchronization.STATUS_ROLLED_BACK);
        assertThat(tryLockInOtherThread(lock, "SABA WHOLE")).isTrue();
    }

    @Test
    void sameTransactionCanLockTwice_andReleasesFully() throws Exception {
        StockBatchLock lock = new StockBatchLock();
        TransactionSynchronizationManager.initSynchronization();
        lock.lock("SABA WHOLE");
        lock.lock("SABA WHOLE", "KITCHEN TOWEL"); // 编辑时先锁新货品、再锁原货品 → 重入
        completeTransaction(TransactionSynchronization.STATUS_COMMITTED);
        assertThat(tryLockInOtherThread(lock, "SABA WHOLE")).isTrue();
        assertThat(tryLockInOtherThread(lock, "KITCHEN TOWEL")).isTrue();
    }

    @Test
    void differentProductsDoNotBlockEachOther() throws Exception {
        StockBatchLock lock = new StockBatchLock();
        // 找一个与 SABA WHOLE 不在同一把锁上的货品名
        String other = "KITCHEN TOWEL";
        int s1 = Math.floorMod(StockBatchLock.normalize("SABA WHOLE").hashCode(), 256);
        for (int i = 0; Math.floorMod(StockBatchLock.normalize(other).hashCode(), 256) == s1; i++) other = "ITEM " + i;

        TransactionSynchronizationManager.initSynchronization();
        lock.lock("SABA WHOLE");
        assertThat(tryLockInOtherThread(lock, other)).isTrue();
        completeTransaction(TransactionSynchronization.STATUS_COMMITTED);
    }

    @Test
    void calledOutsideTransaction_failsLoudly() {
        StockBatchLock lock = new StockBatchLock();
        assertThatThrownBy(() -> lock.lock("SABA WHOLE")).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void blankNamesAreIgnored() {
        StockBatchLock lock = new StockBatchLock();
        TransactionSynchronizationManager.initSynchronization();
        lock.lock(null, "  ");
        assertThat(TransactionSynchronizationManager.getSynchronizations()).isEmpty();
    }

    /** 在另一个线程的"事务"里尝试加锁；拿不到会在 15 秒内报错，这里用 1 秒超时判断是否被挡住 */
    private static boolean tryLockInOtherThread(StockBatchLock lock, String product) throws Exception {
        ExecutorService ex = Executors.newSingleThreadExecutor();
        Future<Boolean> f = ex.submit(() -> {
            TransactionSynchronizationManager.initSynchronization();
            try {
                lock.lock(product);
                return true;
            } catch (BusinessException e) {
                return false;
            } finally {
                completeTransaction(TransactionSynchronization.STATUS_COMMITTED);
            }
        });
        try {
            return f.get(1, TimeUnit.SECONDS);
        } catch (TimeoutException blocked) {
            return false;
        } finally {
            ex.shutdownNow(); // 打断仍在等锁的线程
        }
    }
}
