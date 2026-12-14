package com.asteria.pojo.entity.VO;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * 题库内 AI 解析状态（POST/GET /api/banks/{id}/ai-parse 的返回体）。
 *
 * <p>两类字段要分清：
 * <ul>
 *   <li><b>任务字段</b>（taskId/status/totalCount/doneCount/failedCount/errorMessage）：本次任务的进度快照；</li>
 *   <li><b>实时计数</b>（aiDoneCount/aiPendingCount/aiFailedCount）：直接从 question.ai_status 现算，
 *       是"题库现在到底还有多少题没解析"的唯一真相源 —— 任务可能已经结束，但这三个数一直是准的。</li>
 * </ul>
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class BankAiParseVO {

    /** 任务 id；没有任何任务时为 null */
    private String taskId;

    /** IDLE 没有任务 / RUNNING 进行中 / SUCCESS 完成 / FAILED 失败或中断 */
    private String status;

    /** 本次任务要处理的题数 */
    private Integer totalCount;

    /** 本次任务已处理题数（成功 + 失败） */
    private Integer doneCount;

    /** 本次任务失败题数 */
    private Integer failedCount;

    /** 失败原因（已脱敏） */
    private String errorMessage;

    /** 题库里已解析完成的题数（ai_status = DONE） */
    private Integer aiDoneCount;

    /** 还没解析的题数（ai_status = PENDING） */
    private Integer aiPendingCount;

    /** 解析失败的题数（ai_status = FAILED） */
    private Integer aiFailedCount;

    /** 任务最近更新时间（用于前端展示/判断是否卡死） */
    private LocalDateTime updatedAt;
}
