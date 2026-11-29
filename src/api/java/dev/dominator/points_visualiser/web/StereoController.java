package dev.dominator.points_visualiser.web;

import dev.dominator.points_visualiser.model.PointCloud;
import dev.dominator.points_visualiser.model.Pose;
import dev.dominator.points_visualiser.stereo.CalibrationStore;
import dev.dominator.points_visualiser.stereo.StereoCalibration;
import org.opencv.core.Mat;
import org.opencv.core.MatOfByte;
import org.opencv.imgcodecs.Imgcodecs;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.config.annotation.CorsRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

@RestController
public class StereoController implements WebMvcConfigurer {

	private final CalibrationStore calibrationStore;
	private final PointCloudSocket socket;

	public StereoController(CalibrationStore calibrationStore, PointCloudSocket socket) {
		this.calibrationStore = calibrationStore;
		this.socket = socket;
	}

	/// A multipart POST needs no CORS preflight, so without this any web page open in a browser
	/// on the network could overwrite the calibration or push frames. No origin is allowed.
	@Override
	public void addCorsMappings(CorsRegistry registry) {
		registry.addMapping("/**").allowedOrigins();
	}

	/// `left` and `right` are matched by order.
	@PostMapping("/calibration")
	public StereoCalibration calibrate(
		@RequestParam List<MultipartFile> left,
		@RequestParam List<MultipartFile> right,
		@RequestParam int columns,
		@RequestParam int rows,
		@RequestParam double squareSize
	) throws IOException {
		var leftImages = new ArrayList<Mat>();
		var rightImages = new ArrayList<Mat>();
		StereoCalibration calibration;
		try {
			// lists exist before the try, so a bad photo still releases the photos decoded before it
			decode(left, leftImages);
			decode(right, rightImages);
			calibration = StereoCalibration.calibrate(leftImages, rightImages, columns, rows, squareSize);
		} finally {
			leftImages.forEach(Mat::release);
			rightImages.forEach(Mat::release);
		}
		calibrationStore.save(calibration);
		return calibration;
	}

	@GetMapping("/calibration")
	public StereoCalibration calibration() {
		return calibrationStore.reconstructor()
			.orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "The rig is not calibrated"))
			.calibration();
	}

	public record FrameResult(int points) {
	}

	@PostMapping("/frames")
	public FrameResult frame(
		@RequestPart MultipartFile left,
		@RequestPart MultipartFile right,
		@RequestPart Pose pose
	) throws IOException {
		var reconstructor = calibrationStore.reconstructor()
			.orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT, "Calibrate the rig first"));
		var images = new ArrayList<Mat>();
		PointCloud cloud;
		try {
			decode(List.of(left, right), images);
			cloud = reconstructor.reconstruct(images.get(0), images.get(1), pose);
		} finally {
			images.forEach(Mat::release);
		}
		socket.broadcast(cloud);
		return new FrameResult(cloud.size());
	}

	@ExceptionHandler(IllegalArgumentException.class)
	public ProblemDetail badRequest(IllegalArgumentException e) {
		return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, e.getMessage());
	}

	private static void decode(List<MultipartFile> files, List<Mat> images) throws IOException {
		for (var file : files) {
			images.add(decode(file));
		}
	}

	private static Mat decode(MultipartFile file) throws IOException {
		// imdecode fails an assertion on an empty buffer instead of returning an empty image
		if (file.isEmpty()) {
			throw new IllegalArgumentException(file.getOriginalFilename() + " is empty");
		}
		var image = Imgcodecs.imdecode(new MatOfByte(file.getBytes()), Imgcodecs.IMREAD_COLOR);
		if (image.empty()) {
			throw new IllegalArgumentException("Cannot read " + file.getOriginalFilename() + " as an image");
		}
		return image;
	}
}
