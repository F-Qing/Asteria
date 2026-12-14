package com.asteria.pojo.entity.DTO;

/**
 * 追加导入目标：把新上传文件解析出的题目，导入到**已有题库**的指定章节。
 *
 * <p>什么时候用：用户在导入页选择「追加到已有题库」，并选定章节。
 * 此时不再新建题库，也不会按文件自带的章节标题分章 —— 所有题目统一归入目标章节。
 *
 * @param bankId      目标题库 id（必填）
 * @param chapterMode {@link #MODE_EXISTING} 选择已有章节；{@link #MODE_CUSTOM} 新建/复用同名章节
 * @param chapterId   已有章节 id（chapterMode = EXISTING 时必填）
 * @param chapterName 新章节名称（chapterMode = CUSTOM 时必填；同名章节已存在时直接复用它）
 */
public record ImportTargetDTO(Long bankId, String chapterMode, Long chapterId, String chapterName) {

    /** 导入到题库里已有的章节（chapterId 指定） */
    public static final String MODE_EXISTING = "EXISTING";

    /** 导入到指定名称的章节：不存在就新建，已存在就复用 */
    public static final String MODE_CUSTOM = "CUSTOM";
}
