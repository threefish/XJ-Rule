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

import cn.xjbpm.rule.repository.SysRoleRepository;
import cn.xjbpm.rule.repository.entity.SysRoleEntity;
import lombok.AllArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.Comparator;
import java.util.List;

/**
 * 系统角色服务
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@Service
@AllArgsConstructor
public class SysRoleService {

    private final SysRoleRepository sysRoleRepository;

    public SysRoleEntity get(Long id) {
        return id == null ? null : sysRoleRepository.findById(id).orElse(null);
    }

    public SysRoleEntity getByCode(String code) {
        return code == null ? null : sysRoleRepository.findByCode(code).orElse(null);
    }

    public SysRoleEntity require(Long id) {
        SysRoleEntity role = get(id);
        if (role == null) {
            throw new IllegalArgumentException("角色不存在: " + id);
        }
        return role;
    }

    public List<SysRoleEntity> listOptions() {
        return sysRoleRepository.findAll().stream()
                .sorted(Comparator.comparing(role -> SysRoleEntity.CODE_ADMIN.equals(role.getCode()) ? 0 : 1))
                .toList();
    }
}
