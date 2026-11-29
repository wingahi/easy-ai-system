package com.wgh.rag.auth.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.wgh.rag.auth.entity.WghPermission;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.Collection;
import java.util.List;

/**
 * 权限 Mapper
 */
@Mapper
public interface PermissionMapper extends BaseMapper<WghPermission> {

    /** 全量权限项（按模块、权限码排序），仅取管理端需要的列 */
    List<WghPermission> selectAllOrdered();

    /** 按权限码批量解析权限项（用于校验"权限码必须来自已知集合"） */
    List<WghPermission> selectByCodes(@Param("codes") Collection<String> codes);
}
