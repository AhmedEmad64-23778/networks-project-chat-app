package edu.guc.chat.server;

import java.io.IOException;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;


/**
 * Parts 1 to 5: the first chat server, using plain TCP sockets on port 5000.
 * Every client gets a name (User-1, User-2, ...) and its own ClientHandler thread.
 * A line sent by one client is broadcast to everyone else.
 * Clients send a heartbeat (/ping) every 10 seconds; a client that stays silent for
 * 30 seconds is disconnected. Test it with TestClient.
 */
public class ChatServer {

    /** The TCP port the server listens on. */
    public static final int PORT = 5000;
    
 
    /** The line a client sends to say "I am still here". It is not shown to others. */
    public static final String HEARTBEAT = "/ping";
    
    /** How often a client sends the heartbeat. */
    public static final int HEARTBEAT_INTERVAL_MS = 10000;   
    
    /** A client that sends nothing (not even a heartbeat) for this long is disconnected. */
    public static final int CLIENT_TIMEOUT_MS = 30000;      

    
    /** Everyone connected right now. Thread-safe, because every client has its own thread. */
    private static final Set<ClientHandler> clients = ConcurrentHashMap.newKeySet();

    
    /** Gives each new client a unique number for its name. */
    private static final AtomicInteger nextId = new AtomicInteger(1);

    /**
     * Accepts clients forever. Each one is handled on its own thread from the pool,
     * so this loop is free to accept the next client at once.
     */
    public static void main(String[] args) {
       
        ExecutorService pool = Executors.newCachedThreadPool();

        System.out.println("Server starting on port " + PORT + "...");
        try (ServerSocket serverSocket = new ServerSocket(PORT)) {
            System.out.println("Waiting for clients...");

            
            while (true) {
                Socket clientSocket = serverSocket.accept();
                String name = "User-" + nextId.getAndIncrement();
                pool.execute(new ClientHandler(clientSocket, name));
            }
        } catch (IOException e) {
            System.out.println("Server error: " + e.getMessage()); }
         finally {
            pool.shutdown(); }
        
    }


    /** Adds a client to the online set. */
    static void addClient(ClientHandler client) {
        clients.add(client); }
    

    /** Removes a client from the online set. */
    static void removeClient(ClientHandler client) {
        clients.remove(client); }
    

    /** How many clients are online. */
    static int clientCount() {
        return clients.size(); }
    

   
    /** Sends a message to every client except the sender. */
    static void broadcast(String message, ClientHandler sender) {
        for (ClientHandler client : clients) {
            if (client != sender) {
                client.send(message); }
        }
    }
}   
	
