package com.asteria.server.mapper;

import com.asteria.pojo.entity.AiParseTask;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;

/** 题库内 AI 解析任务 Mapper（表 ai_parse_task） */
@Mapper
public interface AiParseTaskMapper extends BaseMapper<AiParseTask> {
}
