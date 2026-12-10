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
import cn.xjbpm.rule.service.SiteAccessGuard;
import cn.xjbpm.rule.service.SiteFileService;
import cn.xjbpm.rule.utils.SiteGatePage;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;

/**
 * 站点入口（免鉴权）
 * <p>
 * {@code /s/**} 静态内容由 WebConfig 注册的资源处理器直接输出，本站点控制器只负责把根地址指向入口文件；
 * 门禁判定全部在 {@link cn.xjbpm.rule.interceptor.SiteAccessInterceptor} 中完成，因此进入本方法时已确定可访问。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@RestController
@RequiredArgsConstructor
public class SiteAccessApi {

    private final SiteAccessGuard siteAccessGuard;
    private final SiteFileService siteFileService;

    @GetMapping({"/s/{siteKey}", "/s/{siteKey}/"})
    public void entry(@PathVariable String siteKey, HttpServletRequest request, HttpServletResponse response) throws IOException {
        SiteEntity site = siteAccessGuard.resolveSite(siteKey);
        if (site == null) {
            response.sendError(HttpServletResponse.SC_NOT_FOUND);
            return;
        }
        String contextPath = request.getContextPath();
        if (!siteFileService.entryPageExists(site)) {
            log.info("站点入口暂无内容: siteKey={}, entryPage={}", siteKey, site.getEntryPage());
            response.setStatus(HttpServletResponse.SC_NOT_FOUND);
            response.setContentType("text/html;charset=UTF-8");
            response.getWriter().write(SiteGatePage.empty(site.getName()));
            return;
        }
        response.sendRedirect(siteAccessGuard.entryTarget(contextPath, siteKey, site.getEntryPage()));
    }
}
