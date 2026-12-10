/**
 * Copyright 2025 threefish.
 * <p>
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 * <p>
 * http://www.apache.org/licenses/LICENSE-2.0
 */

package cn.xjbpm.rule.channel.wechat;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.HexFormat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class WeChatMediaCryptoTest {

    @Test
    void ecbRoundTripAcceptsAllInboundKeyEncodings() {
        byte[] plaintext = "图片与文件".getBytes(StandardCharsets.UTF_8);
        byte[] key = WeChatMediaCrypto.randomKey();
        byte[] ciphertext = WeChatMediaCrypto.encrypt(plaintext, key);
        String hex = HexFormat.of().formatHex(key);

        assertThat(WeChatMediaCrypto.decrypt(ciphertext, hex)).isEqualTo(plaintext);
        assertThat(WeChatMediaCrypto.decrypt(ciphertext,
                Base64.getEncoder().encodeToString(key))).isEqualTo(plaintext);
        assertThat(WeChatMediaCrypto.decrypt(ciphertext,
                Base64.getEncoder().encodeToString(hex.getBytes(StandardCharsets.US_ASCII)))).isEqualTo(plaintext);
    }

    @Test
    void outboundKeyUsesBase64OfHexTextToMatchTheReferenceProtocol() {
        byte[] key = HexFormat.of().parseHex("000102030405060708090a0b0c0d0e0f");

        String encoded = WeChatMediaCrypto.mediaAesKey(key);

        assertThat(new String(Base64.getDecoder().decode(encoded), StandardCharsets.US_ASCII))
                .isEqualTo("000102030405060708090a0b0c0d0e0f");
        assertThat(WeChatMediaCrypto.paddedSize(0)).isEqualTo(16);
        assertThat(WeChatMediaCrypto.paddedSize(16)).isEqualTo(32);
        assertThat(WeChatMediaCrypto.paddedSize(17)).isEqualTo(32);
    }

    @Test
    void malformedKeysAndCiphertextAreRejected() {
        assertThatThrownBy(() -> WeChatMediaCrypto.decrypt(new byte[16], "not-a-key"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> WeChatMediaCrypto.decrypt(new byte[15], "00".repeat(16)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("整数倍");
    }
}
