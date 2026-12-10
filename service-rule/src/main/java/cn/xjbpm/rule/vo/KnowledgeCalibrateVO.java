/**
 * Copyright 2025 threefish.
 * <p>
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 * <p>
 * http://www.apache.org/licenses/LICENSE-2.0
 */

package cn.xjbpm.rule.vo;

import lombok.Data;

import java.util.List;

/**
 * 知识库阈值标定视图对象
 */
public class KnowledgeCalibrateVO {

    @Data
    public static class Request {
        /** 标定作用的知识库 */
        private Long knowledgeBaseId;
        /** 真实提问 + 期望命中的分块，即标定输入样本 */
        private List<Sample> samples;
        /** 无真实样本时是否自动生成兜底样本 */
        private Boolean generateIfEmpty;
        /** 自动生成样本条数，默认 30 */
        private Integer autoSampleCount;
    }

    @Data
    public static class Sample {
        private String query;
        private Long expectedChunkId;
    }
}
