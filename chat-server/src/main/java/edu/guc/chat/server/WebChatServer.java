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

/**
 * The chat server for phones (Parts 6 to 9).
 *
 * Phones connect with a WebSocket on port 8080. Every frame they send goes to Role 2's
 * ProtocolHandler (JSON or PIPE), which checks the rules (login first, acks, duplicates,
 * errors) and then calls back the ServerActions methods of this server's Connection class.
 *
 * This class keeps who is online, saves accounts and messages in Role 4's SQLite storage,
 * routes every message to one user, a group, or back to the sender (latency test), and
 * re-sends messages a user missed while offline. It also prints live metrics every 5 seconds
 * and serves Role 3's web page on port 8443.
 *
 * Run: WebChatServer [database file] [https]
 *   - WebChatServer chat.db        -> plain http/ws (used by the load test)
 *   - WebChatServer chat.db https  -> HTTPS page and wss chat, needed for encryption on phones
 */
public class WebChatServer extends WebSocketServer {
    /** Port of the WebSocket chat server. */
    public static final int WS_PORT = 8080;
    /**
     * Heartbeat: the library pings every phone every 3 s and drops one that has not answered
     * for about 1.5 times this value (so a phone in airplane mode leaves the online count in 5-8 s).
     */
    public static final int CONNECTION_LOST_TIMEOUT_S = 3;
    /** How long message ids are remembered to catch duplicates. */
    public static final long DEDUP_KEEP_MS = 10 * 60 * 1000;
    /** How often the metrics line is printed. */
    public static final int REPORT_EVERY_S = 5;
    /** Group names: a message to a group goes to every user except the sender. */
    public static final Set<String> GROUPS = Set.of("Team CSEN503");
    /** Default database file, created in the folder the server runs from. */
    public static final String DB_FILE = "chat.db";
    /** Port of the web page server (Role 3's client). */
    public static final int PAGE_PORT = 8443;
    /** Where Role 3's page is, relative to the chat-server folder. */
    public static final String WEB_FOLDER = "../client";

    /** Ids of recent messages, shared by all connections, so a resent message is not delivered twice. */
    private final DedupStore dedup = new DedupStore(DEDUP_KEEP_MS);

    /** username -> that user's newest connection. */
    private final Map<String, Connection> online = new ConcurrentHashMap<>();
    /** Every message, and which recipients still have to ack it (on disk). */
    private final SqliteMessageStore store;
    /** Accounts with BCrypt password hashes (on disk). */
    private final UserStore users;

    /** The live counters printed every 5 seconds (Part 7). */
    private final Metrics metrics = new Metrics();
    /** "user|messageId" -> when the server sent it to that user; used to time the delivery. */
    private final Map<String, Long> sentAt = new ConcurrentHashMap<>();

    /** True when the chat runs over wss (TLS). */
    private boolean secure = false;

    /** Switches the chat port to wss. Must be called before start(). */
    public void useTls(SSLContext ssl) {
        setWebSocketFactory(new DefaultSSLWebSocketServerFactory(ssl));
        secure = true;
    }
    
    /** Opens the database and sets the heartbeat timeout. */
    public WebChatServer(int port, String dbFile) throws SQLException {
        super(new InetSocketAddress(port));
        store = new SqliteMessageStore(dbFile);
        users = new UserStore(dbFile);
        setConnectionLostTimeout(CONNECTION_LOST_TIMEOUT_S);
        setReuseAddr(true);
    }

    /**
     * Starts the chat server and the page server. With the argument "https", both use the
     * self-signed certificate from Certificates, and the addresses phones should open are printed.
     */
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

    
    /** Called once when the server is ready: starts the thread that prints the metrics. */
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

    
    /** A phone connected: give it its own Connection. Its name is known only after login. */
    public void onOpen(WebSocket ws, ClientHandshake handshake) {
        ws.setAttachment(new Connection(ws));
        System.out.println("New connection from " + ws.getRemoteSocketAddress());
    }

    
    /** A frame arrived: hand it to that phone's Connection (and so to the protocol). */
    public void onMessage(WebSocket ws, String frame) {
        Connection c = ws.getAttachment();
        if (c != null) c.onFrame(frame);
    }

    
    /**
     * A phone disconnected. It is removed from the online list only if that entry is still
     * this connection (after a reconnect, a newer connection may already have replaced it).
     */
    public void onClose(WebSocket ws, int code, String reason, boolean remote) {
        Connection c = ws.getAttachment();
        if (c != null && c.username != null && online.remove(c.username, c)) {
            System.out.println(c.username + " disconnected. People online: " + online.size());
        }
    }

    
    /** Logs an error. ws is null for a server error, such as the port being in use. */
    public void onError(WebSocket ws, Exception e) {
        System.out.println("Error" + (ws == null ? "" : " on " + ws.getRemoteSocketAddress()) + ": " + e);
    }

