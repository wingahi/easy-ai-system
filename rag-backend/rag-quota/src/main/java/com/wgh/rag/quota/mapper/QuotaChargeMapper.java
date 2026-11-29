package com.wgh.rag.quota.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.wgh.rag.quota.entity.QuotaChargeEntity;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 配额扣费流水 Mapper。
 *
 * <p>退款状态迁移全部使用条件 UPDATE：影响行数为 0 即视为「已被其它事务处理/不可退」，
 * 由数据库唯一键（{@code charge_id}）与状态条件共同保证幂等，不依赖进程内存。</p>
 */
@Mapper
public interface QuotaChargeMapper extends BaseMapper<QuotaChargeEntity> {

    QuotaChargeEntity selectByChargeId(@Param("chargeId") String chargeId);

    /**
     * 按任务标识取最近一条流水（HITL 续跑按「运行」维度复用一个轮次）。
     */
    QuotaChargeEntity selectLatestByTaskId(@Param("taskId") String taskId);

    /**
     * 取某个会话在指定时刻之前最近的一条流水（用于识别「本轮对话是否已结算」）。
     */
    QuotaChargeEntity selectLatestBySessionBefore(@Param("sessionId") Long sessionId,
                                                  @Param("before") LocalDateTime before);

    /**
     * 执行已开始且已产出，扣费生效：仅允许从 CHARGED 迁移。
     *
     * <p>同一条 UPDATE 同时写入 {@code output_at}（首次产出时间），使「已产出」在崩溃后仍可见；
     * 补偿作业只扫描 {@code output_at IS NULL} 的流水，已产出的一律不自动退款。</p>
     *
     * @return 1 表示迁移成功；0 表示已结算/已退款/不存在
     */
    int markSettled(@Param("chargeId") String chargeId);

    /**
     * 流水置已退：仅允许从 CHARGED / REFUND_FAILED 迁移。
     * <p>必须与计数条件减一在同一个事务内执行。</p>
     *
     * @return 1 表示本次完成退款迁移；0 表示已退/已结算/不存在
     */
    int markRefunded(@Param("chargeId") String chargeId);

    /**
     * 人工退款：允许从 CHARGED / REFUND_FAILED / DEAD 迁移（DEAD 只允许人工触发，自动作业不扫描）。
     *
     * @return 1 表示本次完成退款迁移；0 表示已退/已结算/不存在
     */
    int markRefundedManually(@Param("chargeId") String chargeId);

    /**
     * 人工核销：确认该笔扣费有效，置 SETTLED 并结束补偿流程（不改变计数）。
     *
     * @return 1 表示核销成功；0 表示已结算/已退款/不存在
     */
    int markWrittenOff(@Param("chargeId") String chargeId, @Param("note") String note);

    /**
     * 退款失败：置 REFUND_FAILED 并累计重试次数。
     */
    int markRefundFailed(@Param("chargeId") String chargeId,
                         @Param("nextRetryAt") LocalDateTime nextRetryAt,
                         @Param("lastError") String lastError);

    /**
     * 补偿次数耗尽：置 DEAD 等人工处理。
     */
    int markDead(@Param("chargeId") String chargeId, @Param("lastError") String lastError);

    /**
     * 回填会话关联（会话在扣费之后创建）。
     */
    int attachSession(@Param("chargeId") String chargeId, @Param("sessionId") Long sessionId);

    /**
     * 管理端分页查询退款异常流水（退款失败 / 人工处理）。
     * <p>只读查询，不参与退款状态机；status 为空时返回两类异常。</p>
     */
    List<QuotaChargeEntity> selectRefundIssues(@Param("status") String status,
                                               @Param("username") String username,
                                               @Param("offset") int offset,
                                               @Param("limit") int limit);

    /** 管理端退款异常流水总数。 */
    long countRefundIssues(@Param("status") String status,
                           @Param("username") String username);

    /**
     * 扫描待补偿流水：
     * <ul>
     *   <li>已扣未决：{@code CHARGED} 且超过保护期；</li>
     *   <li>退款失败：{@code REFUND_FAILED} 且已到退避时间。</li>
     * </ul>
     */
    List<QuotaChargeEntity> selectDueRefunds(@Param("protectionCutoff") LocalDateTime protectionCutoff,
                                             @Param("now") LocalDateTime now,
                                             @Param("limit") int limit);
}
