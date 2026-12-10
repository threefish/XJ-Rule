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

package cn.xjbpm.rule.constant;

/**
 * 知识库检索结果原因。
 * <p>
 * 检索服务写入、工具层按原因分支并原样回传给模型，三处必须同源。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
public final class SearchReasons {

    /** 有命中结果 */
    public static final String OK = "ok";
    /** 知识库为空或尚未完成索引 */
    public static final String KB_EMPTY = "kb_empty";
    /** 有向量但不达相似度阈值 */
    public static final String NO_MATCH = "no_match";

    private SearchReasons() {
    }
}
