package com.example.myserver;

import com.google.gson.JsonArray;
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
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/** 云排行榜使用独立端口，避免查询和上传请求进入对战配对队列。 */
public class CloudRankServer implements Runnable {
    private final Path file = Paths.get("cloud-ranks.json");
    private final List<JsonObject> ranks = new ArrayList<>();

    @Override public void run() {
        try {
            // 重启时加载之前写入服务端工作目录的成绩。
            if (Files.exists(file)) {
                try (BufferedReader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
                    JsonParser.parseReader(reader).getAsJsonArray().forEach(item -> ranks.add(item.getAsJsonObject()));
                }
            }
            try (ServerSocket server = new ServerSocket(8889)) {
                System.out.println("Cloud rankings listening on 8889");
                while (true) {
                    Socket socket = server.accept();
                    new Thread(() -> handle(socket)).start();
                }
            }
        } catch (Exception e) {
            System.err.println("Cloud ranking service failed: " + e.getMessage());
        }
    }

    private void handle(Socket socket) {
        try (Socket connection = socket;
             BufferedReader in = new BufferedReader(new InputStreamReader(connection.getInputStream(), StandardCharsets.UTF_8));
             PrintWriter out = new PrintWriter(new OutputStreamWriter(connection.getOutputStream(), StandardCharsets.UTF_8), true)) {
            connection.setSoTimeout(10000);
            String line = in.readLine();
            if (line == null || line.length() > 4096) throw new IOException("Invalid request");
            // 一行 JSON 对应一次请求，返回值也以一行 JSON 发送。
            out.println(process(JsonParser.parseString(line).getAsJsonObject()));
        } catch (Exception e) {
            System.err.println("Cloud ranking request failed: " + e.getMessage());
        }
    }

    // 多个客户端可能同时请求，串行处理内存数据及其文件写入。
    private synchronized String process(JsonObject request) throws IOException {
        String type = request.get("type").getAsString();
        String difficulty = request.get("difficulty").getAsString();
        if (!difficulty.equals("Easy") && !difficulty.equals("Normal") && !difficulty.equals("Hard")) {
            throw new IOException("Invalid difficulty");
        }
        JsonObject response = new JsonObject();
        if (type.equals("UPLOAD")) {
            String id = request.get("id").getAsString();
            String name = request.get("name").getAsString().trim();
            int score = request.get("score").getAsInt();
            if (id.length() > 80 || id.isEmpty() || name.isEmpty() || name.length() > 40 || score < 0) {
                throw new IOException("Invalid score");
            }
            // 同一条本地成绩重试上传时保持相同 ID，避免重复入榜。
            boolean exists = ranks.stream().anyMatch(rank -> rank.get("id").getAsString().equals(id));
            if (!exists) {
                JsonObject rank = new JsonObject();
                rank.addProperty("id", id);
                rank.addProperty("name", name);
                rank.addProperty("score", score);
                rank.addProperty("difficulty", difficulty);
                ranks.add(rank);
                try {
                    persist();
                } catch (IOException e) {
                    ranks.remove(rank);
                    throw e;
                }
            }
            response.addProperty("ok", true);
        } else if (type.equals("LIST")) {
            JsonArray result = new JsonArray();
            // 按请求难度筛选并按分数降序返回前 50 条。
            ranks.stream().filter(rank -> rank.get("difficulty").getAsString().equals(difficulty))
                    .sorted(Comparator.comparingInt((JsonObject rank) -> rank.get("score").getAsInt()).reversed())
                    .limit(50).forEach(result::add);
            response.addProperty("ok", true);
            response.add("ranks", result);
        } else {
            throw new IOException("Invalid request type");
        }
        return response.toString();
    }

    private void persist() throws IOException {
        JsonArray data = new JsonArray();
        ranks.forEach(data::add);
        // 先写临时文件，再替换正式文件，降低写入中断造成损坏的概率。
        Path temp = file.resolveSibling(file.getFileName() + ".tmp");
        try (BufferedWriter writer = Files.newBufferedWriter(temp, StandardCharsets.UTF_8)) {
            writer.write(data.toString());
        }
        try {
            Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (java.nio.file.AtomicMoveNotSupportedException e) {
            Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
        }
    }
}
