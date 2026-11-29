package com.wgh.rag.auth.mapper;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;

/**
 * 用户-角色 关联 Mapper（操作 wgh_user_role 关系表）
 */
@Mapper
public interface UserRoleMapper {

    int insert(@Param("userId") Long userId, @Param("roleId") Long roleId);

    int deleteByUserId(@Param("userId") Long userId);

    List<String> selectRoleCodesByUserId(@Param("userId") Long userId);

    /** 统计仍绑定该角色的未删除用户数（删除角色前的占用检查） */
    long countUsersByRoleId(@Param("roleId") Long roleId);
}
