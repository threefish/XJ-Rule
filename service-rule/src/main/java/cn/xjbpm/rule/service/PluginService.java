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
package cn.xjbpm.rule.service;

import cn.xjbpm.rule.repository.PluginRepository;
import cn.xjbpm.rule.repository.entity.PluginEntity;
import cn.xjbpm.rule.utils.FieldUtil;
import cn.xjbpm.rule.vo.PluginVO;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PostConstruct;
import jakarta.persistence.criteria.Predicate;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

/**
 * 插件管理服务
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@Service
public class PluginService {

    private final PluginRepository pluginRepository;
    private final PluginLoader pluginLoader;
    private final PluginToolExecutor pluginToolExecutor;
    private final ObjectMapper objectMapper;
    private final PluginConfigService pluginConfigService;

    public PluginService(PluginRepository pluginRepository,
                         PluginLoader pluginLoader,
                         PluginToolExecutor pluginToolExecutor,
                         ObjectMapper objectMapper,
                         PluginConfigService pluginConfigService) {
        this.pluginRepository = pluginRepository;
        this.pluginLoader = pluginLoader;
        this.pluginToolExecutor = pluginToolExecutor;
        this.objectMapper = objectMapper;
        this.pluginConfigService = pluginConfigService;
    }

    @PostConstruct
    public void init() {
        List<PluginEntity> enabledPlugins = pluginRepository.findByEnabledTrueOrderBySortOrderAscIdAsc();
        int toolCount = 0;
        int disabledCount = 0;
        for (PluginEntity plugin : enabledPlugins) {
            PluginRuntimeConfig runtime = pluginConfigService.runtime(plugin);
            if (!runtime.ready()) {
                plugin.setEnabled(false);
                pluginRepository.save(plugin);
                disabledCount++;
                log.warn("插件 {} 缺少必填配置 {}，已自动禁用；配置完成后再启用",
                        plugin.getPluginKey(), runtime.missingRequired());
                continue;
            }
            try {
                loadAndRegister(plugin);
                toolCount += pluginToolExecutor.getToolNames(plugin.getPluginKey()).size();
            } catch (Exception e) {
                log.error("初始化插件失败: {} ({})", plugin.getPluginKey(), e.getMessage());
                plugin.setStatus("ERROR");
                plugin.setLastError(truncate(e.getMessage(), 1000));
                pluginRepository.save(plugin);
            }
        }
        log.info("插件系统初始化完成，加载 {} 个插件（{} 个因未配置而禁用），共 {} 个工具",
                enabledPlugins.size() - disabledCount, disabledCount, toolCount);
    }

    public Page<PluginEntity> findPage(PluginVO.ListItem query, Pageable pageable) {
        Specification<PluginEntity> specification = (root, cq, cb) -> {
            List<Predicate> predicates = new ArrayList<>();
            if (query != null) {
                if (StringUtils.hasText(query.getName())) {
                    predicates.add(cb.like(FieldUtil.field(root, PluginEntity::getName), "%" + query.getName() + "%"));
                }
                if (StringUtils.hasText(query.getPluginKey())) {
                    predicates.add(cb.like(FieldUtil.field(root, PluginEntity::getPluginKey), "%" + query.getPluginKey() + "%"));
                }
                if (Objects.nonNull(query.getEnabled())) {
                    predicates.add(cb.equal(FieldUtil.field(root, PluginEntity::getEnabled), query.getEnabled()));
                }
            }
            return cb.and(predicates.toArray(new Predicate[0]));
        };
        return pluginRepository.findAll(specification, newestFirst(pageable));
    }

    /** 列表默认按 id 倒序，新上传的插件排在最前。 */
    private Pageable newestFirst(Pageable pageable) {
        if (pageable == null) {
            return PageRequest.of(0, 100, Sort.by(Sort.Direction.DESC, "id"));
        }
        if (pageable.getSort().isSorted()) {
            return pageable;
        }
        return PageRequest.of(pageable.getPageNumber(), pageable.getPageSize(),
                Sort.by(Sort.Direction.DESC, "id"));
    }

    public List<PluginEntity> findAllById(List<Long> ids) {
        if (ids == null || ids.isEmpty()) {
            return List.of();
        }
        return pluginRepository.findAllById(ids);
    }

    public PluginVO.Detail detail(Long id) {
        PluginEntity entity = pluginRepository.findById(id)
                .orElseThrow(() -> new IllegalArgumentException("插件不存在: " + id));
        PluginVO.Detail detail = PluginVO.Detail.fromEntity(entity);
        try {
            detail.setToolDefinitions(objectMapper.readValue(entity.getToolDefinitions(),
                    new TypeReference<List<PluginVO.ToolDefinition>>() {}));
            detail.setToolSources(objectMapper.readValue(entity.getToolSources(),
                    new TypeReference<Map<String, String>>() {}));
            detail.setTestCases(parseTestCaseMap(entity.getTestCases()));
        } catch (JsonProcessingException e) {
            log.warn("解析插件数据失败: {}", id, e);
        }
        PluginVO.ConfigDetail config = pluginConfigService.view(entity);
        detail.setConfigSchema(config.getSchema());
        detail.setConfigReady(config.isReady());
        detail.setConfigMissing(config.getMissingRequired());
        return detail;
    }

    public Long uploadPlugin(MultipartFile file) throws IOException {
        PluginLoader.PluginParseResult parseResult = pluginLoader.parseZip(file);
        PluginLoader.PluginManifest manifest = parseResult.getManifest();

        String pluginKey = manifest.getName();
        if (!pluginKey.matches("[a-z0-9-]+")) {
            throw new IllegalArgumentException("pluginKey 格式不正确，仅允许 [a-z0-9-]: " + pluginKey);
        }

        Path classesDir = pluginLoader.compilePlugin(pluginKey, parseResult.getToolSources());
        pluginLoader.savePluginFiles(pluginKey, parseResult);

        String toolDefsJson = objectMapper.writeValueAsString(parseResult.getToolDefinitions());
        String toolSourcesJson = objectMapper.writeValueAsString(parseResult.getToolSources());
        String testCasesJson = parseResult.getTestCases() != null
                ? objectMapper.writeValueAsString(parseResult.getTestCases()) : null;

        Map<String, Object> configSchema = pluginConfigService.parseSchema(parseResult.getConfigSchemaJson());

        PluginEntity entity = pluginRepository.findByPluginKey(pluginKey).orElseGet(PluginEntity::new);
        entity.setPluginKey(pluginKey);
        entity.setName(manifest.getDisplayName() != null ? manifest.getDisplayName() : manifest.getName());
        entity.setVersion(manifest.getVersion() != null ? manifest.getVersion() : PluginEntity.DEFAULT_VERSION);
        entity.setAuthor(manifest.getAuthor());
        entity.setDescription(manifest.getDescription());
        entity.setToolDefinitions(toolDefsJson);
        entity.setToolSources(toolSourcesJson);
        entity.setTestCases(testCasesJson);
        entity.setConfigSchema(configSchema.isEmpty() ? null : objectMapper.writeValueAsString(configSchema));
        entity.setSourceType("UPLOAD");
        entity.setStatus("ACTIVE");
        entity.setLastError(null);
        PluginRuntimeConfig runtime = pluginConfigService.runtime(entity);
        if (!runtime.ready()) {
            // 缺少必填配置的插件不注册工具，配置完成后再由用户手动启用
            entity.setEnabled(false);
        } else if (entity.getId() == null) {
            entity.setEnabled(true);
        }

        try {
            entity = pluginRepository.save(entity);
        } catch (DataIntegrityViolationException e) {
            throw new IllegalArgumentException("pluginKey 已存在: " + pluginKey);
        }

        if (Boolean.TRUE.equals(entity.getEnabled())) {
            unload(entity);
            loadAndRegister(entity);
        } else {
            unload(entity);
            if (!runtime.ready()) {
                log.warn("插件 {} 缺少必填配置 {}，已保持禁用状态", pluginKey, runtime.missingRequired());
            }
        }

        log.info("插件上传成功: {} (v{})", pluginKey, entity.getVersion());
        return entity.getId();
    }

    public Long savePlugin(PluginVO.Save request) throws IOException {
        String pluginKey = request.getPluginKey();
        if (!pluginKey.matches("[a-z0-9-]+")) {
            throw new IllegalArgumentException("pluginKey 格式不正确: " + pluginKey);
        }

        Map<String, String> toolSources = objectMapper.readValue(request.getToolSources(),
                new TypeReference<Map<String, String>>() {});

        Path classesDir = pluginLoader.compilePlugin(pluginKey, toolSources);
        pluginLoader.savePluginFiles(pluginKey, buildParseResultForForm(request));

        PluginEntity entity = pluginRepository.findByPluginKey(pluginKey).orElseGet(PluginEntity::new);
        entity.setPluginKey(pluginKey);
        entity.setName(request.getName());
        entity.setVersion(request.getVersion());
        entity.setAuthor(request.getAuthor());
        entity.setDescription(request.getDescription());
        entity.setToolDefinitions(request.getToolDefinitions());
        entity.setToolSources(request.getToolSources());
        entity.setTestCases(request.getTestCases());
        if (StringUtils.hasText(request.getConfigSchema())) {
            Map<String, Object> configSchema = pluginConfigService.parseSchema(request.getConfigSchema());
            entity.setConfigSchema(configSchema.isEmpty() ? null : objectMapper.writeValueAsString(configSchema));
        }
        entity.setSourceType("FORM");
        entity.setStatus("ACTIVE");
        entity.setLastError(null);
        entity.setSortOrder(request.getSortOrder());
        PluginRuntimeConfig runtime = pluginConfigService.runtime(entity);
        if (!runtime.ready()) {
            entity.setEnabled(false);
        } else if (entity.getId() == null) {
            entity.setEnabled(request.getEnabled());
        }

        entity = pluginRepository.save(entity);

        if (Boolean.TRUE.equals(entity.getEnabled())) {
            unload(entity);
            loadAndRegister(entity);
        } else {
            unload(entity);
            if (!runtime.ready()) {
                log.warn("插件 {} 缺少必填配置 {}，已保持禁用状态", pluginKey, runtime.missingRequired());
            }
        }

        return entity.getId();
    }

    public void delete(Long id) {
        PluginEntity entity = pluginRepository.findById(id)
                .orElseThrow(() -> new IllegalArgumentException("插件不存在: " + id));
        unload(entity);
        pluginLoader.deletePluginFiles(entity.getPluginKey());
        pluginRepository.delete(entity);
        log.info("插件已删除: {}", entity.getPluginKey());
    }

    public void toggle(Long id, Boolean enabled) {
        PluginEntity entity = pluginRepository.findById(id)
                .orElseThrow(() -> new IllegalArgumentException("插件不存在: " + id));
        PluginRuntimeConfig runtime = pluginConfigService.runtime(entity);
        if (Boolean.TRUE.equals(enabled) && !runtime.ready()) {
            throw new IllegalArgumentException("请先在「配置」中补全必填项后再启用："
                    + String.join("、", runtime.missingRequired()));
        }
        entity.setEnabled(enabled);

        if (Boolean.TRUE.equals(enabled)) {
            try {
                loadAndRegister(entity);
                entity.setStatus("ACTIVE");
                entity.setLastError(null);
            } catch (Exception e) {
                entity.setStatus("ERROR");
                entity.setLastError(truncate(e.getMessage(), 1000));
                log.error("启用插件失败: {}", entity.getPluginKey(), e);
            }
        } else {
            unload(entity);
        }

        pluginRepository.save(entity);
    }

    public PluginVO.TestResult testTool(Long pluginId, String toolName, Map<String, Object> arguments) {
        PluginEntity entity = pluginRepository.findById(pluginId)
                .orElseThrow(() -> new IllegalArgumentException("插件不存在: " + pluginId));

        long start = System.currentTimeMillis();
        var result = pluginToolExecutor.execute(entity.getPluginKey(), toolName, arguments);
        long duration = System.currentTimeMillis() - start;

        PluginVO.TestResult testResult = new PluginVO.TestResult();
        testResult.setToolName(toolName);
        testResult.setSuccess(!result.isError());
        testResult.setDurationMs(duration);
        if (result.content() != null && !result.content().isEmpty()) {
            var content = result.content().get(0);
            if (content instanceof io.modelcontextprotocol.spec.McpSchema.TextContent tc) {
                if (result.isError()) {
                    testResult.setError(tc.text());
                } else {
                    testResult.setResult(tc.text());
                }
            }
        }
        return testResult;
    }

    public PluginVO.TestAllResult testAll(Long pluginId) {
        PluginEntity entity = pluginRepository.findById(pluginId)
                .orElseThrow(() -> new IllegalArgumentException("插件不存在: " + pluginId));

        List<PluginVO.ToolDefinition> toolDefs;
        try {
            toolDefs = objectMapper.readValue(entity.getToolDefinitions(),
                    new TypeReference<List<PluginVO.ToolDefinition>>() {});
        } catch (JsonProcessingException e) {
            throw new RuntimeException("解析工具定义失败", e);
        }

        Map<String, List<PluginVO.TestCase>> testCases = parseTestCaseMap(entity.getTestCases());

        List<PluginVO.TestResult> results = new ArrayList<>();
        int passed = 0, failed = 0;

        for (PluginVO.ToolDefinition toolDef : toolDefs) {
            // 表单保存的用例以工具名为 key；ZIP 上传的用例以文件名（toolName.json）为 key
            List<PluginVO.TestCase> cases = testCases.get(toolDef.getName());
            if (cases == null) {
                cases = testCases.get(toolDef.getName() + ".json");
            }
            if (cases == null) {
                cases = List.of();
            }
            if (cases.isEmpty()) {
                PluginVO.TestResult r = new PluginVO.TestResult();
                r.setToolName(toolDef.getName());
                r.setCaseName("(无测试用例)");
                r.setSuccess(true);
                r.setDurationMs(0);
                results.add(r);
                passed++;
            } else {
                for (PluginVO.TestCase tc : cases) {
                    PluginVO.TestResult r = testTool(pluginId, toolDef.getName(), tc.getInput());
                    r.setCaseName(tc.getName());
                    results.add(r);
                    if (r.isSuccess()) passed++;
                    else failed++;
                }
            }
        }

        PluginVO.TestAllResult allResult = new PluginVO.TestAllResult();
        allResult.setPluginKey(entity.getPluginKey());
        allResult.setTotal(passed + failed);
        allResult.setPassed(passed);
        allResult.setFailed(failed);
        allResult.setResults(results);
        return allResult;
    }

    /**
     * 兼容两种测试用例存储格式：
     * 表单保存为 {"toolName":[{name,input}]}，ZIP 上传为 {"toolName.json":"[{name,input}]"}。
     */
    private Map<String, List<PluginVO.TestCase>> parseTestCaseMap(String json) {
        Map<String, List<PluginVO.TestCase>> result = new LinkedHashMap<>();
        if (!StringUtils.hasText(json)) {
            return result;
        }
        try {
            Map<String, Object> raw = objectMapper.readValue(json, new TypeReference<Map<String, Object>>() {});
            for (Map.Entry<String, Object> entry : raw.entrySet()) {
                List<PluginVO.TestCase> cases = parseTestCaseList(entry.getValue());
                if (cases.isEmpty()) {
                    continue;
                }
                String key = entry.getKey();
                if (key.endsWith(".json")) {
                    key = key.substring(0, key.length() - 5);
                }
                result.put(key, cases);
            }
        } catch (Exception e) {
            log.warn("解析测试用例失败: {}", e.getMessage());
        }
        return result;
    }

    private List<PluginVO.TestCase> parseTestCaseList(Object raw) {
        if (raw == null) {
            return List.of();
        }
        try {
            if (raw instanceof String text) {
                if (!StringUtils.hasText(text)) {
                    return List.of();
                }
                return objectMapper.readValue(text, new TypeReference<List<PluginVO.TestCase>>() {});
            }
            if (raw instanceof List<?>) {
                return objectMapper.convertValue(raw, new TypeReference<List<PluginVO.TestCase>>() {});
            }
        } catch (Exception e) {
            log.warn("解析测试用例条目失败: {}", e.getMessage());
        }
        return List.of();
    }

    public PluginVO.CompileCheckResult compileCheck(MultipartFile file) {
        long start = System.currentTimeMillis();
        PluginVO.CompileCheckResult result = new PluginVO.CompileCheckResult();
        try {
            PluginLoader.PluginParseResult parseResult = pluginLoader.parseZip(file);
            String tempKey = "__compile_check_" + System.currentTimeMillis();
            Path classesDir = pluginLoader.compilePlugin(tempKey, parseResult.getToolSources());

            List<String> compiledClasses = new ArrayList<>();
            try (var stream = Files.walk(classesDir)) {
                stream.filter(p -> p.toString().endsWith(".class"))
                        .forEach(p -> compiledClasses.add(classesDir.relativize(p).toString().replace(".class", "")));
            }

            pluginLoader.deletePluginFiles(tempKey);

            result.setSuccess(true);
            result.setCompiledClasses(compiledClasses);
            result.setErrors(List.of());
            result.setWarnings(List.of());
        } catch (PluginLoader.PluginCompileException e) {
            result.setSuccess(false);
            result.setErrors(List.of(e.getMessage()));
            result.setWarnings(List.of());
            result.setCompiledClasses(List.of());
        } catch (Exception e) {
            result.setSuccess(false);
            result.setErrors(List.of(e.getMessage()));
            result.setWarnings(List.of());
            result.setCompiledClasses(List.of());
        }
        result.setDurationMs(System.currentTimeMillis() - start);
        return result;
    }

    public byte[] exportPlugin(Long id) throws IOException {
        PluginEntity entity = pluginRepository.findById(id)
                .orElseThrow(() -> new IllegalArgumentException("插件不存在: " + id));

        Map<String, String> toolDefs = new LinkedHashMap<>();
        List<PluginVO.ToolDefinition> defs = objectMapper.readValue(entity.getToolDefinitions(),
                new TypeReference<List<PluginVO.ToolDefinition>>() {});
        for (PluginVO.ToolDefinition def : defs) {
            toolDefs.put(def.getName(), objectMapper.writeValueAsString(def));
        }

        Map<String, String> toolSources = objectMapper.readValue(entity.getToolSources(),
                new TypeReference<Map<String, String>>() {});

        // toolSources 的 key 已经是类名（带 .java），直接使用
        Map<String, String> toolSourcesWithClassName = new LinkedHashMap<>(toolSources);

        Map<String, String> testCases = new LinkedHashMap<>();
        if (StringUtils.hasText(entity.getTestCases())) {
            try {
                Map<String, Object> rawCases = objectMapper.readValue(entity.getTestCases(),
                        new TypeReference<Map<String, Object>>() {});
                for (Map.Entry<String, Object> entry : rawCases.entrySet()) {
                    String fileName = entry.getKey().endsWith(".json")
                            ? entry.getKey() : entry.getKey() + ".json";
                    Object value = entry.getValue();
                    String content = value instanceof String text ? text : objectMapper.writeValueAsString(value);
                    testCases.put(fileName, content);
                }
            } catch (Exception e) {
                log.warn("导出测试用例失败: {}", entity.getPluginKey(), e);
            }
        }

        return pluginLoader.exportPlugin(
                entity.getPluginKey(),
                buildManifestJson(entity),
                toolDefs,
                toolSourcesWithClassName,
                testCases
        );
    }

    public List<PluginToolInfo> getEnabledPluginTools() {
        List<PluginToolInfo> result = new ArrayList<>();
        List<PluginEntity> enabledPlugins = pluginRepository.findByEnabledTrueOrderBySortOrderAscIdAsc();

        for (PluginEntity plugin : enabledPlugins) {
            if (!pluginToolExecutor.isLoaded(plugin.getPluginKey())) continue;

            try {
                List<PluginVO.ToolDefinition> defs = objectMapper.readValue(plugin.getToolDefinitions(),
                        new TypeReference<>() {});
                for (PluginVO.ToolDefinition def : defs) {
                    String fullName = "plugin_" + plugin.getPluginKey() + "_" + def.getName();
                    result.add(new PluginToolInfo(
                            fullName, plugin.getPluginKey(), plugin.getName(), def.getName(),
                            def.getDescription(), def.getProperties(), def.getRequired(),
                            Boolean.TRUE.equals(def.getReadOnly())
                    ));
                }
            } catch (JsonProcessingException e) {
                log.warn("解析插件工具定义失败: {}", plugin.getPluginKey(), e);
            }
        }
        return result;
    }

    public PluginVO.ListItem toListItem(PluginEntity entity) {
        PluginVO.ListItem item = PluginVO.ListItem.fromEntity(entity);
        if (item == null) {
            return null;
        }
        try {
            List<PluginVO.ToolDefinition> defs = objectMapper.readValue(entity.getToolDefinitions(),
                    new TypeReference<List<PluginVO.ToolDefinition>>() {});
            item.setToolCount(defs.size());
        } catch (Exception e) {
            item.setToolCount(0);
        }
        PluginRuntimeConfig runtime = pluginConfigService.runtime(entity);
        item.setConfigReady(runtime.ready());
        item.setConfigMissing(runtime.missingRequired());
        return item;
    }

    public PluginVO.ConfigDetail getConfig(Long pluginId) {
        PluginEntity entity = pluginRepository.findById(pluginId)
                .orElseThrow(() -> new IllegalArgumentException("插件不存在: " + pluginId));
        return pluginConfigService.view(entity);
    }

    public void saveConfig(PluginVO.ConfigSaveRequest request) {
        PluginEntity entity = pluginRepository.findById(request.getPluginId())
                .orElseThrow(() -> new IllegalArgumentException("插件不存在: " + request.getPluginId()));
        pluginConfigService.mergeAndStore(entity, request.getValues(), request.getClearKeys());

        PluginEntity current = pluginRepository.findById(request.getPluginId()).orElse(entity);
        PluginRuntimeConfig runtime = pluginConfigService.runtime(current);
        if (!runtime.ready() && Boolean.TRUE.equals(current.getEnabled())) {
            // 必填项被清空后插件不能继续运行：取消注册并标记禁用，配置补全后再启用
            current.setEnabled(false);
            pluginRepository.save(current);
            unload(current);
            log.warn("插件 {} 配置不完整（缺少 {}），已自动禁用", current.getPluginKey(), runtime.missingRequired());
        }
        log.info("插件配置已更新: {}", entity.getPluginKey());
    }

    /**
     * 获取指定插件的工具列表
     */
    public List<PluginVO.ToolDefinition> getPluginTools(Long pluginId) {
        PluginEntity entity = pluginRepository.findById(pluginId)
                .orElseThrow(() -> new IllegalArgumentException("插件不存在: " + pluginId));
        
        try {
            return objectMapper.readValue(entity.getToolDefinitions(),
                    new TypeReference<List<PluginVO.ToolDefinition>>() {});
        } catch (JsonProcessingException e) {
            log.error("解析工具定义失败: {}", entity.getPluginKey(), e);
            return List.of();
        }
    }

    private void loadAndRegister(PluginEntity entity) {
        String pluginKey = entity.getPluginKey();
        Path classesDir = pluginLoader.getClassesDir(pluginKey);
        if (!Files.isDirectory(classesDir)) {
            try {
                Map<String, String> sources = objectMapper.readValue(entity.getToolSources(),
                        new TypeReference<>() {});
                pluginLoader.compilePlugin(pluginKey, sources);
            } catch (Exception e) {
                throw new RuntimeException("编译插件失败: " + pluginKey, e);
            }
        }

        // 从 toolDefinitions 中读取工具名和 className 映射
        Map<String, String> classNameMap = new LinkedHashMap<>();
        try {
            List<PluginVO.ToolDefinition> defs = objectMapper.readValue(entity.getToolDefinitions(),
                    new TypeReference<>() {});
            
            for (PluginVO.ToolDefinition def : defs) {
                String toolName = def.getName();
                String className = def.getClassName();
                
                if (className != null && !className.trim().isEmpty()) {
                    classNameMap.put(toolName, className);
                }
            }
        } catch (JsonProcessingException e) {
            log.warn("解析工具定义失败: {}", pluginKey, e);
        }

        // 加载插件，传入 className 映射
        pluginToolExecutor.loadPlugin(pluginKey, classesDir, classNameMap);
        pluginConfigService.refresh(entity);
    }

    private void unload(PluginEntity entity) {
        String pluginKey = entity.getPluginKey();
        pluginToolExecutor.unloadPlugin(pluginKey);
        pluginConfigService.evict(pluginKey);
    }

    private String buildManifestJson(PluginEntity entity) throws JsonProcessingException {
        Map<String, Object> manifest = new LinkedHashMap<>();
        manifest.put("name", entity.getPluginKey());
        manifest.put("displayName", entity.getName());
        manifest.put("version", entity.getVersion());
        manifest.put("author", entity.getAuthor());
        manifest.put("description", entity.getDescription());

        List<PluginVO.ToolDefinition> defs = objectMapper.readValue(entity.getToolDefinitions(),
                new TypeReference<>() {});
        manifest.put("tools", defs.stream().map(PluginVO.ToolDefinition::getName).toList());
        Map<String, Object> configSchema = pluginConfigService.parseSchema(entity.getConfigSchema());
        if (!configSchema.isEmpty()) {
            manifest.put("config", configSchema);
        }

        return objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(manifest);
    }

    private PluginLoader.PluginParseResult buildParseResultForForm(PluginVO.Save request) throws JsonProcessingException {
        PluginLoader.PluginParseResult result = new PluginLoader.PluginParseResult();
        PluginLoader.PluginManifest manifest = new PluginLoader.PluginManifest();
        manifest.setName(request.getPluginKey());
        manifest.setDisplayName(request.getName());
        manifest.setVersion(request.getVersion());
        manifest.setAuthor(request.getAuthor());
        manifest.setDescription(request.getDescription());

        List<PluginVO.ToolDefinition> defs = objectMapper.readValue(request.getToolDefinitions(),
                new TypeReference<>() {});
        manifest.setTools(defs.stream().map(PluginVO.ToolDefinition::getName).toList());
        if (StringUtils.hasText(request.getConfigSchema())) {
            manifest.setConfig(pluginConfigService.parseSchema(request.getConfigSchema()));
        }
        result.setManifest(manifest);
        return result;
    }

    private String truncate(String text, int maxLen) {
        if (text == null) return null;
        return text.length() <= maxLen ? text : text.substring(0, maxLen);
    }
}
