/**
 * Copyright 2025 threefish.
 * <p>
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 * <p>
 * http://www.apache.org/licenses/LICENSE-2.0
 * <p>
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package cn.xjbpm.rule.vo;

import cn.xjbpm.rule.repository.entity.SiteEntity;
import cn.xjbpm.rule.constant.TimeFormats;
import com.fasterxml.jackson.annotation.JsonFormat;
import jakarta.validation.constraints.NotBlank;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 站点视图对象
 *
 * @author 黄川 huchuc@vip.qq.com
 */
public class SiteVO {

    @Data
    public static class Save {
        @JsonFormat(shape = JsonFormat.Shape.STRING)
        private Long id;

        /**
         * 只读兼容字段：站点标识由服务端按名称生成，创建时提交的值会被忽略；
         * 编辑时也不会修改（它同时是访问地址与存储目录）
         */
        private String siteKey;

        @NotBlank
        private String name;

        private String description;

        /** PUBLIC / ACCESS_CODE */
        private String accessMode;

        /**
         * 隔离策略 INHERIT / ON / OFF。不用三态 Boolean：本类 null 表示“字段未提交”，
         * Boolean 会让 AI 的 update_site 在缺省时覆盖掉管理员的隔离设置。
         */
        private String sandboxMode;

        private Boolean enabled;

        /**
         * 归属用户名。仅管理员在创建或编辑时生效，用于替他人建站或转移归属；
         * 普通用户提交该字段会被忽略，归属始终是本人
         */
        private String ownerId;
    }

    @Data
    public static class ListItem {
        @JsonFormat(shape = JsonFormat.Shape.STRING)
        private Long id;

        private String siteKey;

        private String name;

        private String description;

        private String accessMode;

        private String accessCode;

        private Boolean enabled;

        /** 隔离策略：null 跟随全局，true 强制隔离，false 放开隔离 */
        private Boolean sandboxEnabled;

        private String source;

        /** 归属用户名，管理页按该字段筛选 */
        private String ownerId;

        /** 归属用户显示名，用户已删除时回落为用户名 */
        private String ownerDisplayName;

        private Integer fileCount;

        private Long totalSize;

        /** 完整访问链接，前端直接复制 */
        private String url;

        @JsonFormat(pattern = TimeFormats.DATE_TIME_PATTERN, timezone = TimeFormats.ZONE_GMT8)
        private LocalDateTime lastWriteTime;

        @JsonFormat(pattern = TimeFormats.DATE_TIME_PATTERN, timezone = TimeFormats.ZONE_GMT8)
        private LocalDateTime createTime;

        @JsonFormat(pattern = TimeFormats.DATE_TIME_PATTERN, timezone = TimeFormats.ZONE_GMT8)
        private LocalDateTime updateTime;

        public static ListItem fromEntity(SiteEntity entity) {
            if (entity == null) return null;
            ListItem item = new ListItem();
            item.setId(entity.getId());
            item.setSiteKey(entity.getSiteKey());
            item.setName(entity.getName());
            item.setDescription(entity.getDescription());
            item.setAccessMode(entity.getAccessMode());
            item.setEnabled(entity.getEnabled());
            item.setSandboxEnabled(entity.getSandboxEnabled());
            item.setSource(entity.getSource());
            item.setOwnerId(entity.getOwnerId());
            item.setFileCount(entity.getFileCount());
            item.setTotalSize(entity.getTotalSize());
            item.setLastWriteTime(entity.getLastWriteTime());
            item.setCreateTime(entity.getCreateTime());
            item.setUpdateTime(entity.getUpdateTime());
            return item;
        }
    }

    @Data
    public static class Detail {
        @JsonFormat(shape = JsonFormat.Shape.STRING)
        private Long id;

        private String siteKey;

        private String name;

        private String description;

        private String entryPage;

        private String accessMode;

        private String accessCode;

        private Boolean enabled;

        /** 隔离策略：null 跟随全局，true 强制隔离，false 放开隔离 */
        private Boolean sandboxEnabled;

