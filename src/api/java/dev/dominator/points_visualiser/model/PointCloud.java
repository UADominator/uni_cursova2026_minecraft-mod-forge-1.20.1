package dev.dominator.points_visualiser.model;

import java.nio.ByteBuffer;

/// Points in world coordinates (meters) and the camera position they were seen from.
///
/// @param xyz x, y, z of every point, in a row
/// @param rgb 0xRRGGBB color of every point
public record PointCloud(Pose.Vec3 pov, float[] xyz, int[] rgb) {

	public int size() {
		return rgb.length;
	}

	/// Binary WebSocket message, big-endian:
	/// `float povX, povY, povZ; int count; count * (float x, y, z; int rgb)`.
	public ByteBuffer encode() {
		var buffer = ByteBuffer.allocate(4 * 4 + size() * 4 * 4);
		buffer.putFloat((float) pov.x()).putFloat((float) pov.y()).putFloat((float) pov.z());
		buffer.putInt(size());
		for (int i = 0; i < size(); i++) {
			buffer.putFloat(xyz[i * 3]).putFloat(xyz[i * 3 + 1]).putFloat(xyz[i * 3 + 2]).putInt(rgb[i]);
		}
		return buffer.flip();
	}

	public static PointCloud decode(ByteBuffer buffer) {
		var pov = new Pose.Vec3(buffer.getFloat(), buffer.getFloat(), buffer.getFloat());
		int count = buffer.getInt();
		var xyz = new float[count * 3];
		var rgb = new int[count];
		for (int i = 0; i < count; i++) {
			xyz[i * 3] = buffer.getFloat();
			xyz[i * 3 + 1] = buffer.getFloat();
			xyz[i * 3 + 2] = buffer.getFloat();
			rgb[i] = buffer.getInt();
		}
		return new PointCloud(pov, xyz, rgb);
	}
}
