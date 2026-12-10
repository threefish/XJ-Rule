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

import cn.xjbpm.rule.repository.entity.SiteEntity;
import cn.xjbpm.rule.security.RequireRole;
import cn.xjbpm.rule.service.SiteFileService;
import cn.xjbpm.rule.service.SiteService;
import cn.xjbpm.rule.vo.SiteVO;
import cn.xjbpm.rule.vo.common.IDRequestVO;
import cn.xjbpm.rule.vo.common.PageVO;
import cn.xjbpm.rule.vo.common.ResultVO;
import cn.xjbpm.rule.constant.Messages;
import com.fasterxml.jackson.annotation.JsonFormat;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.List;
import java.util.stream.Collectors;

/**
 * 站点管理 API
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@RequireRole(RequireRole.Role.ANY)
@RestController
@RequestMapping("/manage/ruleflow/site")
@RequiredArgsConstructor
public class SiteManageApi {

    private final SiteService siteService;
    private final SiteFileService siteFileService;

    @PostMapping("/page")
    public ResultVO<PageVO<SiteVO.ListItem>> page(Pageable pageable, @RequestBody(required = false) SiteVO.ListItem query) {
        // 普通用户在服务层强制按归属过滤，传 ownerId 也只作用于管理员筛选
        Page<SiteEntity> page = siteService.findPage(query, pageable);
        List<SiteVO.ListItem> voList = page.getContent().stream()
                .map(siteService::toListItem)
                .collect(Collectors.toList());
        siteService.fillOwnerDisplayNames(voList);
        return ResultVO.success(PageVO.of(page, voList));
    }

    @PostMapping("/detail")
    public ResultVO<SiteVO.Detail> detail(@Validated @RequestBody IDRequestVO request) {
        SiteVO.Detail detail = siteService.toDetail(
                siteService.refreshStats(siteService.findAccessible(request.getId())));
        siteService.fillOwnerDisplayName(detail);
        return ResultVO.success(detail);
    }

    @PostMapping("/save")
    public ResultVO<String> save(@RequestBody SiteVO.Save request) {
        SiteEntity entity = request.getId() == null
                ? siteService.create(request, SiteEntity.SOURCE_MANUAL)
                : siteService.update(request);
        return ResultVO.success(String.valueOf(entity.getId()));
    }

    @PostMapping("/delete")
    public ResultVO<String> delete(@Validated @RequestBody IDRequestVO request) {
        siteService.delete(request.getId());
        return ResultVO.success(Messages.OK);
    }

    @PostMapping("/toggle")
    public ResultVO<String> toggle(@Validated @RequestBody SiteVO.ToggleRequest request) {
        siteService.toggle(request.getId(), request.getEnabled());
        return ResultVO.success(Messages.OK);
    }

    @PostMapping("/reset-code")
    public ResultVO<SiteVO.Detail> resetCode(@Validated @RequestBody IDRequestVO request) {
        SiteVO.Detail detail = siteService.toDetail(siteService.resetAccessCode(request.getId()));
        siteService.fillOwnerDisplayName(detail);
        return ResultVO.success(detail);
    }

    @PostMapping("/files")
    public ResultVO<List<SiteVO.FileItem>> files(@RequestBody SiteVO.FileQuery request) {
        SiteEntity entity = siteService.findAccessible(request.getId());
        return ResultVO.success(siteFileService.list(siteService.refreshStats(entity),
                Boolean.TRUE.equals(request.getIncludeDirs())));
    }

    @PostMapping("/file-content")
    public ResultVO<SiteVO.FileContent> fileContent(@RequestBody FileRequest request) {
        SiteEntity entity = siteService.findAccessible(request.getId());
        return ResultVO.success(siteFileService.read(entity, request.getPath(), request.getMaxBytes()));
    }

    @PostMapping("/save-file")
    public ResultVO<SiteVO.FileItem> saveFile(@RequestBody SiteVO.SaveFileRequest request) {
        SiteEntity entity = siteService.findAccessible(request.getId());
        return ResultVO.success(siteFileService.write(entity, request.getPath(), request.getContent(),
                request.getLastModifiedMillis()));
    }

    @PostMapping("/move-node")
    public ResultVO<SiteVO.FileItem> moveNode(@RequestBody SiteVO.MoveRequest request) {
        SiteEntity entity = siteService.findAccessible(request.getId());
        return ResultVO.success(siteFileService.move(entity, request.getPath(), request.getTarget(),
                request.getLastModifiedMillis()));
    }

    @PostMapping("/create-dir")
    public ResultVO<String> createDir(@RequestBody FileRequest request) {
        SiteEntity entity = siteService.findAccessible(request.getId());
        siteFileService.createDir(entity, request.getPath());
        return ResultVO.success(Messages.OK);
    }

    @PostMapping("/delete-dir")
    public ResultVO<String> deleteDir(@RequestBody FileRequest request) {
        SiteEntity entity = siteService.findAccessible(request.getId());
        siteFileService.deleteDir(entity, request.getPath());
        return ResultVO.success(Messages.OK);
    }

    @PostMapping("/delete-file")
    public ResultVO<String> deleteFile(@RequestBody FileRequest request) {
        SiteEntity entity = siteService.findAccessible(request.getId());
        siteFileService.delete(entity, request.getPath());
        return ResultVO.success(Messages.OK);
    }

    @PostMapping("/upload-asset")
    public ResultVO<SiteVO.FileItem> uploadAsset(@RequestParam("id") Long id,
                                                @RequestParam("file") MultipartFile file,
                                                @RequestParam(value = "dir", required = false) String dir) throws IOException {
        SiteEntity entity = siteService.findAccessible(id);
        if (file == null || file.isEmpty()) {
            return ResultVO.fail(400, "请选择要上传的素材文件");
        }
        return ResultVO.success(siteFileService.writeAsset(entity, file.getOriginalFilename(), file.getBytes(), dir));
    }

    @Data
    public static class FileRequest {
        @JsonFormat(shape = JsonFormat.Shape.STRING)
        private Long id;
        private String path;
        private Integer maxBytes;
    }
}
