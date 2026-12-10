/**
 * Copyright 2025 threefish.
 * <p>
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 * <p>
 * http://www.apache.org/licenses/LICENSE-2.0
 */
package cn.xjbpm.rule.init;

import cn.xjbpm.rule.service.config.SysConfigService;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/**
 * 系统配置加载：在数据初始化（@Order(1)）之后执行。
 * <p>
 * 先导入 YAML 中显式配置的值（仅首次），再加载数据库覆盖值并写回属性 bean，
 * 之后运行期以配置表为准。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Component
@Order(2)
@RequiredArgsConstructor
public class SysConfigInitializer implements ApplicationRunner {

    private final SysConfigService sysConfigService;

    @Override
    public void run(ApplicationArguments args) {
        sysConfigService.initialize();
    }
}
