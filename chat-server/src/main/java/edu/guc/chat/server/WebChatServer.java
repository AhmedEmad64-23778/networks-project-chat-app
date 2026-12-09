package edu.guc.chat.server;

import edu.guc.chat.protocol.DedupStore;
import edu.guc.chat.protocol.Message;
import edu.guc.chat.protocol.ProtocolHandler;
import edu.guc.chat.protocol.ServerActions;
import edu.guc.chat.storage.SqliteMessageStore;
import edu.guc.chat.storage.StoredMessage;
import edu.guc.chat.storage.UserStore;
import org.java_websocket.WebSocket;
import org.java_websocket.handshake.ClientHandshake;
import org.java_websocket.server.DefaultSSLWebSocketServerFactory;
import org.java_websocket.server.WebSocketServer;

import javax.net.ssl.SSLContext;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.nio.file.Paths;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

public class WebChatServer extends WebSocketServer {
    public static final int WS_PORT = 8080;
    public static final int CONNECTION_LOST_TIMEOUT_S = 30;
    public static final long DEDUP_KEEP_MS = 10 * 60 * 1000;
    public static final int REPORT_EVERY_S = 5;
    public static final Set<String> GROUPS = Set.of("Team CSEN503");
    public static final String DB_FILE = "chat.db";
    public static final int PAGE_PORT = 8443;
    public static final String WEB_FOLDER = "../client";

    private final DedupStore dedup = new DedupStore(DEDUP_KEEP_MS);

    private final Map<String, Connection> online = new ConcurrentHashMap<>();
    private final SqliteMessageStore store;
    private final UserStore users;

    private final Metrics metrics = new Metrics();
    private final Map<String, Long> sentAt = new ConcurrentHashMap<>();

    private boolean secure = false;

    public void useTls(SSLContext ssl) {
        setWebSocketFactory(new DefaultSSLWebSocketServerFactory(ssl));
        secure = true;
    }
    
    public WebChatServer(int port, String dbFile) throws SQLException {
        super(new InetSocketAddress(port));
        store = new SqliteMessageStore(dbFile);
        users = new UserStore(dbFile);
        setConnectionLostTimeout(CONNECTION_LOST_TIMEOUT_S);
        setReuseAddr(true);
    }

