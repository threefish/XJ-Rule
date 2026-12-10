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

import cn.xjbpm.rule.properties.DeploymentProperties;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * DeploymentGuardTest服务
 *
 * @author 黄川 huchuc@vip.qq.com
 */
class DeploymentGuardTest {

    @Test
    void singleInstanceStartsNormally() {
        DeploymentProperties properties = new DeploymentProperties();
        assertThatCode(() -> new DeploymentGuard(properties).afterPropertiesSet())
                .doesNotThrowAnyException();
    }

    @Test
    void clusterWithoutAcknowledgementFailsFast() {
        DeploymentProperties properties = new DeploymentProperties();
        properties.setMode(DeploymentProperties.MODE_CLUSTER);

        assertThatThrownBy(() -> new DeploymentGuard(properties).afterPropertiesSet())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("allow-unsafe-cluster");
    }

    @Test
    void acknowledgedClusterStarts() {
        DeploymentProperties properties = new DeploymentProperties();
        properties.setMode(DeploymentProperties.MODE_CLUSTER);
        properties.setAllowUnsafeCluster(true);

        assertThatCode(() -> new DeploymentGuard(properties).afterPropertiesSet())
                .doesNotThrowAnyException();
    }
}
