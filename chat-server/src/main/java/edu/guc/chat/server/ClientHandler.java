package edu.guc.chat.server;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * One connected TCP client (Parts 3 to 5). Runs on its own thread:
 * reads the client's lines, broadcasts them, and cleans up exactly once when the
 * client leaves, disconnects suddenly or stops sending heartbeats.
 */
public class ClientHandler implements Runnable {

    private final Socket socket;
    private final String name;

    /** Set in run(); volatile so other threads calling send() see it. */
    private volatile PrintWriter out;

    /** Makes sure close() does its work only once, even if two threads call it. */
    private final AtomicBoolean closed = new AtomicBoolean(false);

    public ClientHandler(Socket socket, String name) {
        this.socket = socket;
        this.name = name;
    }

    @Override
    /**
     * Reads lines until the client leaves. A read that waits longer than
     * CLIENT_TIMEOUT_MS throws SocketTimeoutException: the client is treated as dead.
     */
    public void run() {
        System.out.println(name + " connected from " + socket.getInetAddress());

        try {
            socket.setSoTimeout(ChatServer.CLIENT_TIMEOUT_MS);

            BufferedReader in = new BufferedReader(
                    new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
            
            out = new PrintWriter(
                    new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8), true);

            ChatServer.addClient(this);
            
            send("Welcome, you are " + name + ". People online: " + ChatServer.clientCount());
            
            ChatServer.broadcast(name + " joined the chat.", this);

            String line;
            
            while ((line = in.readLine()) != null) {
        
                if (line.equals(ChatServer.HEARTBEAT)) {
                    continue; }
                
                System.out.println(name + ": " + line);
                ChatServer.broadcast(name + ": " + line, this);
            }
        } catch (SocketTimeoutException e) {
            System.out.println(name + " timed out (silent for "
                    + ChatServer.CLIENT_TIMEOUT_MS / 1000 + " seconds).");
            send("You were disconnected: no heartbeat received."); }
        
         catch (IOException e) {
            if (!closed.get()) {
                System.out.println(name + " connection error: " + e.getMessage()); }
         }   
         finally {
            close(); }
        
    }

    /**
     * Sends one line to this client. If the line cannot be written,
     * the connection is broken, so the client is closed.
     */
    public void send(String message) {
        PrintWriter writer = out;
        
        if (writer == null || closed.get()) {
            return; }
        
        writer.println(message);
        
        if (writer.checkError()) {
        	
            System.out.println("Could not send to " + name + ", disconnecting them.");
            close();   }
        
    }

    /**
     * Removes the client, tells the others, and closes the socket.
     * compareAndSet lets only the first caller do this.
     */
    public void close() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        ChatServer.removeClient(this);
        ChatServer.broadcast(name + " left the chat.", this);
        System.out.println(name + " disconnected. People online: " + ChatServer.clientCount());
        
        try {
            socket.close();
        } catch (IOException ignored) { }
        
    }
}