package com.wgh.rag.kb.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;

/**
 * 标签关系 Mapper（wgh_kb_tag_rel / wgh_file_tag_rel）。
 *
 * <p>关系表读写保持与迁移前一致的语义：不走 MyBatis 租户插件改写，租户归属由上游
 * 知识库/文件（本身已按租户隔离）校验后确定。</p>
 */
@Mapper
@InterceptorIgnore(tenantLine = "true")
public interface TagRelationMapper {

    int deleteKbTagRelByTagId(@Param("tagId") Long tagId);

    int deleteFileTagRelByTagId(@Param("tagId") Long tagId);

    int deleteKbTagRelByKbId(@Param("kbId") Long kbId);

    int deleteFileTagRelByFileId(@Param("fileId") Long fileId);

    int insertKbTagRels(@Param("kbId") Long kbId, @Param("tagIds") List<Long> tagIds);

    int insertFileTagRels(@Param("fileId") Long fileId, @Param("tagIds") List<Long> tagIds);

    List<Long> selectTagIdsByKbId(@Param("kbId") Long kbId);

    List<Long> selectTagIdsByFileId(@Param("fileId") Long fileId);

    List<Long> selectKbIdsByTagId(@Param("tagId") Long tagId);
}
