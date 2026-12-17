package com.example.myserver;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.ArrayList;
import java.util.List;

public class GameServer {
    public static void main(String args[]){
        // 云排行榜监听 8889；原有对战服务继续监听 8888。
        new Thread(new CloudRankServer()).start();
        new GameServer();
    }

    private final List<Service> waiting = new ArrayList<>();
    public  GameServer(){
        try{
            //创建server socket
            ServerSocket serverSocket = new ServerSocket(8888);
            System.out.println("Cloud rankings listening on 8888");
            while (true) {
                Socket socket = serverSocket.accept();

                Service service = new Service(socket);

                synchronized (waiting) {
                    waiting.add(service);
                    if (waiting.size() == 2) {
                        Service p1 = waiting.remove(0);
                        Service p2 = waiting.remove(0);
                        p1.partner = p2;
                        p1.playerId = 1;
                        p2.partner = p1;
                        p2.playerId = 2;

                        p1.sendMessge(p1.socket, "{\"type\":\"START\",\"player\":1}");
                        p2.sendMessge(p2.socket, "{\"type\":\"START\",\"player\":2}");

                        System.out.println("room started");
                    }
                }
                new Thread(service).start();
            }
        }catch (Exception ex){
            ex.printStackTrace();
        }
    }
    class Service implements Runnable{
        private Socket socket;
        private BufferedReader in = null;
        private PrintWriter pout = null;
        private Service partner = null;
        private int playerId = 0;
        private int score = 0;
        private boolean dead = false;
        public Service(Socket socket){
            this.socket = socket;
            try{
                in = new BufferedReader(new InputStreamReader(socket.getInputStream(), "UTF-8"));
                pout = new PrintWriter(new BufferedWriter(
                        new OutputStreamWriter(socket.getOutputStream(),"utf-8")),true);
            }catch (IOException ex){
                ex.printStackTrace();
            }
        }
        @Override
        public void run() {
            String content = "";
            System.out.println("player" + playerId + " wait client message");
            try {
                while ((content = in.readLine()) != null) {
                    System.out.println("player" + playerId + " recv: " + content);
                    if(content.equals("bye")){
                        System.out.println("disconnect from client,close socket");
                        break;
                    }
                    if (partner == null) {
                        continue;
                    }
                    handle(content);
                }
            } catch (Exception ex){
                ex.printStackTrace();
            } finally {
                close();
            }
        }
        public void sendMessge(Socket socket, String message) {
            System.out.println("player" + playerId + " message to client:" + message);
            pout.println(message);
        }

        private void handle(String content) {
            synchronized (GameServer.this) {
                JsonObject msg;
                try {
                    msg = JsonParser.parseString(content).getAsJsonObject();
                } catch (Exception ex) {
                    System.out.println("invalid json: " + content);
                    return;
                }

                String type = msg.has("type") ? msg.get("type").getAsString() : "";
                if ("DEAD".equals(type)) {
                    if (dead) return;
                    score = msg.has("score") ? msg.get("score").getAsInt() : 0;
                    dead = true;
                    partner.sendMessge(partner.socket, content);
                    checkOver();
                } else if ("CHAT".equals(type)) {
                    // 只转发预设快捷消息给当前配对的对手。
                    String text = msg.has("text") ? msg.get("text").getAsString() : "";
                    if (text.equals("加油！") || text.equals("打得不错！")
                            || text.equals("继续战斗！") || text.equals("再来一局！")) {
                        partner.sendMessge(partner.socket, content);
                    }
                } else {
                    partner.sendMessge(partner.socket, content);
                }
            }
        }

        private void checkOver() {
            if (!dead || !partner.dead) return;
            int winner;
            if (score > partner.score) winner = playerId;
            else if (partner.score > score) winner = partner.playerId;
            else winner = 0;

            JsonObject scores = new JsonObject();
            scores.addProperty(String.valueOf(playerId), score);
            scores.addProperty(String.valueOf(partner.playerId), partner.score);

            JsonObject over = new JsonObject();
            over.addProperty("type", "OVER");
            over.add("scores", scores);
            over.addProperty("winner", winner);

            String overJson = over.toString();
            sendMessge(socket, overJson);
            partner.sendMessge(partner.socket, overJson);
        }

        private void close() {
            synchronized (waiting) {
                waiting.remove(this);
            }
            try{
                socket.close();
            }catch (IOException ex){
                ex.printStackTrace();
            }
            if (partner != null) {
                partner.sendMessge(partner.socket, "{\"type\":\"PEER_LEFT\"}");
            }
        }

    }
}
