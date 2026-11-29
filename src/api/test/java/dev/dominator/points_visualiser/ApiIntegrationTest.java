package dev.dominator.points_visualiser;

import dev.dominator.points_visualiser.model.PointCloud;
import dev.dominator.points_visualiser.stereo.CalibrationStore;
import dev.dominator.points_visualiser.web.PointCloudSocket;
import jakarta.websocket.ContainerProvider;
import nu.pattern.OpenCV;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.MatOfByte;
import org.opencv.core.Scalar;
import org.opencv.imgcodecs.Imgcodecs;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.client.RestClient;
import org.springframework.web.socket.BinaryMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;
import org.springframework.web.socket.handler.BinaryWebSocketHandler;

import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
	properties = "stereo.calibration-file=build/tmp/apiTest/calibration.json")
class ApiIntegrationTest {

	@LocalServerPort
	int port;
	@Autowired
	CalibrationStore calibrationStore;

	@BeforeAll
	static void loadOpenCv() {
		OpenCV.loadLocally();
	}

	@Test
	void frameIsPushedToWebSocket() throws Exception {
		calibrationStore.save(SyntheticRig.calibration());

		var received = new CompletableFuture<PointCloud>();
		var container = ContainerProvider.getWebSocketContainer();
		container.setDefaultMaxBinaryMessageBufferSize(64 * 1024 * 1024);
		var session = new StandardWebSocketClient(container).execute(new BinaryWebSocketHandler() {
			@Override
			protected void handleBinaryMessage(WebSocketSession session, BinaryMessage message) {
				received.complete(PointCloud.decode(message.getPayload()));
			}
		}, "ws://localhost:" + port + PointCloudSocket.PATH).get(5, TimeUnit.SECONDS);

		var photos = SyntheticRig.wall(20);
		var form = new LinkedMultiValueMap<String, Object>();
		form.add("left", png(photos[0], "left.png"));
		form.add("right", png(photos[1], "right.png"));
		var json = new HttpHeaders();
		json.setContentType(MediaType.APPLICATION_JSON);
		form.add("pose", new HttpEntity<>(Map.of(
			"position", Map.of("x", 0, "y", 64, "z", 0),
			"rotation", Map.of("x", 0, "y", 0, "z", 0, "w", 1)), json));

		var response = RestClient.create("http://localhost:" + port).post().uri("/frames")
			.contentType(MediaType.MULTIPART_FORM_DATA).body(form)
			.retrieve().body(Map.class);

		var cloud = received.get(10, TimeUnit.SECONDS);
		session.close();
		assertEquals(response.get("points"), cloud.size());
		assertEquals(64, cloud.pov().y(), 1e-6);
		double depth = SyntheticRig.FOCAL * SyntheticRig.BASELINE / 20;
		assertEquals(-depth, StereoTest.median(cloud, 2), depth * 0.02);
	}

	@Test
	void calibrationOfBlankPhotosIsBadRequest() {
		var blank = new Mat(SyntheticRig.HEIGHT, SyntheticRig.WIDTH, CvType.CV_8UC3, new Scalar(255, 255, 255));
		var form = new LinkedMultiValueMap<String, Object>();
		for (int i = 0; i < 3; i++) {
			form.add("left", png(blank, "l" + i + ".png"));
			form.add("right", png(blank, "r" + i + ".png"));
		}
		form.add("columns", "9");
		form.add("rows", "6");
		form.add("squareSize", "0.025");

		var status = RestClient.create("http://localhost:" + port).post().uri("/calibration")
			.contentType(MediaType.MULTIPART_FORM_DATA).body(form)
			.exchange((request, response) -> response.getStatusCode());

		assertEquals(HttpStatusCode.valueOf(400), status);
	}

	@Test
	void frameWithZeroRotationIsBadRequest() {
		calibrationStore.save(SyntheticRig.calibration());
		var photos = SyntheticRig.wall(20);
		var form = new LinkedMultiValueMap<String, Object>();
		form.add("left", png(photos[0], "left.png"));
		form.add("right", png(photos[1], "right.png"));
		var json = new HttpHeaders();
		json.setContentType(MediaType.APPLICATION_JSON);
		form.add("pose", new HttpEntity<>(Map.of(
			"position", Map.of("x", 0, "y", 64, "z", 0),
			"rotation", Map.of("x", 0, "y", 0, "z", 0, "w", 0)), json));

		assertEquals(HttpStatusCode.valueOf(400), postStatus("/frames", form, null));
	}

	@Test
	void emptyPhotoIsBadRequest() {
		var blank = new Mat(SyntheticRig.HEIGHT, SyntheticRig.WIDTH, CvType.CV_8UC3, new Scalar(255, 255, 255));
		var form = new LinkedMultiValueMap<String, Object>();
		form.add("left", new ByteArrayResource(new byte[0]) {
			@Override
			public String getFilename() {
				return "empty.png";
			}
		});
		form.add("right", png(blank, "r.png"));
		form.add("columns", "9");
		form.add("rows", "6");
		form.add("squareSize", "0.025");

		assertEquals(HttpStatusCode.valueOf(400), postStatus("/calibration", form, null));
	}

	@Test
	void crossOriginPostIsForbidden() {
		var blank = new Mat(SyntheticRig.HEIGHT, SyntheticRig.WIDTH, CvType.CV_8UC3, new Scalar(255, 255, 255));
		var form = new LinkedMultiValueMap<String, Object>();
		form.add("left", png(blank, "l.png"));
		form.add("right", png(blank, "r.png"));
		form.add("columns", "9");
		form.add("rows", "6");
		form.add("squareSize", "0.025");

		assertEquals(HttpStatusCode.valueOf(403), postStatus("/calibration", form, "http://example.com"));
	}

	private HttpStatusCode postStatus(String uri, LinkedMultiValueMap<String, Object> form, String origin) {
		var request = RestClient.create("http://localhost:" + port).post().uri(uri)
			.contentType(MediaType.MULTIPART_FORM_DATA).body(form);
		if (origin != null) {
			request.header(HttpHeaders.ORIGIN, origin);
		}
		return request.exchange((req, response) -> response.getStatusCode());
	}

	private static ByteArrayResource png(Mat image, String name) {
		var bytes = new MatOfByte();
		Imgcodecs.imencode(".png", image, bytes);
		return new ByteArrayResource(bytes.toArray()) {
			@Override
			public String getFilename() {
				return name;
			}
		};
	}
}
