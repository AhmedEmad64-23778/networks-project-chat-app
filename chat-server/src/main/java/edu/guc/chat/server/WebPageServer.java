package edu.guc.chat.server;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.Executors;

import javax.net.ssl.SSLContext;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;

/**
 * Part 9: a small web server that sends Role 3's page (index.html, app.js, style.css)
 * to phones, over HTTP or HTTPS. Uses the HTTP server that comes with Java.
 */
public class WebPageServer {

    /** Starts serving the files of folder on port. ssl == null means plain HTTP. */
    public static HttpServer start(int port, Path folder, SSLContext ssl) throws IOException {
        Path root = folder.toAbsolutePath().normalize();

        HttpServer server;
        if (ssl == null) {
            server = HttpServer.create(new InetSocketAddress(port), 0);
        } else {
            HttpsServer https = HttpsServer.create(new InetSocketAddress(port), 0);
            https.setHttpsConfigurator(new HttpsConfigurator(ssl));
            server = https;
        }

        server.createContext("/", exchange -> serve(exchange, root));
        server.setExecutor(Executors.newCachedThreadPool());
        server.start();
        return server;
    }

    /**
     * Answers one request. "/" means index.html. A path outside the folder
     * (for example /../chat.db) or a missing file gets 404, so only the page files can be downloaded.
     */
    private static void serve(HttpExchange exchange, Path root) throws IOException {
        String path = exchange.getRequestURI().getPath();
        if (path.equals("/")) path = "/index.html";

        Path file = root.resolve(path.substring(1)).normalize();
        if (!file.startsWith(root) || !Files.isRegularFile(file)) {
            byte[] notFound = "Not found".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(404, notFound.length);
            try (OutputStream out = exchange.getResponseBody()) { out.write(notFound); }
            return;
        }

        byte[] body = Files.readAllBytes(file);
        exchange.getResponseHeaders().set("Content-Type", contentType(file));
        exchange.sendResponseHeaders(200, body.length);
        try (OutputStream out = exchange.getResponseBody()) { out.write(body); }
    }

    /** Tells the browser what kind of file it gets, so it runs or shows it correctly. */
    private static String contentType(Path file) {
        String name = file.getFileName().toString();
        if (name.endsWith(".html")) return "text/html; charset=utf-8";
        if (name.endsWith(".js")) return "text/javascript; charset=utf-8";
        if (name.endsWith(".css")) return "text/css; charset=utf-8";
        return "application/octet-stream";
    }
}