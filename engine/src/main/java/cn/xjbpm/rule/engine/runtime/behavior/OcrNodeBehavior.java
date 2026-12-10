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

import cn.xjbpm.rule.common.utils.VariableUtils;
import cn.xjbpm.rule.common.utils.http.HttpCallException;
import cn.xjbpm.rule.common.utils.http.HttpCallResult;
import cn.xjbpm.rule.common.utils.http.HttpCallUtil;
import cn.xjbpm.rule.common.utils.http.TimeoutOptions;
import cn.xjbpm.rule.engine.definition.model.nodes.OcrNode;
import cn.xjbpm.rule.engine.definition.model.nodes.OcrNode.ImageSource;
import cn.xjbpm.rule.engine.definition.model.nodes.OcrNode.OcrType;
import cn.xjbpm.rule.engine.runtime.model.FlowContext;
import cn.xjbpm.rule.engine.runtime.model.credentials.OcrCredential;
import com.baidu.aip.ocr.AipOcr;
import lombok.extern.slf4j.Slf4j;
import org.json.JSONArray;
import org.json.JSONObject;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * OCR识别节点行为处理器
 * 支持百度OCR文字识别服务
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
public class OcrNodeBehavior implements NodeBehavior {

    private static final int MAX_IMAGE_BYTES = 3_000_000;
    private static final int BUFFER_SIZE = 8192;
    private static final Pattern WHITESPACE = Pattern.compile("\\s+");

    private final OcrNode node;

    public OcrNodeBehavior(OcrNode node) {
        this.node = node;
    }

    @Override
    public void execution(FlowContext context) throws Exception {
        log.info("执行OCR识别节点: {}, 类型: {}", node.getName(), node.getOcrType());

        OcrCredential credential = context.getEngineServices()
                .getCredentialsManager()
                .getOcrCredential(node.getCredentialId());

        String imageData = getImageData(context);

        AipOcr client = credential.getClient();

        JSONObject result = executeOcr(client, imageData);

        if (result.has("error_code")) {
            String errorCode = result.optString("error_code", "");
            String errorMsg = result.optString("error_msg", "未知错误");
            log.error("OCR识别失败: errorCode={}, errorMsg={}", errorCode, errorMsg);
            throw new RuntimeException("OCR识别失败: " + errorMsg);
        }

        Map<String, Object> resultMap = parseResult(result);

        String outputVar = getOutputVariable();
        VariableUtils.setPathVariableByValue(outputVar, resultMap, context.getVariable());
        context.setNodeOutput(node.getId(), resultMap);

        if (context.isDebugModel()) {
            context.addTraceLog(node.getId(), "OCR识别完成: {}",
                    new Object[]{node.getOcrType().name()});
        }
    }

    /**
     * 获取图像数据
     */
    private String getImageData(FlowContext context) {
        switch (node.getImageSource()) {
            case BASE64:
                return node.getImageData();
            case URL:
                return node.getImageUrl();
            case VARIABLE:
                Object value = VariableUtils.getByPathVariable(
                        node.getImageData(), context.getVariable());
                return value != null ? value.toString() : null;
            default:
                return node.getImageData();
        }
    }

    /**
     * 执行OCR识别。
     * <p>
     * SDK 的 String 重载会把参数当作本地图片路径，传 Base64 会直接返回 SDK102，
     * 因此非 URL 场景一律使用 byte[] 重载；URL 场景优先使用 Url 接口，
     * 无 Url 接口的类型（银行卡、发票、表格、营业执照）先下载图片再走 byte[] 重载。
     */
    private JSONObject executeOcr(AipOcr client, String imageData) {
        HashMap<String, String> options = new HashMap<>();
        options.put("language_type", node.getLanguageType());
        options.put("detect_direction", String.valueOf(node.isDetectDirection()));
        options.put("detect_language", String.valueOf(node.isDetectLanguage()));
        boolean urlSource = node.getImageSource() == ImageSource.URL;

        switch (node.getOcrType()) {
            case GENERAL_BASIC:
                return urlSource
                        ? client.basicGeneralUrl(imageData, options)
                        : client.basicGeneral(resolveImageBytes(imageData), options);
            case GENERAL_ACCURATE:
                return urlSource
                        ? client.accurateGeneralUrl(imageData, options)
                        : client.accurateGeneral(resolveImageBytes(imageData), options);
            case GENERAL_ENHANCED:
                return urlSource
                        ? client.enhancedGeneralUrl(imageData, options)
                        : client.enhancedGeneral(resolveImageBytes(imageData), options);
            case ID_CARD_FRONT:
                return urlSource
                        ? client.idcardUrl(imageData, "front", options)
                        : client.idcard(resolveImageBytes(imageData), "front", options);
            case ID_CARD_BACK:
                return urlSource
                        ? client.idcardUrl(imageData, "back", options)
                        : client.idcard(resolveImageBytes(imageData), "back", options);
            case BANK_CARD:
                return client.bankcard(resolveImageBytes(imageData), options);
            case INVOICE:
                return client.vatInvoice(resolveImageBytes(imageData), options);
            case TABLE:
                return client.tableRecognitionAsync(resolveImageBytes(imageData), options);
            case DRIVING_LICENSE:
                return urlSource
                        ? client.drivingLicenseUrl(imageData, options)
                        : client.drivingLicense(resolveImageBytes(imageData), options);
            case VEHICLE_LICENSE:
                return urlSource
                        ? client.vehicleLicenseUrl(imageData, options)
                        : client.vehicleLicense(resolveImageBytes(imageData), options);
            case BUSINESS_LICENSE:
                return client.businessLicense(resolveImageBytes(imageData), options);
            default:
                return client.basicGeneral(resolveImageBytes(imageData), options);
        }
    }

