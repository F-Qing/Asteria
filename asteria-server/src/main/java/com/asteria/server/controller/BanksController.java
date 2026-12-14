package com.asteria.server.controller;

import com.asteria.common.exception.BusinessException;
import com.asteria.common.result.ApiResponse;
import com.asteria.pojo.entity.DTO.ImportTargetDTO;
import com.asteria.pojo.entity.VO.BankAiParseVO;
import com.asteria.pojo.entity.VO.BankDetailVO;
import com.asteria.pojo.entity.VO.BankResultVO;
import com.asteria.pojo.entity.VO.BanksVO;
import com.asteria.pojo.entity.VO.PageResultVO;
import com.asteria.server.Services.BankAiParseService;
import com.asteria.server.Services.BanksService;
import com.asteria.server.ai.AiHeaders;
import com.asteria.server.ai.AiRequestConfig;
import jakarta.servlet.http.HttpServletRequest;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;

@RestController
@Slf4j
@RequestMapping("/api/banks")
public class BanksController {

    @Autowired
    private BanksService banksService;

    @Autowired
    private BankAiParseService bankAiParseService;

    /** 题库分页查询：GET /api/banks?keyword=&page=1&pageSize=100 */
    @GetMapping
    public ApiResponse<PageResultVO<BanksVO>> pageQuery(
            @RequestParam(value = "keyword", required = false) String keyword,
            @RequestParam(value = "page", defaultValue = "1") Integer page,
            @RequestParam(value = "pageSize", defaultValue = "100") Integer pageSize) {
        return ApiResponse.ok(banksService.pageQuery(keyword, page, pageSize));
    }

    /** 查询题库详情：GET /api/banks/{id}（含章节列表） */
    @GetMapping("/{id}")
    public ApiResponse<BankDetailVO> getBankDetail(@PathVariable Long id) {
        BankDetailVO detail = banksService.getBankDetail(id);
        if (detail == null) {
            return ApiResponse.error(40401, "题库不存在：" + id);
        }
        return ApiResponse.ok(detail);
    }

    /**
     * multipart 接收：file 必传，bankName 可选（缺省由前端取文件名），
     * aiParse 可选（true = 入库后用 AI 逐题生成解析，缺答案的题顺带补答案）。
     *
     * <p><b>追加导入</b>（v1.0.7 新增）：传 targetBankId + chapterMode 时，
     * 不再新建题库，而是把文件里的题目全部导入到目标题库的指定章节：
     * <ul>
     *   <li>chapterMode=EXISTING + chapterId：导入到已有章节；</li>
     *   <li>chapterMode=CUSTOM + chapterName：导入到同名章节（不存在则新建）。</li>
     * </ul>
     */
    @PostMapping("/import")
    public ApiResponse<BanksVO> importBanks(
            @RequestParam("file") MultipartFile file,
            @RequestParam(value = "bankName", required = false) String bankName,
            @RequestParam(value = "aiParse", defaultValue = "false") boolean aiParse,
            @RequestParam(value = "targetBankId", required = false) Long targetBankId,
            @RequestParam(value = "chapterMode", required = false) String chapterMode,
            @RequestParam(value = "chapterId", required = false) Long chapterId,
            @RequestParam(value = "chapterName", required = false) String chapterName,
            HttpServletRequest request) throws IOException {

        // AI 配置从请求头取好再传给 Service（Service 不碰 HttpServletRequest，这是分层约定）。
        // 勾了 AI 解析却没配置 AI → 直接抛 40020，别让用户以为解析过了。
        AiRequestConfig aiConfig = aiParse ? AiHeaders.require(request) : null;

        // 追加导入：只做参数形态校验，题库/章节是否存在交给 Service 在事务里校验
        ImportTargetDTO target = null;
        if (targetBankId != null) {
            if (ImportTargetDTO.MODE_EXISTING.equalsIgnoreCase(chapterMode)) {
                if (chapterId == null) {
                    throw new BusinessException(40004, "追加导入：请选择要导入的章节");
                }
                target = new ImportTargetDTO(targetBankId, ImportTargetDTO.MODE_EXISTING, chapterId, null);
            } else if (ImportTargetDTO.MODE_CUSTOM.equalsIgnoreCase(chapterMode)) {
                if (chapterName == null || chapterName.isBlank()) {
                    throw new BusinessException(40004, "追加导入：请填写章节名称");
                }
                target = new ImportTargetDTO(targetBankId, ImportTargetDTO.MODE_CUSTOM, null, chapterName.trim());
            } else {
                throw new BusinessException(40004, "追加导入：请指定章节（chapterMode=EXISTING 或 CUSTOM）");
            }
        } else if (chapterMode != null && !chapterMode.isBlank()) {
            throw new BusinessException(40004, "追加导入：缺少目标题库 targetBankId");
        }

        log.info("收到上传：fileName={}, size={}B, bankName={}, aiParse={}, targetBankId={}, chapterMode={}",
                file.getOriginalFilename(), file.getSize(), bankName, aiParse, targetBankId, chapterMode);
        return ApiResponse.ok(banksService.importBanks(file, bankName, aiConfig, target));
    }

    /** 查询导入任务进度：GET /api/banks/import/{taskId} */
    @GetMapping("/import/{taskId}")
    public ApiResponse<BankResultVO> getImportTask(@PathVariable String taskId) {
        return ApiResponse.ok(banksService.Message(taskId));
    }

    /** 删除题库：DELETE /api/banks/{id}（章节、题目靠外键级联删除） */
    @DeleteMapping("/{id}")
    public ApiResponse<Void> deleteBank(@PathVariable Long id) {
        banksService.deleteBank(id);
        return ApiResponse.ok();
    }

    // ========== 题库内 AI 补解析（v1.0.7 新增） ==========

    /**
     * 对已有题库里「还没解析成功」的题批量补解析：POST /api/banks/{id}/ai-parse
     *
     * <p>需要 X-AI-* 请求头（BYOK）。只处理 ai_status != DONE 的题，已解析的题不会重复调用模型。
     * 立即返回任务快照，进度通过下面的 GET 接口轮询。
     */
    @PostMapping("/{id}/ai-parse")
    public ApiResponse<BankAiParseVO> startAiParse(@PathVariable Long id, HttpServletRequest request) {
        return ApiResponse.ok(bankAiParseService.start(id, AiHeaders.require(request)));
    }

    /** 查询题库内 AI 解析状态：GET /api/banks/{id}/ai-parse */
    @GetMapping("/{id}/ai-parse")
    public ApiResponse<BankAiParseVO> getAiParseStatus(@PathVariable Long id) {
        return ApiResponse.ok(bankAiParseService.status(id));
    }
}
