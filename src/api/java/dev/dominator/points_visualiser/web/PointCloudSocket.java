package dev.dominator.points_visualiser.web;

import dev.dominator.points_visualiser.model.PointCloud;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.socket.BinaryMessage;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;
import org.springframework.web.socket.handler.BinaryWebSocketHandler;
import org.springframework.web.socket.handler.ConcurrentWebSocketSessionDecorator;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/// The message format is described in {@link PointCloud#encode()}.
@Configuration
@EnableWebSocket
public class PointCloudSocket extends BinaryWebSocketHandler implements WebSocketConfigurer {

	public static final String PATH = "/ws/points";
	private static final Logger LOG = LoggerFactory.getLogger(PointCloudSocket.class);

	// A client that stops reading for this long gets no more messages, but the session stays open.
	private static final int SEND_TIME_LIMIT_MS = 10_000;
	private static final int BUFFER_SIZE_LIMIT = 512 * 1024 * 1024;

	private final Map<String, WebSocketSession> sessions = new ConcurrentHashMap<>();
	// daemon threads, so a send stuck on a dead client does not keep the JVM alive
	private final ExecutorService sender = Executors.newCachedThreadPool(runnable -> {
		var thread = new Thread(runnable, "point-cloud-sender");
		thread.setDaemon(true);
		return thread;
	});

	@Override
	public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
		registry.addHandler(this, PATH);
	}

	@Override
	public void afterConnectionEstablished(WebSocketSession session) {
		// queues messages while another thread sends, instead of blocking it
		sessions.put(session.getId(), new ConcurrentWebSocketSessionDecorator(session, SEND_TIME_LIMIT_MS, BUFFER_SIZE_LIMIT));
	}

	@Override
	public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
		sessions.remove(session.getId());
	}

	public void broadcast(PointCloud cloud) {
		var payload = cloud.encode();
		for (var session : sessions.values()) {
			// sending moves the buffer position, so every session gets its own view
			var message = new BinaryMessage(payload.duplicate());
			// the first sender sends synchronously, so it must not be the request thread
			sender.execute(() -> send(session, message));
		}
	}

	private static void send(WebSocketSession session, BinaryMessage message) {
		try {
			session.sendMessage(message);
		} catch (Exception e) {
			// a session closed by the client but not yet removed throws IllegalStateException
			LOG.warn("Cannot send a point cloud to {}", session.getRemoteAddress(), e);
		}
	}
}
