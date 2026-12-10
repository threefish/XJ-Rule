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
import cn.xjbpm.rule.service.ConnectionService;
import cn.xjbpm.rule.vo.ConnectionVO;
import cn.xjbpm.rule.vo.common.IDRequestVO;
import cn.xjbpm.rule.vo.common.PageVO;
import cn.xjbpm.rule.vo.common.ResultVO;
import lombok.AllArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 连接管理API
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@RequireRole(RequireRole.Role.ADMIN)
@RestController
@RequestMapping("/manage/ruleflow/connection")
@AllArgsConstructor
@Slf4j
public class ConnectionApi {

    private final ConnectionService connectionService;

    @PostMapping("/page")
    public ResultVO<PageVO<ConnectionVO>> page(Pageable pageable, @RequestBody ConnectionVO.PageQuery query) {
        Page<ConnectionVO> page = connectionService.findPage(query, pageable);
        return ResultVO.success(PageVO.of(page));
    }

    @PostMapping("/details")
    public ResultVO<ConnectionVO> details(@Validated @RequestBody IDRequestVO request) {
        return ResultVO.success(connectionService.findById(request.getId()));
    }

    @PostMapping("/save")
    public ResultVO<Boolean> save(@Validated @RequestBody ConnectionVO request) {
        return ResultVO.success(connectionService.save(request));
    }

    @PostMapping("/delete")
    public ResultVO<Boolean> delete(@Validated @RequestBody IDRequestVO request) {
        return ResultVO.success(connectionService.deleteById(request.getId()));
    }

    @PostMapping("/enable")
    public ResultVO<Boolean> enable(@Validated @RequestBody IDRequestVO request) {
        return ResultVO.success(connectionService.enable(request.getId()));
    }

    @PostMapping("/disable")
    public ResultVO<Boolean> disable(@Validated @RequestBody IDRequestVO request) {
        return ResultVO.success(connectionService.disable(request.getId()));
    }

    @PostMapping("/options")
    public ResultVO<List<ConnectionVO.Option>> options() {
        return ResultVO.success(connectionService.options());
    }
}
