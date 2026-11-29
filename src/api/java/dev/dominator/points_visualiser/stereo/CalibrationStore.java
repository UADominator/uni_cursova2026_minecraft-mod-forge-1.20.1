package dev.dominator.points_visualiser.stereo;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.Optional;

@Component
public class CalibrationStore {

	private final JsonMapper jsonMapper;
	private final File file;
	private volatile StereoReconstructor reconstructor;

	public CalibrationStore(JsonMapper jsonMapper, @Value("${stereo.calibration-file}") File file) {
		this.jsonMapper = jsonMapper;
		this.file = file;
		if (file.isFile()) {
			reconstructor = new StereoReconstructor(jsonMapper.readValue(file, StereoCalibration.class));
		}
	}

	public Optional<StereoReconstructor> reconstructor() {
		return Optional.ofNullable(reconstructor);
	}

	public synchronized void save(StereoCalibration calibration) {
		var parent = file.getAbsoluteFile().getParentFile();
		if (parent != null) {
			parent.mkdirs();
		}
		// a crash while writing must not leave a broken file, the constructor cannot start with one
		var temp = new File(file.getAbsoluteFile().getParentFile(), file.getName() + ".tmp");
		jsonMapper.writeValue(temp, calibration);
		try {
			Files.move(temp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
		reconstructor = new StereoReconstructor(calibration);
	}
}
