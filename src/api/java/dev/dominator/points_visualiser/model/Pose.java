package dev.dominator.points_visualiser.model;

/// Pose of the stereo rig in the world: meters, Y-up, right-handed (the Minecraft axes).
/// The rig origin is the optical center of the left camera. With the identity rotation
/// the rig looks along -Z, X points to the right and Y points up.
public record Pose(Vec3 position, Quat rotation) {

	public Pose {
		if (position == null || rotation == null) {
			throw new IllegalArgumentException("A pose needs a position and a rotation");
		}
		double n = rotation.x * rotation.x + rotation.y * rotation.y + rotation.z * rotation.z + rotation.w * rotation.w;
		if (!(n > 0) || !Double.isFinite(n)) {
			throw new IllegalArgumentException("The rotation must be a non-zero finite quaternion, got " + rotation);
		}
	}

	public record Vec3(double x, double y, double z) {
	}

	/// Unit quaternion. Non-unit values are normalized on use.
	public record Quat(double x, double y, double z, double w) {
	}

	public void toWorld(double[] p) {
		double n = Math.sqrt(rotation.x * rotation.x + rotation.y * rotation.y
			+ rotation.z * rotation.z + rotation.w * rotation.w);
		double qx = rotation.x / n, qy = rotation.y / n, qz = rotation.z / n, qw = rotation.w / n;

		// v' = v + 2w(q x v) + 2 q x (q x v)
		double tx = 2 * (qy * p[2] - qz * p[1]);
		double ty = 2 * (qz * p[0] - qx * p[2]);
		double tz = 2 * (qx * p[1] - qy * p[0]);
		double x = p[0] + qw * tx + (qy * tz - qz * ty);
		double y = p[1] + qw * ty + (qz * tx - qx * tz);
		double z = p[2] + qw * tz + (qx * ty - qy * tx);

		p[0] = x + position.x;
		p[1] = y + position.y;
		p[2] = z + position.z;
	}
}
