-- ============================================================
-- 题库内 AI 解析任务表：ai_parse_task
--
-- 用途：用户在题库详情页点「AI 解析」时，记录这一次补解析任务的过程与终态
--       （进度轮询、失败原因、崩溃后判断是否中断）。
-- 注意：哪些题解析过，仍以 question.ai_status 为准；本表不重复存题目明细。
--
-- 前置：必须先执行 bank_tables.sql（bank / question 已存在）
-- 用法：mysql -uroot -p finaltext < ai_parse_task.sql
-- ⚠️ 可重复执行（CREATE TABLE IF NOT EXISTS）
-- ============================================================

USE finaltext;

CREATE TABLE IF NOT EXISTS ai_parse_task (
  id            VARCHAR(36)  NOT NULL COMMENT '任务ID：应用生成UUID，一次点击一个任务',
  bank_id       BIGINT       NOT NULL COMMENT '所属题库ID',
  status        VARCHAR(20)  NOT NULL COMMENT 'RUNNING进行中 / SUCCESS已完成 / FAILED失败或中断',
  total_count   INT          NOT NULL DEFAULT 0 COMMENT '本次要处理的题目数（点击时快照）',
  done_count    INT          NOT NULL DEFAULT 0 COMMENT '已处理题数（成功+失败）',
  failed_count  INT          NOT NULL DEFAULT 0 COMMENT '处理失败的题数',
  error_message VARCHAR(500) DEFAULT NULL COMMENT '失败/中断原因（已脱敏，截断到列宽）',
  created_at    DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
  updated_at    DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '最近更新时间（同时充当心跳）',
  PRIMARY KEY (id),
  KEY idx_apt_bank_created (bank_id, created_at),
  CONSTRAINT fk_apt_bank FOREIGN KEY (bank_id) REFERENCES bank (id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='题库内AI解析任务';
