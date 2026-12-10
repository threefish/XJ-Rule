/**
 * Copyright 2025 threefish.
 * <p>
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 * <p>
 * http://www.apache.org/licenses/LICENSE-2.0
 */
package cn.xjbpm.rule.service.config;

import java.util.List;

/**
 * 向可热改配置注册表追加配置键的扩展点。
 * <p>
 * 注册表按锚点键把贡献的配置块插回原有位置，保证页面分组顺序不随模块拆分改变。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
public interface SysConfigContributor {

    /**
     * 插入锚点：贡献的键紧跟在该键之后；返回 null 表示追加到末尾。
     */
    String anchorKey();

    /**
     * 每次应用启动只调用一次；reader/applier 绑定到模块自己的属性 bean。
     */
    List<SysConfigKey> contribute();
}
