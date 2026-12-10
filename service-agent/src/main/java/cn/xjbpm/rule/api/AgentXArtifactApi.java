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

import cn.xjbpm.rule.agentx.AgentXException;
import cn.xjbpm.rule.agentx.artifact.AgentXArtifactItem;
import cn.xjbpm.rule.agentx.artifact.AgentXArtifactService;
import cn.xjbpm.rule.constant.Messages;
import cn.xjbpm.rule.repository.entity.AgentXArtifactEntity;
import cn.xjbpm.rule.security.RequireRole;
import cn.xjbpm.rule.service.UserContext;
import cn.xjbpm.rule.vo.AgentXArtifactVO;
import cn.xjbpm.rule.vo.common.ResultVO;
import lombok.RequiredArgsConstructor;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.Resource;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * 智能助手：文件产出。
 * <p>
 * 归属按会话校验；下载接口直接回传字节流，前端通过带鉴权的 fetch 取 Blob。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@RequireRole(RequireRole.Role.ANY)
@RestController
@RequestMapping("/api/agentx/artifact")
@RequiredArgsConstructor
public class AgentXArtifactApi {

    private final AgentXArtifactService artifactService;

    @PostMapping("/list")
    public ResultVO<List<AgentXArtifactItem>> list(@RequestBody AgentXArtifactVO.ListRequest request) {
        return ResultVO.success(artifactService.list(requireUser(), UserContext.isAdmin(), request.getSessionId())
                .stream().map(AgentXArtifactItem::from).toList());
    }

    @GetMapping("/download")
    public ResponseEntity<Resource> download(@RequestParam("id") Long id) {
        AgentXArtifactEntity entity = artifactService.getOwned(id, requireUser(), UserContext.isAdmin());
        byte[] bytes = artifactService.read(entity);
        MediaType mediaType;
        try {
            mediaType = entity.getMime() == null || entity.getMime().isBlank()
                    ? MediaType.APPLICATION_OCTET_STREAM
                    : MediaType.parseMediaType(entity.getMime());
        } catch (Exception e) {
            mediaType = MediaType.APPLICATION_OCTET_STREAM;
        }
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(mediaType);
        headers.setContentLength(bytes.length);
        headers.setContentDisposition(ContentDisposition.attachment()
                .filename(entity.getName(), StandardCharsets.UTF_8)
                .build());
        return ResponseEntity.ok().headers(headers).body(new ByteArrayResource(bytes));
    }

    private String requireUser() {
        return UserContext.requireUsername(
                () -> new AgentXException(AgentXException.CODE_FORBIDDEN, Messages.NOT_LOGGED_IN));
    }
}
