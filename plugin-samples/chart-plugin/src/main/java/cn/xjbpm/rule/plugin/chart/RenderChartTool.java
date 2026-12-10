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

package cn.xjbpm.rule.plugin.chart;

import cn.xjbpm.rule.plugin.api.PluginTool;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 图表生成插件：把简化参数转换成 Chart.js v4 配置，生成 QuickChart 图片 URL。
 * 仅依赖 JDK，无 API Key。
 */
public class RenderChartTool implements PluginTool {

    private static final String CHART_URL = "https://quickchart.io/chart";
    private static final int MAX_URL_LENGTH = 15000;
    private static final int MAX_DATASETS = 20;
    private static final int MAX_POINTS = 5000;

    @Override
    public Object execute(Map<String, Object> args) {
        int width = clamp(intValue(args.get("width"), 800), 200, 2000);
        int height = clamp(intValue(args.get("height"), 450), 200, 2000);
        String background = text(args.get("background"));
        if (background == null) {
            background = "white";
        }
        if (background.length() > 40) {
            throw new IllegalArgumentException("background 颜色值过长");
        }
        String format = text(args.get("format"));
        format = format == null ? "png" : format.toLowerCase(Locale.ROOT);
        if (!format.equals("png") && !format.equals("svg")) {
            throw new IllegalArgumentException("format 只支持 png 或 svg");
        }

        String chartType;
        String title;
        Map<String, Object> config;
        Object rawConfig = args.get("config");
        if (rawConfig != null) {
            config = asMap(rawConfig);
            if (config.isEmpty()) {
                throw new IllegalArgumentException("config 不能为空对象");
            }
            config.putIfAbsent("version", "4");
            chartType = text(config.get("type"));
            title = extractTitle(config);
            if (title == null) {
                title = text(args.get("title"));
            }
        } else {
            String inputType = text(args.get("type"));
            inputType = inputType == null ? "bar" : inputType;

            boolean area = false;
            boolean horizontal = false;
            boolean stacked = false;
            String normalized = inputType.toLowerCase(Locale.ROOT).replace("-", "_").replace(" ", "");
            switch (normalized) {
                case "bar", "line", "pie", "doughnut", "radar", "scatter", "bubble" -> chartType = normalized;
                case "polararea" -> chartType = "polarArea";
                case "area" -> {
                    chartType = "line";
                    area = true;
                }
                case "horizontalbar" -> {
                    chartType = "bar";
                    horizontal = true;
                }
                case "stackedbar" -> {
                    chartType = "bar";
                    stacked = true;
                }
                default -> throw new IllegalArgumentException("不支持的图表类型：" + inputType
                        + "。可用：bar、line、area、pie、doughnut、radar、polarArea、scatter、bubble、horizontalBar、stackedBar");
            }

            title = text(args.get("title"));
            List<Object> labels = asList(args.get("labels"));
            List<Object> rawDatasets = asList(args.get("datasets"));
            if (rawDatasets.isEmpty()) {
                throw new IllegalArgumentException("datasets 不能为空，每项至少包含 data 数组");
            }
            if (labels.isEmpty() && !normalized.equals("scatter") && !normalized.equals("bubble")) {
                throw new IllegalArgumentException("labels 不能为空；散点图/气泡图可省略 labels，改用 {x,y} 数据点");
            }

            List<Object> datasets = new ArrayList<>();
            int points = 0;
            for (Object rawDataset : rawDatasets) {
                Map<String, Object> dataset = asMap(rawDataset);
                Object data = dataset.get("data");
                if (!(data instanceof List<?> list) || list.isEmpty()) {
                    throw new IllegalArgumentException("每个 dataset 都必须包含非空 data 数组");
                }
                if (area && !dataset.containsKey("fill")) {
                    dataset.put("fill", true);
                }
                datasets.add(dataset);
                points += list.size();
            }
            if (datasets.size() > MAX_DATASETS) {
                throw new IllegalArgumentException("datasets 最多 " + MAX_DATASETS + " 组");
            }
            if (points > MAX_POINTS) {
                throw new IllegalArgumentException("数据点最多 " + MAX_POINTS + " 个");
            }

            Map<String, Object> data = new LinkedHashMap<>();
            if (!labels.isEmpty()) {
                data.put("labels", labels);
            }
            data.put("datasets", datasets);

            config = new LinkedHashMap<>();
            config.put("type", chartType);
            config.put("data", data);
            config.put("options", buildOptions(args, title, horizontal, stacked));
            config.put("version", "4");
        }

        String json = stringify(config);
        String imageUrl = CHART_URL
                + "?w=" + width
                + "&h=" + height
                + "&bkg=" + URLEncoder.encode(background, StandardCharsets.UTF_8)
                + "&f=" + format
                + "&version=4"
                + "&devicePixelRatio=1"
                + "&c=" + URLEncoder.encode(json, StandardCharsets.UTF_8);
        if (imageUrl.length() > MAX_URL_LENGTH) {
            throw new IllegalArgumentException("图表配置过大（URL 长度 " + imageUrl.length()
                    + "），请减少 labels/datasets 数量或改用更精简的数据");
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("success", true);
        result.put("chartType", chartType);
        if (title != null) {
            result.put("title", title);
        }
        result.put("width", width);
        result.put("height", height);
        result.put("format", format);
        result.put("imageUrl", imageUrl);
        result.put("source", "QuickChart");
        return result;
    }

    private static Map<String, Object> buildOptions(Map<String, Object> args, String title,
                                                    boolean horizontal, boolean stacked) {
        Map<String, Object> options = new LinkedHashMap<>();
        Map<String, Object> plugins = new LinkedHashMap<>();

        if (title != null) {
            Map<String, Object> titleConfig = new LinkedHashMap<>();
            titleConfig.put("display", true);
            titleConfig.put("text", title);
            titleConfig.put("font", Map.of("size", 16, "weight", "bold"));
            titleConfig.put("padding", Map.of("top", 8, "bottom", 12));
            plugins.put("title", titleConfig);
            options.put("title", titleConfig);
        }

        Map<String, Object> legend = new LinkedHashMap<>();
        legend.put("display", booleanValue(args.get("legend"), true));
        legend.put("position", "bottom");
        plugins.put("legend", legend);
        options.put("legend", legend);
        options.put("plugins", plugins);

        String xTitle = text(args.get("x_title"));
        String yTitle = text(args.get("y_title"));
        if (xTitle != null || yTitle != null || stacked) {
            Map<String, Object> x = new LinkedHashMap<>();
            Map<String, Object> y = new LinkedHashMap<>();
            if (xTitle != null) {
                x.put("title", Map.of("display", true, "text", xTitle));
            }
            if (yTitle != null) {
                y.put("title", Map.of("display", true, "text", yTitle));
            }
            if (stacked) {
                x.put("stacked", true);
                y.put("stacked", true);
            }
            Map<String, Object> scales = new LinkedHashMap<>();
            scales.put("x", x);
            scales.put("y", y);
            options.put("scales", scales);
        }
        if (horizontal) {
            options.put("indexAxis", "y");
        }

        Map<String, Object> userOptions = asMap(args.get("options"));
        deepMerge(options, userOptions);
        return options;
    }

    private static String extractTitle(Map<String, Object> config) {
        Map<String, Object> options = asMap(config.get("options"));
        String title = text(asMap(asMap(options.get("plugins")).get("title")).get("text"));
        if (title == null) {
            title = text(asMap(options.get("title")).get("text"));
        }
        return title;
    }

    private static void deepMerge(Map<String, Object> target, Map<String, Object> override) {
        for (Map.Entry<String, Object> entry : override.entrySet()) {
            Object existing = target.get(entry.getKey());
            Object value = entry.getValue();
            if (existing instanceof Map<?, ?> existingMap && value instanceof Map<?, ?> valueMap) {
                Map<String, Object> merged = asMap(existingMap);
                deepMerge(merged, asMap(valueMap));
                target.put(entry.getKey(), merged);
            } else {
                target.put(entry.getKey(), value);
            }
        }
    }

    private static String stringify(Object value) {
        StringBuilder result = new StringBuilder();
        write(value, result);
        return result.toString();
    }

    private static void write(Object value, StringBuilder out) {
        if (value == null) {
            out.append("null");
            return;
        }
        if (value instanceof String text) {
            quote(text, out);
            return;
        }
        if (value instanceof Number || value instanceof Boolean) {
            out.append(value);
            return;
        }
        if (value instanceof Map<?, ?> map) {
            out.append('{');
            boolean first = true;
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                if (!first) {
                    out.append(',');
                }
                first = false;
                quote(String.valueOf(entry.getKey()), out);
                out.append(':');
                write(entry.getValue(), out);
            }
            out.append('}');
            return;
        }
        if (value instanceof Iterable<?> iterable) {
            out.append('[');
            boolean first = true;
            for (Object item : iterable) {
                if (!first) {
                    out.append(',');
                }
                first = false;
                write(item, out);
            }
            out.append(']');
            return;
        }
        quote(String.valueOf(value), out);
    }

