package dev.dominator.points_visualiser;

import dev.dominator.points_visualiser.model.PointCloud;
import dev.dominator.points_visualiser.model.Pose;
import dev.dominator.points_visualiser.stereo.StereoCalibration;
import dev.dominator.points_visualiser.stereo.StereoReconstructor;
import nu.pattern.OpenCV;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.Size;
import org.opencv.imgproc.Imgproc;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StereoTest {

	static final Pose.Quat IDENTITY = new Pose.Quat(0, 0, 0, 1);
	/// 90 degrees around +Y: forward (-Z) turns into -X
	static final Pose.Quat YAW_90 = new Pose.Quat(0, Math.sin(Math.PI / 4), 0, Math.cos(Math.PI / 4));

	@BeforeAll
	static void loadOpenCv() {
		OpenCV.loadLocally();
	}

	@Test
	void poseRotatesThenTranslates() {
		var p = new double[]{0, 0, -1};
		new Pose(new Pose.Vec3(10, 64, -5), YAW_90).toWorld(p);
		assertArrayEquals(new double[]{9, 64, -5}, p, 1e-9);
	}

	@Test
	void wallDepthMatchesDisparity() {
		var photos = SyntheticRig.wall(20);
		var cloud = new StereoReconstructor(SyntheticRig.calibration())
			.reconstruct(photos[0], photos[1], new Pose(new Pose.Vec3(0, 0, 0), IDENTITY));

		double depth = SyntheticRig.FOCAL * SyntheticRig.BASELINE / 20;
		assertTrue(cloud.size() > SyntheticRig.WIDTH * SyntheticRig.HEIGHT / 2, "points: " + cloud.size());
		assertEquals(-depth, median(cloud, 2), depth * 0.02);
		assertEquals(0, median(cloud, 1), 0.05);
	}

	@Test
	void wallMovesWithPose() {
		var photos = SyntheticRig.wall(20);
		var pose = new Pose(new Pose.Vec3(10, 64, -5), YAW_90);
		var cloud = new StereoReconstructor(SyntheticRig.calibration()).reconstruct(photos[0], photos[1], pose);

		double depth = SyntheticRig.FOCAL * SyntheticRig.BASELINE / 20;
		assertEquals(10 - depth, median(cloud, 0), depth * 0.02);
		assertEquals(64, median(cloud, 1), 0.05);
		assertEquals(pose.position(), cloud.pov());
	}

	@Test
	void reconstructRejectsOtherPhotoSize() {
		var small = new Mat(10, 10, CvType.CV_8UC3);
		var reconstructor = new StereoReconstructor(SyntheticRig.calibration());
		var pose = new Pose(new Pose.Vec3(0, 0, 0), IDENTITY);
		assertThrows(IllegalArgumentException.class,
			() -> reconstructor.reconstruct(small, small, pose));
	}

	@Test
	void calibrationFindsFocalAndBaseline() {
		int columns = 9, rows = 6;
		double square = 0.025;
		double[][] rotations = {
			{0, 0, 0}, {0.3, 0, 0}, {-0.3, 0, 0}, {0, 0.3, 0}, {0, -0.3, 0},
			{0.2, 0.2, 0.1}, {-0.2, 0.25, -0.1}, {0.25, -0.2, 0.2},
		};
		List<Mat> left = new ArrayList<>();
		List<Mat> right = new ArrayList<>();
		for (var rvec : rotations) {
			// center the board in front of the rig, half a meter away
			var photos = SyntheticRig.chessboard(columns, rows, square, rvec,
				new double[]{-6 * square + SyntheticRig.BASELINE / 2, -4.5 * square, 0.5});
			left.add(photos[0]);
			right.add(photos[1]);
		}

		var calibration = StereoCalibration.calibrate(left, right, columns, rows, square);

		assertEquals(SyntheticRig.FOCAL, calibration.leftMatrix()[0], SyntheticRig.FOCAL * 0.02);
		assertEquals(SyntheticRig.FOCAL, calibration.rightMatrix()[4], SyntheticRig.FOCAL * 0.02);
		assertEquals(SyntheticRig.BASELINE, calibration.baseline(), SyntheticRig.BASELINE * 0.02);
		assertTrue(calibration.rmsError() < 1, "rms: " + calibration.rmsError());
	}

	@Test
	void calibrationRejectsBadBoard() {
		var board = boardPhotos(9, 6, 0.025);
		assertThrows(IllegalArgumentException.class,
			() -> StereoCalibration.calibrate(board[0], board[1], 2, 6, 0.025));
		assertThrows(IllegalArgumentException.class,
			() -> StereoCalibration.calibrate(board[0], board[1], 9, 6, 0));
		assertThrows(IllegalArgumentException.class,
			() -> StereoCalibration.calibrate(board[0], board[1], 9, 6, Double.NaN));
		var symmetric = boardPhotos(8, 6, 0.025);
		assertThrows(IllegalArgumentException.class,
			() -> StereoCalibration.calibrate(symmetric[0], symmetric[1], 8, 6, 0.025));
	}

	@SuppressWarnings("unchecked")
	private static List<Mat>[] boardPhotos(int columns, int rows, double square) {
		List<Mat> left = new ArrayList<>();
		List<Mat> right = new ArrayList<>();
		for (var rvec : new double[][]{{0, 0, 0}, {0.3, 0, 0}, {0, 0.3, 0}, {0.2, 0.2, 0.1}}) {
			var photos = SyntheticRig.chessboard(columns, rows, square, rvec, new double[]{
				-(columns + 3) / 2.0 * square + SyntheticRig.BASELINE / 2, -(rows + 3) / 2.0 * square, 0.5});
			left.add(photos[0]);
			right.add(photos[1]);
		}
		return new List[]{left, right};
	}

	@Test
	void poseRejectsZeroOrMissingRotation() {
		var origin = new Pose.Vec3(0, 0, 0);
		assertThrows(IllegalArgumentException.class, () -> new Pose(origin, new Pose.Quat(0, 0, 0, 0)));
		assertThrows(IllegalArgumentException.class, () -> new Pose(origin, null));
		assertThrows(IllegalArgumentException.class, () -> new Pose(null, IDENTITY));
	}

	@Test
	void subPixelDisparityIsDropped() {
		// a far wall with a disparity of half a pixel
		var left = new Mat(SyntheticRig.HEIGHT, SyntheticRig.WIDTH, CvType.CV_8UC3);
		Core.randu(left, 0, 256);
		Imgproc.GaussianBlur(left, left, new Size(3, 3), 0);
		var shift = new Mat(2, 3, CvType.CV_64F);
		shift.put(0, 0, 1, 0, -0.5, 0, 1, 0);
		var right = new Mat();
		Imgproc.warpAffine(left, right, shift, left.size());
		var cloud = new StereoReconstructor(SyntheticRig.calibration())
			.reconstruct(left, right, new Pose(new Pose.Vec3(0, 0, 0), IDENTITY));

		double maxDepth = SyntheticRig.FOCAL * SyntheticRig.BASELINE;
		for (int i = 0; i < cloud.size(); i++) {
			assertTrue(-cloud.xyz()[i * 3 + 2] <= maxDepth * 1.01, "depth: " + -cloud.xyz()[i * 3 + 2]);
		}
	}

	@Test
	void encodeDecodeRoundTrip() {
		var cloud = new PointCloud(new Pose.Vec3(1, 2, 3), new float[]{4, 5, 6, 7, 8, 9}, new int[]{0xFF0000, 0x00FF00});
		var decoded = PointCloud.decode(cloud.encode());
		assertEquals(cloud.pov(), decoded.pov());
		assertArrayEquals(cloud.xyz(), decoded.xyz());
		assertArrayEquals(cloud.rgb(), decoded.rgb());
	}

	static double median(PointCloud cloud, int axis) {
		var values = new double[cloud.size()];
		for (int i = 0; i < values.length; i++) {
			values[i] = cloud.xyz()[i * 3 + axis];
		}
		Arrays.sort(values);
		return values[values.length / 2];
	}
}
