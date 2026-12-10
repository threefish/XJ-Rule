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

import lombok.experimental.UtilityClass;
import org.springframework.web.util.HtmlUtils;

/**
 * 站点门禁页渲染（纯静态 HTML，不依赖前端构建）
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@UtilityClass
public class SiteGatePage {

    private static final String STYLE = """
            *{box-sizing:border-box}
            body{margin:0;min-height:100vh;display:flex;align-items:center;justify-content:center;
            background:#f5f7fa;font-family:-apple-system,BlinkMacSystemFont,'Segoe UI','PingFang SC','Microsoft YaHei',sans-serif;color:#1f2329}
            .card{width:100%;max-width:380px;background:#fff;border-radius:12px;padding:32px 28px;border:1px solid #e5e8ef}
            h1{margin:0 0 6px;font-size:19px;font-weight:600}
            p.tip{margin:0 0 22px;font-size:13px;color:#6b7280;line-height:1.6}
            label{display:block;font-size:13px;color:#4b5563;margin-bottom:8px}
            input{width:100%;height:42px;padding:0 12px;font-size:16px;letter-spacing:3px;text-transform:uppercase;
            border:1px solid #d5d9e0;border-radius:8px;outline:none}
            input:focus{border-color:#1677ff}
            button{width:100%;height:42px;margin-top:18px;font-size:15px;color:#fff;background:#1677ff;border:0;
            border-radius:8px;cursor:pointer}
            button:hover{background:#0958d9}
            .err{margin:0 0 16px;padding:10px 12px;font-size:13px;color:#c0392b;background:#fdf0ef;border-radius:8px;border:1px solid #f7d4d1}
            .foot{margin-top:18px;font-size:12px;color:#9aa3af;text-align:center}
            """;

    /**
     * next 由控制器校验过，只可能是本站点的同源相对路径
     */
    public static String unlock(String siteName, String action, String error, String next) {
        return """
                <!DOCTYPE html>
                <html lang="zh-CN">
                <head>
                <meta charset="UTF-8">
                <meta name="viewport" content="width=device-width,initial-scale=1">
                <meta name="robots" content="noindex,nofollow">
                <title>访问验证</title>
                <style>%s</style>
                </head>
                <body>
                <div class="card">
                <h1>%s</h1>
                <p class="tip">该站点已开启访问码保护，请输入访问码后查看。</p>
                %s<form method="post" action="%s">
                <label for="code">访问码</label>
                <input id="code" name="code" autocomplete="off" autocapitalize="characters" spellcheck="false" maxlength="32" placeholder="访问码" required>
                <input type="hidden" name="next" value="%s">
                <button type="submit">进入站点</button>
                </form>
                <div class="foot">由规则引擎开放平台托管</div>
                </div>
                </body>
                </html>
                """.formatted(STYLE, HtmlUtils.htmlEscape(siteName),
                error == null ? "" : "<div class=\"err\">" + HtmlUtils.htmlEscape(error) + "</div>",
                HtmlUtils.htmlEscape(action), HtmlUtils.htmlEscape(next));
    }

    /**
     * 访问码模式但未配置访问码：明确告知配置异常，不渲染输入框，避免被误当成公开站点
     */
    public static String misconfigured(String siteName) {
        return """
                <!DOCTYPE html>
                <html lang="zh-CN">
                <head>
                <meta charset="UTF-8">
                <meta name="viewport" content="width=device-width,initial-scale=1">
                <meta name="robots" content="noindex,nofollow">
                <title>站点配置异常</title>
                <style>%s</style>
                </head>
                <body>
                <div class="card">
                <h1>%s</h1>
                <p class="tip">该站点开启了访问码保护，但尚未配置访问码，暂时无法访问。请联系站点管理员重新生成访问码。</p>
                <div class="foot">由规则引擎开放平台托管</div>
                </div>
                </body>
                </html>
                """.formatted(STYLE, HtmlUtils.htmlEscape(siteName));
    }

    public static String empty(String siteName) {
        return """
                <!DOCTYPE html>
                <html lang="zh-CN">
                <head>
                <meta charset="UTF-8">
                <meta name="viewport" content="width=device-width,initial-scale=1">
                <meta name="robots" content="noindex,nofollow">
                <title>站点暂无内容</title>
                <style>%s</style>
                </head>
                <body>
                <div class="card">
                <h1>%s</h1>
                <p class="tip">站点还没有可访问的页面。请在智能对话中让 AI 生成内容，或检查站点的入口文件配置。</p>
                </div>
                </body>
                </html>
                """.formatted(STYLE, HtmlUtils.htmlEscape(siteName));
    }
}