    private static void quote(String value, StringBuilder out) {
        out.append('"');
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                case '\b' -> out.append("\\b");
                case '\f' -> out.append("\\f");
                default -> {
                    if (c < 0x20) {
                        out.append(String.format("\\u%04x", (int) c));
                    } else {
                        out.append(c);
                    }
                }
            }
        }
        out.append('"');
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    private static Map<String, Object> asMap(Object value) {
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> result = new LinkedHashMap<>();
            map.forEach((key, item) -> result.put(String.valueOf(key), item));
            return result;
        }
        return new LinkedHashMap<>();
    }

    private static List<Object> asList(Object value) {
        if (value instanceof List<?> list) {
            return new ArrayList<>(list);
        }
        return new ArrayList<>();
    }

    private static String text(Object value) {
        if (value == null) {
            return null;
        }
        String result = String.valueOf(value).trim();
        return result.isEmpty() ? null : result;
    }

    private static int intValue(Object value, int fallback) {
        if (value instanceof Number number) {
            return number.intValue();
        }
        try {
            return value == null ? fallback : (int) Double.parseDouble(String.valueOf(value));
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static boolean booleanValue(Object value, boolean fallback) {
        if (value instanceof Boolean bool) {
            return bool;
        }
        if (value == null) {
            return fallback;
        }
        return Boolean.parseBoolean(String.valueOf(value));
    }
}
