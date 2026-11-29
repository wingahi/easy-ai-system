package com.wgh.rag.scheduler.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.wgh.rag.scheduler.entity.TenantSchedulePolicy;
import org.apache.ibatis.annotations.Param;

import java.util.List;

/**
 * 租户调度策略 Mapper。
 *
 * <p>写入使用 {@code version} 乐观锁；影响行数为 0 表示已被并发修改，由管理端提示刷新。
 */
public interface TenantSchedulePolicyMapper extends BaseMapper<TenantSchedulePolicy> {

    /** 全量策略（策略缓存刷新使用，按租户与车道排序便于稳定快照）。 */
    List<TenantSchedulePolicy> selectAllPolicies();

    /** 单租户全部车道策略。 */
    List<TenantSchedulePolicy> selectByTenant(@Param("tenantId") String tenantId);

    /** 乐观锁更新；返回 0 表示版本冲突。 */
    int updateWithVersion(@Param("policy") TenantSchedulePolicy policy,
                          @Param("expectedVersion") int expectedVersion);
}
