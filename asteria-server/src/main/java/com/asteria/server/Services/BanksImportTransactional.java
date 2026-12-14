package com.asteria.server.Services;

import com.asteria.common.Tool.RawQuestion;
import com.asteria.common.exception.BusinessException;
import com.asteria.pojo.entity.Bank;
import com.asteria.pojo.entity.BankImport;
import com.asteria.pojo.entity.Chapter;
import com.asteria.pojo.entity.DTO.ImportTargetDTO;
import com.asteria.pojo.entity.Question;
import com.asteria.pojo.enums.AiStatus;
import com.asteria.pojo.enums.AnswerSource;
import com.asteria.pojo.enums.ImportStatus;
import com.asteria.pojo.enums.QuestionType;
import com.asteria.server.mapper.BankMapper;
import com.asteria.server.mapper.BanksImportMapper;
import com.asteria.server.mapper.ChapterMapper;
import com.asteria.server.mapper.QuestionMapper;
import com.asteria.server.parser.AnswerNormalizer;
import com.asteria.server.parser.QuestionClassifier;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 导入的「入库」环节：题库 + 章节 + 题目 + 任务状态，全部在**一个事务**里。
 *
 * <p>为什么要单独一个类：Spring 的 {@code @Transactional} 靠代理生效，
 * 同类内部调用（this.xxx）不走代理。把它放在独立 Bean 上、由后台线程**跨 Bean 调用**，
 * 事务才真的生效。
 *
 * <p>这里只做"写库"。解析、判型、归一化、读写文件、sleep 都在事务外面。
 *
 * <p><b>v1.0.7 新增「追加导入」</b>：{@code target != null} 时不再新建题库，
 * 而是把本次解析出的题目全部归入已有题库的指定章节（已有章节或自定义章节）。
 */
@Service
@Slf4j
public class BanksImportTransactional {

    /** error_message 列宽上限（varchar(500)） */
    private static final int MAX_ERROR_LENGTH = 500;

    /** 题目没有章节信息时，统一归到这一章 */
    private static final String DEFAULT_CHAPTER_NAME = "默认章节";

    @Autowired
    private BankMapper bankMapper;
    @Autowired
    private BanksImportMapper bankImportMapper;
    @Autowired
    private ChapterMapper chapterMapper;
    @Autowired
    private QuestionMapper questionMapper;
    @Autowired
    private QuestionClassifier questionClassifier;
    @Autowired
    private AnswerNormalizer answerNormalizer;
    @Autowired
    private ObjectMapper objectMapper;

    /** 一次导入的结果：题库 id、实际入库题数、跳过的题数 */
    public record Outcome(Long bankId, int totalCount, int skippedCount) {
    }

