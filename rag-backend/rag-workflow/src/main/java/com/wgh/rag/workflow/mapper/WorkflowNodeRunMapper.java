package com.wgh.rag.workflow.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.wgh.rag.workflow.entity.WorkflowNodeRun;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface WorkflowNodeRunMapper extends BaseMapper<WorkflowNodeRun> {

    /**
     * HITL 确认的原子闸门：仅待确认的节点可迁移为 SUCCESS。
     *
     * @return 1 表示本次成功确认；0 表示已被其它请求确认
     */
    int claimHitlPending(@Param("id") Long id, @Param("outputJson") String outputJson);
}
