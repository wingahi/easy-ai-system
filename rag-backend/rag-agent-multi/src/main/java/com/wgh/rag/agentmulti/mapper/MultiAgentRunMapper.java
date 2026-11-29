package com.wgh.rag.agentmulti.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.wgh.rag.agentmulti.entity.MultiAgentRun;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface MultiAgentRunMapper extends BaseMapper<MultiAgentRun> {

    /**
     * HITL 确认的原子闸门：仅 PAUSED 运行可推进为 RUNNING。
     *
     * @return 1 表示本次成功推进；0 表示已被其它请求推进/非暂停态
     */
    int claimPausedForResume(@Param("runId") String runId);
}
