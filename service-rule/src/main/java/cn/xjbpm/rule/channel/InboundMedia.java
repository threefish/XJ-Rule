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

package cn.xjbpm.rule.channel;

/**
 * 入站媒体的下载凭据，只在本轮内存里存在。
 * <p>
 * 下载地址是通道侧临时地址（企微为五分钟有效），aeskey 让下载内容以密文存储；
 * 两者都不进会话表、不进落库转轮，重启后拿旧地址必然失效——这与 req_id 同一条纪律。
 * <p>
 * 钉钉这类通道回调只给一次性下载码，地址要在真正下载前再换：把换链放进
 * {@link UrlResolver}，下载发生在工作线程，回调线程不必为了换链等待。
 *
 * @param mediaType  通道侧媒体类型：image / file
 * @param url        下载地址；需要延后换取时为 null
 * @param aesKey     解密密钥，通道未加密时可为 null
 * @param fileName   通道侧原始文件名，未提供时可为 null
 * @param urlResolver 延后解析下载地址，静态地址时为 null
 * @param cryptoAlgorithm 下载内容的解密算法
 * @author 黄川 huchuc@vip.qq.com
 */
public record InboundMedia(String mediaType, String url, String aesKey, String fileName,
                           UrlResolver urlResolver, CryptoAlgorithm cryptoAlgorithm) {

    public InboundMedia(String mediaType, String url, String aesKey) {
        this(mediaType, url, aesKey, null, null);
    }

    public InboundMedia(String mediaType, String url, String aesKey, String fileName, UrlResolver urlResolver) {
        this(mediaType, url, aesKey, fileName, urlResolver, CryptoAlgorithm.WECOM_AES_CBC);
    }

    public InboundMedia {
        cryptoAlgorithm = cryptoAlgorithm == null ? CryptoAlgorithm.WECOM_AES_CBC : cryptoAlgorithm;
    }

    public boolean isImage() {
        return "image".equalsIgnoreCase(mediaType);
    }

    public boolean isFile() {
        return "file".equalsIgnoreCase(mediaType);
    }

    /**
     * 下载前调用。解析失败直接抛出，由媒体服务计入本轮失败项，不影响其余附件。
     */
    public String resolveUrl() {
        return urlResolver == null ? url : urlResolver.resolve();
    }

    /**
     * UrlResolver服务
     *
     * @author 黄川 huchuc@vip.qq.com
     */
    @FunctionalInterface
    public interface UrlResolver {
        String resolve();
    }

    public enum CryptoAlgorithm {
        WECOM_AES_CBC,
        WECHAT_AES_ECB
    }
}
