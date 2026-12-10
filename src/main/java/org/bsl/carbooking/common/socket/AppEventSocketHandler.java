package org.bsl.carbooking.common.socket;

import org.springframework.stereotype.Component;
import org.springframework.web.socket.*;
import org.springframework.web.socket.handler.TextWebSocketHandler;
import org.springframework.web.socket.handler.ConcurrentWebSocketSessionDecorator;
import java.io.IOException;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

@Component
public class AppEventSocketHandler extends TextWebSocketHandler {
    private final Map<String, WebSocketSession> sessions = new ConcurrentHashMap<>();
    @Override public void afterConnectionEstablished(WebSocketSession session){
        sessions.put(session.getId(), new ConcurrentWebSocketSessionDecorator(session, 5000, 65536));
    }
    @Override public void afterConnectionClosed(WebSocketSession session, CloseStatus status){ sessions.remove(session.getId()); }
    @Override public void handleTransportError(WebSocketSession session, Throwable exception){ discard(session.getId(), sessions.get(session.getId())); }
    @Override protected void handleTextMessage(WebSocketSession session, TextMessage message){
        if ("ping".equals(message.getPayload())) send(session.getId(), sessions.get(session.getId()), new TextMessage("pong"));
    }
    private void discard(String id, WebSocketSession session){
        if(session == null) return;
        sessions.remove(id,session);
        try { session.close(); } catch(IOException | RuntimeException ignored) { }
    }
    private void send(String id, WebSocketSession session, TextMessage message){
        if(session == null) return;
        try { if(session.isOpen()) session.sendMessage(message); else discard(id,session); }
        catch(IOException | RuntimeException ex){ discard(id,session); }
    }
    public void broadcast(String json){
        TextMessage message = new TextMessage(json);
        sessions.forEach((id, session) -> send(id,session,message));
    }
}
