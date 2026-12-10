package edu.guc.chat.client;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Scanner;
import java.util.concurrent.atomic.AtomicBoolean;

import edu.guc.chat.server.ChatServer;

/**
 * Console client for the TCP server (Parts 1 to 5).
 * Type a line to send it to everyone; "bye" leaves; "/freeze" stops the heartbeat
 * to test that the server drops silent clients after 30 seconds.
 */
public class TestClient {

    public static void main(String[] args) {
        try (Socket clientSocket = new Socket("localhost", ChatServer.PORT);
             BufferedReader in = new BufferedReader(
                     new InputStreamReader(clientSocket.getInputStream(), StandardCharsets.UTF_8));
        		
             PrintWriter out = new PrintWriter(
                     new OutputStreamWriter(clientSocket.getOutputStream(), StandardCharsets.UTF_8), true);
        		
             Scanner keyboard = new Scanner(System.in)) {

            
            // Listener thread: prints everything the server sends while main reads the keyboard.
            Thread listener = new Thread(() -> {
                try {
                	
                    String line;
                    
                    while ((line = in.readLine()) != null) {
                        System.out.println(line); }
                    
                    System.out.println("Server closed the connection.");
                    
                } 
                catch (IOException e) {}
            } );
            
            listener.setDaemon(true);   
            listener.start();
            // Heartbeat thread: sends /ping every 10 seconds until /freeze.
            AtomicBoolean heartbeatOn = new AtomicBoolean(true);
            Thread heartbeat = new Thread(() -> {
                try {
                    while (heartbeatOn.get()) {
                        Thread.sleep(ChatServer.HEARTBEAT_INTERVAL_MS); 
                        
                        if (heartbeatOn.get()) {
                            out.println(ChatServer.HEARTBEAT); }         
                        
                    }
                } catch (InterruptedException e) { }
                   
                
            });
            
            heartbeat.setDaemon(true);
            heartbeat.start();

            System.out.println("Type messages and press Enter (type 'bye' to quit):");
            
            while (keyboard.hasNextLine()) {
                String message = keyboard.nextLine();

                if (!listener.isAlive()) {
                    break;   
                }
                if (message.equalsIgnoreCase("bye")) {
                    break;
                }
                if (message.equalsIgnoreCase("/freeze")) {
                    heartbeatOn.set(false);
                    
                    System.out.println("Heartbeat stopped. Don't type anything; the server should drop you in about "
                            + ChatServer.CLIENT_TIMEOUT_MS / 1000 + " seconds.");
                    continue;
                }
                out.println(message);
            }
            System.out.println("Leaving the chat.");
        } catch (IOException e) {
            System.out.println("Could not talk to the server: " + e.getMessage()); }
        
    }
}