    /**
     * 一次导入的入库动作（事务方法）。
     *
     * <p>顺序：插题库（新建模式）→ 确定章节 → 逐题（判型/归一化/过滤/插入）→ 更新任务状态。
     * 任何一步抛异常 → 整个事务回滚，不会留下"半截题库"。
     *
     * @param aiParse 是否还要做 AI 解析：true 时任务状态停在 AI_PROCESSING，
     *                由后台的 AI 阶段跑完再收尾成 SUCCESS
     * @param target  追加导入目标；null = 新建题库（按文件章节分章）
     */
    @Transactional(rollbackFor = Exception.class)
    public Outcome saveImport(String taskId, String bankName, String originalFileName, String ext,
                              List<RawQuestion> rawQuestions, boolean aiParse,
                              ImportTargetDTO target) throws JsonProcessingException {

        // 1) 题库：新建模式才插；追加模式复用目标题库
        Long bankId;
        Long fixedChapterId = null;
        if (target != null) {
            bankId = target.bankId();
            // 目标题库可能在上传与后台入库之间被删掉，这里再确认一次（事务内）
            if (bankMapper.selectById(bankId) == null) {
                throw new BusinessException(40401, "目标题库不存在：" + bankId);
            }
            fixedChapterId = resolveChapter(bankId, target);
            log.info("追加导入：taskId={}, 目标题库={}, 目标章节={}", taskId, bankId, fixedChapterId);
        } else {
            Bank bank = new Bank();
            bank.setName(bankName);
            bank.setFileName(originalFileName);
            bank.setFileType(ext);
            bankMapper.insert(bank);
            bankId = bank.getId();
        }

        // 2) 章节
        Map<String, Long> chapterIds = new LinkedHashMap<>();
        if (fixedChapterId == null) {
            // 新建题库：按题目里带的章节名分组建。
            // 没带章节名的题（原文没有章节标题，或题目出现在所有章节标题之前）统一归到「默认章节」。
            // 用 LinkedHashMap：章节按"首次出现的顺序"排，正好就是 sort 的顺序。
            for (RawQuestion rawQuestion : rawQuestions) {
                String name = chapterNameOf(rawQuestion);
                chapterIds.computeIfAbsent(name, n -> {
                    Chapter c = new Chapter();
                    c.setBankId(bankId);
                    c.setName(n);
                    c.setSort(chapterIds.size() + 1);
                    chapterMapper.insert(c);
                    return c.getId();
                });
            }
            log.info("章节划分：taskId={}, 共 {} 章，{}", taskId, chapterIds.size(), chapterIds.keySet());
        } else {
            log.info("章节划分：taskId={}, 全部题目归入指定章节 id={}", taskId, fixedChapterId);
        }

        // 3) 逐题：查题干 → 判型 → 归一化 → 过滤 → 插入
        int no = 0;
        int inserted = 0;
        int skipped = 0;
        int skippedNoStem = 0;      // 没有题干被跳过的题数
        int skippedNoType = 0;      // 判不出题型被跳过的题数
        List<Integer> skippedNos = new ArrayList<>();

        for (RawQuestion rawQuestion : rawQuestions) {
            no++;

            // 3.1 【必须放在判型之前】没有题干 → 跳过。
            //     为什么不能让数据库兜：stem 列是 TEXT NOT NULL 且**没有默认值**，
            //     而 MyBatis-Plus 默认字段策略是 NOT_NULL —— 字段为 null 时它会把该列
            //     从 INSERT 的列清单里整个剔掉，于是 MySQL 严格模式直接报
            //     1364「Field 'stem' doesn't have a default value」。
            //     导入是同一个事务，一条脏数据就能把整批题目全部回滚，
            //     前端只看到一个 SQL 报错。所以空题干必须在这里拦掉。
            String stem = rawQuestion.getRawStem();
            if (stem == null || stem.isBlank()) {
                skipped++;
                skippedNoStem++;
                skippedNos.add(no);
                continue;
            }

            // 3.2 判不出题型 → 跳过（不入库）
            QuestionType type = questionClassifier.classify(rawQuestion);
            if (type == null) {
                skipped++;
                skippedNoType++;
                skippedNos.add(no);
                continue;
            }

            // 3.3 【改】答案取不到不再跳过：answer 列是 NOT NULL，用空串占位，
            //     缺答案的题照样入库，交给后台的 AI 阶段补答案（未开启 AI 时就一直是空串）
            String answer = answerNormalizer.normalize(rawQuestion, type);
            if (answer == null) {
                answer = "";
            }

            // 3.4 组装并插入（注意：每题都 new 一个新对象，绝不复用同一个）
            Question question = new Question();
            question.setBankId(bankId);
            question.setChapterId(fixedChapterId != null
                    ? fixedChapterId
                    : chapterIds.get(chapterNameOf(rawQuestion)));
            question.setType(type.name());
            question.setStem(stem.trim());
            question.setOptions(objectMapper.writeValueAsString(rawQuestion.getRawOptions()));
            question.setAnswer(answer);
            // AI 状态与答案来源显式写死，不依赖数据库默认值：
            //   刚入库的题一定「还没解析」，答案一定「来自文件」。
            //   写死的好处是断点续跑的逻辑不依赖 DDL 默认值 —— 换库、改默认值都不会影响它。
            question.setAiStatus(AiStatus.PENDING.name());
            question.setAiRetryCount(0);
            question.setAnswerSource(AnswerSource.FILE.name());
            questionMapper.insert(question);
            inserted++;
        }

        // 3.5 一道题都没入库 → 整体失败（抛异常让事务回滚，避免留下一个空题库）
        if (inserted == 0) {
            // 三种情况的成因完全不同，提示要分开给，用户才知道该改什么：
            //   no == 0        → 连题都没切出来，多半是缺【第 N 题】题号（没有题号整份文件都进不了切块）
            //   skippedNoStem  → 切出来了，但块里没有「题目：/题干：」，题干提不出来
            //   skippedNoType  → 题干有了，但判不出题型（缺题型标签、缺答案、也没有选项）
            throw new IllegalStateException(no == 0
                    ? "未识别到题目，请按标准格式整理：每道题以【第 N 题】开头，并写「题目：题干」（上传页可查看格式要求）"
                    : "解析出 " + no + " 题但全部无法入库（无题干 " + skippedNoStem
                    + " 题、题型无法识别 " + skippedNoType + " 题），请按标准格式整理后重新上传（上传页可查看格式要求）");
        }

        // 4) 任务收尾：必须放在所有题目插入【之后】，且和上面同一个事务。
        //    要 AI 解析就先别标 SUCCESS —— 否则前端轮询到 SUCCESS 就停止轮询、
        //    刷新题库了，而 AI 还一道题都没跑。最终状态由后面的 AI 阶段收尾。
        bankImportMapper.updateById(BankImport.builder()
                .taskId(taskId)
                .status(aiParse ? ImportStatus.AI_PROCESSING.name() : ImportStatus.SUCCESS.name())
                .progress(aiParse ? 0 : 100)
                .totalCount(inserted)
                .bankId(bankId)
                .build());

        if (skipped > 0) {
            log.warn("taskId={} 跳过 {} 题（无题干 {} 题 / 题型无法识别 {} 题）：第 {} 题",
                    taskId, skipped, skippedNoStem, skippedNoType, skippedNos);
        }
        log.info("入库完成：taskId={}, bankId={}, 入库{}题, 跳过{}题, aiParse={}, append={}",
                taskId, bankId, inserted, skipped, aiParse, target != null);

        return new Outcome(bankId, inserted, skipped);
    }

