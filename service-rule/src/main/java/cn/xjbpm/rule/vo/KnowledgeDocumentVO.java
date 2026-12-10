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

import cn.xjbpm.rule.repository.entity.KnowledgeDocumentEntity;
import cn.xjbpm.rule.constant.TimeFormats;
import com.fasterxml.jackson.annotation.JsonFormat;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 知识库文档视图对象
 *
 * @author 黄川 huchuc@vip.qq.com
 */
public class KnowledgeDocumentVO {

    @Data
    public static class Detail {
        private Long id;
        private Long knowledgeBaseId;
        private String fileName;
        private String fileType;
        private Long fileSize;
        private String status;
        private Integer chunkCount;
        private String errorMessage;
        /** 仅上传接口返回：true 表示内容重复，已跳过并返回已有文档 */
        private Boolean duplicate;
        @JsonFormat(pattern = TimeFormats.DATE_TIME_PATTERN, timezone = TimeFormats.ZONE_GMT8)
        private LocalDateTime createTime;
        @JsonFormat(pattern = TimeFormats.DATE_TIME_PATTERN, timezone = TimeFormats.ZONE_GMT8)
        private LocalDateTime updateTime;

        public static Detail fromEntity(KnowledgeDocumentEntity entity) {
            return fromEntity(entity, null);
        }

        public static Detail fromEntity(KnowledgeDocumentEntity entity, Boolean duplicate) {
            Detail detail = new Detail();
            detail.setId(entity.getId());
            detail.setKnowledgeBaseId(entity.getKnowledgeBaseId());
            detail.setFileName(entity.getFileName());
            detail.setFileType(entity.getFileType());
            detail.setFileSize(entity.getFileSize());
            detail.setStatus(entity.getStatus());
            detail.setChunkCount(entity.getChunkCount());
            detail.setErrorMessage(entity.getErrorMessage());
            detail.setDuplicate(duplicate);
            detail.setCreateTime(entity.getCreateTime());
            detail.setUpdateTime(entity.getUpdateTime());
            return detail;
        }
    }
}
