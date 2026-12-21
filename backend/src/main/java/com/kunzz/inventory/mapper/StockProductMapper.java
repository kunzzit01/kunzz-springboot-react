package com.kunzz.inventory.mapper;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;
import java.util.Map;

/**
 * 货品种类（stock_data 台账）Mapper：对齐线上 stockapi.php?action=list
 * 支持 system_assign（多值逗号分隔 LIKE 匹配）+ product_search 动态过滤
 */
@Mapper
public interface StockProductMapper {

    /** 按 id 查单行（改价日志取旧价用） */
    Map<String, Object> findById(@Param("id") Integer id);

    /** 列表（systemAssign 为 null/空 = 总览全部；keyword：exact=false 多字段模糊（名称/编号/规格/类型/供应商/冰箱分类），exact=true 货品名完全等于）
     *  systemAssign 非空时：冰箱分类/位次/单价 取自 stock_data_system 里**该系统**那一行（2026-09-18 起按系统各存一份）；
     *  为空（总览）时这三个字段返回空，总览改用 service 拼好的「4 套」文本 */
    List<Map<String, Object>> listRows(@Param("systemAssign") String systemAssign,
                                       @Param("keyword") String keyword,
                                       @Param("exact") boolean exact);

    /** 插入新记录（price/冰箱分类/位次 不在这里写：2026-09-18 起改由 StockDataSystemMapper 按系统写） */
    int insertRow(@Param("r") Map<String, Object> r);

    /** 刚插入行的自增 id（@Transactional 内与 insertRow 同一连接） */
    Integer lastInsertId();

    /** 更新记录（price/冰箱分类/位次 同上，不在这里写） */
    int updateRow(@Param("id") Integer id, @Param("r") Map<String, Object> r);

    /** 批准记录（设置 approver） */
    int approveRow(@Param("id") Integer id, @Param("approver") String approver);

    /** 按名字整批改名（维护页「重命名产品」用：流水改了名，台账必须跟着改，否则下次进货从下拉带出的还是旧名）
     *  updated_at 自赋值 = 保持原值不刷新时间戳 */
    int renameProductName(@Param("oldName") String oldName, @Param("newName") String newName);

    /** 某货品在某系统台账表里的净库存（停用前校验用；按货品编号匹配，table 只允许 stockinout_data / jXstockedit_data） */
    java.math.BigDecimal netStockByCode(@Param("table") String table, @Param("productCode") String productCode);

    /** 某编号下库存不为 0 的批次（货品+规格+显示价，最多 5 条）；productName 非空时只看这个货品名。
     *  table 只允许 stockinout_data / jXstockedit_data（2026-12-21，停用 / 改编号前校验用） */
    java.util.List<Map<String, Object>> nonZeroBatchesByCode(@Param("table") String table,
                                                             @Param("productCode") String productCode,
                                                             @Param("productName") String productName);

    /** 同编号下的货品名（排除某行；去重，最多 10 个）：货品种类新增/改编号时查「编号是否已被别的货品名占用」 */
    java.util.List<String> namesByCode(@Param("productCode") String productCode, @Param("excludeId") Integer excludeId);

    /** 删除记录 */
    int deleteRow(@Param("id") Integer id);
}
