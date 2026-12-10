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
package cn.xjbpm.rule.api;

import cn.xjbpm.rule.common.constant.RuleFlowConstant;
import cn.xjbpm.rule.constant.FileTypes;
import cn.xjbpm.rule.repository.entity.PluginEntity;
import cn.xjbpm.rule.security.RequireRole;
import cn.xjbpm.rule.service.PluginService;
import cn.xjbpm.rule.service.UserContext;
import cn.xjbpm.rule.utils.FileMimeTypes;
import cn.xjbpm.rule.vo.PluginVO;
import cn.xjbpm.rule.vo.common.IDRequestVO;
import cn.xjbpm.rule.vo.common.PageVO;
import cn.xjbpm.rule.vo.common.ResultVO;
import cn.xjbpm.rule.constant.Messages;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.Resource;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.List;
import java.util.stream.Collectors;

/**
 * 插件管理 API
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@RequireRole(RequireRole.Role.ADMIN)
@RestController
@RequestMapping("/manage/ruleflow/plugin")
@RequiredArgsConstructor
public class PluginManageApi {

    private final PluginService pluginService;

    @RequireRole(RequireRole.Role.ANY)
    @PostMapping("/page")
    public ResultVO<PageVO<PluginVO.ListItem>> page(Pageable pageable,
                                                     @RequestBody(required = false) PluginVO.ListItem query) {
        // 插件工具仅管理员可用，普通用户对话页拿不到插件列表
        if (!UserContext.isAdmin()) {
            return ResultVO.success(emptyPage(pageable));
        }
        Page<PluginEntity> page = pluginService.findPage(query, pageable);
        List<PluginVO.ListItem> voList = page.getContent().stream()
                .map(pluginService::toListItem)
                .collect(Collectors.toList());
        return ResultVO.success(PageVO.of(page, voList));
    }

    @PostMapping("/detail")
    public ResultVO<PluginVO.Detail> detail(@Validated @RequestBody IDRequestVO request) {
        return ResultVO.success(pluginService.detail(request.getId()));
    }

    @PostMapping("/save")
    public ResultVO<String> save(@Validated @RequestBody PluginVO.Save request) throws IOException {
        if (RuleFlowConstant.DEMO_MODE) {
            return ResultVO.fail("演示模式禁止上传插件");
        }
        Long id = pluginService.savePlugin(request);
        return ResultVO.success(String.valueOf(id));
    }

    @PostMapping("/upload")
    public ResultVO<String> upload(@RequestParam("file") MultipartFile file) throws IOException {
        if (RuleFlowConstant.DEMO_MODE) {
            return ResultVO.fail("演示模式禁止上传插件");
        }
        Long id = pluginService.uploadPlugin(file);
        return ResultVO.success(String.valueOf(id));
    }

    @PostMapping("/delete")
    public ResultVO<String> delete(@Validated @RequestBody IDRequestVO request) {
        if (RuleFlowConstant.DEMO_MODE) {
            return ResultVO.fail("演示模式禁止此操作");
        }
        pluginService.delete(request.getId());
        return ResultVO.success(Messages.OK);
    }

    @PostMapping("/toggle")
    public ResultVO<String> toggle(@Validated @RequestBody PluginVO.ToggleRequest request) {
        if (RuleFlowConstant.DEMO_MODE) {
            return ResultVO.fail("演示模式禁止此操作");
        }
        pluginService.toggle(request.getId(), request.getEnabled());
        return ResultVO.success(Messages.OK);
    }

    @PostMapping("/test")
    public ResultVO<PluginVO.TestResult> testTool(@Validated @RequestBody PluginVO.TestRequest request) {
        return ResultVO.success(pluginService.testTool(request.getPluginId(), request.getToolName(), request.getArguments()));
    }

    @PostMapping("/test-all")
    public ResultVO<PluginVO.TestAllResult> testAll(@Validated @RequestBody PluginVO.TestAllRequest request) {
        return ResultVO.success(pluginService.testAll(request.getPluginId()));
    }

    @PostMapping("/compile-check")
    public ResultVO<PluginVO.CompileCheckResult> compileCheck(@RequestParam("file") MultipartFile file) {
        if (RuleFlowConstant.DEMO_MODE) {
            return ResultVO.fail("演示模式禁止此操作");
        }
        return ResultVO.success(pluginService.compileCheck(file));
    }

    @GetMapping("/template")
    public ResponseEntity<Resource> downloadTemplate() {
        ClassPathResource resource = new ClassPathResource("plugin-template/plugin-template.zip");
        if (!resource.exists()) {
            return ResponseEntity.notFound().build();
        }
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(FileMimeTypes.ZIP))
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"plugin-template.zip\"")
                .body(resource);
    }

    @PostMapping("/export")
    public void exportPlugin(@Validated @RequestBody IDRequestVO request, HttpServletResponse response) throws IOException {
        byte[] zip = pluginService.exportPlugin(request.getId());
        response.setContentType(MediaType.APPLICATION_OCTET_STREAM_VALUE);
        response.setHeader(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"plugin-export.zip\"");
        response.getOutputStream().write(zip);
        response.getOutputStream().flush();
    }

    @PostMapping("/tools")
    public ResultVO<List<PluginVO.ToolDefinition>> getPluginTools(@Validated @RequestBody IDRequestVO request) {
        return ResultVO.success(pluginService.getPluginTools(request.getId()));
    }

    @PostMapping("/config/detail")
    public ResultVO<PluginVO.ConfigDetail> configDetail(@Validated @RequestBody IDRequestVO request) {
        return ResultVO.success(pluginService.getConfig(request.getId()));
    }

    @PostMapping("/config/save")
    public ResultVO<String> saveConfig(@Validated @RequestBody PluginVO.ConfigSaveRequest request) {
        if (RuleFlowConstant.DEMO_MODE) {
            return ResultVO.fail("演示模式禁止此操作");
        }
        pluginService.saveConfig(request);
        return ResultVO.success(Messages.OK);
    }

    private PageVO<PluginVO.ListItem> emptyPage(Pageable pageable) {
        PageVO<PluginVO.ListItem> empty = new PageVO<>();
        empty.setContent(List.of());
        empty.setTotalElements(0L);
        empty.setTotalPages(0);
        empty.setNumber(pageable == null ? 0 : pageable.getPageNumber());
        empty.setSize(pageable == null ? 0 : pageable.getPageSize());
        return empty;
    }
}
