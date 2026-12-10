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

package cn.xjbpm.rule.engine.runtime;

import akka.actor.ActorSystem;
import cn.hutool.core.util.IdUtil;
import cn.hutool.core.util.StrUtil;
import cn.xjbpm.rule.common.utils.VariableTranslateUtils;
import cn.xjbpm.rule.custom.EngineServices;
import cn.xjbpm.rule.custom.RuleFlowModelCacheManager;
import cn.xjbpm.rule.dto.ExcuteRuleFlow;
import cn.xjbpm.rule.dto.ExcuteRuleFlowResult;
import cn.xjbpm.rule.dto.ExcutingHistoryLogVO;
import cn.xjbpm.rule.dto.RuleFlowStatus;
import cn.xjbpm.rule.engine.definition.model.RuleFlowModel;
import cn.xjbpm.rule.engine.runtime.actor.AkkaRuleFlowScheduler;
import cn.xjbpm.rule.engine.runtime.behavior.model.FileModel;
import cn.xjbpm.rule.engine.runtime.model.ExecutStatus;
import cn.xjbpm.rule.engine.runtime.model.FlowContext;
import cn.xjbpm.rule.engine.runtime.model.NodeExcution;
import cn.xjbpm.rule.event.RuleFlowDebugEvent;
import cn.xjbpm.rule.event.RuleFlowExcuteCompledEvent;
import cn.xjbpm.rule.properties.RuleProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;
import org.springframework.util.Assert;
import org.springframework.util.StringUtils;

import java.io.File;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.stream.Collectors;

/**
 * @author 黄川 huchuc@vip.qq.com
 * date: 2022/9/30
 */
@Component
@Slf4j
public class RuleFlowExcuteService implements DisposableBean {

    private final RuleFlowModelCacheManager ruleFlowModelCacheManager;
    private final ApplicationEventPublisher applicationEventPublisher;
    private final EngineServices engineServices;
    private final ActorSystem actorSystem;

    private final AkkaRuleFlowScheduler scheduler;

    public RuleFlowExcuteService(RuleFlowModelCacheManager ruleFlowModelCacheManager,
                                 ApplicationEventPublisher applicationEventPublisher,
                                 EngineServices engineServices,
                                 RuleProperties ruleProperties) {
        this.ruleFlowModelCacheManager = ruleFlowModelCacheManager;
        this.applicationEventPublisher = applicationEventPublisher;
        this.engineServices = engineServices;
        this.actorSystem = ActorSystem.create(ruleProperties.getAkkaSystemName());
        // 调试事件发布回调
        Consumer<FlowContext> debugPublisher = ctx -> {
            if (ctx.isDebugModel()) {
                applicationEventPublisher.publishEvent(RuleFlowDebugEvent.create(ctx));
            }
        };
        this.scheduler = new AkkaRuleFlowScheduler(actorSystem,
                ruleProperties.getAkkaDefaultExecuteTimeoutSeconds(),
                ruleProperties.getAkkaGlobalWorkerPoolInitSize(),
                ruleProperties.getAkkaGlobalWorkerPoolMaxSize(),
                debugPublisher
        );
    }

    @Override
    public void destroy() {
        actorSystem.terminate();
    }

    /**
     * 开始规则流
     *
     * @param request
     * @return
     */
    public ExcuteRuleFlowResult startFlow(ExcuteRuleFlow request) {
        Assert.isTrue(StrUtil.isNotBlank(request.getKey()), "规则编码不能为空");
        RuleFlowModel ruleFlowModel;
        if (StringUtils.hasText(request.getContent())) {
            ruleFlowModel = ruleFlowModelCacheManager.convertToModel(request.getContent());
        } else {
            ruleFlowModel = ruleFlowModelCacheManager.getModel(request.getKey());
        }
        ExcuteRuleFlowResult processInstance = new ExcuteRuleFlowResult();
        processInstance.setRequestId(request.getRequestId());
        processInstance.setId(IdUtil.getSnowflakeNextId());
        processInstance.setRuleFlowKey(ruleFlowModel.getKey());
        Map<String, Object> runtimeVar = VariableTranslateUtils.translate(ruleFlowModel.getBusinessObjectModels(), false, request.getVariables());
        runtimeVar.put("_executionId", String.valueOf(processInstance.getId()));
        runtimeVar.put("_requestId", request.getRequestId());
        runtimeVar.put("_ruleFlowKey", ruleFlowModel.getKey());
        runtimeVar.put("_startTime", System.currentTimeMillis());
        FlowContext flowContext = new FlowContext(processInstance, runtimeVar, request.isDebugModel(), this.engineServices);
        long startTime = System.currentTimeMillis();
        if (request.isAsyncExcute()) {
            scheduler.startFlowAsync(ruleFlowModel, flowContext, request.getSkipNodeIds(), failure -> {
                if (Objects.isNull(failure)) {
                    processInstance.setStatus(RuleFlowStatus.COMPLETED);
                } else {
                    handFailure(processInstance, flowContext, failure);
                }
                processInstance.setNodeExcutions(flowContext.getNodeExcutions());
                processInstance.setTimeConsuming((System.currentTimeMillis() - startTime));
                processInstance.setTraceLogs(flowContext.getTraceLogs());
                doComplete(flowContext, ruleFlowModel, processInstance, request);
            });
        } else {
            try {
                scheduler.startFlow(ruleFlowModel, flowContext, request.getSkipNodeIds());
                processInstance.setStatus(RuleFlowStatus.COMPLETED);
            } catch (Exception e) {
                handFailure(processInstance, flowContext, e);
            } finally {
                processInstance.setNodeExcutions(flowContext.getNodeExcutions());
                processInstance.setTimeConsuming((System.currentTimeMillis() - startTime));
                processInstance.setTraceLogs(flowContext.getTraceLogs());
            }
            doComplete(flowContext, ruleFlowModel, processInstance, request);
        }
        return processInstance;
    }

