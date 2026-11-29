package dev.dominator.points_visualiser;

import dev.dominator.points_visualiser.stereo.StereoCalibration;
import org.opencv.calib3d.Calib3d;
import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.MatOfDouble;
import org.opencv.core.MatOfPoint2f;
import org.opencv.core.MatOfPoint3f;
import org.opencv.core.Point;
import org.opencv.core.Point3;
import org.opencv.core.Rect;
import org.opencv.core.Scalar;
import org.opencv.core.Size;
import org.opencv.imgproc.Imgproc;

/// An ideal rig: two identical pinhole cameras without distortion, the right one
/// BASELINE meters to the right of the left one.
public final class SyntheticRig {

	public static final int WIDTH = 640, HEIGHT = 480;
	public static final double FOCAL = 500, BASELINE = 0.06;

	private SyntheticRig() {
	}

	public static double[] cameraMatrix() {
		return new double[]{FOCAL, 0, WIDTH / 2.0, 0, FOCAL, HEIGHT / 2.0, 0, 0, 1};
	}

	public static StereoCalibration calibration() {
		return new StereoCalibration(WIDTH, HEIGHT,
			cameraMatrix(), new double[5], cameraMatrix(), new double[5],
			new double[]{1, 0, 0, 0, 1, 0, 0, 0, 1}, new double[]{-BASELINE, 0, 0}, 0);
	}

	/// A textured wall parallel to the image plane, seen with the given disparity.
	/// Returns {left, right}.
	public static Mat[] wall(int disparity) {
		var left = new Mat(HEIGHT, WIDTH, CvType.CV_8UC3);
		Core.randu(left, 0, 256);
		Imgproc.GaussianBlur(left, left, new Size(3, 3), 0);
		var right = new Mat(HEIGHT, WIDTH, CvType.CV_8UC3);
		Core.randu(right, 0, 256);
		// a wall point at left column x is at right column x - disparity
		left.submat(new Rect(disparity, 0, WIDTH - disparity, HEIGHT))
			.copyTo(right.submat(new Rect(0, 0, WIDTH - disparity, HEIGHT)));
		return new Mat[]{left, right};
	}

	/// Photos of a chessboard with the given inner corners, placed by rvec and tvec
	/// in the left camera frame. Returns {left, right}.
	public static Mat[] chessboard(int columns, int rows, double square, double[] rvec, double[] tvec) {
		int px = 40;
		var board = new Mat((rows + 3) * px, (columns + 3) * px, CvType.CV_8UC3, new Scalar(255, 255, 255));
		for (int r = 0; r <= rows; r++) {
			for (int c = 0; c <= columns; c++) {
				if ((r + c) % 2 == 0) {
					Imgproc.rectangle(board, new Point((c + 1) * px, (r + 1) * px),
						new Point((c + 2) * px - 1, (r + 2) * px - 1), new Scalar(0, 0, 0), -1);
				}
			}
		}
		// the board image corners in meters, with the image origin one square before the board
		double w = (columns + 3) * square, h = (rows + 3) * square;
		var outline = new MatOfPoint3f(new Point3(0, 0, 0), new Point3(w, 0, 0), new Point3(w, h, 0), new Point3(0, h, 0));
		var source = new MatOfPoint2f(new Point(0, 0), new Point(board.cols(), 0),
			new Point(board.cols(), board.rows()), new Point(0, board.rows()));

		var rightT = new double[]{tvec[0] - BASELINE, tvec[1], tvec[2]};
		return new Mat[]{photo(board, outline, source, rvec, tvec), photo(board, outline, source, rvec, rightT)};
	}

	private static Mat photo(Mat board, MatOfPoint3f outline, MatOfPoint2f source, double[] rvec, double[] tvec) {
		var projected = new MatOfPoint2f();
		var k = new Mat(3, 3, CvType.CV_64F);
		k.put(0, 0, cameraMatrix());
		Calib3d.projectPoints(outline, new MatOfDouble(rvec), new MatOfDouble(tvec), k, new MatOfDouble(), projected);
		var homography = Imgproc.getPerspectiveTransform(source, projected);
		var photo = new Mat();
		Imgproc.warpPerspective(board, photo, homography, new Size(WIDTH, HEIGHT),
			Imgproc.INTER_LINEAR, Core.BORDER_CONSTANT, new Scalar(128, 128, 128));
		return photo;
	}
}
