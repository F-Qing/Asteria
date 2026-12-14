package com.asteria.server.Services;

import com.asteria.pojo.entity.VO.BankAiParseVO;
import com.asteria.server.ai.AiRequestConfig;

/**
 * 题库内 AI 解析：对已有题库里「还没解析成功」的题批量补解析。
 *
 * <p>为什么要有它：用户在导入时可能忘记勾「AI 解析」，或者当时没配 AK；
 * 事后进题库详情页点一下就能补齐，不需要把文件重新导一遍。
 */
public interface BankAiParseService {

    /**
     * 启动一次补解析任务。
     *
     * <p>只处理 ai_status 不是 DONE 的题（PENDING 没跑过 / FAILED 上次失败），
     * 已经解析成功的题一律不动 —— 模型调用要花钱，重复生成纯属浪费。
     *
     * @param bankId   题库 id；不存在时抛 40401
     * @param aiConfig 用户带来的 AI 配置（从 X-AI-* 请求头取，Controller 里用 AiHeaders.require 取好）
     * @return 任务快照；如果题库没有待解析的题，直接返回 IDLE/SUCCESS 状态（不创建任务）
     */
    BankAiParseVO start(Long bankId, AiRequestConfig aiConfig);

    /** 查询最近一次补解析任务的状态 + 题库实时的解析计数 */
    BankAiParseVO status(Long bankId);
}
