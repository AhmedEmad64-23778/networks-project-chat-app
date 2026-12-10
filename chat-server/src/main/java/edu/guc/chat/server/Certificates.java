package edu.guc.chat.server;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.nio.file.Paths;
import java.security.KeyStore;
import java.util.Collections;
import java.util.List;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;

/**
 * Part 9: the HTTPS certificate.
 * Creates a self-signed certificate the first time (chat-keystore.p12, ignored by Git) with
 * keytool, which comes with Java, and loads it as an SSLContext for the page server (HTTPS)
 * and the chat server (wss). Browsers show a warning once, because nobody signed it.
 */
public class Certificates {
    /** File that holds the private key and the certificate. */
    public static final String KEYSTORE_FILE = "chat-keystore.p12";
    /** Password of that file. Fine for a self-signed local demo certificate. */
    public static final String PASSWORD = "chatserver";

    /** Loads the certificate (creating it first if needed) and returns the HTTPS/TLS settings. */
    public static SSLContext load() throws Exception {
        File file = new File(KEYSTORE_FILE);
        if (!file.exists()) create(file);

        KeyStore keyStore = KeyStore.getInstance("PKCS12");
        try (InputStream in = new FileInputStream(file)) {
            keyStore.load(in, PASSWORD.toCharArray());
        }

        KeyManagerFactory keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        keys.init(keyStore, PASSWORD.toCharArray());

        SSLContext ssl = SSLContext.getInstance("TLS");
        ssl.init(keys.getKeyManagers(), null, null);
        return ssl;
    }

    /**
     * Runs keytool to make a 2048-bit RSA key and a certificate valid for one year,
     * for localhost and every IPv4 address of this laptop, so phones can use the laptop's IP.
     */
    private static void create(File file) throws Exception {
        String keytool = Paths.get(System.getProperty("java.home"), "bin", "keytool").toString();

        StringBuilder names = new StringBuilder("dns:localhost,ip:127.0.0.1");
        for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
            if (!ni.isUp() || ni.isLoopback()) continue;
            for (InetAddress a : Collections.list(ni.getInetAddresses())) {
                if (a instanceof Inet4Address) names.append(",ip:").append(a.getHostAddress());
            }
        }

        List<String> command = List.of(keytool, "-genkeypair",
                "-alias", "chat", "-keyalg", "RSA", "-keysize", "2048", "-validity", "365",
                "-keystore", file.getPath(), "-storetype", "PKCS12",
                "-storepass", PASSWORD, "-keypass", PASSWORD,
                "-dname", "CN=Chat Server", "-ext", "SAN=" + names);

        System.out.println("Creating the HTTPS certificate " + file.getName() + " ...");
        Process process = new ProcessBuilder(command).inheritIO().start();
        if (process.waitFor() != 0) throw new IllegalStateException("keytool could not create the certificate");
    }
}