package com.example.demo;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PostConstruct;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.TextWebSocketHandler;

import java.io.IOException;
import java.util.*;
import java.util.concurrent.*;

@Component
public class GameHandler extends TextWebSocketHandler {

    // --- 공통 상태 관리 (유저, 점수, 색상, 세션 복구) ---
    private final Map<WebSocketSession, String> players = new ConcurrentHashMap<>();
    private final Map<String, Integer> scoreBoard = new ConcurrentHashMap<>();
    private final Map<String, String> userColors = new ConcurrentHashMap<>();
    private final Map<String, String> deviceToNickname = new ConcurrentHashMap<>();
    private final Map<WebSocketSession, String> sessionToDevice = new ConcurrentHashMap<>();

    // --- 게임 상태 관리 ---
    private String currentGameMode = "NONE";
    private ScheduledExecutorService reminderService;
    private final Random random = new Random();

    // --- 이구동성 전용 변수 ---
    private List<String> iguTopics;
    private final Map<WebSocketSession, String> iguAnswers = new ConcurrentHashMap<>();


    @PostConstruct
    @SuppressWarnings("unchecked")
    public void loadGameData() {
        ObjectMapper mapper = new ObjectMapper();
        try {
            Map<String, Object> gameData = mapper.readValue(new ClassPathResource("game_data.json").getInputStream(), Map.class);
            iguTopics = (List<String>) gameData.get("iguTopics");
            System.out.println("✅ [성공] 이구동성 데이터 로드 완료!");
        } catch (Exception e) {
            // 파일이 없거나 에러가 나면 기본 주제 사용
            iguTopics = Arrays.asList("여름 과일", "라면 브랜드", "치킨 브랜드", "짜장 vs 짬뽕", "부먹 vs 찍먹");
            System.out.println("⚠️ [경고] game_data.json 파일을 찾을 수 없어 기본 주제를 사용합니다.");
        }
    }

    @Override
    public void afterConnectionEstablished(WebSocketSession session) throws Exception {
        // 안드로이드에서 신분증(INIT)이 날아올 때까지 대기
    }

    @Override
    protected void handleTextMessage(WebSocketSession session, TextMessage message) throws Exception {
        String payload = message.getPayload().trim();

        // 🌟 1. 자동 로그인 & 세션 복구 (INIT)
        if (payload.startsWith("INIT:")) {
            String deviceId = payload.substring(5);
            sessionToDevice.put(session, deviceId);

            String nickname;
            if (deviceToNickname.containsKey(deviceId)) {
                // 기존 유저 복구
                nickname = deviceToNickname.get(deviceId);
                players.put(session, nickname);
                System.out.println("🔄 [복구 성공] " + nickname + " 님이 재접속했습니다.");
                session.sendMessage(new TextMessage("✅ <b>기존 닉네임과 점수, 색상이 성공적으로 복구되었습니다!</b>"));
                broadcast("👋 [" + nickname + "] 님이 재접속하셨습니다.");
            } else {
                // 신규 유저 생성
                nickname = "익명_" + session.getId().substring(0, 4);
                deviceToNickname.put(deviceId, nickname);
                players.put(session, nickname);
                scoreBoard.put(nickname, 0);
                System.out.println("🎉 [새로운 접속] " + nickname + " 님 연결됨!");
                session.sendMessage(new TextMessage("✅ <b>환영합니다! 임시 닉네임이 부여되었습니다.</b>"));
                broadcast("👋 [" + nickname + "] 님이 입장하셨습니다.");
            }
            broadcastScore();
            return;
        }

        String nickname = players.get(session);
        if (nickname == null) return; // 인증되지 않은 세션 차단

        System.out.println("💌 [수신] " + nickname + ": " + payload);

        // 🌟 2. 닉네임 변경 로직
        if (payload.startsWith("/닉네임 ")) {
            String[] parts = payload.substring(5).trim().split(" ");
            String newName = parts[0];
            String newColor = (parts.length > 1) ? parts[1] : "#000000";

            int oldScore = scoreBoard.getOrDefault(nickname, 0);
            scoreBoard.remove(nickname);
            players.put(session, newName);
            scoreBoard.put(newName, oldScore);
            userColors.put(newName, newColor);

            String deviceId = sessionToDevice.get(session);
            if (deviceId != null) deviceToNickname.put(deviceId, newName);

            broadcast("✅ [" + nickname + "] 님이 [" + newName + "](으)로 변경했습니다.");
            broadcastScore();
            return;
        }

        // 🌟 3. 게임 시작 명령어
        if (payload.startsWith("/시작")) {
            if (!currentGameMode.equals("NONE")) {
                session.sendMessage(new TextMessage("⚠️ 이미 게임이 진행 중입니다!"));
                return;
            }
            // 🚨 테스트를 위해 1명으로 뒀습니다. 친구들과 할 때는 2명으로 변경하세요!
            if (players.size() < 1) {
                session.sendMessage(new TextMessage("⚠️ 게임을 시작하려면 최소 2명이 필요합니다!"));
                return;
            }
            if (payload.equals("/시작 이구동성")) {
                startIguGame();
            }
            return;
        }

        // 🌟 4. 이구동성 정답 입력 처리
        if (currentGameMode.equals("IGU") && payload.startsWith("/")) {

            // 🚨 [핵심 추가] 이미 내 통신선(session)이 제출한 기록이 있는지 검사!
            if (iguAnswers.containsKey(session)) {
                String myOldAnswer = iguAnswers.get(session);
                session.sendMessage(new TextMessage("⚠️ 이미 정답을 확정하셨습니다! (제출한 답: " + myOldAnswer + ")"));
                return; // 얄짤없이 여기서 통신 컷! (아래 저장 로직으로 못 넘어감)
            }

            // 제출 기록이 없다면 정상적으로 정답 저장
            String answer = payload.substring(1).trim();
            iguAnswers.put(session, answer);
            broadcast("🔔 [" + nickname + "]님 입력 완료! (" + iguAnswers.size() + "/" + players.size() + ")");

            if (iguAnswers.size() == players.size()) {
                endIguGame();
            }
            return;
        }

        // 🌟 5. 일반 채팅 처리
        String color = userColors.getOrDefault(nickname, "#000000");
        broadcast("<font color='" + color + "'>💬 <b>[" + nickname + "]</b></font>: " + payload);
    }

