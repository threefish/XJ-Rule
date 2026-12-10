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
package cn.xjbpm.rule.agentx.tools.artifact;

import cn.xjbpm.rule.agentx.artifact.AgentXArtifactItem;
import cn.xjbpm.rule.agentx.artifact.AgentXArtifactService;
import cn.xjbpm.rule.agentx.config.AgentXProperties;
import cn.xjbpm.rule.agentx.kernel.AgentXTool;
import cn.xjbpm.rule.agentx.kernel.AgentXToolContext;
import cn.xjbpm.rule.common.utils.http.HttpCallException;
import cn.xjbpm.rule.common.utils.http.HttpCallResult;
import cn.xjbpm.rule.common.utils.http.HttpCallUtil;
import cn.xjbpm.rule.common.utils.http.TimeoutOptions;
import cn.xjbpm.rule.constant.ToolNames;
import cn.xjbpm.rule.repository.entity.AgentXArtifactEntity;
import cn.xjbpm.rule.service.UserContext;
import cn.xjbpm.rule.utils.FileMimeTypes;
import cn.xjbpm.rule.utils.FileNameUtil;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 从外部 URL 下载文件并保存为产出。
 * <p>
 * 复用 {@link HttpCallUtil} 的 SSRF 防护与超时控制；大小上限取参数与配置的较小值，流式读取过程中再次校验。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
public class AgentXDownloadFileTool extends AgentXTool {

    private static final int BUFFER_SIZE = 8192;

    private final AgentXToolContext context;
    private final AgentXArtifactService artifactService;
    private final AgentXProperties properties;
    private final ObjectMapper objectMapper;

    public AgentXDownloadFileTool(AgentXToolContext context, AgentXArtifactService artifactService,
                                  AgentXProperties properties, ObjectMapper objectMapper) {
        super(Spec.write(ToolNames.DOWNLOAD_FILE,
                "从外部 URL 下载文件并保存为产出，返回产出 ID；下载前校验 SSRF、文件大小与扩展名。",
                schema()), context);
        this.context = context;
        this.artifactService = artifactService;
        this.properties = properties;
        this.objectMapper = objectMapper;
    }

    private static Map<String, Object> schema() {
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("url", Map.of("type", "string",
                "description", "文件 URL，必须以 http:// 或 https:// 开头"));
        properties.put("fileName", Map.of("type", "string",
                "description", "覆盖文件名（含扩展名），缺省从响应或 URL 提取"));
        properties.put("maxFileSize", Map.of("type", "integer",
                "description", "允许的最大字节数，超过系统上限时按系统上限"));
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("properties", properties);
        schema.put("required", List.of("url"));
        return schema;
    }

    @Override
    protected String execute(Map<String, Object> input) {
        String username = UserContext.requireUsername();
        String url = text(input, "url");
        if (url == null || url.isBlank()) {
            throw new IllegalArgumentException("缺少必填参数 url");
        }
        validateUrl(url.trim());

        long maxBytes = properties.getMaxArtifactBytes();
        Long requested = longArg(input, "maxFileSize");
        if (requested != null && requested > 0) {
            maxBytes = Math.min(requested, maxBytes);
        }

        Download download = download(url.trim(), maxBytes);
        String fileName = text(input, "fileName");
        if (fileName == null || fileName.isBlank()) {
            fileName = download.fileName;
        }
        if (fileName == null || fileName.isBlank()) {
            String extension = download.mime == null ? "" : FileMimeTypes.extensionOf(download.mime);
            fileName = "download-" + System.currentTimeMillis()
                    + (extension.isEmpty() ? "" : "." + extension);
        }
        String mime = download.mime;
        if (mime == null || mime.isBlank()) {
            mime = FileMimeTypes.mimeOf(FileNameUtil.extension(fileName));
        }
        AgentXArtifactEntity entity = artifactService.saveDownloaded(
                context.sessionId(), context.turnId(), username, fileName, mime, download.data);
        try {
            return objectMapper.writeValueAsString(AgentXArtifactItem.from(entity).toPayload());
        } catch (Exception e) {
            throw new IllegalStateException("结果序列化失败: " + e.getMessage(), e);
        }
    }

