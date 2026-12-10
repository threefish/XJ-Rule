/**
 * Copyright 2025 threefish.
 * <p>
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 * <p>
 * http://www.apache.org/licenses/LICENSE-2.0
 */
package cn.xjbpm.rule.service;

import cn.xjbpm.rule.properties.SiteProperties;
import cn.xjbpm.rule.repository.entity.SiteEntity;
import cn.xjbpm.rule.vo.SiteDataVO;
import cn.xjbpm.rule.vo.SiteVO;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * 站点表单定义（{@code forms.json}）读写与提交载荷校验
 * <p>
 * 定义仍然遵循"站点元数据以磁盘为唯一真源"：写在站点目录里的 {@code forms.json}，
 * 既能在文件编辑器里直接改，也能被 AI 用工具改，不新增数据库列。
 * 站点没有 forms.json 就等于没开数据收集，提交接口一律 404。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SiteFormService {

    public static final String FORMS_FILE = "forms.json";

    /** 一个站点最多几个表单 */
    private static final int MAX_FORMS = 20;
    /** 一个表单最多几个字段 */
    private static final int MAX_FIELDS = 30;
    /** forms.json 最大字节数，解析成本要可控 */
    private static final long MAX_FORMS_BYTES = 128 * 1024L;
    /** 单条正则匹配的最长耗时，公开接口不能被一个灾难性回溯拖死 */
    private static final long PATTERN_TIMEOUT_MS = 200L;
    private static final int MAX_PATTERN_LENGTH = 64;

    /** 字段名会被拼进 json 路径表达式，所以只允许安全标识符，这是统计侧白名单的地基 */
    private static final Pattern FIELD_NAME = Pattern.compile("^[A-Za-z][A-Za-z0-9_]{0,31}$");
    private static final Pattern FORM_KEY = Pattern.compile("^[a-z][a-z0-9_-]{0,31}$");
    private static final Pattern EMAIL = Pattern.compile("^[^@\\s]+@[^@\\s]+\\.[A-Za-z]{2,}$");

    private static final Set<String> FIELD_TYPES = Set.of(
            "text", "textarea", "number", "select", "checkbox", "date", "email");

    private final SiteProperties siteProperties;
    private final SiteService siteService;
    private final SiteFileService siteFileService;
    private final ObjectMapper objectMapper;

    /** 解析结果按 (修改时间, 体积) 失效，提交链路上每个请求都要读一次定义，不能每次都重新解析 */
    private final Map<String, Cached> cache = new ConcurrentHashMap<>();
    private final Map<String, Pattern> patternCache = new ConcurrentHashMap<>();

    /**
     * 站点已定义的表单；没有 forms.json 返回空列表，不报错
     */
    public List<SiteDataVO.FormDef> forms(SiteEntity site) {
        return load(site).forms();
    }

    public SiteDataVO.FormDef findForm(SiteEntity site, String formKey) {
        if (!StringUtils.hasText(formKey)) {
            return null;
        }
        String key = formKey.trim();
        return load(site).forms().stream().filter(f -> key.equals(f.getKey())).findFirst().orElse(null);
    }

    /**
     * 新增或按 key 覆盖一个表单定义，写盘走 {@link SiteFileService#write} 以复用同一套原子写与配额。
     * forms.json 是站点内可托管文件，定义里不放任何密钥——它本来就能被公开访问。
     */
    public SiteVO.FileItem saveForm(SiteEntity site, SiteDataVO.FormDef form, Long lastModifiedMillis) {
        SiteDataVO.FormDef incoming = requireValidForm(form);
        List<SiteDataVO.FormDef> forms = new ArrayList<>(load(site).forms());
        int index = -1;
        for (int i = 0; i < forms.size(); i++) {
            if (incoming.getKey().equals(forms.get(i).getKey())) {
                index = i;
                break;
            }
        }
        if (index < 0) {
            if (forms.size() >= MAX_FORMS) {
                throw new IllegalArgumentException("站点表单数量已达上限 " + MAX_FORMS);
            }
            forms.add(incoming);
        } else {
            forms.set(index, incoming);
        }
        SiteDataVO.FormsFile next = new SiteDataVO.FormsFile();
        next.setForms(forms);
        String json = toJson(next);
        SiteVO.FileItem item = siteFileService.write(site, FORMS_FILE, json, lastModifiedMillis);
        cache.remove(site.getSiteKey());
        log.info("站点表单定义写入: siteKey={}, formKey={}, fields={}, 位置={}",
                site.getSiteKey(), incoming.getKey(), incoming.getFields().size(), index < 0 ? "新增" : "覆盖");
        return item;
    }

    /**
     * 删除一个表单定义。定义删了但 sqlite 里的历史数据保留，误删定义不该连带丢采集结果
     */
    public SiteVO.FileItem removeForm(SiteEntity site, String formKey, Long lastModifiedMillis) {
        List<SiteDataVO.FormDef> forms = new ArrayList<>(load(site).forms());
        boolean removed = forms.removeIf(f -> f.getKey().equals(formKey));
        if (!removed) {
            throw new IllegalArgumentException("表单不存在: " + formKey);
        }
        SiteDataVO.FormsFile next = new SiteDataVO.FormsFile();
        next.setForms(forms);
        SiteVO.FileItem item = siteFileService.write(site, FORMS_FILE, toJson(next), lastModifiedMillis);
        cache.remove(site.getSiteKey());
        log.info("站点表单定义移除: siteKey={}, formKey={}", site.getSiteKey(), formKey);
        return item;
    }

    /**
     * 按定义校验访客提交：未知字段直接丢弃、必填/长度/枚举/正则/区间逐项检查，
     * 返回按定义顺序排好的载荷（写库前唯一的形状来源）
     */
    public Map<String, Object> sanitize(SiteDataVO.FormDef form, Map<String, Object> raw) {
        Map<String, Object> source = raw == null ? Map.of() : raw;
        Map<String, Object> clean = new LinkedHashMap<>();
        int maxValueLength = siteProperties.getMaxFieldValueLength();
        for (SiteDataVO.FieldDef field : form.getFields()) {
            Object value = source.get(field.getName());
            Object checked = checkOne(field, value, maxValueLength);
            if (checked != null) {
                clean.put(field.getName(), checked);
            } else if (Boolean.TRUE.equals(field.getRequired())) {
                throw new IllegalArgumentException("请填写" + label(field));
            }
        }
        if (clean.isEmpty()) {
            throw new IllegalArgumentException("没有可保存的内容");
        }
        return clean;
    }

    private Object checkOne(SiteDataVO.FieldDef field, Object value, int maxValueLength) {
        String type = StringUtils.hasText(field.getType()) ? field.getType().trim().toLowerCase(Locale.ROOT) : "text";
        boolean blank = value == null || (value instanceof String text && text.isBlank());
        if (blank) {
            return null;
        }
        int maxLength = capLength(field, maxValueLength);
        switch (type) {
            case "number" -> {
                double number = toNumber(field, value);
                if (field.getMin() != null && number < field.getMin()) {
                    throw new IllegalArgumentException(label(field) + " 不能小于 " + trimNumber(field.getMin()));
                }
                if (field.getMax() != null && number > field.getMax()) {
                    throw new IllegalArgumentException(label(field) + " 不能大于 " + trimNumber(field.getMax()));
                }
                return number;
            }
            case "checkbox" -> {
                if (value instanceof Boolean bool) {
                    return bool;
                }
                String text = String.valueOf(value).trim().toLowerCase(Locale.ROOT);
                if (List.of("true", "1", "on", "yes", "y").contains(text)) {
                    return Boolean.TRUE;
                }
                if (List.of("false", "0", "off", "no", "n", "").contains(text)) {
                    return null;
                }
                throw new IllegalArgumentException(label(field) + " 只能是勾或未勾");
            }
            case "select" -> {
                String text = limit(plain(value), maxLength, field);
                List<String> options = field.getOptions();
                if (options == null || options.isEmpty()) {
                    return text;
                }
                if (!options.contains(text)) {
                    throw new IllegalArgumentException(label(field) + " 不是可选值");
                }
                return text;
            }
            case "date" -> {
                String text = limit(plain(value), maxLength == 0 ? 40 : maxLength, field);
                try {
                    LocalDate.parse(text);
                } catch (DateTimeParseException e) {
                    throw new IllegalArgumentException(label(field) + " 日期格式应为 yyyy-MM-dd");
                }
                return text;
            }
            case "email" -> {
                String text = limit(plain(value), maxLength, field);
                if (!EMAIL.matcher(text).matches()) {
                    throw new IllegalArgumentException(label(field) + " 邮箱格式不正确");
                }
                return text;
            }
            default -> {
                String text = limit(plain(value), maxLength, field);
                if (StringUtils.hasText(field.getPattern()) && !matches(field.getPattern(), text)) {
                    throw new IllegalArgumentException(label(field) + " 格式不正确");
                }
                return text;
            }
        }
    }

    private double toNumber(SiteDataVO.FieldDef field, Object value) {
        double number;
        if (value instanceof Number numeric) {
            number = numeric.doubleValue();
        } else {
            try {
                number = Double.parseDouble(String.valueOf(value).trim());
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException(label(field) + " 必须是数字");
            }
        }
        if (!Double.isFinite(number)) {
            throw new IllegalArgumentException(label(field) + " 必须是数字");
        }
        return number;
    }

    private int capLength(SiteDataVO.FieldDef field, int maxValueLength) {
        int declared = field.getMaxLength() == null ? 0 : field.getMaxLength();
        if (declared <= 0) {
            return "textarea".equalsIgnoreCase(field.getType()) ? 5000 : 200;
        }
        return Math.min(declared, maxValueLength);
    }

    private String limit(String text, int maxLength, SiteDataVO.FieldDef field) {
        if (maxLength > 0 && text.length() > maxLength) {
            throw new IllegalArgumentException(label(field) + " 不能超过 " + maxLength + " 个字");
        }
        return text;
    }

    private String plain(Object value) {
        String text = String.valueOf(value).trim();
        // 控制字符进库后既难看也没法统计，替换成空格而不是整条拒绝
        return text.replaceAll("\\p{Cntrl}", " ");
    }

    private String label(SiteDataVO.FieldDef field) {
        return StringUtils.hasText(field.getLabel()) ? field.getLabel().trim() : field.getName();
    }

    private String trimNumber(double number) {
        return number == Math.rint(number) ? String.valueOf((long) number) : String.valueOf(number);
    }

    /**
     * 定义本身要先自证合法：字段名必须是安全标识符（统计侧要把它拼进 json 路径），
     * 类型必须是封闭枚举，数量与长度都有上限
     */
    public SiteDataVO.FormDef requireValidForm(SiteDataVO.FormDef form) {
        if (form == null || !StringUtils.hasText(form.getKey())) {
            throw new IllegalArgumentException("表单 key 不能为空");
        }
        SiteDataVO.FormDef clean = new SiteDataVO.FormDef();
        String key = form.getKey().trim();
        if (!FORM_KEY.matcher(key).matches()) {
            throw new IllegalArgumentException("表单 key 只能用小写字母、数字、下划线或连字符，且以字母开头: " + key);
        }
        clean.setKey(key);
        clean.setLabel(StringUtils.hasText(form.getLabel()) ? form.getLabel().trim() : key);
        if (StringUtils.hasText(form.getHoneypot())) {
            String honeypot = form.getHoneypot().trim();
            if (!FIELD_NAME.matcher(honeypot).matches()) {
                throw new IllegalArgumentException("蜜罐字段名不合法: " + honeypot);
            }
            clean.setHoneypot(honeypot);
        }
        clean.setMaxRows(form.getMaxRows());
        clean.setPerIpPerHour(form.getPerIpPerHour());

        List<SiteDataVO.FieldDef> fields = form.getFields();
        if (fields == null || fields.isEmpty()) {
            throw new IllegalArgumentException("表单至少需要一个字段");
        }
        if (fields.size() > MAX_FIELDS) {
            throw new IllegalArgumentException("单个表单最多 " + MAX_FIELDS + " 个字段");
        }
        List<SiteDataVO.FieldDef> cleanFields = new ArrayList<>();
        List<String> seen = new ArrayList<>();
        for (SiteDataVO.FieldDef field : fields) {
            SiteDataVO.FieldDef one = new SiteDataVO.FieldDef();
            String name = field.getName() == null ? "" : field.getName().trim();
            if (!FIELD_NAME.matcher(name).matches()) {
                throw new IllegalArgumentException("字段名只能由字母、数字、下划线组成且以字母开头: " + field.getName());
            }
            if (seen.contains(name) || name.equals(clean.getHoneypot())) {
                throw new IllegalArgumentException("字段名重复或与蜜罐同名: " + name);
            }
            seen.add(name);
            one.setName(name);
            one.setLabel(StringUtils.hasText(field.getLabel()) ? field.getLabel().trim() : name);
            String type = StringUtils.hasText(field.getType()) ? field.getType().trim().toLowerCase(Locale.ROOT) : "text";
            if (!FIELD_TYPES.contains(type)) {
                throw new IllegalArgumentException("字段类型不支持: " + type + "，可用 " + FIELD_TYPES);
            }
            one.setType(type);
            one.setRequired(Boolean.TRUE.equals(field.getRequired()));
            one.setMaxLength(field.getMaxLength());
            one.setMin(field.getMin());
            one.setMax(field.getMax());
            if (field.getOptions() != null && !field.getOptions().isEmpty()) {
                if (field.getOptions().size() > 50) {
                    throw new IllegalArgumentException(name + " 的可选项最多 50 个");
                }
                one.setOptions(field.getOptions().stream().filter(StringUtils::hasText).map(String::trim).toList());
            }
            if (StringUtils.hasText(field.getPattern())) {
                String pattern = field.getPattern().trim();
                if (pattern.length() > MAX_PATTERN_LENGTH) {
                    throw new IllegalArgumentException(name + " 的正则过长（最多 " + MAX_PATTERN_LENGTH + " 字符）");
                }
                try {
                    Pattern.compile(pattern);
                } catch (PatternSyntaxException e) {
                    throw new IllegalArgumentException(name + " 的正则不合法: " + e.getMessage());
                }
                one.setPattern(pattern);
            }
            cleanFields.add(one);
        }
        clean.setFields(cleanFields);
        return clean;
    }

    /**
     * 带超时的正则匹配：访客提交是公开入口，一个回溯爆炸的正则就能占住一个请求线程
     */
    private boolean matches(String regex, String value) {
        Pattern pattern = patternCache.computeIfAbsent(regex, item -> Pattern.compile(item));
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(PATTERN_TIMEOUT_MS);
        try {
            return pattern.matcher(new GuardedText(value, deadline)).matches();
        } catch (RuntimeException e) {
            log.warn("表单正则校验超时或失败，按不合法处理: pattern={}", regex);
            return false;
        }
    }

    private record Cached(long modifiedMillis, long size, List<SiteDataVO.FormDef> forms) {
    }

    /**
     * 读 forms.json 原文（带磁盘缓存），不存在返回空结构
     */
    private LoadResult load(SiteEntity site) {
        Path dir = siteService.siteDir(site.getSiteKey()).normalize();
        Path file = dir.resolve(FORMS_FILE);
        if (!Files.isRegularFile(file)) {
            return new LoadResult(List.of(), null);
        }
        long modified;
        long size;
        try {
            modified = Files.getLastModifiedTime(file).toMillis();
            size = Files.size(file);
        } catch (IOException e) {
            throw new UncheckedIOException("表单定义时间读取失败: " + FORMS_FILE, e);
        }
        if (size > MAX_FORMS_BYTES) {
            throw new IllegalArgumentException(FORMS_FILE + " 超过 " + MAX_FORMS_BYTES / 1024 + "KB，请精简表单定义");
        }
        Cached cached = cache.get(site.getSiteKey());
        if (cached != null && cached.modifiedMillis() == modified && cached.size() == size) {
            return new LoadResult(cached.forms(), modified);
        }
        String text;
        try {
            text = Files.readString(file, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("表单定义读取失败: " + FORMS_FILE, e);
        }
        SiteDataVO.FormsFile bean;
        try {
            bean = objectMapper.readValue(text, SiteDataVO.FormsFile.class);
        } catch (IOException e) {
            throw new IllegalArgumentException(FORMS_FILE + " 不是合法 JSON：" + rootMessage(e));
        }
        List<SiteDataVO.FormDef> forms = new ArrayList<>();
        if (bean.getForms() != null) {
            for (SiteDataVO.FormDef form : bean.getForms()) {
                // 定义坏了一行也不放过：宁可整站拒绝，也不要统计时字段名里冒出引号
                forms.add(requireValidForm(form));
            }
        }
        if (forms.size() > MAX_FORMS) {
            throw new IllegalArgumentException("站点表单数量不能超过 " + MAX_FORMS);
        }
        cache.put(site.getSiteKey(), new Cached(modified, size, forms));
        return new LoadResult(forms, modified);
    }

    /**
     * forms.json 解析后的形态：表单定义列表 + 磁盘修改时间（管理面板可据此提示是否刚被 AI 改过）
     */
    private record LoadResult(List<SiteDataVO.FormDef> forms, Long modifiedMillis) {
    }

    private static String rootMessage(Throwable e) {
        Throwable cause = e;
        while (cause.getCause() != null && cause.getCause() != cause) {
            cause = cause.getCause();
        }
        String message = cause.getMessage();
        return message == null ? cause.getClass().getSimpleName() : message.replaceAll("\\s+", " ");
    }

    /**
     * 定义被 AI 改过的时间戳，管理面板用来提示"定义刚变过"
     */
    public Long formsModifiedMillis(SiteEntity site) {
        return load(site).modifiedMillis();
    }

    private String toJson(SiteDataVO.FormsFile file) {
        try {
            // 缩进输出：这个文件要能在文件编辑器里手改，压成一行没法看
            return objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(file) + "\n";
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("表单定义序列化失败: " + rootMessage(e), e);
        }
    }

    /**
     * 只在字符串上委托的 CharSequence，用来在正则回溯时检查耗时并中断
     */
    private static final class GuardedText implements CharSequence {

        private final String text;
        private final long deadline;

        private GuardedText(String text, long deadline) {
            this.text = text;
            this.deadline = deadline;
        }

        @Override
        public int length() {
            return text.length();
        }

        @Override
        public char charAt(int index) {
            if (System.nanoTime() > deadline) {
                throw new IllegalStateException("pattern timeout");
            }
            return text.charAt(index);
        }

        @Override
        public CharSequence subSequence(int start, int end) {
            return new GuardedText(text.substring(start, end), deadline);
        }

        @Override
        public String toString() {
            return text;
        }
    }
}
