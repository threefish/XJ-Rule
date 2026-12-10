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
package cn.xjbpm.rule.channel;

import cn.xjbpm.rule.utils.FileMimeTypes;

import java.util.List;

/**
 * 入站媒体在提示词里的呈现。
 * <p>
 * 只声明「有哪些附件、fileId 是多少」：图片走 vision_understand(fileId)，其他文件走
 * read_uploaded_file(fileId)，都不把字节写进上下文。编号只在本轮内有效，跨轮一律用 fileId
 * 引用，避免多轮累计编号与 Web 端错位。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
public final class AgentXAttachmentManifest {

    private AgentXAttachmentManifest() {
    }

    /**
     * 与来源无关的附件引用：IM 入站媒体与自动化任务附件都归一到这里再渲染。
     */
    public record AttachmentRef(Long fileId, String originalName, String mimeType, long fileSize) {

        public boolean isImage() {
            return mimeType != null && mimeType.startsWith(FileMimeTypes.IMAGE_PREFIX);
        }
    }

    /**
     * @return 例如「2 张图片、1 个文件」
     */
    public static String summary(List<ChannelInboundMediaService.ResolvedAttachment> attachments) {
        if (attachments == null || attachments.isEmpty()) {
            return "";
        }
        return summaryRefs(attachments.stream()
                .map(item -> new AttachmentRef(item.fileId(), item.originalName(), item.mimeType(),
                        item.fileSize()))
                .toList());
    }

    /** 附件数量摘要，用于提示词里的「附带 N 张图片、M 个文件」。 */
    public static String summaryRefs(List<AttachmentRef> attachments) {
        if (attachments == null || attachments.isEmpty()) {
            return "";
        }
        long images = attachments.stream().filter(AttachmentRef::isImage).count();
        long files = attachments.size() - images;
        StringBuilder sb = new StringBuilder();
        if (images > 0) {
            sb.append(images).append(" 张图片");
        }
        if (files > 0) {
            sb.append(sb.isEmpty() ? "" : "、").append(files).append(" 个文件");
        }
        return sb.toString();
    }

    /**
     * 附件清单：图片按「图片N」、其他按「文件N」在本轮内独立编号，每行必带 fileId。
     */
    public static String render(List<ChannelInboundMediaService.ResolvedAttachment> attachments) {
        if (attachments == null || attachments.isEmpty()) {
            return "";
        }
        return renderRefs(attachments.stream()
                .map(item -> new AttachmentRef(item.fileId(), item.originalName(), item.mimeType(),
                        item.fileSize()))
                .toList());
    }

    /** 附件清单正文：编号只在本轮内有效，跨轮一律用 fileId 引用。 */
    public static String renderRefs(List<AttachmentRef> attachments) {
        if (attachments == null || attachments.isEmpty()) {
            return "";
        }
        int imageIndex = 0;
        int fileIndex = 0;
        StringBuilder sb = new StringBuilder("【本轮附件清单】（仅本轮有效，引用请使用 fileId）\n");
        for (AttachmentRef item : attachments) {
            String label = item.isImage() ? "图片" + (++imageIndex) : "文件" + (++fileIndex);
            sb.append("- ").append(label).append('：')
                    .append(item.originalName() == null ? "未命名" : item.originalName())
                    .append("（fileId=").append(item.fileId())
                    .append("，").append(item.mimeType() == null ? FileMimeTypes.OCTET_STREAM : item.mimeType())
                    .append("，").append(formatSize(item.fileSize())).append("）\n");
        }
        sb.append("图片内容必须调用 vision_understand(fileId) 获取，其他文件用 read_uploaded_file(fileId)；"
                + "没有工具结果不得描述附件内容。\n");
        return sb.toString();
    }

    /**
     * 失败原因里可能带处理入口（如钉钉 IP 白名单），要求助手转述出去，否则用户只能反复重发。
     */
    public static String failureNote(List<ChannelInboundMediaService.MediaFailure> failures) {
        return MediaFailureNotes.note(failures);
    }

    private static String formatSize(long bytes) {
        if (bytes < 1024) {
            return bytes + " B";
        }
        if (bytes < 1024 * 1024) {
            return String.format("%.1f KB", bytes / 1024.0);
        }
        return String.format("%.1f MB", bytes / (1024.0 * 1024));
    }
}
