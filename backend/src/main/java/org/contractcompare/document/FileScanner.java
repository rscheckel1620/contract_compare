package org.contractcompare.document;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import org.contractcompare.common.AppException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Thin adapter to ClamAV's documented INSTREAM protocol; detection is entirely ClamAV. */
@Component
public class FileScanner {
    private final String host;
    private final int port;

    public FileScanner(
            @Value("${app.scanner.host}") String host, @Value("${app.scanner.port}") int port) {
        this.host = host;
        this.port = port;
    }

    public boolean healthy() {
        try (var socket = new Socket()) {
            socket.connect(new InetSocketAddress(host, port), 2000);
            socket.setSoTimeout(2000);
            socket.getOutputStream().write("zPING\0".getBytes(StandardCharsets.US_ASCII));
            socket.getOutputStream().flush();
            return new String(socket.getInputStream().readNBytes(4), StandardCharsets.US_ASCII)
                    .equals("PONG");
        } catch (Exception e) {
            return false;
        }
    }

    public void scan(Path path) {
        try (var socket = new Socket()) {
            socket.connect(new InetSocketAddress(host, port), 5000);
            socket.setSoTimeout(60000);
            var out = new DataOutputStream(socket.getOutputStream());
            out.write("zINSTREAM\0".getBytes(StandardCharsets.US_ASCII));
            try (var file = Files.newInputStream(path)) {
                byte[] buffer = new byte[32768];
                int n;
                while ((n = file.read(buffer)) != -1) {
                    out.writeInt(n);
                    out.write(buffer, 0, n);
                }
            }
            out.writeInt(0);
            out.flush();
            var response = new ByteArrayOutputStream();
            int c;
            while ((c = socket.getInputStream().read()) != -1 && c != 0 && response.size() < 4096)
                response.write(c);
            String message = response.toString(StandardCharsets.UTF_8).trim();
            if (message.endsWith("FOUND"))
                throw new AppException(422, "UNSAFE_FILE", "文件安全检查未通过，请核对原件");
            if (!message.equals("stream: OK"))
                throw new IOException("Scanner did not approve the stream");
        } catch (AppException e) {
            throw e;
        } catch (IOException e) {
            throw new AppException(503, "SCANNER_UNAVAILABLE", "文件扫描服务暂不可用，请稍后重试");
        }
    }
}
