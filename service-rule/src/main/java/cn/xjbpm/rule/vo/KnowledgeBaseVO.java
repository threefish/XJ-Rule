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

import cn.xjbpm.rule.repository.entity.KnowledgeBaseEntity;
import cn.xjbpm.rule.constant.TimeFormats;
import com.fasterxml.jackson.annotation.JsonFormat;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 知识库视图对象
 *
 * @author 黄川 huchuc@vip.qq.com
 */
public class KnowledgeBaseVO {

    @Data
    public static class Detail {
        private Long id;
        private String name;
        private String description;
        private Integer chunkSize;
        private Integer chunkOverlap;
        private Integer documentCount;
        private Integer chunkCount;
        private String status;
        @JsonFormat(pattern = TimeFormats.DATE_TIME_PATTERN, timezone = TimeFormats.ZONE_GMT8)
        private LocalDateTime createTime;
        @JsonFormat(pattern = TimeFormats.DATE_TIME_PATTERN, timezone = TimeFormats.ZONE_GMT8)
        private LocalDateTime updateTime;

        public static Detail fromEntity(KnowledgeBaseEntity entity) {
            Detail detail = new Detail();
            detail.setId(entity.getId());
            detail.setName(entity.getName());
            detail.setDescription(entity.getDescription());
            detail.setChunkSize(entity.getChunkSize());
            detail.setChunkOverlap(entity.getChunkOverlap());
            detail.setDocumentCount(entity.getDocumentCount());
            detail.setChunkCount(entity.getChunkCount());
            detail.setStatus(entity.getStatus());
            detail.setCreateTime(entity.getCreateTime());
            detail.setUpdateTime(entity.getUpdateTime());
            return detail;
        }
    }
}
