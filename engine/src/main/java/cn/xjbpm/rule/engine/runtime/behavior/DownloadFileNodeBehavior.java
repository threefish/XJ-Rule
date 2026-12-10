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

package cn.xjbpm.rule.engine.runtime.behavior;

import cn.hutool.core.collection.CollUtil;
import cn.hutool.core.io.FileUtil;
import cn.xjbpm.rule.common.utils.FilePathValidatorUtils;
import cn.xjbpm.rule.common.utils.JsonUtils;
import cn.xjbpm.rule.common.utils.StringUtils;
import cn.xjbpm.rule.common.utils.http.HttpCallResult;
import cn.xjbpm.rule.common.utils.http.HttpCallUtil;
import cn.xjbpm.rule.common.utils.http.TimeoutOptions;
import cn.xjbpm.rule.custom.CredentialsManager;
import cn.xjbpm.rule.engine.aviator.AviatorContext;
import cn.xjbpm.rule.engine.aviator.AviatorExecutor;
import cn.xjbpm.rule.engine.definition.model.nodes.DownloadFileNode;
import cn.xjbpm.rule.engine.runtime.behavior.model.FileModel;
import cn.xjbpm.rule.engine.runtime.model.FlowContext;
import cn.xjbpm.rule.engine.runtime.model.credentials.HttpCredential;
import cn.xjbpm.rule.engine.runtime.trace.TraceRedactor;
import cn.xjbpm.rule.properties.RuleProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.core.io.Resource;
import org.springframework.util.Assert;

import java.io.File;
import java.io.InputStream;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * @author 黄川 huchuc@vip.qq.com
 * date: 2022/9/30
 */
@Slf4j
@SuppressWarnings("all")
public class DownloadFileNodeBehavior implements NodeBehavior {

    private final DownloadFileNode node;

    public DownloadFileNodeBehavior(DownloadFileNode node) {
        this.node = node;
    }

    @Override
    public void execution(FlowContext context) throws Exception {
        log.info("Starting Excute HttpNode");
        RuleProperties ruleProperties = context.getEngineServices().getRuleProperties();
        Map<String, String> headers = new HashMap<>();
        if (CollUtil.isNotEmpty(node.getHeaders())) {
            for (DownloadFileNode.Header header : node.getHeaders()) {
                if (header.isEnabled() && StringUtils.isNotBlank(header.getKey()) && StringUtils.isNotBlank(header.getValue())) {
                    headers.put(header.getKey(), AviatorExecutor.evaluateString(AviatorContext.create(header.getValue(), context.getVariable())));
                }
            }
        }
        Map<String, String> queryParams = new HashMap<>();
        if (CollUtil.isNotEmpty(node.getQueryParams())) {
            for (DownloadFileNode.QueryParam queryParam : node.getQueryParams()) {
                if (queryParam.isEnabled() && StringUtils.isNotBlank(queryParam.getKey()) && StringUtils.isNotBlank(queryParam.getValue())) {
                    queryParams.put(queryParam.getKey(), AviatorExecutor.evaluateString(AviatorContext.create(queryParam.getValue(), context.getVariable())));
                }
            }
        }
        CredentialsManager credentialsManager = context.getEngineServices().getCredentialsManager();
        HttpCredential httpCredentials = credentialsManager.getHttpCredential(node.getCredentialId());
        Set<String> credentialQueryKeys = Set.of();
        Set<String> credentialHeaderKeys = Set.of();
        if (httpCredentials.getQuerys() != null) {
            queryParams.putAll(httpCredentials.getQuerys());
            credentialQueryKeys = httpCredentials.getQuerys().keySet();
        }
        if (httpCredentials.getHeaders() != null) {
            headers.putAll(httpCredentials.getHeaders());
            credentialHeaderKeys = httpCredentials.getHeaders().keySet();
        }
        String body = node.getBody();
        if (node.getEnableBody() == true) {
            body = AviatorExecutor.evaluateString(AviatorContext.create(node.getBody(), context.getVariable()));
        }
        String localSaveFilePath = AviatorExecutor.evaluateString(AviatorContext.create(node.getLocalSaveFilePath(), context.getVariable()));
        String url = AviatorExecutor.evaluateString(AviatorContext.create(node.getUrl(), context.getVariable()));
        Assert.hasText(localSaveFilePath, "本地存储文件路径不能为空");
        final String saveFilePath = FilePathValidatorUtils.ensureRelative(localSaveFilePath);
        String ruleFlowKey = context.getProcessInstance().getRuleFlowKey();
        String executionId = String.valueOf(context.getProcessInstance().getId());
        Path baseDir = Paths.get(ruleProperties.getAttachmentPath(), ruleFlowKey, executionId, node.getId());
        FilePathValidatorUtils.validateForWrite(baseDir.resolve(saveFilePath).toString());

        boolean autoFileName = !saveFilePath.contains(".");
        File[] targetFile = new File[]{baseDir.resolve(saveFilePath).toFile()};

        TimeoutOptions timeout = TimeoutOptions.VERAY_SLOW.copy();
        if (StringUtils.isNotBlank(node.getProxy())) {
            timeout.setProxyHost(node.getProxy());
        }
        HttpCallResult httpCallResult = HttpCallUtil.executeStreaming(node.getMethod(), url, body, headers, queryParams, timeout, (InputStream inputStream, ResponseEntity<Resource> resp) -> {
            if (autoFileName) {
                String fileName = extractFileNameFromResponse(resp, url);
                if (fileName != null) {
                    fileName = sanitizeFileName(fileName);
                    targetFile[0] = baseDir.resolve(fileName).toFile();
                } else {
                    String ext = extractExtensionFromContentType(resp);
                    if (ext != null) {
                        targetFile[0] = baseDir.resolve(saveFilePath + "." + ext).toFile();
                    }
                }
            }
            FileUtil.mkParentDirs(targetFile[0]);
            FileUtil.writeFromStream(inputStream, targetFile[0]);
        });
        if (context.isDebugModel()) {
            context.addTraceLog(node.getId(), "http call params:'{}' header:'{}' body:'{}' result:'{}'",
                    JsonUtils.obj2Json(TraceRedactor.params(queryParams, credentialQueryKeys)),
                    JsonUtils.obj2Json(TraceRedactor.header(headers, credentialHeaderKeys)),
                    TraceRedactor.body(body),
                    JsonUtils.obj2Json(httpCallResult));
        }
        if (log.isInfoEnabled()) {
            log.info("DownloadFileNode Http Call Result:{}", JsonUtils.obj2Json(httpCallResult));
        }
        Map<String, Object> response = httpCallResult.toMap();
        response.put("file", FileModel.of(targetFile[0]));
        context.setNodeOutput(node.getId(), response);
        if (httpCallResult.is2xx() == false) {
            throw new RuntimeException(String.format("调用失败！状态码:%s 请求地址:%s", httpCallResult.getStatusCode(), url));
        }
    }

