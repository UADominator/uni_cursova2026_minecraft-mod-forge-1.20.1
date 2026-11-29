package dev.dominator.points_visualiser.stereo;

import dev.dominator.points_visualiser.model.PointCloud;
import dev.dominator.points_visualiser.model.Pose;
import org.opencv.calib3d.Calib3d;
import org.opencv.calib3d.StereoSGBM;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.Rect;
import org.opencv.imgproc.Imgproc;

import java.util.Arrays;
import java.util.List;

public class StereoReconstructor {

	// Must be a multiple of 16. Sets the closest visible depth: focal * baseline / NUM_DISPARITIES.
	private static final int NUM_DISPARITIES = 128;
	private static final int BLOCK_SIZE = 5;
	// Below one pixel the disparity error is as large as the disparity, and the depth goes to infinity.
	private static final float MIN_DISPARITY = 1;

	private final StereoCalibration calibration;
	private final Mat leftMapX = new Mat(), leftMapY = new Mat();
	private final Mat rightMapX = new Mat(), rightMapY = new Mat();
	private final Mat q = new Mat();
	/// rotation from the original left camera to the rectified one
	private final double[] r1;

	public StereoReconstructor(StereoCalibration calibration) {
		this.calibration = calibration;
		var k1 = StereoCalibration.toMat(calibration.leftMatrix(), 3);
		var d1 = StereoCalibration.toMat(calibration.leftDistortion(), 1);
		var k2 = StereoCalibration.toMat(calibration.rightMatrix(), 3);
		var d2 = StereoCalibration.toMat(calibration.rightDistortion(), 1);
		var size = calibration.size();

		var r1 = new Mat();
		var r2 = new Mat();
		var p1 = new Mat();
		var p2 = new Mat();
		Calib3d.stereoRectify(k1, d1, k2, d2, size,
			StereoCalibration.toMat(calibration.rotation(), 3), StereoCalibration.toMat(calibration.translation(), 3),
			r1, r2, p1, p2, q, Calib3d.CALIB_ZERO_DISPARITY, 0, size, new Rect(), new Rect());
		Calib3d.initUndistortRectifyMap(k1, d1, r1, p1, size, CvType.CV_32FC1, leftMapX, leftMapY);
		Calib3d.initUndistortRectifyMap(k2, d2, r2, p2, size, CvType.CV_32FC1, rightMapX, rightMapY);
		this.r1 = StereoCalibration.toArray(r1);
	}

	public StereoCalibration calibration() {
		return calibration;
	}

	/// @param left BGR photo of the left camera
	/// @param right BGR photo of the right camera
	public PointCloud reconstruct(Mat left, Mat right, Pose pose) {
		var size = calibration.size();
		if (!left.size().equals(size) || !right.size().equals(size)) {
			throw new IllegalArgumentException("Photos must be " + size + " as in the calibration, got "
				+ left.size() + " and " + right.size());
		}

		var leftRect = new Mat();
		var rightRect = new Mat();
		Imgproc.remap(left, leftRect, leftMapX, leftMapY, Imgproc.INTER_LINEAR);
		Imgproc.remap(right, rightRect, rightMapX, rightMapY, Imgproc.INTER_LINEAR);

		var leftGray = new Mat();
		var rightGray = new Mat();
		Imgproc.cvtColor(leftRect, leftGray, Imgproc.COLOR_BGR2GRAY);
		Imgproc.cvtColor(rightRect, rightGray, Imgproc.COLOR_BGR2GRAY);

		// P1 and P2 are the smoothness penalties recommended in the OpenCV docs
		var sgbm = StereoSGBM.create(0, NUM_DISPARITIES, BLOCK_SIZE,
			8 * BLOCK_SIZE * BLOCK_SIZE, 32 * BLOCK_SIZE * BLOCK_SIZE,
			1, 63, 10, 100, 2, StereoSGBM.MODE_SGBM_3WAY);
		var disparityFixed = new Mat();
		sgbm.compute(leftGray, rightGray, disparityFixed);
		// SGBM returns fixed-point values with 4 fractional bits
		var disparity = new Mat();
		disparityFixed.convertTo(disparity, CvType.CV_32F, 1.0 / 16);

		var points = new Mat();
		Calib3d.reprojectImageTo3D(disparity, points, q, true);

		int count = (int) disparity.total();
		var disparities = new float[count];
		disparity.get(0, 0, disparities);
		var xyzRect = new float[count * 3];
		points.get(0, 0, xyzRect);
		var bgr = new byte[count * 3];
		leftRect.get(0, 0, bgr);
		// the GC does not see native memory, so full-size images would pile up until finalization
		for (var mat : List.of(leftRect, rightRect, leftGray, rightGray, disparityFixed, disparity, points)) {
			mat.release();
		}

		var xyz = new float[count * 3];
		var rgb = new int[count];
		var p = new double[3];
		int n = 0;
		for (int i = 0; i < count; i++) {
			// unmatched pixels get minDisparity - 1
			if (disparities[i] < MIN_DISPARITY) {
				continue;
			}
			double x = xyzRect[i * 3], y = xyzRect[i * 3 + 1], z = xyzRect[i * 3 + 2];
			// back from the rectified camera to the real left camera: R1^T * p
			double cx = r1[0] * x + r1[3] * y + r1[6] * z;
			double cy = r1[1] * x + r1[4] * y + r1[7] * z;
			double cz = r1[2] * x + r1[5] * y + r1[8] * z;
			// OpenCV camera axes (Y down, Z forward) to the rig axes (Y up, -Z forward)
			p[0] = cx;
			p[1] = -cy;
			p[2] = -cz;
			pose.toWorld(p);
			xyz[n * 3] = (float) p[0];
			xyz[n * 3 + 1] = (float) p[1];
			xyz[n * 3 + 2] = (float) p[2];
			rgb[n] = (bgr[i * 3 + 2] & 0xFF) << 16 | (bgr[i * 3 + 1] & 0xFF) << 8 | (bgr[i * 3] & 0xFF);
			n++;
		}
		return new PointCloud(pose.position(), Arrays.copyOf(xyz, n * 3), Arrays.copyOf(rgb, n));
	}
}
