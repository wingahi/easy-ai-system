package com.wgh.rag.auth.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.wgh.rag.auth.entity.WghRole;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;

/**
 * 角色 Mapper
 * <p>
 * 角色管理相关方法使用显式列名，避免依赖不同环境可能缺失的基础审计列（create_by/update_by）。
 */
@Mapper
public interface RoleMapper extends BaseMapper<WghRole> {

    List<WghRole> selectAllActive();

    WghRole selectActiveByCode(@Param("roleCode") String roleCode);

    int insertRole(WghRole role);

    int updateRoleInfo(WghRole role);

    int deleteRoleById(@Param("id") Long id);
}
