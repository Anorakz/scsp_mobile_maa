import java.nio.file.*;
import java.security.*;
import java.util.Base64;
import java.util.HexFormat;
import java.nio.charset.StandardCharsets;

// java tools/SignResource.java pi-172-1 dist/SCSP-MAA-resources.zip
class SignResource {
    public static void main(String[] args) throws Exception {
        String tag = args[0];
        if (!tag.matches("pi-[1-9][0-9]*-[1-9][0-9]*")) throw new IllegalArgumentException(tag);
        var store = KeyStore.getInstance(Path.of(System.getenv("KEYSTORE_PATH")).toFile(),
            System.getenv("KEYSTORE_PASSWORD").toCharArray());
        var key = (PrivateKey) store.getKey(System.getenv("KEY_ALIAS"), System.getenv("KEY_PASSWORD").toCharArray());
        var hash = MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(Path.of(args[1])));
        var signature = Signature.getInstance("SHA256withRSA");
        signature.initSign(key);
        signature.update((tag + ":" + HexFormat.of().formatHex(hash)).getBytes(StandardCharsets.UTF_8));
        System.out.println("signature:" + Base64.getEncoder().encodeToString(signature.sign()));
    }
}