    /**
     * 追加导入时确定目标章节。
     *
     * <p>EXISTING：必须传 chapterId，且章节要属于目标题库（防跨库串数据）；
     * CUSTOM：按名称找，找不到才新建（sort 排到最后）—— 这样重复导入到同一章名不会产生重复章节。
     */
    private Long resolveChapter(Long bankId, ImportTargetDTO target) {
        String mode = target.chapterMode();
        if (ImportTargetDTO.MODE_EXISTING.equalsIgnoreCase(mode)) {
            Long chapterId = target.chapterId();
            if (chapterId == null) {
                throw new BusinessException(40004, "追加导入：请选择要导入的章节");
            }
            Chapter chapter = chapterMapper.selectById(chapterId);
            if (chapter == null || !bankId.equals(chapter.getBankId())) {
                throw new BusinessException(40004, "追加导入：所选章节不属于目标题库");
            }
            return chapterId;
        }

        if (ImportTargetDTO.MODE_CUSTOM.equalsIgnoreCase(mode)) {
            String name = target.chapterName();
            if (name == null || name.isBlank()) {
                throw new BusinessException(40004, "追加导入：请填写章节名称");
            }
            name = name.trim();
            Chapter existing = chapterMapper.selectOne(
                    Wrappers.<Chapter>lambdaQuery()
                            .eq(Chapter::getBankId, bankId)
                            .eq(Chapter::getName, name)
                            .last("LIMIT 1"));
            if (existing != null) {
                return existing.getId();
            }
            long count = chapterMapper.selectCount(
                    Wrappers.<Chapter>lambdaQuery().eq(Chapter::getBankId, bankId));
            Chapter chapter = new Chapter();
            chapter.setBankId(bankId);
            chapter.setName(name);
            chapter.setSort((int) count + 1);
            chapterMapper.insert(chapter);
            return chapter.getId();
        }

        throw new BusinessException(40004, "追加导入：请指定章节方式（EXISTING / CUSTOM）");
    }

    /**
     * 记录导入失败（**独立事务**）。
     *
     * <p>必须由调用方在 catch 里调用：如果把它写在入库事务里，事务回滚会把"失败记录"一起抹掉，
     * 任务就会永远卡在 PARSING。
     */
    @Transactional(rollbackFor = Exception.class)
    public void markFailed(String taskId, String reason) {
        bankImportMapper.updateById(BankImport.builder()
                .taskId(taskId)
                .status(ImportStatus.FAILED.name())
                .errorMessage(truncate(reason))
                .build());
    }

    /** 截断到列宽以内（error_message 是 varchar(500)，而异常信息可能上千字符） */
    private String truncate(String text) {
        if (text == null) {
            return null;
        }
        return text.length() > MAX_ERROR_LENGTH ? text.substring(0, MAX_ERROR_LENGTH) : text;
    }

    /**
     * 这道题该归到哪一章。
     *
     * <p>章节名首尾空白要裁掉：同一个章节名在多个分块里出现时，裁掉后才合并得起来
     * （否则「第一章」和「第一章 」会变成两章）。
     */
    private String chapterNameOf(RawQuestion rawQuestion) {
        String name = rawQuestion.getChapterName();
        return (name == null || name.isBlank()) ? DEFAULT_CHAPTER_NAME : name.trim();
    }
}