    private Download download(String url, long maxBytes) {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        Download download = new Download();
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("User-Agent", "Mozilla/5.0 (compatible; RuleEngine/1.0)");
        HttpCallResult result;
        try {
            result = HttpCallUtil.executeStreaming(HttpMethod.GET, url, null, headers, null,
                    TimeoutOptions.SLOW, (InputStream stream, ResponseEntity<Resource> response) -> {
                        String declared = response.getHeaders().getFirst("Content-Length");
                        if (declared != null) {
                            try {
                                if (Long.parseLong(declared) > maxBytes) {
                                    throw new SizeExceededException("文件大小 " + declared
                                            + " 字节超过限制 " + maxBytes + " 字节");
                                }
                            } catch (NumberFormatException ignored) {
                                // 非法长度头按流式累计校验
                            }
                        }
                        MediaType contentType = response.getHeaders().getContentType();
                        download.mime = contentType == null ? null
                                : contentType.getType() + "/" + contentType.getSubtype();
                        String disposition = response.getHeaders().getFirst("Content-Disposition");
                        if (disposition != null) {
                            download.fileName = FileNameUtil.fromContentDisposition(disposition);
                        }
                        if (download.fileName == null || download.fileName.isBlank()) {
                            download.fileName = fileNameFromUrl(url);
                        }
                        byte[] chunk = new byte[BUFFER_SIZE];
                        int read;
                        long total = 0;
                        try {
                            while ((read = stream.read(chunk)) != -1) {
                                total += read;
                                if (total > maxBytes) {
                                    throw new SizeExceededException("下载内容超过限制 " + maxBytes + " 字节，已中止");
                                }
                                buffer.write(chunk, 0, read);
                            }
                        } catch (IOException e) {
                            throw new IllegalStateException("下载读取失败: " + e.getMessage(), e);
                        }
                    });
        } catch (HttpCallException e) {
            Throwable cause = e.getCause();
            if (cause instanceof SizeExceededException) {
                throw new IllegalArgumentException(cause.getMessage());
            }
            throw new IllegalStateException("下载失败: " + e.getMessage(), e);
        }
        if (!result.is2xx()) {
            throw new IllegalArgumentException("下载失败，HTTP 状态码: " + result.getStatusCode());
        }
        download.data = buffer.toByteArray();
        if (download.data.length == 0) {
            throw new IllegalArgumentException("下载内容为空");
        }
        return download;
    }

    private void validateUrl(String url) {
        URI uri;
        try {
            uri = URI.create(url);
        } catch (Exception e) {
            throw new IllegalArgumentException("url 格式非法");
        }
        String scheme = uri.getScheme();
        if (scheme == null || !(scheme.equalsIgnoreCase("http") || scheme.equalsIgnoreCase("https"))) {
            throw new IllegalArgumentException("url 必须以 http:// 或 https:// 开头");
        }
    }

    private String fileNameFromUrl(String url) {
        try {
            String path = URI.create(url).getPath();
            if (path == null) {
                return null;
            }
            String name = path.substring(path.lastIndexOf('/') + 1);
            if (name.isBlank() || !name.contains(".")) {
                return null;
            }
            return URLDecoder.decode(name, StandardCharsets.UTF_8);
        } catch (Exception e) {
            return null;
        }
    }

    private String text(Map<String, Object> input, String key) {
        Object value = input == null ? null : input.get(key);
        return value == null ? null : value.toString();
    }

    private Long longArg(Map<String, Object> input, String key) {
        Object value = input == null ? null : input.get(key);
        if (value instanceof Number number) {
            return number.longValue();
        }
        if (value != null) {
            try {
                return Long.parseLong(value.toString().trim());
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }

    private static final class Download {
        private byte[] data;
        private String fileName;
        private String mime;
    }

    private static final class SizeExceededException extends RuntimeException {
        private SizeExceededException(String message) {
            super(message);
        }
    }
}
