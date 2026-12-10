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
import cn.xjbpm.rule.vo.PluginVO;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 插件上传/列表/工具 schema 与配置的交互边界测试。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
class PluginServiceConfigTest {

    private static final String CONFIG_SCHEMA = """
            {"properties":{"apiKey":{"type":"string","secret":true}},"required":["apiKey"]}
            """;

    private PluginRepository repository;
    private PluginLoader pluginLoader;
    private PluginToolExecutor executor;
    private PluginConfigService configService;
    private PluginService service;

    @BeforeEach
    void setUp() {
        repository = mock(PluginRepository.class);
        pluginLoader = mock(PluginLoader.class);
        executor = mock(PluginToolExecutor.class);
        configService = mock(PluginConfigService.class);
        service = new PluginService(repository, pluginLoader, executor,
                new ObjectMapper(), configService);
    }

    @Test
    void reuploadUpdatesSchemaButKeepsStoredConfig() throws Exception {
        PluginEntity existing = new PluginEntity();
        existing.setId(1L);
        existing.setPluginKey("pixabay");
        existing.setConfigData("ENCRYPTED-BLOB");
        existing.setEnabled(false);

        when(repository.findByPluginKey("pixabay")).thenReturn(Optional.of(existing));
        when(repository.save(any(PluginEntity.class))).thenAnswer(inv -> inv.getArgument(0));
        when(pluginLoader.parseZip(any(MultipartFile.class))).thenReturn(parseResult());
        when(pluginLoader.compilePlugin(anyString(), any())).thenReturn(null);
        when(configService.parseSchema(any())).thenReturn(
                Map.of("properties", Map.of("apiKey", Map.of("type", "string", "secret", true)),
                        "required", List.of("apiKey")));
        when(configService.runtime(any(PluginEntity.class))).thenReturn(
                new PluginRuntimeConfig(Map.of("apiKey", "x"), List.of(), List.of()));

        service.uploadPlugin(mock(MultipartFile.class));

        assertEquals("ENCRYPTED-BLOB", existing.getConfigData(), "重新上传不应覆盖已保存的配置");
        assertTrue(existing.getConfigSchema().contains("apiKey"));
        assertFalse(existing.getEnabled(), "原本禁用的插件重新上传后仍应保持禁用");
    }

    @Test
    void uploadWithoutConfigKeepsPluginDisabled() throws Exception {
        when(repository.findByPluginKey("pixabay")).thenReturn(Optional.empty());
        when(repository.save(any(PluginEntity.class))).thenAnswer(inv -> inv.getArgument(0));
        when(pluginLoader.parseZip(any(MultipartFile.class))).thenReturn(parseResult());
        when(pluginLoader.compilePlugin(anyString(), any())).thenReturn(null);
        when(configService.parseSchema(any())).thenReturn(
                Map.of("properties", Map.of("apiKey", Map.of("type", "string", "secret", true)),
                        "required", List.of("apiKey")));
        when(configService.runtime(any(PluginEntity.class))).thenReturn(
                new PluginRuntimeConfig(Map.of(), List.of("apiKey"), List.of()));

        service.uploadPlugin(mock(MultipartFile.class));

        PluginEntity saved = captureSaved();
        assertFalse(saved.getEnabled(), "缺少必填配置的新插件应默认为禁用");
        verify(executor, never()).loadPlugin(anyString(), any(), any());
    }

    @Test
    void toggleRefusesEnablingUnconfiguredPlugin() {
        PluginEntity entity = new PluginEntity();
        entity.setId(1L);
        entity.setPluginKey("pixabay");
        entity.setEnabled(false);
        when(repository.findById(1L)).thenReturn(Optional.of(entity));
        when(configService.runtime(entity)).thenReturn(
                new PluginRuntimeConfig(Map.of(), List.of("apiKey"), List.of()));

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> service.toggle(1L, true));

