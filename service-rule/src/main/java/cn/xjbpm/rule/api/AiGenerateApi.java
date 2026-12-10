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

import cn.xjbpm.rule.security.RequireRole;
import cn.xjbpm.rule.service.UserContext;
import cn.xjbpm.rule.service.ai.AiGenerateService;
import cn.xjbpm.rule.vo.AiGenerateVO;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * 页面内 AI 生成接口。
 * <p>
 * 通用契约：格式规范与当前数据由调用页面提供，服务端不感知具体业务形态。
 */
@Slf4j
@RestController
@RequestMapping("/manage/ruleflow/aigenerate")
@RequiredArgsConstructor
public class AiGenerateApi {

    private final AiGenerateService aiGenerateService;

    @RequireRole(RequireRole.Role.ANY)
    @PostMapping(value = "/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter stream(@Validated @RequestBody AiGenerateVO.Request request) {
        // ThreadLocal 在当前 servlet 线程捕获，异步执行时重新注入
        UserContext.CurrentUser currentUser = UserContext.current();
        log.info("AI 生成请求: targetId={}, model={}, user={}",
                request.getTargetId(), request.getModel(),
                currentUser == null ? "anonymous" : currentUser.username());
        SseEmitter emitter = aiGenerateService.newEmitter();
        aiGenerateService.generate(request, currentUser, emitter);
        return emitter;
    }
}
