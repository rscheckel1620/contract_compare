package org.contractcompare.identity;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.*;
import javax.crypto.Cipher;
import javax.crypto.spec.*;
import org.contractcompare.common.AppException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class ConfigurationCipher {
    private final String key;

    public ConfigurationCipher(@Value("${app.config-encryption-key:}") String key) {
        this.key = key;
    }

    public boolean configured() {
        return key.matches("[a-fA-F0-9]{64}");
    }

    public String encrypt(String value) {
        try {
            if (!configured())
                throw new AppException(
                        503, "ENCRYPTION_KEY_MISSING", "请先在部署配置中设置 CONFIG_ENCRYPTION_KEY");
            byte[] nonce = new byte[12];
            new SecureRandom().nextBytes(nonce);
            var cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(
                    Cipher.ENCRYPT_MODE,
                    new SecretKeySpec(HexFormat.of().parseHex(key), "AES"),
                    new GCMParameterSpec(128, nonce));
            var data = cipher.doFinal(value.getBytes(StandardCharsets.UTF_8));
            var all = new byte[nonce.length + data.length];
            System.arraycopy(nonce, 0, all, 0, nonce.length);
            System.arraycopy(data, 0, all, nonce.length, data.length);
            return Base64.getEncoder().encodeToString(all);
        } catch (AppException e) {
            throw e;
        } catch (Exception e) {
            throw new AppException(503, "CONFIGURATION_UNAVAILABLE", "配置加密不可用");
        }
    }

    public String decrypt(String value) {
        try {
            var all = Base64.getDecoder().decode(value);
            var cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(
                    Cipher.DECRYPT_MODE,
                    new SecretKeySpec(HexFormat.of().parseHex(key), "AES"),
                    new GCMParameterSpec(128, Arrays.copyOfRange(all, 0, 12)));
            return new String(
                    cipher.doFinal(Arrays.copyOfRange(all, 12, all.length)),
                    StandardCharsets.UTF_8);
        } catch (Exception e) {
            throw new AppException(503, "CONFIGURATION_UNAVAILABLE", "无法解密身份配置，请核对部署密钥");
        }
    }
}
