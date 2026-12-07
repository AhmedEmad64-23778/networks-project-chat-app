package edu.guc.chat.server;

import java.io.IOException;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;


public class ChatServer {

    public static final int PORT = 5000;
    
 
    public static final String HEARTBEAT = "/ping";
    
    public static final int HEARTBEAT_INTERVAL_MS = 10000;   
    
    public static final int CLIENT_TIMEOUT_MS = 30000;      

    
    private static final Set<ClientHandler> clients = ConcurrentHashMap.newKeySet();

    
    private static final AtomicInteger nextId = new AtomicInteger(1);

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


    static void addClient(ClientHandler client) {
        clients.add(client); }
    

    static void removeClient(ClientHandler client) {
        clients.remove(client); }
    

    static int clientCount() {
        return clients.size(); }
    

   
    static void broadcast(String message, ClientHandler sender) {
        for (ClientHandler client : clients) {
            if (client != sender) {
                client.send(message); }
        }
    }
}   
	