    private static final Pattern FILENAME_PATTERN = Pattern.compile("filename\\s*=\\s*\"?([^\";]+)\"?", Pattern.CASE_INSENSITIVE);
    private static final Pattern FILENAME_EXT_PATTERN = Pattern.compile("filename\\*\\s*=\\s*(?:UTF-8|utf-8)''(.+)", Pattern.CASE_INSENSITIVE);

    private String extractFileNameFromResponse(ResponseEntity<Resource> resp, String url) {
        if (resp.getHeaders() != null) {
            List<String> dispositions = resp.getHeaders().get("Content-Disposition");
            if (dispositions != null && !dispositions.isEmpty()) {
                String disposition = dispositions.get(0);
                String fileName = extractFromContentDisposition(disposition);
                if (fileName != null) {
                    log.info("从 Content-Disposition 提取文件名: {}", fileName);
                    return fileName;
                }
            }
        }
        String fileName = extractFileNameFromUrl(url);
        if (fileName != null) {
            log.info("从 URL 提取文件名: {}", fileName);
        }
        return fileName;
    }

    private String extractFromContentDisposition(String disposition) {
        Matcher extMatcher = FILENAME_EXT_PATTERN.matcher(disposition);
        if (extMatcher.find()) {
            try {
                return URLDecoder.decode(extMatcher.group(1), StandardCharsets.UTF_8);
            } catch (Exception ignored) {
            }
        }
        Matcher matcher = FILENAME_PATTERN.matcher(disposition);
        if (matcher.find()) {
            String name = matcher.group(1).trim();
            if (!name.isBlank()) {
                try {
                    return URLDecoder.decode(name, StandardCharsets.UTF_8);
                } catch (Exception e) {
                    return name;
                }
            }
        }
        return null;
    }

    private String extractFileNameFromUrl(String url) {
        try {
            String path = URI.create(url).getPath();
            if (path != null && path.contains("/")) {
                String name = path.substring(path.lastIndexOf('/') + 1);
                if (!name.isBlank() && name.contains(".")) {
                    return URLDecoder.decode(name, StandardCharsets.UTF_8);
                }
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    private static String sanitizeFileName(String fileName) {
        fileName = FilePathValidatorUtils.ensureRelative(fileName);
        int lastSep = Math.max(fileName.lastIndexOf('/'), fileName.lastIndexOf('\\'));
        if (lastSep >= 0) {
            fileName = fileName.substring(lastSep + 1);
        }
        fileName = fileName.replace("..", "");
        return fileName.isBlank() ? null : fileName;
    }

    private static String extractExtensionFromContentType(ResponseEntity<Resource> resp) {
        if (resp.getHeaders() == null || resp.getHeaders().getContentType() == null) {
            return null;
        }
        String mimeType = resp.getHeaders().getContentType().toString().toLowerCase();
        return switch (mimeType) {
            case "image/jpeg" -> "jpg";
            case "image/png" -> "png";
            case "image/gif" -> "gif";
            case "image/webp" -> "webp";
            case "image/bmp" -> "bmp";
            case "image/svg+xml" -> "svg";
            case "application/pdf" -> "pdf";
            case "application/zip" -> "zip";
            case "application/gzip" -> "gz";
            case "application/x-tar" -> "tar";
            case "application/x-7z-compressed" -> "7z";
            case "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet" -> "xlsx";
            case "application/vnd.openxmlformats-officedocument.wordprocessingml.document" -> "docx";
            case "application/vnd.openxmlformats-officedocument.presentationml.presentation" -> "pptx";
            case "application/msword" -> "doc";
            case "application/vnd.ms-excel" -> "xls";
            case "application/vnd.ms-powerpoint" -> "ppt";
            case "text/plain" -> "txt";
            case "text/csv" -> "csv";
            case "text/html" -> "html";
            case "text/css" -> "css";
            case "text/xml", "application/xml" -> "xml";
            case "application/json" -> "json";
            case "audio/mpeg" -> "mp3";
            case "audio/wav" -> "wav";
            case "audio/ogg" -> "ogg";
            case "video/mp4" -> "mp4";
            case "video/mpeg" -> "mpeg";
            case "video/webm" -> "webm";
            default -> null;
        };
    }

}