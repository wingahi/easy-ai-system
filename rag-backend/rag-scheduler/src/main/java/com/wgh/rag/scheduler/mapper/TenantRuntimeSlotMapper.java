package com.wgh.rag.scheduler.mapper;

import org.apache.ibatis.annotations.Param;

import java.util.List;
import java.util.Map;

/**
 * 租户集群运行槽 Mapper（wgh_tenant_runtime_slot）。
 *
 * <p>槽位只用于多副本下的租户并发约束与漂移观测：执行前原子占用、结束后释放，
 * 周期性用作业表实际在跑数校正，进程异常退出造成的泄漏最多保留一个对账周期。
 */
public interface TenantRuntimeSlotMapper {

    /**
     * 原子占槽：未达上限则 +1。
     *
     * @return 1 表示占槽成功；0 表示已达上限
     */
    int tryAcquire(@Param("tenantId") String tenantId,
                   @Param("lane") String lane,
                   @Param("limit") int limit);

    /** 释放槽位；重复释放不会产生负数。 */
    int release(@Param("tenantId") String tenantId, @Param("lane") String lane);

    /**
     * 槽位与作业表实际在跑数的偏差：所有 (tenant, lane) 键的绝对差之和。
     *
     * <p>键集合取「槽位表 ∪ 作业表」并集，避免槽位表缺行时漏算。
     */
    long currentDrift();

    /** 用作业表实际在跑数覆盖已有槽位行。 */
    int refreshFromJobs();

    /** 无在跑作业的槽位归零，保留行便于管理端观测。 */
    int zeroIdleSlots();

    /** 全部槽位（管理端租户视图使用）。 */
    List<Map<String, Object>> selectAllSlots();
}
