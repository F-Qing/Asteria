package com.asteria.server.Services.impl;

import com.asteria.common.exception.BusinessException;
import com.asteria.pojo.entity.AiParseTask;
import com.asteria.pojo.entity.Bank;
import com.asteria.pojo.entity.Question;
import com.asteria.pojo.entity.VO.BankAiParseVO;
import com.asteria.pojo.enums.AiStatus;
import com.asteria.pojo.enums.AnswerSource;
import com.asteria.server.Services.BankAiParseService;
import com.asteria.server.ai.AiErrors;
import com.asteria.server.ai.AiRequestConfig;
import com.asteria.server.ai.QuestionAiEnricher;
import com.asteria.server.mapper.AiParseTaskMapper;
import com.asteria.server.mapper.BankMapper;
import com.asteria.server.mapper.QuestionMapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 题库内 AI 补解析的实现。
 *
 * <p>设计取舍（和导入时的 AI 阶段保持一致）：
 * <ul>
 *   <li><b>并发</b>：虚拟线程 + 信号量（{@value #CONCURRENCY}）。模型调用几乎全在等网络，
 *       虚拟线程等待时不占 OS 线程；信号量限的是"同时在飞的上游请求数"，同时避免把
 *       数据库连接池（Hikari 默认 10）打满；</li>
 *   <li><b>可续跑</b>：只捞 ai_status != DONE 的题。失败题下次再点会重新处理，
 *       已成功的题永远不会被重复调用（省钱）；</li>
 *   <li><b>崩溃可解释</b>：任务行一直更新 updated_at（心跳）。如果服务中途重启，
 *       前端查到的 RUNNING 任务会因超过 {@value #STALE_MINUTES} 分钟没更新而被判成 FAILED，
 *       用户知道"中断了、再点一次"即可。</li>
 * </ul>
 */
@Service
@Slf4j
public class BankAiParseServiceImpl implements BankAiParseService {

    /** 同时在飞的上游模型请求数：6~8 与导入阶段同一个量级，给数据库连接池留余量 */
    private static final int CONCURRENCY = 8;

    private static final String ST_IDLE = "IDLE";
    private static final String ST_RUNNING = "RUNNING";
    private static final String ST_SUCCESS = "SUCCESS";
    private static final String ST_FAILED = "FAILED";

    /** RUNNING 但超过这么久没更新 → 视为服务重启导致的中断 */
    private static final int STALE_MINUTES = 5;

    /** error_message 列宽上限 */
    private static final int MAX_ERROR_LENGTH = 500;

    @Autowired
    private BankMapper bankMapper;
    @Autowired
    private QuestionMapper questionMapper;
    @Autowired
    private AiParseTaskMapper aiParseTaskMapper;
    @Autowired
    private QuestionAiEnricher questionAiEnricher;

    @Override
    public BankAiParseVO start(Long bankId, AiRequestConfig aiConfig) {
        Bank bank = bankMapper.selectById(bankId);
        if (bank == null) {
            throw new BusinessException(40401, "题库不存在：" + bankId);
        }

        // 只捞"还没解析成功"的题：PENDING（没碰过）+ FAILED（上次失败，重试）
        List<Question> questions = questionMapper.selectList(
                Wrappers.<Question>lambdaQuery()
                        .eq(Question::getBankId, bankId)
                        .ne(Question::getAiStatus, AiStatus.DONE.name()));

        if (questions.isEmpty()) {
            log.info("题库内 AI 解析：没有需要处理的题，直接返回。bankId={}", bankId);
            return status(bankId);
        }

        AiParseTask task = new AiParseTask();
        task.setId(UUID.randomUUID().toString());
        task.setBankId(bankId);
        task.setStatus(ST_RUNNING);
        task.setTotalCount(questions.size());
        task.setDoneCount(0);
        task.setFailedCount(0);
        aiParseTaskMapper.insert(task);

        log.info("题库内 AI 解析开始：taskId={}, bankId={}, 待处理{}题, 并发度{}",
                task.getId(), bankId, questions.size(), CONCURRENCY);

        Thread worker = new Thread(() -> runTask(task.getId(), bankId, questions, aiConfig),
                "ai-parse-" + bankId);
        worker.setDaemon(true);
        worker.start();

        return toVO(task, bankId);
    }

    @Override
    public BankAiParseVO status(Long bankId) {
        if (bankMapper.selectById(bankId) == null) {
            throw new BusinessException(40401, "题库不存在：" + bankId);
        }
        AiParseTask task = aiParseTaskMapper.selectOne(
                Wrappers.<AiParseTask>lambdaQuery()
                        .eq(AiParseTask::getBankId, bankId)
                        .orderByDesc(AiParseTask::getCreatedAt)
                        .last("LIMIT 1"));

        if (task == null) {
            return BankAiParseVO.builder()
                    .status(ST_IDLE)
                    .totalCount(0)
                    .doneCount(0)
                    .failedCount(0)
                    .aiDoneCount(countByStatus(bankId, AiStatus.DONE))
                    .aiPendingCount(countByStatus(bankId, AiStatus.PENDING))
                    .aiFailedCount(countByStatus(bankId, AiStatus.FAILED))
                    .build();
        }

        // 卡死自愈：服务重启会让后台线程消失，任务行永远停在 RUNNING。
        // 用 updated_at 心跳判断：超过 STALE_MINUTES 没更新就判为中断。
        if (ST_RUNNING.equals(task.getStatus())
                && task.getUpdatedAt() != null
                && task.getUpdatedAt().isBefore(LocalDateTime.now().minusMinutes(STALE_MINUTES))) {
            log.warn("AI 解析任务疑似中断：taskId={}, bankId={}, 最后更新={}",
                    task.getId(), bankId, task.getUpdatedAt());
            if (task.getDoneCount() != null && task.getTotalCount() != null && task.getDoneCount() > 0) {
                markTask(task.getId(), ST_FAILED,
                        "解析中断：已完成 " + task.getDoneCount() + " 道，还有 "
                                + Math.max(0, task.getTotalCount() - task.getDoneCount())
                                + " 道未处理。可重新点击「AI 解析」继续（已完成的题不会重复处理）。");
            } else {
                markTask(task.getId(), ST_FAILED, "解析中断（服务可能已重启）。可重新点击「AI 解析」继续。");
            }
            task.setStatus(ST_FAILED);
        }

        return toVO(task, bankId);
    }

    // ========== 后台任务 ==========

    private void runTask(String taskId, Long bankId, List<Question> questions, AiRequestConfig aiConfig) {
        int total = questions.size();
        AtomicInteger done = new AtomicInteger();
        AtomicInteger failed = new AtomicInteger();

        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            Semaphore limiter = new Semaphore(CONCURRENCY);

            for (Question question : questions) {
                executor.submit(() -> {
                    try {
                        limiter.acquire();
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        log.warn("AI 补解析被中断，放弃剩余任务：questionId={}", question.getId());
                        return;
                    }
                    try {
                        enrichOne(question, aiConfig);
                    } catch (Exception e) {
                        failed.incrementAndGet();
                        markEnrichFailed(question, aiConfig, e);
                    } finally {
                        limiter.release();
                        int finished = done.incrementAndGet();
                        persistProgress(taskId, finished, failed.get());
                    }
                });
            }
            // try-with-resources 的 close() 会等所有虚拟线程结束
        } catch (Exception e) {
            log.error("AI 补解析批处理异常：taskId={}", taskId, e);
        }

        int doneCount = done.get();
        int failedCount = failed.get();
        if (failedCount >= total) {
            markTask(taskId, ST_FAILED,
                    "全部 " + total + " 道题解析失败，请检查 AI 配置是否正确（Key / 余额 / 网络）");
        } else {
            markTask(taskId, ST_SUCCESS, null);
        }
        log.info("题库内 AI 解析结束：taskId={}, bankId={}, 成功{}题, 失败{}题",
                taskId, bankId, doneCount - failedCount, failedCount);
    }

    /** 处理一道题：调模型 → 写回解析（缺答案时连答案一起写）。和导入阶段同一套写回规则 */
    private void enrichOne(Question question, AiRequestConfig aiConfig) {
        QuestionAiEnricher.EnrichResult result = questionAiEnricher.enrich(question, aiConfig);

        Question patch = new Question();
        patch.setId(question.getId());
        patch.setAnalysis(result.analysis());
        patch.setAiStatus(AiStatus.DONE.name());
        patch.setAiError(null);                     // 之前失败过的，这次成功了要把错误清掉
        patch.setAiEnrichedAt(LocalDateTime.now());
        if (result.answerFromAi()) {
            // 只有"原本缺答案、这次由模型补出来"才动 answer，并标明来源是 AI
            patch.setAnswer(result.answer());
            patch.setAnswerSource(AnswerSource.AI.name());
        }
        questionMapper.updateById(patch);
    }

    /** 记录单题失败：只写状态相关列，不碰已有解析内容 */
    private void markEnrichFailed(Question question, AiRequestConfig aiConfig, Exception e) {
        String reason = AiErrors.mask(e, aiConfig);
        log.warn("AI 补解析失败：questionId={}, 原因={}", question.getId(), reason);
        try {
            Question patch = new Question();
            patch.setId(question.getId());
            patch.setAiStatus(AiStatus.FAILED.name());
            patch.setAiError(truncate(reason));
            patch.setAiRetryCount((question.getAiRetryCount() == null ? 0 : question.getAiRetryCount()) + 1);
            questionMapper.updateById(patch);
        } catch (Exception ex) {
            log.error("写入 AI 失败状态时又出错：questionId={}", question.getId(), ex);
        }
    }

    // ========== 任务行读写 ==========

    /** 每处理完一题刷新一次进度行（同时充当心跳，供 status() 判断任务是否卡死） */
    private void persistProgress(String taskId, int doneCount, int failedCount) {
        try {
            AiParseTask patch = new AiParseTask();
            patch.setId(taskId);
            patch.setDoneCount(doneCount);
            patch.setFailedCount(failedCount);
            aiParseTaskMapper.updateById(patch);
        } catch (Exception e) {
            // 进度写失败不能影响题目本身的解析
            log.warn("刷新 AI 解析进度失败：taskId={}", taskId, e);
        }
    }

    private void markTask(String taskId, String status, String errorMessage) {
        try {
            AiParseTask patch = new AiParseTask();
            patch.setId(taskId);
            patch.setStatus(status);
            if (errorMessage != null) {
                patch.setErrorMessage(truncate(errorMessage));
            }
            aiParseTaskMapper.updateById(patch);
        } catch (Exception e) {
            log.error("写入 AI 解析任务终态失败：taskId={}", taskId, e);
        }
    }

    private int countByStatus(Long bankId, AiStatus status) {
        Long count = questionMapper.selectCount(
                Wrappers.<Question>lambdaQuery()
                        .eq(Question::getBankId, bankId)
                        .eq(Question::getAiStatus, status.name()));
        return count == null ? 0 : count.intValue();
    }

    private BankAiParseVO toVO(AiParseTask task, Long bankId) {
        return BankAiParseVO.builder()
                .taskId(task.getId())
                .status(task.getStatus())
                .totalCount(nz(task.getTotalCount()))
                .doneCount(nz(task.getDoneCount()))
                .failedCount(nz(task.getFailedCount()))
                .errorMessage(task.getErrorMessage())
                .updatedAt(task.getUpdatedAt())
                .aiDoneCount(countByStatus(bankId, AiStatus.DONE))
                .aiPendingCount(countByStatus(bankId, AiStatus.PENDING))
                .aiFailedCount(countByStatus(bankId, AiStatus.FAILED))
                .build();
    }

    private static int nz(Integer v) {
        return v == null ? 0 : v;
    }

    private String truncate(String text) {
        if (text == null) {
            return null;
        }
        return text.length() > MAX_ERROR_LENGTH ? text.substring(0, MAX_ERROR_LENGTH) : text;
    }
}