    /** Who must receive a message: the sender (latency test), one user, or every member of a group. */
    private Set<String> recipientsOf(Message m) throws SQLException {
        if (m.to().equals(m.from())) return Set.of(m.from());
        if (!GROUPS.contains(m.to())) return Set.of(m.to());
        Set<String> members = new HashSet<>(users.users());
        members.addAll(online.keySet());
        members.remove(m.from());
        return members;
    }

    /** Sends a message now if the user is online. If not, it waits in the database until their next login. */
    private void deliver(String user, Message m) {
        Connection c = online.get(user);
        if (c != null) sendTo(c, user, m);
    }

    /** Sends a message to one user and notes the time, so the ack can be timed. */
    private void sendTo(Connection c, String user, Message m) {
        sentAt.put(user + "|" + m.id(), System.currentTimeMillis());
        c.protocol.send(m);
    }

    /** How many saved messages are not yet acked by their recipients (for the metrics). */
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

    /** Converts a protocol message to the storage format. */
    private static StoredMessage toStored(Message m) {
        return new StoredMessage(m.id(), m.from(), m.to(), m.ts(), m.body(), m.enc());
    }

    /** Converts a stored message back to a protocol message. */
    private static Message toMessage(StoredMessage s) {
        return new Message(Message.MSG, s.id(), s.from(), s.to(), s.ts(), s.body(), s.enc(), "");
    }

    /** 2 to 20 letters, digits, - or _, and not a group name. */
    private static boolean validName(String name) {
        return name.matches("[A-Za-z0-9_-]{2,20}") && !GROUPS.contains(name);
    }

    /**
     * One phone's connection. It owns that phone's ProtocolHandler and answers the protocol's
     * callbacks (ServerActions): send text, a user logged in, a new message, an ack,
     * register, login, does a name have an account, and history.
     */
    private class Connection implements ServerActions {
        final WebSocket ws;
        final ProtocolHandler protocol;
        volatile String username;

        Connection(WebSocket ws) {
            this.ws = ws;
            this.protocol = new ProtocolHandler(dedup, this);
        }

        /** Every frame goes to the protocol, which calls the methods below. */
        void onFrame(String frame) {
            protocol.onFrame(frame);
        }

        
        /** Writes a frame to this phone if the connection is still open. */
        public void sendText(String frame) {
            if (ws.isOpen()) ws.send(frame);
        }

        
        /**
         * The phone is now this user (after hello, register or login).
         * Marks them online and sends every message they have not acked yet.
         */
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

        
        /**
         * A new (non-duplicate) message. It is saved with its recipients BEFORE this method
         * returns, and the protocol acks the sender only after that, so an acked message is on disk.
         * Latency-test messages (to yourself) are sent straight back and not saved.
         */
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

        
        /**
     * A recipient confirmed a message: mark it delivered, record how long it took, and pass the
     * ack on to the sender (their ticks). An ack with body "read" means the recipient saw it.
     */
        public void onReceiverAck(Message ack) {
            try {
                store.markDelivered(ack.ackId(), ack.from());
            } catch (SQLException e) {
                System.out.println("Could not record the ack of " + ack.from() + ": " + e.getMessage());
            }

            Long sent = sentAt.remove(ack.from() + "|" + ack.ackId());
            if (sent != null) metrics.messageDelivered(System.currentTimeMillis() - sent);

            // Pass the ack on to the message's sender, so their phone can show ✓✓ (received)
            // or, when the body is "read", that the message was seen. Only if the sender is online.
            Connection sender = online.get(ack.to());
            if (sender != null && !ack.to().equals(ack.from())) sender.protocol.send(ack);
        }

        
        /** Creates an account. Returns null if it worked, or the reason it was refused. */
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

        
        /** Checks a password. Returns null if it is right, or the reason it was refused. */
        public String login(String name, String password) {
            try {
                return users.login(name, password) ? null : "Wrong username or password.";
            } catch (SQLException e) {
                System.out.println("Login failed: " + e.getMessage());
                return "Server error, try again.";
            }
        }

        
        /** The protocol refuses a plain hello for a name that has an account (it must log in). */
        public boolean hasAccount(String name) {
            try {
                return users.exists(name);
            } catch (SQLException e) {
                throw new IllegalStateException(e);
            }
        }

        
        /** Every stored message this user sent or received, including group messages. */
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

    /** The laptop's IPv4 addresses (Wi-Fi, Ethernet), to print the address phones should open. */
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