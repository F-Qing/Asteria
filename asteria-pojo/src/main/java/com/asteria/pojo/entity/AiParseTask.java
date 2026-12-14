package com.asteria.pojo.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 题库内 AI 解析任务，对应 finaltext.ai_parse_task 表。
 *
 * <p>为什么单独一张表（而不是复用 import_task）：
 * <ol>
 *   <li>语义不同：import_task 描述"一次文件导入"，本表描述"一次对已有题库的补解析"；</li>
 *   <li>生命周期不同：导入任务结束后前端就不再关心；补解析可能因为没配 Key 反复重试，需要保留最近一次状态；</li>
 *   <li>导入任务表里没有"已处理/失败题数"这两个列，硬塞进去会让两张表的含义都变模糊。</li>
 * </ol>
 *
 * <p>真正的"哪些题解析过"仍然以 question.ai_status 为准，本表只记录一次任务的过程与终态。
 */
@Data
@TableName("ai_parse_task")
public class AiParseTask {

    /** 任务 ID：应用生成 UUID（一次点击 = 一个任务） */
    @TableId(type = IdType.INPUT)
    private String id;

    /** 所属题库 id */
    private Long bankId;

    /** RUNNING 进行中 / SUCCESS 已完成 / FAILED 失败 */
    private String status;

    /** 本次要处理的题目数（点击时快照） */
    private Integer totalCount;

    /** 已处理题数（成功 + 失败） */
    private Integer doneCount;

    /** 处理失败的题数 */
    private Integer failedCount;

    /** 失败原因（已脱敏，截断到列宽） */
    private String errorMessage;

    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createdAt;

    @TableField(fill = FieldFill.INSERT_UPDATE)
    private LocalDateTime updatedAt;
}
