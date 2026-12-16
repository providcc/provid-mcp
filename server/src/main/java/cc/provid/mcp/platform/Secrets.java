package cc.provid.mcp.platform;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;

/** Stable token helpers and sealed state envelopes using the unified master key. */
public final class Secrets {
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final int IV_LEN = 12;
    private final SecretKeySpec key;

    public Secrets(String masterKey) {
        if (masterKey == null || masterKey.isBlank() || masterKey.length() < 32)
            throw new IllegalArgumentException("Set PROVID_MCP_MASTER_KEY (32+ characters)");
        this.key = Crypto.derive(masterKey);
    }

    public static String random() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    public static String digest(String text) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256")
                    .digest((text == null ? "" : text).getBytes(StandardCharsets.UTF_8));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(hash);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    public byte[] seal(byte[] data) throws GeneralSecurityException {
        byte[] nonce = new byte[IV_LEN];
        RANDOM.nextBytes(nonce);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(128, nonce));
        cipher.updateAAD(new byte[] {1});
        return ByteBuffer.allocate(data.length + 1 + IV_LEN + 16)
                .put((byte) 1)
                .put(nonce)
                .put(cipher.doFinal(data))
                .array();
    }

    public byte[] open(byte[] data) throws GeneralSecurityException {
        if (data.length < 1 + IV_LEN + 16 || data[0] != 1)
            throw new GeneralSecurityException("Unknown envelope version");
        byte[] nonce = new byte[IV_LEN];
        System.arraycopy(data, 1, nonce, 0, IV_LEN);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, nonce));
        cipher.updateAAD(new byte[] {data[0]});
        return cipher.doFinal(data, 1 + IV_LEN, data.length - 1 - IV_LEN);
    }
}
