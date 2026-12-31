package in.demo.filing.organisation;

import io.minio.*;
import java.io.*;
import java.nio.file.*;
import java.security.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
class Vault {
    private final String scanner;
    private final String bucket;
    private final MinioClient client;

    Vault(@Value("${docket.scanner:clamscan}") String scanner,
          @Value("${docket.bucket:docket-private}") String bucket,
          @Value("${docket.s3:}") String endpoint) {
        this.scanner = scanner;
        this.bucket = bucket;
        client = endpoint.isBlank() ? null : MinioClient.builder().endpoint(endpoint)
            .credentials(System.getenv("DOCKET_ACCESS"), System.getenv("DOCKET_SECRET")).build();
    }

    static String digest(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable");
        }
    }

    String scan(byte[] bytes) {
        Path file = null;
        try {
            file = Files.createTempFile("docket-", ".pdf");
            Files.write(file, bytes);
            ProcessBuilder command = new ProcessBuilder(scanner, "--no-summary", "--max-filesize=26M",
                "--alert-exceeds-max=yes", file.toString()).redirectErrorStream(true)
                .redirectOutput(ProcessBuilder.Redirect.DISCARD);
            command.environment().clear();
            Process process = command.start();
            if (!process.waitFor(45, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                return "QUARANTINED";
            }
            return switch (process.exitValue()) {
                case 0 -> "CLEAN";
                case 1 -> "REJECTED";
                default -> "QUARANTINED";
            };
        } catch (IOException ex) {
            return "QUARANTINED";
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return "QUARANTINED";
        } finally {
            if (file != null) {
                try { Files.deleteIfExists(file); }
                catch (IOException ex) { throw new IllegalStateException("Quarantine cleanup failed"); }
            }
        }
    }

    String store(String key, byte[] bytes) {
        if (client == null) return null;
        try {
            client.putObject(PutObjectArgs.builder().bucket(bucket).object(key)
                .stream(new ByteArrayInputStream(bytes), bytes.length, -1).contentType("application/pdf").build());
            return key;
        } catch (Exception ex) {
            throw new IllegalStateException("Private storage unavailable");
        }
    }

    byte[] read(String key, byte[] local, String hash) {
        byte[] bytes = local;
        if (key != null) {
            try (var stream = client.getObject(GetObjectArgs.builder().bucket(bucket).object(key).build())) {
                bytes = stream.readNBytes(25000001);
            } catch (Exception ex) {
                throw new IllegalStateException("Private storage unavailable");
            }
        }
        if (!hash.equals(digest(bytes))) throw new IllegalStateException("Original checksum mismatch");
        return bytes;
    }
}
