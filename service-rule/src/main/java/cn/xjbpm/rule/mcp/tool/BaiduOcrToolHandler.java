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

package cn.xjbpm.rule.mcp.tool;

import cn.xjbpm.rule.common.utils.LogMaskUtils;
import cn.xjbpm.rule.common.utils.http.HttpCallException;
import cn.xjbpm.rule.common.utils.http.HttpCallResult;
import cn.xjbpm.rule.common.utils.http.HttpCallUtil;
import cn.xjbpm.rule.common.utils.http.TimeoutOptions;
import cn.xjbpm.rule.engine.runtime.model.credentials.OcrCredential;
import cn.xjbpm.rule.manager.DefaultCredentialsManager;
import cn.xjbpm.rule.manager.OcrClientManager;
import cn.xjbpm.rule.mcp.converter.McpResponseConverter;
import cn.xjbpm.rule.properties.RuleProperties;
import cn.xjbpm.rule.repository.ChatAttachmentRepository;
import cn.xjbpm.rule.repository.entity.ChatAttachmentEntity;
import cn.xjbpm.rule.repository.entity.CredentialsEntity;
import cn.xjbpm.rule.repository.enums.CredentialsType;
import cn.xjbpm.rule.service.CredentialsService;
import cn.xjbpm.rule.service.SessionContext;
import cn.xjbpm.rule.service.UserContext;
import cn.xjbpm.rule.utils.PathSafety;
import cn.xjbpm.rule.vo.CredentialsVO;
import cn.xjbpm.rule.constant.Messages;
import cn.xjbpm.rule.utils.FileMimeTypes;
import com.baidu.aip.ocr.AipOcr;
import io.modelcontextprotocol.server.McpSyncServerExchange;
import io.modelcontextprotocol.spec.McpSchema;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.json.JSONArray;
import org.json.JSONObject;
import org.springframework.core.io.Resource;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * 百度 OCR 工具处理器
 * <p>
 * 复用凭据管理中类型为 {@code baidu_ocr} 的加密凭据，将通用文字、身份证、银行卡、
 * 增值税发票、营业执照、驾驶证、行驶证识别封装为内置 Tool，
 * 供聊天 Agent 与外部 MCP 客户端共同使用。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class BaiduOcrToolHandler {

    private static final int MAX_IMAGE_BYTES = 3_000_000;
    private static final long MAX_URL_ENCODED_LENGTH = 4_000_000L;
    private static final int MAX_BASE64_CHARS = 4_000_000;
    private static final int MAX_FULL_TEXT_LENGTH = 20_000;
    private static final int BUFFER_SIZE = 8192;

    private static final Set<String> LANGUAGE_TYPES = Set.of(
            "CHN_ENG", "ENG", "JAP", "KOR", "FRE", "SPA", "POR", "GER", "ITA", "RUS");

    private static final Pattern WHITESPACE = Pattern.compile("\\s+");

    private final CredentialsService credentialsService;
    private final DefaultCredentialsManager credentialsManager;
    private final OcrClientManager ocrClientManager;
    private final ChatAttachmentRepository attachmentRepository;
    private final RuleProperties ruleProperties;

    public McpSchema.CallToolResult baiduOcr(McpSyncServerExchange exchange, Map<String, Object> args) {
        long start = System.currentTimeMillis();
        Long fileId = McpResponseConverter.getLongParam(args, "fileId");
        String imageUrl = McpResponseConverter.getStringParam(args, "imageUrl");
        String ocrTypeArg = McpResponseConverter.getStringParam(args, "ocrType");
        try {
            OcrSelection selection = resolveOcrType(ocrTypeArg);
            String side = selection.side() != null
                    ? selection.side()
                    : resolveSide(McpResponseConverter.getStringParam(args, "side"));
            String languageType = resolveLanguageType(McpResponseConverter.getStringParam(args, "languageType"));
            boolean detectDirection = McpResponseConverter.getBoolParam(args, "detectDirection", true);
            boolean detectLanguage = McpResponseConverter.getBoolParam(args, "detectLanguage", false);

            CredentialRef credentialRef = resolveCredential(McpResponseConverter.getStringParam(args, "credentialId"));
            ImagePayload image = resolveImage(args);

            log.info("baidu_ocr 开始: ocrType={}, side={}, source={}, fileId={}, imageUrl={}, credentialId={}, imageBytes={}",
                    selection.type().code, side, image.source(), fileId, LogMaskUtils.maskUrl(imageUrl), credentialRef.id(), image.bytes().length);

            OcrCredential credential = loadCredential(credentialRef.id());
            JSONObject result = callWithRetry(selection.type(), side, languageType, detectDirection, detectLanguage,
                    image.bytes(), credentialRef.id(), credential);

            if (result.has("error_code")) {
                return McpResponseConverter.error(mapError(result));
            }

            Map<String, Object> response = new LinkedHashMap<>();
            response.put("success", true);
            response.put("ocrType", selection.type().code);
            response.put("imageSource", image.source());
            response.put("imageFormat", image.format());
            response.put("credentialName", credentialRef.name());
            response.putAll(parseResult(selection.type().code, result));
            response.put("elapsedMillis", System.currentTimeMillis() - start);

            log.info("baidu_ocr 完成: ocrType={}, source={}, textLength={}, elapsed={}ms",
                    selection.type().code, image.source(), response.get("fullTextLength"), response.get("elapsedMillis"));
            return McpResponseConverter.success(response);
        } catch (SecurityException e) {
            return McpResponseConverter.error("图片 URL 不安全或不可访问: " + e.getMessage());
        } catch (IllegalArgumentException e) {
            return McpResponseConverter.error(e.getMessage());
        } catch (Exception e) {
            log.error("baidu_ocr 执行异常: ocrType={}, fileId={}, imageUrl={}", ocrTypeArg, fileId, LogMaskUtils.maskUrl(imageUrl), e);
            return McpResponseConverter.error("百度OCR 调用失败: " + e.getMessage());
        }
    }

    // ---------------------------------------------------------------- 参数解析

    enum OcrType {
        GENERAL_BASIC("general_basic", true),
        ACCURATE_BASIC("accurate_basic", true),
        IDCARD("idcard", false),
        BANKCARD("bankcard", false),
        VAT_INVOICE("vat_invoice", false),
        BUSINESS_LICENSE("business_license", false),
        DRIVING_LICENSE("driving_license", false),
        VEHICLE_LICENSE("vehicle_license", false);

        final String code;
        final boolean text;

        OcrType(String code, boolean text) {
            this.code = code;
            this.text = text;
        }

        static OcrType fromCode(String code) {
            for (OcrType type : values()) {
                if (type.code.equals(code)) {
                    return type;
                }
            }
            throw new IllegalArgumentException("不支持的 ocrType: " + code);
        }
    }

    record OcrSelection(OcrType type, String side) {
    }

    record CredentialRef(String id, String name) {
    }

    record ImagePayload(byte[] bytes, String source, String format) {
    }

    static OcrSelection resolveOcrType(String raw) {
        if (!StringUtils.hasText(raw)) {
            return new OcrSelection(OcrType.GENERAL_BASIC, null);
        }
        String value = raw.trim().toLowerCase(Locale.ROOT).replace('-', '_');
        return switch (value) {
            case "general", "general_basic", "basic_general", "text" ->
                    new OcrSelection(OcrType.GENERAL_BASIC, null);
            case "accurate", "accurate_basic", "general_accurate" ->
                    new OcrSelection(OcrType.ACCURATE_BASIC, null);
            case "idcard", "id_card" -> new OcrSelection(OcrType.IDCARD, null);
            case "id_card_front" -> new OcrSelection(OcrType.IDCARD, "front");
            case "id_card_back" -> new OcrSelection(OcrType.IDCARD, "back");
            case "bankcard", "bank_card" -> new OcrSelection(OcrType.BANKCARD, null);
            case "vat_invoice", "invoice" -> new OcrSelection(OcrType.VAT_INVOICE, null);
            case "business_license", "businesslicense" -> new OcrSelection(OcrType.BUSINESS_LICENSE, null);
            case "driving_license", "drivinglicense" -> new OcrSelection(OcrType.DRIVING_LICENSE, null);
            case "vehicle_license", "vehiclelicense" -> new OcrSelection(OcrType.VEHICLE_LICENSE, null);
            default -> throw new IllegalArgumentException("不支持的 ocrType: " + raw
                    + "，可选值: general_basic, accurate_basic, idcard, bankcard, vat_invoice, "
                    + "business_license, driving_license, vehicle_license");
        };
    }

    static String resolveSide(String raw) {
        if (!StringUtils.hasText(raw)) {
            return "front";
        }
        String value = raw.trim().toLowerCase(Locale.ROOT);
        if ("front".equals(value) || "back".equals(value)) {
            return value;
        }
        throw new IllegalArgumentException("side 仅支持 front 或 back，当前值: " + raw);
    }

    static String resolveLanguageType(String raw) {
        if (!StringUtils.hasText(raw)) {
            return "CHN_ENG";
        }
        String value = raw.trim().toUpperCase(Locale.ROOT);
        if (LANGUAGE_TYPES.contains(value)) {
            return value;
        }
        throw new IllegalArgumentException("不支持的 languageType: " + raw + "，可选值: "
                + String.join(", ", LANGUAGE_TYPES));
    }

    // ---------------------------------------------------------------- 凭据

    private CredentialRef resolveCredential(String rawCredentialId) {
        if (StringUtils.hasText(rawCredentialId)) {
            long id;
            try {
                id = Long.parseLong(rawCredentialId.trim());
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("credentialId 必须是数字: " + rawCredentialId);
            }
            CredentialsVO.Details details = credentialsService.details(id);
            if (details == null) {
                throw new IllegalArgumentException("凭据不存在: " + rawCredentialId);
            }
            if (details.getType() != CredentialsType.baidu_ocr) {
                throw new IllegalArgumentException("凭据「" + details.getName() + "」不是百度OCR类型（当前类型: "
                        + details.getType() + "）");
            }
            return new CredentialRef(String.valueOf(id), details.getName());
        }

        CredentialsVO.PageQuery query = new CredentialsVO.PageQuery();
        query.setType(CredentialsType.baidu_ocr);
        Page<CredentialsEntity> page = credentialsService.findPage(query, PageRequest.of(0, 20));
        List<CredentialsEntity> credentials = page.getContent();
        if (credentials.isEmpty()) {
            throw new IllegalArgumentException(
                    "系统中没有百度OCR凭据，请先在「凭据管理」中新增类型为 baidu_ocr 的凭据（apiKey、secretKey）");
        }
        if (credentials.size() > 1) {
            String options = credentials.stream()
                    .map(entity -> entity.getName() + "(" + entity.getId() + ")")
                    .collect(Collectors.joining("、"));
            throw new IllegalArgumentException("存在多个百度OCR凭据，请通过 credentialId 指定要使用的凭据: " + options);
        }
        CredentialsEntity entity = credentials.get(0);
        return new CredentialRef(String.valueOf(entity.getId()), entity.getName());
    }

    private OcrCredential loadCredential(String credentialId) {
        OcrCredential credential = credentialsManager.getOcrCredential(credentialId);
        if (credential == null) {
            throw new IllegalArgumentException("无法加载百度OCR凭据: " + credentialId);
        }
        if (!StringUtils.hasText(credential.getApiKey()) || !StringUtils.hasText(credential.getSecretKey())) {
            throw new IllegalArgumentException("百度OCR凭据「" + credentialId + "」缺少 apiKey 或 secretKey，请在凭据管理中补充");
        }
        if (credential.getClient() == null) {
            throw new IllegalArgumentException("无法创建百度OCR客户端，请检查凭据配置");
        }
        return credential;
    }

    // ---------------------------------------------------------------- 图片

    private ImagePayload resolveImage(Map<String, Object> args) {
        Long fileId = McpResponseConverter.getLongParam(args, "fileId");
        if (fileId != null) {
            return fromAttachment(fileId);
        }
        String imageUrl = McpResponseConverter.getStringParam(args, "imageUrl");
        if (StringUtils.hasText(imageUrl)) {
            return fromUrl(imageUrl.trim());
        }
        String base64 = McpResponseConverter.getStringParam(args, "imageBase64");
        if (!StringUtils.hasText(base64)) {
            base64 = McpResponseConverter.getStringParam(args, "imageData");
        }
        if (StringUtils.hasText(base64)) {
            return fromBase64(base64);
        }
        throw new IllegalArgumentException(
                "缺少图片参数：请提供 fileId（会话图片附件ID，推荐）、imageUrl 或 imageBase64 之一");
    }

    private ImagePayload fromAttachment(Long fileId) {
        String sessionId = SessionContext.getSessionId();
        if (!StringUtils.hasText(sessionId)) {
            throw new IllegalArgumentException(
                    "fileId 仅在聊天会话中可用；外部 MCP 调用请改用 imageUrl 或 imageBase64");
        }
        ChatAttachmentEntity entity = attachmentRepository.findById(fileId).orElse(null);
        if (entity == null || !sessionId.equals(entity.getSessionId())
                || !UserContext.canAccessOwner(entity.getOwnerId())) {
            throw new IllegalArgumentException("无法读取 fileId=" + fileId
                    + " 对应的图片：文件不存在或不属于当前会话");
        }
        String mimeType = entity.getMimeType();
        if (mimeType == null || !mimeType.startsWith(FileMimeTypes.IMAGE_PREFIX)) {
            throw new IllegalArgumentException("fileId=" + fileId + " 不是图片附件（mimeType=" + mimeType + "）");
        }
        try {
            Path path = PathSafety.resolveWithin(ruleProperties.getAttachmentPath(), entity.getStoragePath());
            if (!Files.isRegularFile(path)) {
                throw new IllegalArgumentException("fileId=" + fileId + " 对应的附件文件不存在");
            }
            if (Files.size(path) > MAX_IMAGE_BYTES) {
                throw new IllegalArgumentException("图片大小超过 3MB 限制，请压缩后再试");
            }
            return buildPayload(Files.readAllBytes(path), "fileId");
        } catch (IOException e) {
            throw new IllegalArgumentException("读取 fileId=" + fileId + " 附件失败: " + e.getMessage());
        }
    }

    private ImagePayload fromUrl(String imageUrl) {
        if (!imageUrl.startsWith("http://") && !imageUrl.startsWith("https://")) {
            throw new IllegalArgumentException("imageUrl 必须以 http:// 或 https:// 开头");
        }
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        HttpCallResult result;
        try {
            result = HttpCallUtil.executeStreaming(
                    HttpMethod.GET, imageUrl, null, null, null,
                    new TimeoutOptions(3000, 10000),
                    (InputStream inputStream, ResponseEntity<Resource> response) -> {
                        try {
                            long contentLength = response.getHeaders().getContentLength();
                            if (contentLength > MAX_IMAGE_BYTES) {
                                throw new ImageTooLargeException();
                            }
                            byte[] chunk = new byte[BUFFER_SIZE];
                            int read;
                            long total = 0;
                            while ((read = inputStream.read(chunk)) != -1) {
                                total += read;
                                if (total > MAX_IMAGE_BYTES) {
                                    throw new ImageTooLargeException();
                                }
                                buffer.write(chunk, 0, read);
                            }
                        } catch (IOException e) {
                            throw new IllegalStateException("读取图片流失败", e);
                        }
                    });
        } catch (HttpCallException e) {
            Throwable cause = e.getCause();
            while (cause != null) {
                if (cause instanceof ImageTooLargeException) {
                    throw new IllegalArgumentException("图片大小超过 3MB 限制，请压缩后再试");
                }
                cause = cause.getCause();
            }
            throw new IllegalArgumentException("下载图片失败: " + e.getMessage());
        }
        if (!result.is2xx()) {
            throw new IllegalArgumentException("下载图片失败，HTTP 状态码: " + result.getStatusCode());
        }
        if (buffer.size() == 0) {
            throw new IllegalArgumentException("下载图片失败：响应内容为空");
        }
        return buildPayload(buffer.toByteArray(), "imageUrl");
    }

    private ImagePayload fromBase64(String raw) {
        byte[] bytes = Base64.getDecoder().decode(normalizeBase64(raw));
        return buildPayload(bytes, "imageBase64");
    }

    static String normalizeBase64(String raw) {
        if (!StringUtils.hasText(raw)) {
            throw new IllegalArgumentException("imageBase64 不能为空");
        }
        String value = raw.trim();
        if (value.regionMatches(true, 0, "data:", 0, 5)) {
            int comma = value.indexOf(',');
            if (comma < 0) {
                throw new IllegalArgumentException("imageBase64 的 data URI 格式不正确，缺少逗号分隔符");
            }
            if (!value.substring(0, comma).toLowerCase(Locale.ROOT).contains("base64")) {
                throw new IllegalArgumentException("imageBase64 仅支持 Base64 编码的 data URI");
            }
            value = value.substring(comma + 1);
        }
        value = WHITESPACE.matcher(value).replaceAll("");
        value = value.replace('-', '+').replace('_', '/');
        if (value.length() > MAX_BASE64_CHARS) {
            throw new IllegalArgumentException("图片过大：Base64 编码超过限制，请压缩图片后再试");
        }
        int remainder = value.length() % 4;
        if (remainder == 1) {
            throw new IllegalArgumentException("imageBase64 不是合法的 Base64 数据");
        }
        if (remainder > 0) {
            value = value + "=".repeat(4 - remainder);
        }
        try {
            Base64.getDecoder().decode(value);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("imageBase64 不是合法的 Base64 数据");
        }
        return value;
    }

    static String detectImageFormat(byte[] bytes) {
        if (bytes.length >= 3
                && (bytes[0] & 0xFF) == 0xFF
                && (bytes[1] & 0xFF) == 0xD8
                && (bytes[2] & 0xFF) == 0xFF) {
            return "JPEG";
        }
        if (bytes.length >= 4
                && (bytes[0] & 0xFF) == 0x89
                && bytes[1] == 'P' && bytes[2] == 'N' && bytes[3] == 'G') {
            return "PNG";
        }
        if (bytes.length >= 2 && bytes[0] == 'B' && bytes[1] == 'M') {
            return "BMP";
        }
        return null;
    }

    private static ImagePayload buildPayload(byte[] bytes, String source) {
        if (bytes.length == 0) {
            throw new IllegalArgumentException("图片内容为空");
        }
        if (bytes.length > MAX_IMAGE_BYTES) {
            throw new IllegalArgumentException("图片大小超过 3MB 限制，请压缩后再试");
        }
        String format = detectImageFormat(bytes);
        if (format == null) {
            throw new IllegalArgumentException("不支持的图片格式，仅支持 JPEG/PNG/BMP");
        }
        String base64 = Base64.getEncoder().encodeToString(bytes);
        long urlEncodedLength = base64.length();
        for (int i = 0; i < base64.length(); i++) {
            char c = base64.charAt(i);
            if (c == '+' || c == '/' || c == '=') {
                urlEncodedLength += 2;
            }
        }
        if (urlEncodedLength > MAX_URL_ENCODED_LENGTH) {
            throw new IllegalArgumentException(
                    "图片过大：Base64 编码并 URL 编码后超过百度 OCR 4MB 限制，请压缩图片后再试");
        }
        return new ImagePayload(bytes, source, format);
    }

    private static class ImageTooLargeException extends RuntimeException {
    }

    // ---------------------------------------------------------------- OCR 调用

    private JSONObject callWithRetry(OcrType type, String side, String languageType,
                                     boolean detectDirection, boolean detectLanguage,
                                     byte[] imageBytes, String credentialId, OcrCredential credential) {
        JSONObject result = callOcr(type, side, languageType, detectDirection, detectLanguage,
                imageBytes, credential.getClient());
        if (isTokenError(result)) {
            log.warn("baidu_ocr access token 失效，刷新客户端后重试一次: credentialId={}", credentialId);
            ocrClientManager.invalidate(credentialId);
            OcrCredential refreshed = credentialsManager.getOcrCredential(credentialId);
            if (refreshed == null || refreshed.getClient() == null) {
                throw new IllegalArgumentException("百度OCR凭据失效，且无法重新创建客户端，请检查凭据配置");
            }
            result = callOcr(type, side, languageType, detectDirection, detectLanguage,
                    imageBytes, refreshed.getClient());
        }
        return result;
    }

    /**
     * 必须使用 byte[] 重载：SDK 的 String 重载会把参数当作本地图片路径，
     * 传 Base64 字符串会直接返回 SDK102（read image file error）。
     */
    private static JSONObject callOcr(OcrType type, String side, String languageType,
                                      boolean detectDirection, boolean detectLanguage,
                                      byte[] imageBytes, AipOcr client) {
        HashMap<String, String> options = new HashMap<>();
        return switch (type) {
            case GENERAL_BASIC -> {
                options.put("language_type", languageType);
                options.put("detect_direction", String.valueOf(detectDirection));
                options.put("detect_language", String.valueOf(detectLanguage));
                yield client.basicGeneral(imageBytes, options);
            }
            case ACCURATE_BASIC -> {
                options.put("language_type", languageType);
                options.put("detect_direction", String.valueOf(detectDirection));
                yield client.accurateGeneral(imageBytes, options);
            }
            case IDCARD -> {
                options.put("detect_direction", String.valueOf(detectDirection));
                yield client.idcard(imageBytes, side, options);
            }
            case BANKCARD -> client.bankcard(imageBytes, options);
            case VAT_INVOICE -> client.vatInvoice(imageBytes, options);
            case BUSINESS_LICENSE -> client.businessLicense(imageBytes, options);
            case DRIVING_LICENSE -> {
                options.put("driving_license_side", side);
                yield client.drivingLicense(imageBytes, options);
            }
            case VEHICLE_LICENSE -> {
                options.put("vehicle_license_side", side);
                yield client.vehicleLicense(imageBytes, options);
            }
        };
    }

    static boolean isTokenError(JSONObject result) {
        String code = result.optString("error_code", "");
        return "110".equals(code) || "111".equals(code);
    }

    static String mapError(JSONObject result) {
        String code = result.optString("error_code", "");
        String message = result.optString("error_msg", Messages.UNKNOWN_ERROR);
        String hint = switch (code) {
            case "110", "111" -> "百度OCR access token 无效或已过期，请检查凭据中的 apiKey/secretKey 是否正确";
            case "17" -> "百度OCR 每日请求量已用完";
            case "18" -> "百度OCR 请求 QPS 超限，请稍后重试";
            case "19" -> "百度OCR 请求总量超限";
            case "6" -> "百度OCR 权限不足，请确认应用已开通该识别接口";
            case "100" -> "百度OCR 参数错误";
            case "216200" -> "图片为空或无法读取";
            case "216201" -> "图片格式不支持，仅支持 JPEG/PNG/BMP";
            case "216202" -> "图片大小超出限制，请压缩后再试";
            case "216203" -> "图片解码失败，请更换图片";
            case "282000" -> "百度OCR 服务内部错误，请稍后重试";
            default -> null;
        };
        if (hint != null) {
            return hint + "（error_code=" + code + ", error_msg=" + message + "）";
        }
        return "百度OCR 调用失败: " + message + "（error_code=" + code + "）";
    }

    // ---------------------------------------------------------------- 结果解析

    static Map<String, Object> parseResult(String ocrType, JSONObject result) {
        OcrType type = OcrType.fromCode(ocrType);
        Map<String, Object> parsed = new LinkedHashMap<>();
        parsed.put("resultKind", type.text ? "text" : "structured");

        if (result.has("direction")) {
            parsed.put("direction", result.optInt("direction"));
        }
        if (result.has("image_status")) {
            parsed.put("imageStatus", result.optString("image_status"));
        }
        if (result.has("risk_type")) {
            parsed.put("riskType", result.optString("risk_type"));
        }
        Object logId = result.opt("log_id");
        if (logId != null) {
            parsed.put("logId", String.valueOf(logId));
        }

        Map<String, String> fields = new LinkedHashMap<>();
        List<String> lines = new ArrayList<>();

        JSONArray wordsArray = result.optJSONArray("words_result");
        JSONObject wordsObject = result.optJSONObject("words_result");
        JSONObject resultObject = result.optJSONObject("result");
        if (wordsArray != null) {
            for (int i = 0; i < wordsArray.length(); i++) {
                Object item = wordsArray.opt(i);
                if (item instanceof JSONObject object) {
                    Object words = object.opt("words");
                    if (words != null) {
                        lines.add(String.valueOf(words));
                    }
                } else if (item != null) {
                    lines.add(String.valueOf(item));
                }
            }
        } else if (wordsObject != null) {
            appendFields(wordsObject, fields, lines);
        } else if (resultObject != null) {
            appendFields(resultObject, fields, lines);
        }

        String fullText = String.join("\n", lines);
        boolean truncated = fullText.length() > MAX_FULL_TEXT_LENGTH;
        parsed.put("fullText", truncated ? fullText.substring(0, MAX_FULL_TEXT_LENGTH) : fullText);
        parsed.put("fullTextLength", fullText.length());
        parsed.put("truncated", truncated);
        parsed.put("empty", fullText.isBlank() && fields.values().stream().allMatch(String::isBlank));
        parsed.put("lineCount", lines.size());
        if (!type.text) {
            parsed.put("fields", fields);
            parsed.put("fieldCount", fields.size());
        }
        return parsed;
    }

    private static void appendFields(JSONObject object, Map<String, String> fields, List<String> lines) {
        for (String key : object.keySet()) {
            String value = valueToString(object.opt(key));
            fields.put(key, value);
            if (!value.isBlank()) {
                lines.add(key + ": " + value);
            }
        }
    }

    private static String valueToString(Object value) {
        if (value == null || value == JSONObject.NULL) {
            return "";
        }
        if (value instanceof JSONArray array) {
            List<String> parts = new ArrayList<>();
            for (int i = 0; i < array.length(); i++) {
                Object item = array.opt(i);
                if (item instanceof JSONObject object) {
                    Object word = object.opt("word");
                    if (word == null) {
                        word = object.opt("words");
                    }
                    parts.add(word != null ? String.valueOf(word) : object.toString());
                } else if (item != null && item != JSONObject.NULL) {
                    parts.add(String.valueOf(item));
                }
            }
            return String.join("；", parts);
        }
        if (value instanceof JSONObject object) {
            Object word = object.opt("words");
            if (word == null) {
                word = object.opt("word");
            }
            return word != null ? String.valueOf(word) : object.toString();
        }
        return String.valueOf(value);
    }
}
