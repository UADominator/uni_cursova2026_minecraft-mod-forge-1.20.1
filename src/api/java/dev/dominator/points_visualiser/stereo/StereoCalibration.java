package dev.dominator.points_visualiser.stereo;

import org.opencv.calib3d.Calib3d;
import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.MatOfPoint2f;
import org.opencv.core.MatOfPoint3f;
import org.opencv.core.Point3;
import org.opencv.core.Size;
import org.opencv.core.TermCriteria;
import org.opencv.imgproc.Imgproc;

import java.util.ArrayList;
import java.util.List;

/// Intrinsics of both cameras and the pose of the right camera relative to the left one,
/// as OpenCV returns them. Matrices are row-major. Translation is in meters.
public record StereoCalibration(
	int width, int height,
	double[] leftMatrix, double[] leftDistortion,
	double[] rightMatrix, double[] rightDistortion,
	double[] rotation, double[] translation,
	double rmsError
) {

	private static final int MAX_CORNERS = 100;
	private static final int CORNER_FLAGS = Calib3d.CALIB_CB_ADAPTIVE_THRESH | Calib3d.CALIB_CB_NORMALIZE_IMAGE;
	private static final TermCriteria SUB_PIX = new TermCriteria(TermCriteria.EPS + TermCriteria.COUNT, 30, 0.001);

	/// Calibrates from pairs of chessboard photos. Pairs where the board is not found
	/// on both photos are skipped.
	///
	/// @param columns inner corners per row
	/// @param rows inner corners per column
	/// @param squareSize side of one square, meters
	public static StereoCalibration calibrate(List<Mat> left, List<Mat> right, int columns, int rows, double squareSize) {
		if (left.size() != right.size()) {
			throw new IllegalArgumentException("Got " + left.size() + " left and " + right.size() + " right photos");
		}
		// findChessboardCorners needs more than 2 corners per side
		if (columns < 3 || rows < 3 || columns > MAX_CORNERS || rows > MAX_CORNERS) {
			throw new IllegalArgumentException("The board must have 3 to " + MAX_CORNERS
				+ " inner corners per side, got " + columns + "x" + rows);
		}
		// a symmetric board can be found rotated by 180 degrees in one photo and not in the other
		if (columns % 2 == rows % 2) {
			throw new IllegalArgumentException("One board side must have an odd and the other an even number"
				+ " of inner corners, got " + columns + "x" + rows);
		}
		if (!(squareSize > 0) || !Double.isFinite(squareSize)) {
			throw new IllegalArgumentException("The square size must be a positive number, got " + squareSize);
		}
		var boardSize = new Size(columns, rows);
		var board = new MatOfPoint3f();
		var corners3d = new ArrayList<Point3>();
		for (int r = 0; r < rows; r++) {
			for (int c = 0; c < columns; c++) {
				corners3d.add(new Point3(c * squareSize, r * squareSize, 0));
			}
		}
		board.fromList(corners3d);

		List<Mat> objectPoints = new ArrayList<>();
		List<Mat> leftPoints = new ArrayList<>();
		List<Mat> rightPoints = new ArrayList<>();
		Size imageSize = null;
		for (int i = 0; i < left.size(); i++) {
			var size = left.get(i).size();
			if (imageSize == null) {
				imageSize = size;
			}
			if (!size.equals(imageSize) || !right.get(i).size().equals(imageSize)) {
				throw new IllegalArgumentException("Photo pair " + i + " has a different size than " + imageSize);
			}
			var l = findCorners(left.get(i), boardSize);
			var r = findCorners(right.get(i), boardSize);
			if (l != null && r != null) {
				objectPoints.add(board);
				leftPoints.add(l);
				rightPoints.add(r);
			}
		}
		if (objectPoints.size() < 3) {
			throw new IllegalArgumentException("The board is found on both photos in only "
				+ objectPoints.size() + " pairs, need at least 3");
		}

		var k1 = new Mat();
		var d1 = new Mat();
		var k2 = new Mat();
		var d2 = new Mat();
		Calib3d.calibrateCamera(objectPoints, leftPoints, imageSize, k1, d1, new ArrayList<>(), new ArrayList<>());
		Calib3d.calibrateCamera(objectPoints, rightPoints, imageSize, k2, d2, new ArrayList<>(), new ArrayList<>());

		var rotation = new Mat();
		var translation = new Mat();
		double rms = Calib3d.stereoCalibrate(objectPoints, leftPoints, rightPoints, k1, d1, k2, d2, imageSize,
			rotation, translation, new Mat(), new Mat(), Calib3d.CALIB_FIX_INTRINSIC);

		return new StereoCalibration((int) imageSize.width, (int) imageSize.height,
			toArray(k1), toArray(d1), toArray(k2), toArray(d2), toArray(rotation), toArray(translation), rms);
	}

	private static MatOfPoint2f findCorners(Mat image, Size boardSize) {
		var gray = new Mat();
		Imgproc.cvtColor(image, gray, Imgproc.COLOR_BGR2GRAY);
		var corners = new MatOfPoint2f();
		if (!Calib3d.findChessboardCorners(gray, boardSize, corners, CORNER_FLAGS)) {
			return null;
		}
		Imgproc.cornerSubPix(gray, corners, new Size(11, 11), new Size(-1, -1), SUB_PIX);
		return corners;
	}

	static double[] toArray(Mat mat) {
		var doubles = new Mat();
		mat.convertTo(doubles, CvType.CV_64F);
		var array = new double[(int) doubles.total()];
		doubles.get(0, 0, array);
		return array;
	}

	static Mat toMat(double[] array, int rows) {
		var mat = new Mat(rows, array.length / rows, CvType.CV_64F);
		mat.put(0, 0, array);
		return mat;
	}

	Size size() {
		return new Size(width, height);
	}

	/// Baseline length, meters.
	public double baseline() {
		return Core.norm(toMat(translation, 3));
	}
}
