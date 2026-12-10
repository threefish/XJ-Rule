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


package cn.xjbpm.rule.utils;

import java.util.*;

/**
 * 敏感数据处理工具类
 *
 * @author 黄川 huchuc@vip.qq.com
 */
public class SensitiveDataUtil {

    private static final String MASK_PATTERN = "******";

    /**
     * 固定敏感字段（已去除分隔符的小写名），这些字段本身不是密钥，但属于连接身份信息
     */
    private static final Set<String> SENSITIVE_KEYS = Set.of(
            "key", "value", "username", "host", "merchantserialnumber"
    );

    /**
     * 敏感字段关键字：凭据类型随前端表单扩展，不能只靠精确名单，
     * 否则 secretKey/appSecret/clientSecret/accessKey 这类字段会原样返回。
     */
    private static final String[] SENSITIVE_KEYWORDS = {
            "password", "passwd", "passphrase", "secret",
            "privatekey", "apikey", "accesskey", "aeskey",
            "apiv3key", "accesstoken", "credential", "token"
    };

    /**
     * 对 Map 中的敏感信息进行脱敏处理
     *
     * @param authDataMap 原始数据
     * @return 脱敏后的新 Map
     */
    public static Map<String, Object> maskSensitiveData(Map<String, Object> authDataMap) {
        if (authDataMap == null) {
            return null;
        }

        Map<String, Object> maskedMap = new LinkedHashMap<>();

        authDataMap.forEach((key, value) -> {
            if (key != null && isSensitiveKey(key)) {
                maskedMap.put(key, maskValue(value));
            } else {
                maskedMap.put(key, value);
            }
        });

        return maskedMap;
    }

    /**
     * 判断 Key 是否属于敏感字段：先归一化（忽略大小写与 _ - 空格 等分隔符），
     * 再按固定名单与关键字匹配，避免新增字段命名变体绕过脱敏
     */
    private static boolean isSensitiveKey(String key) {
        if (key == null) {
            return false;
        }
        String normalized = normalize(key);
        if (SENSITIVE_KEYS.contains(normalized)) {
            return true;
        }
        for (String keyword : SENSITIVE_KEYWORDS) {
            if (normalized.contains(keyword)) {
                return true;
            }
        }
        return false;
    }

    private static String normalize(String key) {
        return key.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
    }

    /**
     * 敏感值一律整体掩码，不保留任何明文片段，避免响应体可被拼凑出部分密钥
     */
    private static Object maskValue(Object value) {
        return value == null ? null : MASK_PATTERN;
    }

    /**
     * 判断值是否为脱敏后的值
     *
     * @param value 待检测的值
     * @return 是否为脱敏值
     */
    public static boolean isMaskedValue(Object value) {
        if (value == null) {
            return false;
        }
        String strValue = String.valueOf(value);
        return strValue.contains(MASK_PATTERN);
    }

    /**
     * 智能合并新旧数据
     * 对于敏感字段，如果新值是脱敏值则保留旧值，否则使用新值
     * 对于非敏感字段，直接使用新值
     *
     * @param oldData 旧数据（原始明文）
     * @param newData 新数据（可能包含脱敏值）
     * @return 合并后的数据
     */
    public static Map<String, Object> mergeAuthData(Map<String, Object> oldData, Map<String, Object> newData) {
        if (oldData == null && newData == null) {
            return new LinkedHashMap<>();
        }
        if (oldData == null) {
            return new LinkedHashMap<>(newData);
        }
        if (newData == null) {
            return new LinkedHashMap<>(oldData);
        }

        Map<String, Object> result = new LinkedHashMap<>();

        Set<String> allKeys = new LinkedHashSet<>();
        allKeys.addAll(oldData.keySet());
        allKeys.addAll(newData.keySet());

        for (String key : allKeys) {
            Object oldValue = oldData.get(key);
            Object newValue = newData.get(key);

            if (isSensitiveKey(key)) {
                if (newValue == null) {
                    result.put(key, null);
                } else if (isMaskedValue(newValue)) {
                    result.put(key, oldValue);
                } else {
                    result.put(key, newValue);
                }
            } else {
                result.put(key, newValue != null ? newValue : oldValue);
            }
        }
        return result;
    }
}
