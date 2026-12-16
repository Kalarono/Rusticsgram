package io.rustics.gram;

import android.util.Base64;
import java.math.BigInteger;
import java.net.URL;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.util.Arrays;
import javax.crypto.*;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import javax.net.ssl.HttpsURLConnection;

/** Web Push is a wakeup only. Never persist decryption keys or interpret a push as a chat message. */
final class WebPush {
    static final String PROVIDER="org.unifiedpush.distributor.fcm";
    static boolean gateway(String url) {
        return url!=null && url.matches("https://fcm[.]distributor[.]unifiedpush[.]org/wpfcm[?]t=[A-Za-z0-9_=:\\-]{12,850}");
    }
    private static String encode(byte[] bytes) {
        return Base64.encodeToString(bytes, Base64.NO_PADDING|Base64.NO_WRAP|Base64.URL_SAFE);
    }
    private static void coordinate(ByteBuffer buffer,BigInteger value) {
        byte[] raw=value.toByteArray();
        int n=Math.min(32,raw.length);
        buffer.put(new byte[32-n]).put(raw,raw.length-n,n);
    }
    private static byte[] point(KeyPair pair) {
        java.security.spec.ECPoint point=((ECPublicKey)pair.getPublic()).getW();
        ByteBuffer data=ByteBuffer.allocate(65).put((byte)4);
        coordinate(data,point.getAffineX());coordinate(data,point.getAffineY());
        return data.array();
    }
    private static byte[] mac(byte[] key,byte[]... pieces) throws GeneralSecurityException {
        Mac mac=Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(key,"HmacSHA256"));
        for(byte[] piece:pieces)mac.update(piece);
        return mac.doFinal();
    }
    private static byte[] ascii(String s){return s.getBytes(StandardCharsets.US_ASCII);}
    static String digest(byte[] raw) throws GeneralSecurityException {
        return encode(MessageDigest.getInstance("SHA-256").digest(raw));
    }
    final String publicKey,authKey;
    final byte[] probe;

    WebPush() throws GeneralSecurityException {
        SecureRandom random=new SecureRandom();
        KeyPairGenerator generator=KeyPairGenerator.getInstance("EC");
        generator.initialize(new ECGenParameterSpec("secp256r1"),random);
        KeyPair recipient=generator.generateKeyPair(),sender=generator.generateKeyPair();
        byte[] ua=point(recipient),as=point(sender),salt=new byte[16],auth=new byte[16];
        random.nextBytes(auth);random.nextBytes(salt);
        publicKey=encode(ua);authKey=encode(auth);
        // RFC 8291, one aes128gcm record. The test only contains a fixed marker.
        KeyAgreement agreement=KeyAgreement.getInstance("ECDH");
        agreement.init(sender.getPrivate());
        agreement.doPhase(recipient.getPublic(),true);
        byte[] ikm=mac(mac(auth,agreement.generateSecret()),ascii("WebPush: info\0"),ua,as,new byte[]{1});
        byte[] prk=mac(salt,ikm);
        byte[] cek=Arrays.copyOf(mac(prk,ascii("Content-Encoding: aes128gcm\0\1")),16);
        byte[] nonce=Arrays.copyOf(mac(prk,ascii("Content-Encoding: nonce\0\1")),12);
        Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE,new SecretKeySpec(cek,"AES"),new GCMParameterSpec(128,nonce));
        byte[] record=cipher.doFinal(ascii("rusticsgram-check\2"));
        probe=ByteBuffer.allocate(86+record.length).put(salt).putInt(4096).put((byte)65).put(as).put(record).array();
    }
    boolean send(String url) throws java.io.IOException {
        if(!gateway(url))return false;
        HttpsURLConnection http=(HttpsURLConnection)new URL(url).openConnection();
        try {
            http.setInstanceFollowRedirects(false);
            http.setConnectTimeout(8000);http.setReadTimeout(8000);
            http.setRequestMethod("POST");http.setDoOutput(true);
            http.setRequestProperty("Content-Type","application/octet-stream");
            http.setRequestProperty("Content-Encoding","aes128gcm");
            http.setRequestProperty("TTL","60");
            http.setRequestProperty("Urgency","high");
            http.setFixedLengthStreamingMode(probe.length);
            try(java.io.OutputStream out=http.getOutputStream()){out.write(probe);}
            int code=http.getResponseCode();
            return code>=200 && code<300;
        } finally {http.disconnect();}
    }
}
