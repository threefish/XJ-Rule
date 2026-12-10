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

package cn.xjbpm.rule.mcp.tool;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.jupiter.api.Test;

import java.math.BigInteger;
import java.util.Base64;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * BaiduOcrToolHandlerTest服务
 *
 * @author 黄川 huchuc@vip.qq.com
 */
class BaiduOcrToolHandlerTest {

    @Test
    void resolveOcrTypeUsesGeneralBasicByDefault() {
        BaiduOcrToolHandler.OcrSelection selection = BaiduOcrToolHandler.resolveOcrType(null);
        assertEquals(BaiduOcrToolHandler.OcrType.GENERAL_BASIC, selection.type());
        assertNull(selection.side());
    }

    @Test
    void resolveOcrTypeSupportsAliases() {
        assertEquals(BaiduOcrToolHandler.OcrType.GENERAL_BASIC,
                BaiduOcrToolHandler.resolveOcrType("text").type());
        assertEquals(BaiduOcrToolHandler.OcrType.ACCURATE_BASIC,
                BaiduOcrToolHandler.resolveOcrType("GENERAL-ACCURATE").type());
        assertEquals(BaiduOcrToolHandler.OcrType.BANKCARD,
                BaiduOcrToolHandler.resolveOcrType(" bank_card ").type());
        assertEquals(BaiduOcrToolHandler.OcrType.IDCARD,
                BaiduOcrToolHandler.resolveOcrType("id_card").type());

        BaiduOcrToolHandler.OcrSelection back = BaiduOcrToolHandler.resolveOcrType("id_card_back");
        assertEquals(BaiduOcrToolHandler.OcrType.IDCARD, back.type());
        assertEquals("back", back.side());
    }

    @Test
    void resolveOcrTypeRejectsUnsupportedValue() {
        assertThrows(IllegalArgumentException.class, () -> BaiduOcrToolHandler.resolveOcrType("table"));
    }

    @Test
    void resolveSideDefaultsToFrontAndValidates() {
        assertEquals("front", BaiduOcrToolHandler.resolveSide(null));
        assertEquals("front", BaiduOcrToolHandler.resolveSide("  "));
        assertEquals("back", BaiduOcrToolHandler.resolveSide(" BACK "));
        assertThrows(IllegalArgumentException.class, () -> BaiduOcrToolHandler.resolveSide("up"));
    }

    @Test
    void resolveLanguageTypeDefaultsAndValidates() {
        assertEquals("CHN_ENG", BaiduOcrToolHandler.resolveLanguageType(null));
        assertEquals("ENG", BaiduOcrToolHandler.resolveLanguageType("eng"));
        assertThrows(IllegalArgumentException.class, () -> BaiduOcrToolHandler.resolveLanguageType("xxx"));
    }

    @Test
    void normalizeBase64HandlesDataUriAndWhitespace() {
        String expected = Base64.getEncoder().encodeToString("hello".getBytes());
        assertEquals(expected, BaiduOcrToolHandler.normalizeBase64("data:image/png;base64," + expected));
        assertEquals(expected, BaiduOcrToolHandler.normalizeBase64("aGVs\nbG8="));
        assertEquals(expected, BaiduOcrToolHandler.normalizeBase64(" aGVsbG8 "));
    }

    @Test
    void normalizeBase64ConvertsUrlSafeAlphabet() {
        byte[] bytes = new byte[]{(byte) 0xFB, (byte) 0xFF, (byte) 0xBF};
        String standard = Base64.getEncoder().encodeToString(bytes);
        String urlSafe = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        String normalized = BaiduOcrToolHandler.normalizeBase64(urlSafe);
        assertEquals(standard, normalized);
        assertEquals(3, Base64.getDecoder().decode(normalized).length);
    }

    @Test
    void normalizeBase64RejectsInvalidInput() {
        assertThrows(IllegalArgumentException.class, () -> BaiduOcrToolHandler.normalizeBase64("abc$"));
        assertThrows(IllegalArgumentException.class, () -> BaiduOcrToolHandler.normalizeBase64("a"));
        assertThrows(IllegalArgumentException.class, () -> BaiduOcrToolHandler.normalizeBase64("data:image/png,abc"));
    }

