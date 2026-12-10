/**
 * Copyright 2025 threefish.
 * <p>
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 * <p>
 * http://www.apache.org/licenses/LICENSE-2.0
 */
package cn.xjbpm.rule.vo;

import lombok.Data;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 站点数据收集（表单 → 站点独立 sqlite）视图对象
 *
 * @author 黄川 huchuc@vip.qq.com
 */
public class SiteDataVO {

    /**
     * 站点内 forms.json 的整体结构
     */
    @Data
    public static class FormsFile {
        private List<FormDef> forms = new ArrayList<>();
    }

    @Data
    public static class FormDef {
        /** 表单标识，同时是提交 URL 的一段，只允许字母数字下划线 */
        private String key;
        private String label;
        private List<FieldDef> fields = new ArrayList<>();
        /** 蜜罐字段名：正常访客不会填它，填了就直接回成功但不入库 */
        private String honeypot;
        /** 本表单行数上限，缺省取全局配置 */
        private Integer maxRows;
        /** 单访客每小时上限，缺省取全局配置 */
        private Integer perIpPerHour;
    }

    @Data
    public static class FieldDef {
        private String name;
        private String label;
        /** text / textarea / number / select / checkbox / date / email */
        private String type = "text";
        private Boolean required;
        private Integer maxLength;
        /** 正则，仅对 text/textarea/email 生效；长度与超时都有限制，见 SiteFormService */
        private String pattern;
        /** select 的可选项，提交值必须命中其中之一 */
        private List<String> options;
        private Double min;
        private Double max;
    }

    /**
     * 记录的等值/区间过滤条件。字段名要么命中表单定义，要么是来源列 ip/ua/device/browser/os/referer；
     * 表单里有同名字段时以表单字段为准
     */
    @Data
    public static class Filter {
        private String field;
        /** eq / ne / contains / gt / gte / lt / lte / in */
        private String op = "eq";
        private String value;
        /** op=in 时的多值 */
        private List<String> values;
    }

    @Data
    public static class RecordQuery {
        private Long id;
        private String formKey;
        private List<Filter> filters;
        /** yyyy-MM-dd 或 yyyy-MM-dd HH:mm:ss */
        private String start;
        private String end;
    }

    @Data
    public static class AggregateRequest {
        private Long id;
        private String formKey;
        /** hour / day / week / month，或表单字段名，或来源列 device / browser / os / ip */
        private String groupBy = "day";
        /** count / sum / avg / min / max / distinctIp */
        private String metric = "count";
        /** sum/avg/min/max 必填的数字字段名 */
        private String metricField;
        private List<Filter> filters;
        private String start;
        private String end;
        /** 分组最多返回多少个桶，按桶标签排序后截断 */
        private Integer limit;
    }

    @Data
    public static class Bucket {
        private String label;
        private Double value;

        public Bucket() {
        }

        public Bucket(String label, Double value) {
            this.label = label;
            this.value = value;
        }
    }

    @Data
    public static class AggregateResult {
        private String formKey;
        private String groupBy;
        private String metric;
        private String metricField;
        private Double total;
        private Long groups;
        private Boolean truncated;
        private List<Bucket> buckets = new ArrayList<>();
    }

    @Data
    public static class RecordItem {
        private Long id;
        private String formKey;
        private Map<String, Object> data;
        private String createdAt;
        /** 访客哈希（sha256(ip+siteKey) 前 16 位）：限流和去重都按它算，不随字段展示变化 */
        private String visitor;
        /** 以下都是服务端从请求本身取到的来源信息，不是访客填的表单字段 */
        private String ip;
        private String ua;
        /** mobile / desktop / bot */
        private String device;
        private String browser;
        private String os;
        private String referer;
    }

    /**
     * 一个表单的定义加上行数，供管理面板与 AI 一次看清结构
     */
    @Data
    public static class FormStat {
        private FormDef form;
        private Long rowCount;
        private String lastCreatedAt;
        /** 访客页面里要 POST 的完整地址 */
        private String submitUrl;
        /** 同源相对地址：站点页面里的 JS 直接 fetch 这个路径即可 */
        private String submitPath;
    }

    @Data
    public static class Overview {
        private Boolean dataEnabled;
        private Boolean dbExists;
        private Long dbSizeBytes;
        private Long totalRows;
        private Integer maxRowsPerForm;
        private Integer maxDbSizeMb;
        private List<FormStat> forms = new ArrayList<>();
        private String message;
    }

    @Data
    public static class DeleteRequest {
        private Long id;
        private String formKey;
        private List<Long> ids;
    }

    /**
     * 服务端从提交请求本身读到的来源信息：这三个值由后端从 HTTP 头取，访客页面报不了
     */
    @Data
    public static class ClientInfo {
        private String ip;
        private String ua;
        private String referer;
    }

    @Data
    public static class SubmitResult {
        private Boolean ok;
        private Long id;
        private String message;
    }
}
