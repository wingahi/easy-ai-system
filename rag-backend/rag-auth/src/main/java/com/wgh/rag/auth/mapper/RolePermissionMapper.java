package com.wgh.rag.auth.mapper;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;

/**
 * 角色-权限 关联 Mapper（操作 wgh_role_permission 关系表）
 */
@Mapper
public interface RolePermissionMapper {

    int insert(@Param("roleId") Long roleId, @Param("permissionId") Long permissionId);

    int deleteByRoleId(@Param("roleId") Long roleId);

    List<String> selectPermCodesByRoleId(@Param("roleId") Long roleId);

    List<String> selectPermCodesByUserId(@Param("userId") Long userId);

    /** 按角色编码集合查询权限（用于默认角色 viewer 及 token 角色回退场景） */
    List<String> selectPermCodesByRoleCodes(@Param("roleCodes") java.util.Collection<String> roleCodes);
}
