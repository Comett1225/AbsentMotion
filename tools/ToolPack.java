import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.Signature;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;
import java.util.HexFormat;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

public class ToolPack {
    static final String KEY_ID = "tools-2026-12";
    static final String PUBLIC_KEY = "MCowBQYDK2VwAyEASw7UWbXUrSPk9uK6fL2A/O+ENZLjbQ+ZRlFf0jXPOz8=";
    static final Pattern WASM = Pattern.compile("[A-Za-z0-9_-][A-Za-z0-9._-]{0,58}\\.wasm");
    static final Pattern AUDIO = Pattern.compile("[A-Za-z0-9_-][A-Za-z0-9._ -]{0,58}\\.(mp3|wav|ogg|m4a|flac|opus)", Pattern.CASE_INSENSITIVE);
    static final java.util.Set<String> FIXED = java.util.Set.of("tool.json", "main.js", "logo.svg", "README.md", "LICENSE", "LICENSE.txt");

    public static void main(String[] a) throws Exception {
        switch (a.length == 0 ? "" : a[0]) {
            case "pack" -> pack(Path.of(a[1]), Path.of(a[2]));
            case "verify" -> System.exit(verify(Path.of(a[1])) ? 0 : 1);
            default -> {
                System.err.println("usage: ToolPack.java pack <tool-folder> <out.amtool>");
                System.err.println("       ToolPack.java verify <tool.amtool>");
                System.exit(2);
            }
        }
    }

    static boolean allowed(String name) {
        return FIXED.contains(name) || WASM.matcher(name).matches() || AUDIO.matcher(name).matches();
    }

    static void pack(Path folder, Path out) throws Exception {
        TreeMap<String, byte[]> files = new TreeMap<>();
        try (var list = Files.list(folder)) {
            for (Path p : (Iterable<Path>) list::iterator) {
                String name = p.getFileName().toString();
                if (Files.isRegularFile(p) && allowed(name)) files.put(name, Files.readAllBytes(p));
                else if (!name.startsWith(".")) System.err.println("left out: " + name);
            }
        }
        for (String need : java.util.List.of("tool.json", "main.js", "logo.svg")) {
            if (!files.containsKey(need)) throw new IllegalStateException("the tool needs " + need);
        }
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
            for (var e : files.entrySet()) {
                ZipEntry entry = new ZipEntry(e.getKey());
                entry.setTime(315532800000L);
                zip.putNextEntry(entry);
                zip.write(e.getValue());
                zip.closeEntry();
            }
        }
        Files.write(out, bytes.toByteArray());
        System.out.println("packed " + files.size() + " files into " + out + " (" + bytes.size() + " bytes, not signed)");
    }

    static String listing(TreeMap<String, byte[]> files) throws Exception {
        StringBuilder text = new StringBuilder("AbsentMotion tool v2\n");
        for (var e : files.entrySet()) {
            if (e.getKey().equals("signature.json")) continue;
            text.append(e.getKey()).append('\t').append(e.getValue().length).append('\t')
                .append(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(e.getValue()))).append('\n');
        }
        return text.toString();
    }

    static boolean verify(Path amtool) throws Exception {
        final int maxEntries = 256;
        final int maxEntryBytes = 32 * 1024 * 1024;
        final int maxTotalBytes = 64 * 1024 * 1024;
        int totalBytes = 0;
        TreeMap<String, byte[]> files = new TreeMap<>();
        try (ZipInputStream zip = new ZipInputStream(Files.newInputStream(amtool))) {
            byte[] chunk = new byte[8192];
            for (ZipEntry e; (e = zip.getNextEntry()) != null; ) {
                if (files.size() >= maxEntries || e.isDirectory() || !(allowed(e.getName()) || e.getName().equals("signature.json"))) {
                    System.out.println("not a tool package: " + e.getName());
                    return false;
                }
                java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
                int entryBytes = 0;
                for (int n; (n = zip.read(chunk)) >= 0; ) {
                    entryBytes += n;
                    totalBytes += n;
                    if (entryBytes > maxEntryBytes || totalBytes > maxTotalBytes) {
                        System.out.println("not a tool package: " + e.getName());
                        return false;
                    }
                    out.write(chunk, 0, n);
                }
                if (files.put(e.getName(), out.toByteArray()) != null) {
                    System.out.println("not a tool package: " + e.getName());
                    return false;
                }
            }
        }
        byte[] raw = files.get("signature.json");
        if (raw == null) {
            System.out.println("not signed");
            return false;
        }
        String json = new String(raw, StandardCharsets.UTF_8);
        Matcher key = Pattern.compile("\"key\"\\s*:\\s*\"([^\"]*)\"").matcher(json);
        Matcher sig = Pattern.compile("\"signature\"\\s*:\\s*\"([A-Za-z0-9+/=]*)\"").matcher(json);
        if (!key.find() || !sig.find() || !key.group(1).equals(KEY_ID)) {
            System.out.println("not signed by AbsentMotion");
            return false;
        }
        Signature verifier = Signature.getInstance("Ed25519");
        verifier.initVerify(KeyFactory.getInstance("Ed25519").generatePublic(new X509EncodedKeySpec(Base64.getDecoder().decode(PUBLIC_KEY))));
        verifier.update(listing(files).getBytes(StandardCharsets.UTF_8));
        boolean ok = verifier.verify(Base64.getDecoder().decode(sig.group(1)));
        System.out.println(ok ? "signed by AbsentMotion" : "not signed by AbsentMotion");
        return ok;
    }
}
