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
package cn.xjbpm.rule.engine.runtime.model.credentials;

import lombok.Data;

/**
 * Git HTTPS 凭据
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Data
public class GitCredential {

    /** Git 用户名 */
    private String username;

    /** 密码或 Personal Access Token */
    private String password;

    /** 提交作者名称（可选，留空时使用仓库配置或服务端默认身份） */
    private String authorName;

    /** 提交作者邮箱（可选，留空时使用仓库配置或服务端默认身份） */
    private String authorEmail;

}
