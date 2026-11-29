package com.wgh.rag.chat.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.wgh.rag.chat.entity.ChatMessage;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;
import java.util.Map;

@Mapper
public interface ChatMessageMapper extends BaseMapper<ChatMessage> {

    /**
     * 成本统计：按天 + 模型聚合助手消息（token 与成本，cost 为 NULL 的按 0 计）
     */
    List<Map<String, Object>> costStatsByDayAndModel(@Param("from") String from, @Param("to") String to);

    /**
     * 窗口反馈计数（按 feedback 值统计助手消息）
     */
    long countFeedbackByWindow(@Param("windowId") Long windowId, @Param("feedback") int feedback);

    /**
     * 差评分页：助手消息 + 所属窗口 + 触发该回复的用户问题
     */
    List<Map<String, Object>> dislikePage(@Param("size") long size, @Param("offset") long offset);

    long dislikeCount();
}