    /**
     * 处理失败
     *
     * @param excuteRuleFlowResult
     * @param flowContext
     * @param failure
     */
    private void handFailure(ExcuteRuleFlowResult excuteRuleFlowResult, FlowContext flowContext, Throwable failure) {
        List<NodeExcution> failedExecutions = flowContext.getNodeExcutions().values().stream()
                .filter(node -> node.getStatus() == ExecutStatus.FAILURE)
                .collect(Collectors.toList());
        if (!failedExecutions.isEmpty()) {
            NodeExcution nodeExcution = failedExecutions.get(0);
            excuteRuleFlowResult.setErrorMessage(StrUtil.subPre(String.format("节点:[%s] 异常描述:%s", nodeExcution.getId(), nodeExcution.getErrorMessage()), 100));
        } else {
            excuteRuleFlowResult.setErrorMessage(StrUtil.subPre(failure.getMessage(), 100));
        }
        excuteRuleFlowResult.setStatus(RuleFlowStatus.FAILED);
    }

    /**
     * 完成
     *
     * @param flowContext
     * @param ruleFlowModel
     * @param processInstance
     * @param request
     */
    private void doComplete(FlowContext flowContext, RuleFlowModel ruleFlowModel, ExcuteRuleFlowResult processInstance, ExcuteRuleFlow request) {
        Map businessVariables = flowContext.getVariable();
        Map<String, Object> response = VariableTranslateUtils.translate(ruleFlowModel.getBusinessObjectModels(), true, businessVariables);
        processInstance.setResponse(response);
        scanFileOutputs(flowContext, processInstance);
        if (flowContext.isDebugModel()) {
            processInstance.setNodesData(flowContext.getNodesData());
            applicationEventPublisher.publishEvent(RuleFlowDebugEvent.create(flowContext));
        }
        if (StrUtil.isNotBlank(ruleFlowModel.getKey())) {
            applicationEventPublisher.publishEvent(RuleFlowExcuteCompledEvent.create(ExcutingHistoryLogVO.create(processInstance, request.getVariables(), ruleFlowModel.getOriginalJson(), request.getRetryOriginId())));
        }
    }

    private static final String[] FILE_PATH_KEYS = {"outputPath", "filePath"};

    private void scanFileOutputs(FlowContext flowContext, ExcuteRuleFlowResult result) {
        Map<String, Object> nodesData = flowContext.getNodesData();
        for (Map.Entry<String, Object> entry : nodesData.entrySet()) {
            String nodeId = entry.getKey();
            Object output = entry.getValue();
            if (!(output instanceof Map)) {
                continue;
            }
            Map<?, ?> nodeOutput = (Map<?, ?>) output;
            String filePath = null;
            for (String key : FILE_PATH_KEYS) {
                Object val = nodeOutput.get(key);
                if (val instanceof String s && !s.isBlank()) {
                    filePath = s;
                    break;
                }
            }
            if (filePath == null) {
                Object fileModel = nodeOutput.get("file");
                if (fileModel instanceof FileModel fm && fm.getPath() != null) {
                    filePath = fm.getPath();
                } else if (fileModel instanceof Map<?, ?> fmMap) {
                    Object path = fmMap.get("path");
                    if (path instanceof String s && !s.isBlank()) {
                        filePath = s;
                    }
                }
            }
            if (filePath != null) {
                File file = new File(filePath);
                if (file.exists() && file.isFile()) {
                    ExcuteRuleFlowResult.FileOutput fo = new ExcuteRuleFlowResult.FileOutput();
                    fo.setNodeId(nodeId);
                    fo.setFilePath(filePath);
                    fo.setFileName(file.getName());
                    result.getFileOutputs().add(fo);
                }
            }
        }
    }

}