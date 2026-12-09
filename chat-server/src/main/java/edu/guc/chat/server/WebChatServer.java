package edu.guc.chat.server;

import edu.guc.chat.protocol.DedupStore;
import edu.guc.chat.protocol.Message;
import edu.guc.chat.protocol.ProtocolHandler;
import edu.guc.chat.protocol.ServerActions;
import org.java_websocket.WebSocket;
import org.java_websocket.handshake.ClientHandshake;
import org.java_websocket.server.WebSocketServer;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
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

    private final DedupStore dedup = new DedupStore(DEDUP_KEEP_MS);

    private final Map<String, Connection> online = new ConcurrentHashMap<>();
    private final Map<String, String> accounts = new ConcurrentHashMap<>();
    private final List<Message> history = Collections.synchronizedList(new ArrayList<>());
    private final Map<String, Map<String, Message>> unacked = new ConcurrentHashMap<>();
    

    private final Metrics metrics = new Metrics();
    private final Map<String, Long> sentAt = new ConcurrentHashMap<>();

    public WebChatServer(int port) {
        super(new InetSocketAddress(port));
        setConnectionLostTimeout(CONNECTION_LOST_TIMEOUT_S);
        setReuseAddr(true);
    }

    public static void main(String[] args) {
        new WebChatServer(WS_PORT).start();
    }

    
    public void onStart() {
        System.out.println("WebSocket chat server started on port " + getPort() + ". Phones connect to:");
        printAddresses(getPort());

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

    private Set<String> recipientsOf(Message m) {
        if (m.to().equals(m.from())) return Set.of(m.from());
        if (!GROUPS.contains(m.to())) return Set.of(m.to());
        Set<String> members = new HashSet<>(accounts.keySet());
        members.addAll(online.keySet());
        members.remove(m.from());
        return members;
    }

    private void deliver(String user, Message m) {
        boolean selfTest = m.to().equals(m.from());
        if (!selfTest) {
            Map<String, Message> waiting = unacked.computeIfAbsent(user, u -> new LinkedHashMap<>());
            synchronized (waiting) { waiting.put(m.id(), m); }
        }
        Connection c = online.get(user);
        if (c != null) sendTo(c, user, m);
    }

    private void sendTo(Connection c, String user, Message m) {
        sentAt.put(user + "|" + m.id(), System.currentTimeMillis());
        c.protocol.send(m);
    }

    private int waitingCount() {
        int total = 0;
        for (Map<String, Message> waiting : unacked.values()) {
            synchronized (waiting) { total += waiting.size(); }
        }
        return total;
    }
    

    private static String hash(String user, String password) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256")
                    .digest((user + ":" + password).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(d);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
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

            Map<String, Message> waiting = unacked.get(name);
            if (waiting == null) return;
            List<Message> copy;
            synchronized (waiting) { copy = new ArrayList<>(waiting.values()); }
            for (Message m : copy) sendTo(this, name, m);
        }

        
        public void onMessage(Message m) {
        	metrics.messageReceived();
            history.add(m);
            System.out.println(m.from() + " -> " + m.to() + ": " + (m.enc() ? "[encrypted]" : m.body()));
            for (String user : recipientsOf(m)) deliver(user, m);
        }

        
        public void onReceiverAck(Message ack) {
            Map<String, Message> waiting = unacked.get(ack.from());
            if (waiting != null) synchronized (waiting) { waiting.remove(ack.ackId()); }

            Long sent = sentAt.remove(ack.from() + "|" + ack.ackId());
            if (sent != null) metrics.messageDelivered(System.currentTimeMillis() - sent);
        }

        
        public String register(String name, String password) {
            if (!validName(name)) return "Username: 2 to 20 letters, digits, - or _.";
            if (password.length() < 4) return "Password: at least 4 characters.";
            if (accounts.putIfAbsent(name, hash(name, password)) != null) return "This username is taken.";
            System.out.println("New account: " + name);
            return null;
        }

        
        public String login(String name, String password) {
            String saved = accounts.get(name);
            return saved != null && saved.equals(hash(name, password)) ? null : "Wrong username or password.";
        }

        
        public boolean hasAccount(String name) {
            return accounts.containsKey(name);
        }

        
        public List<Message> history(String name) {
            List<Message> mine = new ArrayList<>();
            synchronized (history) {
                for (Message m : history) {
                    if (m.from().equals(name) || m.to().equals(name) || GROUPS.contains(m.to())) mine.add(m);
                }
            }
            return mine;
        }
    }

    static void printAddresses(int port) {
        try {
            for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!ni.isUp() || ni.isLoopback()) continue;
                for (InetAddress a : Collections.list(ni.getInetAddresses())) {
                    if (a instanceof Inet4Address) {
                        System.out.println("  ws://" + a.getHostAddress() + ":" + port + "   (" + ni.getDisplayName() + ")");
                    }
                }
            }
        } catch (SocketException e) {
            System.out.println("  (could not list addresses: " + e.getMessage() + ")");
        }
    }
}