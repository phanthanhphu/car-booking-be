package org.bsl.carbooking.common.socket;

import org.junit.jupiter.api.Test;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class AppEventSocketHandlerTest {
    @Test void heartbeatAndBroadcastUseRegisteredSession() throws Exception {
        var session=mock(WebSocketSession.class);
        when(session.getId()).thenReturn("test");
        when(session.isOpen()).thenReturn(true);
        var handler=new AppEventSocketHandler();
        handler.afterConnectionEstablished(session);
        handler.handleTextMessage(session,new TextMessage("ping"));
        verify(session).sendMessage(argThat(m->m instanceof TextMessage&&"pong".equals(((TextMessage)m).getPayload())));
        handler.broadcast("event");
        verify(session).sendMessage(argThat(m->m instanceof TextMessage&&"event".equals(((TextMessage)m).getPayload())));
        handler.afterConnectionClosed(session,org.springframework.web.socket.CloseStatus.NORMAL);
        handler.broadcast("ignored");
        verify(session,never()).sendMessage(argThat(m->m instanceof TextMessage&&"ignored".equals(((TextMessage)m).getPayload())));
    }
}
