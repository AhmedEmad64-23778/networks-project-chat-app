package edu.guc.chat.server;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.net.Socket;
import java.nio.charset.StandardCharsets;


public class ClientHandler implements Runnable {

    private final Socket socket;
    private final String name;
    private volatile PrintWriter out;

    public ClientHandler(Socket socket, String name) {
        this.socket = socket;
        this.name = name;
    }

    

    public void run() {
        System.out.println(name + " connected from " + socket.getInetAddress());

        try (BufferedReader in = new BufferedReader(
                     new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
             PrintWriter writer = new PrintWriter(
                     new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8), true)) {

            out = writer;
            
            ChatServer.addClient(this);   
            
            send("Welcome, you are " + name + ". People online: " + ChatServer.clientCount());
            ChatServer.broadcast(name + " joined the chat.", this);

            String line;
            
            while ((line = in.readLine()) != null) {
                System.out.println(name + ": " + line);
                ChatServer.broadcast(name + ": " + line, this);  }
            
        } 
        catch (IOException e) {
            
            System.out.println(name + " connection error: " + e.getMessage()); }
            
         finally {
            
            ChatServer.removeClient(this);
            ChatServer.broadcast(name + " left the chat.", this);
            System.out.println(name + " disconnected. People online: " + ChatServer.clientCount());
            
            try {
                socket.close();
            } catch (IOException ignored) {}
                
            
        }
    }

    
    public void send(String message) {
        PrintWriter writer = out;
        if (writer != null) {
            writer.println(message); }
        
    }
}