    private byte[] resolveImageBytes(String imageData) {
        if (node.getImageSource() == ImageSource.URL) {
            return downloadImage(imageData);
        }
        return decodeBase64Image(imageData);
    }

    private static byte[] decodeBase64Image(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("OCR 图片数据为空");
        }
        String value = raw.trim();
        if (value.regionMatches(true, 0, "data:", 0, 5)) {
            int comma = value.indexOf(',');
            if (comma < 0) {
                throw new IllegalArgumentException("OCR 图片 data URI 格式不正确，缺少逗号分隔符");
            }
            value = value.substring(comma + 1);
        }
        value = WHITESPACE.matcher(value).replaceAll("").replace('-', '+').replace('_', '/');
        int remainder = value.length() % 4;
        if (remainder == 1) {
            throw new IllegalArgumentException("OCR 图片不是合法的 Base64 数据");
        }
        if (remainder > 0) {
            value = value + "=".repeat(4 - remainder);
        }
        try {
            return Base64.getDecoder().decode(value);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("OCR 图片不是合法的 Base64 数据");
        }
    }

    private static byte[] downloadImage(String imageUrl) {
        if (imageUrl == null || imageUrl.isBlank()) {
            throw new IllegalArgumentException("OCR 图片 URL 为空");
        }
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        HttpCallResult result;
        try {
            result = HttpCallUtil.executeStreaming(
                    HttpMethod.GET, imageUrl.trim(), null, null, null,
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
                            throw new IllegalStateException("读取 OCR 图片流失败", e);
                        }
                    });
        } catch (HttpCallException e) {
            Throwable cause = e.getCause();
            while (cause != null) {
                if (cause instanceof ImageTooLargeException) {
                    throw new IllegalArgumentException("OCR 图片大小超过 3MB 限制，请压缩后再试");
                }
                cause = cause.getCause();
            }
            throw new IllegalArgumentException("下载 OCR 图片失败: " + e.getMessage());
        }
        if (!result.is2xx()) {
            throw new IllegalArgumentException("下载 OCR 图片失败，HTTP 状态码: " + result.getStatusCode());
        }
        if (buffer.size() == 0) {
            throw new IllegalArgumentException("下载 OCR 图片失败：响应内容为空");
        }
        return buffer.toByteArray();
    }

    private static class ImageTooLargeException extends RuntimeException {
    }

    /**
     * 解析识别结果。
     * <p>
     * 通用文字识别返回 words_result 数组；身份证、银行卡、发票、营业执照等
     * 返回 words_result 对象（银行卡为 result 对象），需分别处理。
     */
    private Map<String, Object> parseResult(JSONObject result) {
        Map<String, Object> resultMap = new HashMap<>();
        resultMap.put("rawResult", result.toString());
        resultMap.put("ocrType", node.getOcrType().name());

        if (result.has("direction")) {
            resultMap.put("direction", result.optInt("direction"));
        }
        if (result.has("image_status")) {
            resultMap.put("imageStatus", result.optString("image_status"));
        }
        if (result.has("risk_type")) {
            resultMap.put("riskType", result.optString("risk_type"));
        }

        JSONArray wordsArray = result.optJSONArray("words_result");
        JSONObject wordsObject = result.optJSONObject("words_result");
        JSONObject bankResult = result.optJSONObject("result");

        if (wordsArray != null) {
            List<String> words = new ArrayList<>();
            for (int i = 0; i < wordsArray.length(); i++) {
                JSONObject item = wordsArray.optJSONObject(i);
                if (item != null && item.has("words")) {
                    words.add(item.optString("words"));
                }
            }
            resultMap.put("words", words);
            resultMap.put("fullText", String.join("\n", words));
            resultMap.put("wordsCount", words.size());
            return resultMap;
        }

        JSONObject structured = wordsObject != null ? wordsObject : bankResult;
        if (structured != null) {
            Map<String, String> fields = new LinkedHashMap<>();
            List<String> lines = new ArrayList<>();
            for (String key : structured.keySet()) {
                String value = valueToString(structured.opt(key));
                fields.put(key, value);
                if (!value.isBlank()) {
                    lines.add(key + ": " + value);
                }
            }
            resultMap.put("fields", fields);
            resultMap.put("fieldCount", fields.size());
            resultMap.put("fullText", String.join("\n", lines));
            if (node.getOcrType() == OcrType.ID_CARD_FRONT || node.getOcrType() == OcrType.ID_CARD_BACK) {
                resultMap.put("idCardInfo", fields);
            }
        }
        return resultMap;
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

    /**
     * 获取输出变量路径
     */
    private String getOutputVariable() {
        String outputVar = node.getOutputVariable();
        if (outputVar == null || outputVar.isEmpty()) {
            return "ocrResult";
        }
        return outputVar;
    }
}
