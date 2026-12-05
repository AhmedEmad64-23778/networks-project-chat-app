package edu.guc.chat.server;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;

public class ChatServer {
	public static final int PORT = 5000;
	public static void main(String[] args) {
        System.out.println("Server starting on port " + PORT + "...");
        
        try (ServerSocket serverSocket = new ServerSocket(PORT)) {
            System.out.println("Waiting for a client...");
            
            try (Socket clientSocket = serverSocket.accept();
            		
            	BufferedReader in = new BufferedReader(
            			new InputStreamReader(clientSocket.getInputStream(), StandardCharsets.UTF_8));
            		
            	PrintWriter out = new PrintWriter(
            			new OutputStreamWriter(clientSocket.getOutputStream(), StandardCharsets.UTF_8), true)) {
            	
            
            	System.out.println("Client connected from " + clientSocket.getInetAddress());
                out.println("Welcome to the chat server!");   // send to client
                
                String line;
                
                while ((line = in.readLine()) != null) {
                    System.out.println("Received: " + line);  // show on server
                    out.println("Server got: " + line);        // reply to client
                }
                System.out.println("Client disconnected.");
            	
            }	
        }
        catch (IOException e) {
            // A sudden drop (e.g. Wi-Fi lost) or a port already in use ends up here.
            System.out.println("Server error: " + e.getMessage());
        }
        
        System.out.println("Server stopped.");
        
        
	}
}
