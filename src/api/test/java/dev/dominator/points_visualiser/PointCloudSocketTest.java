package dev.dominator.points_visualiser;

import dev.dominator.points_visualiser.model.PointCloud;
import dev.dominator.points_visualiser.model.Pose;
import dev.dominator.points_visualiser.web.PointCloudSocket;
import org.junit.jupiter.api.Test;
import org.springframework.web.socket.WebSocketMessage;
import org.springframework.web.socket.WebSocketSession;

import java.time.Duration;
import java.util.concurrent.CountDownLatch;

import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class PointCloudSocketTest {

	@Test
	void closedSessionDoesNotStopBroadcast() throws Exception {
		var closed = session("closed");
		doThrow(new IllegalStateException("closed")).when(closed).sendMessage(any());
		var open = session("open");
		var socket = new PointCloudSocket();
		socket.afterConnectionEstablished(closed);
		socket.afterConnectionEstablished(open);

		socket.broadcast(new PointCloud(new Pose.Vec3(0, 0, 0), new float[]{1, 2, 3}, new int[]{0xFFFFFF}));

		verify(open, timeout(1000)).sendMessage(any(WebSocketMessage.class));
	}

	@Test
	void stuckClientDoesNotBlockBroadcast() throws Exception {
		var release = new CountDownLatch(1);
		var stuck = session("stuck");
		doAnswer(invocation -> {
			release.await();
			return null;
		}).when(stuck).sendMessage(any());
		var socket = new PointCloudSocket();
		socket.afterConnectionEstablished(stuck);

		try {
			assertTimeoutPreemptively(Duration.ofSeconds(2), () ->
				socket.broadcast(new PointCloud(new Pose.Vec3(0, 0, 0), new float[]{1, 2, 3}, new int[]{0xFFFFFF})));
		} finally {
			release.countDown();
		}
	}

	private static WebSocketSession session(String id) {
		var session = mock(WebSocketSession.class);
		when(session.getId()).thenReturn(id);
		when(session.isOpen()).thenReturn(true);
		return session;
	}
}
