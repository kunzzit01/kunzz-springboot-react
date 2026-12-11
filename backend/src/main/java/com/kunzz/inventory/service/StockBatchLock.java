package com.kunzz.inventory.service;

import com.kunzz.inventory.common.BusinessException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 进出货按货品加锁（2026-12-11，防两人同时出同一批货都通过库存校验）。
 *
 * 用法：在 @Transactional(isolation = READ_COMMITTED) 方法里、做库存校验之前调用 {@link #lock}。
 * 锁一直持有到事务提交/回滚之后才释放，所以后来的人拿到锁时，前一个人的出货已经提交、查得到。
 * 必须配 READ_COMMITTED：MariaDB 默认 REPEATABLE_READ 下，等锁前做过的查询会把快照定在旧数据上，
 * 拿到锁后仍看不到别人刚提交的出货。
 *
 * 只在单个后端进程内有效（线上只有一个 inventory-backend 服务）。若以后部署多个实例，要改成数据库锁。
 * 不用 SELECT … FOR UPDATE：stockinout_data 没有 product_name 索引，会锁住整张表。
 */
@Component
public class StockBatchLock {

    /** 固定 256 把锁，按货品名哈希分配（不同货品偶尔共用一把，只是多等一下，不影响正确性） */
    private static final int STRIPES = 256;
    private static final long WAIT_SECONDS = 15;

    private final ReentrantLock[] locks = new ReentrantLock[STRIPES];

    public StockBatchLock() {
        for (int i = 0; i < STRIPES; i++) locks[i] = new ReentrantLock();
    }

    /**
     * 锁住这些货品直到当前事务结束。可重复调用（同一事务里已持有的锁会重入，事务结束时一起释放）。
     * 多个货品按锁编号从小到大依次加锁，减少互相等待；仍等不到（约 15 秒）就提示稍后重试，不会卡死。
     */
    public void lock(String... productNames) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            throw new IllegalStateException("StockBatchLock.lock 必须在事务内调用");
        }
        SortedSet<Integer> stripes = new TreeSet<>();
        for (String name : productNames) {
            String key = normalize(name);
            if (!key.isEmpty()) stripes.add(Math.floorMod(key.hashCode(), STRIPES));
        }
        List<ReentrantLock> acquired = new ArrayList<>();
        try {
            for (int s : stripes) {
                ReentrantLock l = locks[s];
                if (!l.tryLock(WAIT_SECONDS, TimeUnit.SECONDS)) {
                    throw new BusinessException("同一货品正在被其他人出入库，请稍后再试");
                }
                acquired.add(l);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            acquired.forEach(ReentrantLock::unlock);
            throw new BusinessException("操作被中断，请重试");
        } catch (RuntimeException e) {
            acquired.forEach(ReentrantLock::unlock);
            throw e;
        }
        if (acquired.isEmpty()) return;
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCompletion(int status) {
                // 倒序释放；每把锁按加锁次数释放（ReentrantLock 可重入，同一事务多次 lock 会多次计数）
                for (int i = acquired.size() - 1; i >= 0; i--) acquired.get(i).unlock();
            }
        });
    }

    /** 与库存校验 SQL 同口径：兼容 &amp;、去首尾空格、忽略大小写 */
    static String normalize(String name) {
        return name == null ? "" : name.replace("&amp;", "&").trim().toLowerCase(Locale.ROOT);
    }
}
