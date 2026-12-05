package edu.guc.chat.client;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Scanner;

import edu.guc.chat.server.ChatServer;

public class TestClient {

    public static void main(String[] args) {
        try (Socket clientSocket = new Socket("localhost", ChatServer.PORT);
             BufferedReader in = new BufferedReader(
                     new InputStreamReader(clientSocket.getInputStream(), StandardCharsets.UTF_8));
             PrintWriter out = new PrintWriter(
                     new OutputStreamWriter(clientSocket.getOutputStream(), StandardCharsets.UTF_8), true);
             Scanner keyboard = new Scanner(System.in)) {

            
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

            System.out.println("Type messages and press Enter (type 'bye' to quit):");
            
            while (keyboard.hasNextLine()) {
                String message = keyboard.nextLine();
                if (message.equalsIgnoreCase("bye")) {
                    break; }
                
                out.println(message);
            }
            
            System.out.println("Leaving the chat.");
            
        } catch (IOException e) {
            System.out.println("Could not talk to the server: " + e.getMessage()); }
        
    }
}