        assertTrue(error.getMessage().contains("补全必填项后再启用"), error.getMessage());
        assertTrue(error.getMessage().contains("apiKey"), error.getMessage());
        assertFalse(entity.getEnabled());
        verify(repository, never()).save(any(PluginEntity.class));
    }

    @Test
    void toggleEnablesConfiguredPlugin(@TempDir java.nio.file.Path classesDir) {
        PluginEntity entity = new PluginEntity();
        entity.setId(1L);
        entity.setPluginKey("pixabay");
        entity.setToolDefinitions("[]");
        entity.setEnabled(false);
        when(repository.findById(1L)).thenReturn(Optional.of(entity));
        when(configService.runtime(entity)).thenReturn(
                new PluginRuntimeConfig(Map.of("apiKey", "x"), List.of(), List.of()));
        when(pluginLoader.getClassesDir("pixabay")).thenReturn(classesDir);
        when(repository.save(any(PluginEntity.class))).thenAnswer(inv -> inv.getArgument(0));

        service.toggle(1L, true);

        assertTrue(entity.getEnabled());
        assertEquals("ACTIVE", entity.getStatus());
    }

    @Test
    void initDisablesEnabledPluginWhoseConfigIsMissing() {
        PluginEntity entity = new PluginEntity();
        entity.setId(1L);
        entity.setPluginKey("pixabay");
        entity.setEnabled(true);
        when(repository.findByEnabledTrueOrderBySortOrderAscIdAsc()).thenReturn(List.of(entity));
        when(configService.runtime(entity)).thenReturn(
                new PluginRuntimeConfig(Map.of(), List.of("apiKey"), List.of()));

        service.init();

        assertFalse(entity.getEnabled(), "启动时应把缺失必填配置的插件置为禁用");
        verify(repository).save(entity);
        verify(executor, never()).loadPlugin(anyString(), any(), any());
    }

    @Test
    void savingIncompleteConfigDisablesEnabledPlugin() {
        PluginEntity entity = new PluginEntity();
        entity.setId(1L);
        entity.setPluginKey("pixabay");
        entity.setToolDefinitions("[]");
        entity.setEnabled(true);
        when(repository.findById(1L)).thenReturn(Optional.of(entity));
        when(repository.save(any(PluginEntity.class))).thenAnswer(inv -> inv.getArgument(0));
        when(configService.runtime(entity)).thenReturn(
                new PluginRuntimeConfig(Map.of(), List.of("apiKey"), List.of()));

        PluginVO.ConfigSaveRequest request = new PluginVO.ConfigSaveRequest();
        request.setPluginId(1L);
        request.setValues(Map.of());
        service.saveConfig(request);

        assertFalse(entity.getEnabled(), "保存后必填项缺失时应自动禁用");
    }

    @Test
    void listItemExposesPendingConfigState() {
        PluginEntity entity = new PluginEntity();
        entity.setId(1L);
        entity.setPluginKey("pixabay");
        entity.setToolDefinitions("[]");
        when(configService.runtime(entity)).thenReturn(
                new PluginRuntimeConfig(Map.of(), List.of("apiKey"), List.of()));

        PluginVO.ListItem item = service.toListItem(entity);

        assertFalse(item.getConfigReady());
        assertEquals(List.of("apiKey"), item.getConfigMissing());
    }

    private PluginEntity captureSaved() {
        ArgumentCaptor<PluginEntity> captor = ArgumentCaptor.forClass(PluginEntity.class);
        verify(repository, org.mockito.Mockito.atLeastOnce()).save(captor.capture());
        return captor.getValue();
    }

    private PluginLoader.PluginParseResult parseResult() {
        PluginLoader.PluginManifest manifest = new PluginLoader.PluginManifest();
        manifest.setName("pixabay");
        manifest.setDisplayName("Pixabay");
        manifest.setVersion("1.1.0");

        PluginLoader.PluginParseResult result = new PluginLoader.PluginParseResult();
        result.setManifest(manifest);
        result.setToolDefinitions(List.of());
        result.setToolSources(Map.of("demo.SearchImagesTool", "class X {}"));
        result.setTestCases(Map.of());
        result.setConfigSchemaJson(CONFIG_SCHEMA);
        return result;
    }
}