        private String source;

        private String createSessionId;

        /** 归属用户名 */
        private String ownerId;

        /** 归属用户显示名，用户已删除时回落为用户名 */
        private String ownerDisplayName;

        private Integer fileCount;

        private Long totalSize;

        private String url;

        @JsonFormat(pattern = TimeFormats.DATE_TIME_PATTERN, timezone = TimeFormats.ZONE_GMT8)
        private LocalDateTime lastWriteTime;

        @JsonFormat(pattern = TimeFormats.DATE_TIME_PATTERN, timezone = TimeFormats.ZONE_GMT8)
        private LocalDateTime createTime;

        @JsonFormat(pattern = TimeFormats.DATE_TIME_PATTERN, timezone = TimeFormats.ZONE_GMT8)
        private LocalDateTime updateTime;

        public static Detail fromEntity(SiteEntity entity) {
            if (entity == null) return null;
            Detail detail = new Detail();
            detail.setId(entity.getId());
            detail.setSiteKey(entity.getSiteKey());
            detail.setName(entity.getName());
            detail.setDescription(entity.getDescription());
            detail.setEntryPage(entity.getEntryPage());
            detail.setAccessMode(entity.getAccessMode());
            detail.setEnabled(entity.getEnabled());
            detail.setSandboxEnabled(entity.getSandboxEnabled());
            detail.setSource(entity.getSource());
            detail.setCreateSessionId(entity.getCreateSessionId());
            detail.setOwnerId(entity.getOwnerId());
            detail.setFileCount(entity.getFileCount());
            detail.setTotalSize(entity.getTotalSize());
            detail.setLastWriteTime(entity.getLastWriteTime());
            detail.setCreateTime(entity.getCreateTime());
            detail.setUpdateTime(entity.getUpdateTime());
            return detail;
        }
    }

    @Data
    public static class ToggleRequest {
        @JsonFormat(shape = JsonFormat.Shape.STRING)
        private Long id;
        private Boolean enabled;
    }

    /**
     * 站点内单个文件信息（磁盘扫描得到，不入库）
     */
    @Data
    public static class FileItem {
        private String path;
        private String fileName;
        private String extension;
        /** true 表示目录节点，仅文件编辑器建树时用；大小与时间只对文件有意义 */
        private Boolean directory;
        private Long size;
        @JsonFormat(pattern = TimeFormats.DATE_TIME_PATTERN, timezone = TimeFormats.ZONE_GMT8)
        private LocalDateTime lastModified;
        /**
         * 保存/上传后回给编辑器的新基线（epoch 毫秒）。
         * lastModified 只到秒，拿它当基线会让下一次保存误判冲突
         */
        private Long lastModifiedMillis;
    }

    @Data
    public static class FileContent {
        private String path;
        private String content;
        private Boolean truncated;
        private Long size;
        /**
         * 读取时的磁盘修改时间（epoch 毫秒）。编辑器保存时原样带回做乐观校验，
         * 它是不透明凭据而非展示字段，所以不给格式化时间
         */
        private Long lastModifiedMillis;
    }

    /**
     * 文件清单查询：includeDirs 为真时额外返回目录节点，供编辑器建树
     */
    @Data
    public static class FileQuery {
        @JsonFormat(shape = JsonFormat.Shape.STRING)
        private Long id;
        private Boolean includeDirs;
    }

    /**
     * 管理台保存文本文件
     */
    @Data
    public static class SaveFileRequest {
        @JsonFormat(shape = JsonFormat.Shape.STRING)
        private Long id;
        private String path;
        private String content;
        private Long lastModifiedMillis;
    }

    /**
     * 重命名或移动：path 与 target 都是站点内相对路径，文件与目录共用
     */
    @Data
    public static class MoveRequest {
        @JsonFormat(shape = JsonFormat.Shape.STRING)
        private Long id;
        private String path;
        private String target;
        private Long lastModifiedMillis;
    }
}
