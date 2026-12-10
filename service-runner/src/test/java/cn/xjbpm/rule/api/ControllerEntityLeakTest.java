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

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.core.type.filter.AnnotationTypeFilter;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.lang.reflect.GenericArrayType;
import java.lang.reflect.Method;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.lang.reflect.TypeVariable;
import java.lang.reflect.WildcardType;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Controller 不得直接返回 JPA 实体：实体的持久化字段与关联关系会随数据库结构变化，
 * 且容易把敏感列（密钥哈希、密文等）带进响应。统一返回 VO。
 */
class ControllerEntityLeakTest {

    private static final String API_PACKAGE = "cn.xjbpm.rule.api";
    private static final String ENTITY_PACKAGE = "cn.xjbpm.rule.repository.entity";

    @Test
    void noControllerHandlerReturnsJpaEntity() throws Exception {
        ClassPathScanningCandidateComponentProvider scanner =
                new ClassPathScanningCandidateComponentProvider(false);
        scanner.addIncludeFilter(new AnnotationTypeFilter(RestController.class));

        Map<String, String> violations = new TreeMap<>();
        for (BeanDefinition candidate : scanner.findCandidateComponents(API_PACKAGE)) {
            Class<?> controller = Class.forName(candidate.getBeanClassName());
            for (Method method : controller.getDeclaredMethods()) {
                if (AnnotatedElementUtils.findMergedAnnotation(method, RequestMapping.class) == null) {
                    continue;
                }
                List<String> leaked = entityTypesIn(method.getGenericReturnType());
                if (!leaked.isEmpty()) {
                    violations.put(controller.getSimpleName() + "#" + method.getName(), leaked.toString());
                }
            }
        }

        assertThat(violations)
                .as("Controller handler 不得直接返回 JPA 实体，请改为 VO")
                .isEmpty();
    }

    private List<String> entityTypesIn(Type type) {
        List<String> found = new ArrayList<>();
        collect(type, found, new HashSet<>());
        return found;
    }

    private void collect(Type type, List<String> found, Set<Type> seen) {
        if (type == null || !seen.add(type)) {
            return;
        }
        if (type instanceof Class<?> clazz) {
            if (clazz.isArray()) {
                collect(clazz.getComponentType(), found, seen);
            } else if (clazz.getPackageName().startsWith(ENTITY_PACKAGE)) {
                found.add(clazz.getName());
            }
        } else if (type instanceof ParameterizedType parameterized) {
            collect(parameterized.getRawType(), found, seen);
            for (Type argument : parameterized.getActualTypeArguments()) {
                collect(argument, found, seen);
            }
        } else if (type instanceof GenericArrayType array) {
            collect(array.getGenericComponentType(), found, seen);
        } else if (type instanceof WildcardType wildcard) {
            for (Type bound : wildcard.getUpperBounds()) {
                collect(bound, found, seen);
            }
        } else if (type instanceof TypeVariable<?> variable) {
            for (Type bound : variable.getBounds()) {
                collect(bound, found, seen);
            }
        }
    }
}