    @Test
    void detectImageFormatRecognizesSupportedFormats() {
        assertEquals("JPEG", BaiduOcrToolHandler.detectImageFormat(
                new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, 0}));
        assertEquals("PNG", BaiduOcrToolHandler.detectImageFormat(
                new byte[]{(byte) 0x89, 'P', 'N', 'G', 0}));
        assertEquals("BMP", BaiduOcrToolHandler.detectImageFormat(new byte[]{'B', 'M', 0, 0}));
        assertNull(BaiduOcrToolHandler.detectImageFormat(new byte[]{1, 2, 3, 4}));
    }

    @Test
    @SuppressWarnings("unchecked")
    void parseResultBuildsTextFromWordsArray() {
        JSONObject result = new JSONObject();
        result.put("log_id", 123456789L);
        result.put("direction", 0);
        result.put("words_result", new JSONArray()
                .put(new JSONObject().put("words", "第一行").put("location", new JSONObject()))
                .put(new JSONObject().put("words", "第二行")));

        Map<String, Object> parsed = BaiduOcrToolHandler.parseResult("general_basic", result);

        assertEquals("text", parsed.get("resultKind"));
        assertEquals("第一行\n第二行", parsed.get("fullText"));
        assertEquals(2, parsed.get("lineCount"));
        assertEquals("123456789", parsed.get("logId"));
        assertEquals(0, parsed.get("direction"));
        assertEquals(false, parsed.get("truncated"));
        assertEquals(false, parsed.get("empty"));
        assertFalse(parsed.containsKey("fields"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void parseResultBuildsFieldsFromIdCardObject() {
        JSONObject words = new JSONObject();
        words.put("姓名", new JSONObject().put("words", "张三").put("location", new JSONObject()));
        words.put("公民身份号码", new JSONObject().put("words", "110101199001011234"));
        JSONObject result = new JSONObject();
        result.put("words_result", words);
        result.put("image_status", "normal");
        result.put("risk_type", "1");

        Map<String, Object> parsed = BaiduOcrToolHandler.parseResult("idcard", result);
        Map<String, String> fields = (Map<String, String>) parsed.get("fields");

        assertEquals("structured", parsed.get("resultKind"));
        assertEquals("张三", fields.get("姓名"));
        assertEquals("110101199001011234", fields.get("公民身份号码"));
        assertEquals(2, parsed.get("fieldCount"));
        assertEquals("normal", parsed.get("imageStatus"));
        assertEquals("1", parsed.get("riskType"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void parseResultReadsBankCardResultObject() {
        JSONObject card = new JSONObject();
        card.put("BankCardNumber", "6222020200112233445");
        card.put("BankName", "中国工商银行");
        JSONObject result = new JSONObject();
        result.put("result", card);

        Map<String, Object> parsed = BaiduOcrToolHandler.parseResult("bankcard", result);
        Map<String, String> fields = (Map<String, String>) parsed.get("fields");

        assertEquals("6222020200112233445", fields.get("BankCardNumber"));
        assertEquals("中国工商银行", fields.get("BankName"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void parseResultJoinsInvoiceArrayFields() {
        JSONObject words = new JSONObject();
        words.put("InvoiceNum", new JSONArray().put(new JSONObject().put("word", "12345678")));
        words.put("CommodityName", new JSONArray()
                .put(new JSONObject().put("word", "商品A"))
                .put(new JSONObject().put("word", "商品B")));
        JSONObject result = new JSONObject();
        result.put("words_result", words);

        Map<String, Object> parsed = BaiduOcrToolHandler.parseResult("vat_invoice", result);
        Map<String, String> fields = (Map<String, String>) parsed.get("fields");

        assertEquals("12345678", fields.get("InvoiceNum"));
        assertEquals("商品A；商品B", fields.get("CommodityName"));
    }

    @Test
    void parseResultKeepsLargeLogIdAsString() {
        JSONObject result = new JSONObject();
        result.put("log_id", new BigInteger("123456789012345678901234567890"));
        result.put("words_result", new JSONArray());

        Map<String, Object> parsed = BaiduOcrToolHandler.parseResult("general_basic", result);

        assertEquals("123456789012345678901234567890", parsed.get("logId"));
    }

    @Test
    void parseResultTruncatesVeryLongText() {
        String longText = "字".repeat(25_000);
        JSONObject result = new JSONObject();
        result.put("words_result", new JSONArray().put(new JSONObject().put("words", longText)));

        Map<String, Object> parsed = BaiduOcrToolHandler.parseResult("accurate_basic", result);

        assertEquals(25_000, parsed.get("fullTextLength"));
        assertEquals(20_000, ((String) parsed.get("fullText")).length());
        assertEquals(true, parsed.get("truncated"));
    }

    @Test
    void mapErrorExplainsCommonErrorCodes() {
        assertTrue(BaiduOcrToolHandler.mapError(new JSONObject()
                .put("error_code", 110).put("error_msg", "Access token invalid"))
                .contains("access token"));
        assertTrue(BaiduOcrToolHandler.mapError(new JSONObject()
                .put("error_code", 17).put("error_msg", "Open api daily request limit reached"))
                .contains("每日请求量"));
        assertTrue(BaiduOcrToolHandler.mapError(new JSONObject()
                .put("error_code", 216201).put("error_msg", "image format error"))
                .contains("图片格式不支持"));
        assertTrue(BaiduOcrToolHandler.mapError(new JSONObject()
                .put("error_code", 216202).put("error_msg", "image size error"))
                .contains("图片大小"));
    }

    @Test
    void isTokenErrorOnlyMatchesExpiredTokenCodes() {
        assertTrue(BaiduOcrToolHandler.isTokenError(new JSONObject().put("error_code", 110)));
        assertTrue(BaiduOcrToolHandler.isTokenError(new JSONObject().put("error_code", 111)));
        assertFalse(BaiduOcrToolHandler.isTokenError(new JSONObject().put("error_code", 17)));
        assertFalse(BaiduOcrToolHandler.isTokenError(new JSONObject()));
    }
}
