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

package cn.xjbpm.rule.custom;

import cn.xjbpm.rule.engine.runtime.model.credentials.*;
import cn.xjbpm.rule.engine.runtime.model.credentials.GitCredential;

/**
 * @author 黄川 huchuc@vip.qq.com
 * date: 2025/12/18
 */
public interface CredentialsManager {

    HttpCredential getHttpCredential(String credentialId);

    SshCredential getSshCredential(String credentialId);

    ApikeyCredential getApikeyCredential(String credentialId);

    DataBaseCredential getDataBaseCredential(String credentialId);

    FtpCredential getFtpCredential(String credentialId);

    EmailCredential getEmailCredential(String credentialId);

    RedisCredential getRedisCredential(String credentialId);

    RabbitMQCredential getRabbitMQCredential(String credentialId);

    KafkaCredential getKafkaCredential(String credentialId);

    MQTTCredential getMQTTCredential(String credentialId);

    DingtalkCredential getDingtalkCredential(String credentialId);

    FeishuCredential getFeishuCredential(String credentialId);

    WecomAiBotCredential getWecomAiBotCredential(String credentialId);

    WeChatBotCredential getWeChatBotCredential(String credentialId);

    CryptoCredential getCryptoCredential(String credentialId);

    OcrCredential getOcrCredential(String credentialId);

    RocketMQCredential getRocketMQCredential(String credentialId);

    WxPayCredential getWxPayCredential(String credentialId);

    GitCredential getGitCredential(String credentialId);
}