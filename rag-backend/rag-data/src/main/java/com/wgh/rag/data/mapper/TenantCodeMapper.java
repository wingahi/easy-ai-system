package com.wgh.rag.data.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import org.apache.ibatis.annotations.Mapper;

import java.util.List;

/**
 * 平台级租户编码查询 Mapper（wgh_tenant 为平台表，无租户 RLS）。
 *
 * <p>显式跳过租户插件改写：维护作业/启动自检运行在无租户上下文或跨租户线程中，
 * 需要枚举全部租户，不能被当前线程的 {@code app.tenant_id} 收窄。</p>
 */
@Mapper
@InterceptorIgnore(tenantLine = "true")
public interface TenantCodeMapper {

    /** 未逻辑删除的全部租户编码（含停用），用于对账与存储清理。 */
    List<String> selectAllCodes();

    /** 启用中的租户编码，用于业务数据扫描。 */
    List<String> selectActiveCodes();
}