    // ==========================================
    // 🗣️ 이구동성 핵심 로직
    // ==========================================
    private void startIguGame() {
        currentGameMode = "IGU";
        iguAnswers.clear();
        String topic = iguTopics.get(random.nextInt(iguTopics.size()));

        broadcast("<br>================================");
        broadcast("🚀 <b>[이구동성] 게임 시작!</b> 주제: [" + topic + "]");
        broadcast("📢 마음의 준비가 되면 <b>'/[정답]'</b> 형식으로 제출하세요! (예: /치킨)");

        reminderService = Executors.newSingleThreadScheduledExecutor();
        reminderService.scheduleAtFixedRate(() -> {
            List<String> wait = new ArrayList<>();
            for (WebSocketSession s : players.keySet()) {
                if (!iguAnswers.containsKey(s)) wait.add(players.get(s));
            }
            if (!wait.isEmpty()) broadcast("📢 빨리 제출하세요: " + String.join(", ", wait));
        }, 10, 10, TimeUnit.SECONDS);
    }

    private void endIguGame() {
        if (reminderService != null) reminderService.shutdown();
        currentGameMode = "NONE";
        if (iguAnswers.isEmpty()) return;

        Map<String, Integer> wordCount = new HashMap<>();
        iguAnswers.values().forEach(w -> wordCount.put(w, wordCount.getOrDefault(w, 0) + 1));

        int maxCount = Collections.max(wordCount.values());
        List<String> bestWords = new ArrayList<>();
        for (Map.Entry<String, Integer> e : wordCount.entrySet()) {
            if (e.getValue() == maxCount) {
                bestWords.add(e.getKey());
            }
        }

        broadcast("<br>⏰ <b>결과 발표!</b>");
        List<String> winners = new ArrayList<>();
        List<WebSocketSession> winnerSessions = new ArrayList<>();

        for (Map.Entry<WebSocketSession, String> e : iguAnswers.entrySet()) {
            broadcast(" - " + players.get(e.getKey()) + " ➔ " + e.getValue());
            if (bestWords.contains(e.getValue())) {
                String winnerName = players.get(e.getKey());
                scoreBoard.put(winnerName, scoreBoard.getOrDefault(winnerName, 0) + 10);
                winners.add(winnerName);
                winnerSessions.add(e.getKey());
            }
        }

        String resultText = String.join(", ", bestWords);
        broadcast("🏆 다수결 정답 <b>[" + resultText + "]</b> 맞춘 사람 +10점!");

        if (!winners.isEmpty()) {
            broadcast("<br><font color='#FF1493'><b>🎉 팡파레!! [" + String.join(", ", winners) + "] 님 점수 획득! </b></font>");
            // 타겟팅 이펙트 (정답자에게만 1:1 전송)
            for (WebSocketSession ws : winnerSessions) {
                try {
                    if (ws.isOpen()) ws.sendMessage(new TextMessage("EFFECT:"));
                } catch (IOException ex) {}
            }
        }
        broadcastScore();
    }

    // ==========================================
    // 📡 공통 유틸리티 & 종료 처리
    // ==========================================
    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) throws Exception {
        String nickname = players.get(session);
        sessionToDevice.remove(session);
        players.remove(session);
        // scoreBoard는 점수 유지를 위해 삭제하지 않음!

        if (nickname != null) {
            System.out.println("👋 [퇴장] " + nickname + " 님 연결 종료 (남은 인원: " + players.size() + "명)");
            broadcast("🚪 [" + nickname + "] 님이 퇴장하셨습니다.");
        }

        broadcastScore();

        if (players.isEmpty()) {
            resetGame();
        }
    }

    private void resetGame() {
        currentGameMode = "NONE";
        if (reminderService != null && !reminderService.isShutdown()) {
            reminderService.shutdown();
        }
        iguAnswers.clear();
        deviceToNickname.clear();
        scoreBoard.clear();
        userColors.clear();
        System.out.println("🔄 [서버 초기화] 방이 비어 모든 상태와 점수 기록을 초기화했습니다.");
    }

    private void broadcastScore() {
        StringBuilder sb = new StringBuilder("SCORE_UPDATE:");
        scoreBoard.entrySet().stream()
                .sorted(Map.Entry.<String, Integer>comparingByValue().reversed())
                .forEach(e -> {
                    // 접속 중인 유저만 필터링하여 유령 유저 방지!
                    if (players.containsValue(e.getKey())) {
                        sb.append(e.getKey()).append(":").append(e.getValue()).append(",");
                    }
                });
        broadcast(sb.toString());
    }

    private void broadcast(String msg) {
        TextMessage tm = new TextMessage(msg);
        for (WebSocketSession s : players.keySet()) {
            try { if (s.isOpen()) s.sendMessage(tm); } catch (IOException e) {}
        }
    }
}