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
package cn.xjbpm.rule.service.tool;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.List;
import java.util.Map;

/**
 * wait_for 条件路径的有效性校验。
 * <p>
 * 只在"路径取不到值，且结果里存在名字相近的字段"时判定条件写错：字段尚未出现（如构建中的
 * {@code $.result}）与路径写错无法区分，误判会打断正常等待，所以没有相近字段就不下结论。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
public final class ProbeConditionValidator {

    private static final int MAX_DEPTH = 3;
    private static final int MAX_CANDIDATES = 12;
    private static final int MAX_CANDIDATE_CHARS = 40;
    private static final int MIN_LEAF_CHARS = 3;

    /**
     * @param valid       条件路径是否可用于本次探测结果
     * @param missingPath 取不到值的条件路径
     * @param candidates  本次结果里相近的实际路径，供模型改写条件
     */
    public record Result(boolean valid, String missingPath, List<String> candidates) {

        private static final Result OK = new Result(true, null, List.of());

        public static Result ok() {
            return OK;
        }

        /**
         * 面向模型的提示：一句规则 + 一份候选，不自动改写路径。
         */
        public String modelHint() {
            if (valid || candidates.isEmpty()) {
                return "";
            }
            return missingPath + " 在本次探测结果中不存在。可用路径：" + String.join("、", candidates.subList(0,
                    Math.min(candidates.size(), 6))) + "。";
        }
    }

    private ProbeConditionValidator() {
    }

    public static Result validate(ProbeCondition.Condition until, ProbeCondition.Condition failIf,
                                  String probeResult) {
        JsonNode root = ProbeCondition.readTree(probeResult);
        if (root == null || !root.isObject()) {
            // 非 JSON 或数组结果：条件按文本/根路径匹配，无法判定路径对错
            return Result.ok();
        }
        Result result = validateOne(until, root);
        return result.valid() ? validateOne(failIf, root) : result;
    }

    private static Result validateOne(ProbeCondition.Condition condition, JsonNode root) {
        if (condition == null || condition.path() == null) {
            return Result.ok();
        }
        String path = condition.path().trim();
        if ("$".equals(path) || "notExists".equals(condition.op())) {
            return Result.ok();
        }
        JsonNode node;
        try {
            node = root.at(ProbeCondition.toPointer(path));
        } catch (IllegalArgumentException e) {
            return new Result(false, path, List.of());
        }
        if (node != null && !node.isMissingNode() && !node.isNull()) {
            return Result.ok();
        }
        List<String> candidates = candidatePaths(root, path);
        // 没有相近字段：可能只是还没出现，不打断等待
        return candidates.isEmpty() ? Result.ok() : new Result(false, path, candidates);
    }

    /**
     * 按叶子名相近程度给出实际路径，形如 {@code $.buildNumber=1672}。
     */
    public static List<String> candidatePaths(String probeResult, String missingPath) {
        JsonNode root = ProbeCondition.readTree(probeResult);
        if (root == null) {
            return List.of();
        }
        return candidatePaths(root, missingPath);
    }

    /**
     * 探测结果里真实存在的路径样本，供模型改写条件；非 JSON 返回空。
     */
    public static List<String> resultPaths(String probeResult) {
        JsonNode root = ProbeCondition.readTree(probeResult);
        if (root == null || !root.isObject()) {
            return List.of();
        }
        List<String> paths = new ArrayList<>();
        for (Leaf leaf : flatten(root)) {
            paths.add(render(leaf));
            if (paths.size() >= MAX_CANDIDATES) {
                break;
            }
        }
        return paths;
    }

    private static List<String> candidatePaths(JsonNode root, String missingPath) {
        String wanted = normalize(leafName(missingPath));
        if (wanted.length() < MIN_LEAF_CHARS) {
            return List.of();
        }
        List<Leaf> hits = new ArrayList<>();
        for (Leaf leaf : flatten(root)) {
            String name = normalize(leafName(leaf.path()));
            if (name.equals(wanted)) {
                hits.add(leaf.withScore(0));
            } else if (!name.isEmpty() && (name.contains(wanted) || wanted.contains(name))) {
                hits.add(leaf.withScore(1));
            }
        }
        hits.sort(Comparator.comparingInt(Leaf::score).thenComparingInt(Leaf::depth).thenComparing(Leaf::path));
        List<String> rendered = new ArrayList<>();
        for (Leaf hit : hits) {
            rendered.add(render(hit));
            if (rendered.size() >= MAX_CANDIDATES) {
                break;
            }
        }
        return rendered;
    }

    /**
     * 广度优先展开到 {@link #MAX_DEPTH} 层，保持字段原始顺序。
     */
    private static List<Leaf> flatten(JsonNode root) {
        List<Leaf> leaves = new ArrayList<>();
        Deque<Leaf> queue = new ArrayDeque<>();
        queue.add(new Leaf("$", root, 0, 0));
        while (!queue.isEmpty()) {
            Leaf current = queue.poll();
            if (current.depth() >= MAX_DEPTH) {
                continue;
            }
            for (Map.Entry<String, JsonNode> child : fieldsOf(current.node())) {
                String key = child.getKey();
                String childPath = key.startsWith("[") ? current.path() + key : current.path() + "." + key;
                Leaf childLeaf = new Leaf(childPath, child.getValue(), current.depth() + 1, 0);
                leaves.add(childLeaf);
                queue.add(childLeaf);
            }
        }
        return leaves;
    }

    private static String render(Leaf leaf) {
        String preview = valuePreview(leaf.node());
        String item = leaf.path() + (preview.isEmpty() ? "" : "=" + preview);
        return item.length() > MAX_CANDIDATE_CHARS ? item.substring(0, MAX_CANDIDATE_CHARS - 1) + "…" : item;
    }

    private static List<Map.Entry<String, JsonNode>> fieldsOf(JsonNode node) {
        if (node.isObject()) {
            List<Map.Entry<String, JsonNode>> entries = new ArrayList<>();
            node.fields().forEachRemaining(entries::add);
            return entries;
        }
        if (node.isArray()) {
            List<Map.Entry<String, JsonNode>> entries = new ArrayList<>();
            for (int i = 0; i < node.size(); i++) {
                entries.add(Map.entry("[" + i + "]", node.get(i)));
            }
            return entries;
        }
        return List.of();
    }

    /**
     * 取路径最后一段字段名，忽略数组下标。
     */
    private static String leafName(String path) {
        String value = path.trim();
        int dot = value.lastIndexOf('.');
        String tail = dot < 0 ? value : value.substring(dot + 1);
        int bracket = tail.indexOf('[');
        return bracket < 0 ? tail : tail.substring(0, bracket);
    }

    private static String normalize(String name) {
        return name == null ? "" : name.toLowerCase().replaceAll("[^a-z0-9]", "");
    }

    private static String valuePreview(JsonNode node) {
        if (node.isTextual()) {
            String text = node.asText("");
            return text.length() > 16 ? "\"" + text.substring(0, 16) + "…\"" : "\"" + text + "\"";
        }
        if (node.isNumber() || node.isBoolean()) {
            return node.asText("");
        }
        if (node.isArray()) {
            return "[" + node.size() + "]";
        }
        return node.isObject() ? "{…}" : "";
    }

    private record Leaf(String path, JsonNode node, int depth, int score) {

        Leaf withScore(int newScore) {
            return new Leaf(path, node, depth, newScore);
        }
    }
}