    public static void main(String[] args) throws Exception {
        String dbFile = args.length > 0 ? args[0] : DB_FILE;
        boolean https = args.length > 1 && args[1].equalsIgnoreCase("https");

        WebChatServer server = new WebChatServer(WS_PORT, dbFile);
        SSLContext ssl = https ? Certificates.load() : null;
        if (ssl != null) server.useTls(ssl);
        server.start();

        WebPageServer.start(PAGE_PORT, Paths.get(WEB_FOLDER), ssl);
        System.out.println("Chat page on port " + PAGE_PORT + (https ? " (HTTPS)" : " (HTTP)") + ". Phones open:");
        for (String ip : localAddresses()) {
            System.out.println("  " + (https ? "https" : "http") + "://" + ip + ":" + PAGE_PORT);
        }
    }

    
    public void onStart() {
        System.out.println("WebSocket chat server started on port " + getPort() + (secure ? " (wss, encrypted)" : " (ws)"));

        ScheduledExecutorService board = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "metrics-board");
            t.setDaemon(true);
            return t;
        });
        board.scheduleAtFixedRate(() -> {
            try {
                System.out.println(metrics.report(online.size(), waitingCount()));
            } catch (RuntimeException e) {
                System.out.println("Metrics error: " + e);
            }
        }, REPORT_EVERY_S, REPORT_EVERY_S, TimeUnit.SECONDS);
    }

    
    public void onOpen(WebSocket ws, ClientHandshake handshake) {
        ws.setAttachment(new Connection(ws));
        System.out.println("New connection from " + ws.getRemoteSocketAddress());
    }

    
    public void onMessage(WebSocket ws, String frame) {
        Connection c = ws.getAttachment();
        if (c != null) c.onFrame(frame);
    }

    
    public void onClose(WebSocket ws, int code, String reason, boolean remote) {
        Connection c = ws.getAttachment();
        if (c != null && c.username != null && online.remove(c.username, c)) {
            System.out.println(c.username + " disconnected. People online: " + online.size());
        }
    }

    
    public void onError(WebSocket ws, Exception e) {
        System.out.println("Error" + (ws == null ? "" : " on " + ws.getRemoteSocketAddress()) + ": " + e);
    }

    private Set<String> recipientsOf(Message m) throws SQLException {
        if (m.to().equals(m.from())) return Set.of(m.from());
        if (!GROUPS.contains(m.to())) return Set.of(m.to());
        Set<String> members = new HashSet<>(users.users());
        members.addAll(online.keySet());
        members.remove(m.from());
        return members;
    }

    private void deliver(String user, Message m) {
        Connection c = online.get(user);
        if (c != null) sendTo(c, user, m);
    }

    private void sendTo(Connection c, String user, Message m) {
        sentAt.put(user + "|" + m.id(), System.currentTimeMillis());
        c.protocol.send(m);
    }

    private int waitingCount() {
        try {
            Set<String> names = new HashSet<>(users.users());
            names.addAll(online.keySet());
            int total = 0;
            for (String name : names) total += store.undelivered(name).size();
            return total;
        } catch (SQLException e) {
            System.out.println("Could not count waiting messages: " + e.getMessage());
            return -1;
        }
    }

    private static StoredMessage toStored(Message m) {
        return new StoredMessage(m.id(), m.from(), m.to(), m.ts(), m.body(), m.enc());
    }

    private static Message toMessage(StoredMessage s) {
        return new Message(Message.MSG, s.id(), s.from(), s.to(), s.ts(), s.body(), s.enc(), "");
    }

    private static boolean validName(String name) {
        return name.matches("[A-Za-z0-9_-]{2,20}") && !GROUPS.contains(name);
    }

    private class Connection implements ServerActions {
        final WebSocket ws;
        final ProtocolHandler protocol;
        volatile String username;

        Connection(WebSocket ws) {
            this.ws = ws;
            this.protocol = new ProtocolHandler(dedup, this);
        }

        void onFrame(String frame) {
            protocol.onFrame(frame);
        }

        
        public void sendText(String frame) {
            if (ws.isOpen()) ws.send(frame);
        }

        
        public void onHello(String name) {
            username = name;
            online.put(name, this);
            System.out.println(name + " is online (" + protocol.protocolName() + "). People online: " + online.size());

            try {
                for (StoredMessage s : store.undelivered(name)) sendTo(this, name, toMessage(s));
            } catch (SQLException e) {
                System.out.println("Could not load the missed messages of " + name + ": " + e.getMessage());
            }
        }

        
        public void onMessage(Message m) {
            metrics.messageReceived();
            System.out.println(m.from() + " -> " + m.to() + ": " + (m.enc() ? "[encrypted] " : "") + m.body());
            if (m.to().equals(m.from())) {
                deliver(m.from(), m);
                return;
            }
            try {
                Set<String> recipients = recipientsOf(m);
                if (!store.save(toStored(m), recipients)) return;
                for (String user : recipients) deliver(user, m);
            } catch (SQLException e) {
                throw new IllegalStateException("could not save the message", e);
            }
        }

        
        public void onReceiverAck(Message ack) {
            try {
                store.markDelivered(ack.ackId(), ack.from());
            } catch (SQLException e) {
                System.out.println("Could not record the ack of " + ack.from() + ": " + e.getMessage());
            }

            Long sent = sentAt.remove(ack.from() + "|" + ack.ackId());
            if (sent != null) metrics.messageDelivered(System.currentTimeMillis() - sent);
        }

        
        public String register(String name, String password) {
            if (!validName(name)) return "Username: 2 to 20 letters, digits, - or _.";
            if (password.length() < 4) return "Password: at least 4 characters.";
            try {
                if (!users.register(name, password)) return "This username is taken.";
            } catch (IllegalArgumentException e) {
                return e.getMessage();
            } catch (SQLException e) {
                System.out.println("Register failed: " + e.getMessage());
                return "Server error, try again.";
            }
            System.out.println("New account: " + name);
            return null;
        }

        
        public String login(String name, String password) {
            try {
                return users.login(name, password) ? null : "Wrong username or password.";
            } catch (SQLException e) {
                System.out.println("Login failed: " + e.getMessage());
                return "Server error, try again.";
            }
        }

        
        public boolean hasAccount(String name) {
            try {
                return users.exists(name);
            } catch (SQLException e) {
                throw new IllegalStateException(e);
            }
        }

        
        public List<Message> history(String name) {
            try {
                List<Message> mine = new ArrayList<>();
                for (StoredMessage s : store.history(name)) mine.add(toMessage(s));
                return mine;
            } catch (SQLException e) {
                throw new IllegalStateException(e);
            }
        }
    }

    static List<String> localAddresses() {
        List<String> ips = new ArrayList<>();
        try {
            for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!ni.isUp() || ni.isLoopback()) continue;
                for (InetAddress a : Collections.list(ni.getInetAddresses())) {
                    if (a instanceof Inet4Address) ips.add(a.getHostAddress());
                }
            }
        } catch (SocketException e) {
            System.out.println("  (could not list addresses: " + e.getMessage() + ")");
        }
        return ips;
    }
    
    
}