package online.selfieproxy.portal.domain;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.multipart.MultipartFile;

/**
 * The background images of the login pages, under data/selfieproxy/login-pages/ as
 * "&lt;login page id&gt;-light.&lt;ext&gt;" and "-dark". The caller keeps the returned filename in LoginPage.
 */
@Component
public class LoginPageImageStore {

	private static final Map<String, String> EXTENSION_BY_CONTENT_TYPE = Map.of(
			"image/png", "png",
			"image/jpeg", "jpg",
			"image/gif", "gif",
			"image/webp", "webp");
	private static final Pattern FILENAME = Pattern.compile("[A-Za-z0-9]+-(light|dark)\\.(png|jpg|gif|webp)");

	private final Path imagesDir;

	public LoginPageImageStore(@Value("${selfieproxy.login-page-images-path}") String path) {
		this.imagesDir = Path.of(path);
	}

	public static boolean isSupported(MultipartFile file) {
		return file.getContentType() != null && EXTENSION_BY_CONTENT_TYPE.containsKey(file.getContentType());
	}

	/** Replaces the image of mode ("light"/"dark"), whose filename was previousFilename or null. */
	public String save(String id, String mode, MultipartFile file, String previousFilename) {
		String extension = file.getContentType() == null ? null : EXTENSION_BY_CONTENT_TYPE.get(file.getContentType());
		if (extension == null) {
			throw new IllegalArgumentException("Unsupported image type: " + file.getContentType());
		}
		try (InputStream content = file.getInputStream()) {
			return write(id + "-" + mode + "." + extension, content, previousFilename);
		} catch (IOException e) {
			throw new IllegalStateException("Failed to save the " + mode + " background image", e);
		}
	}

	/**
	 * Takes an image over from an unpacked configuration export. filename is what the export says, so it may
	 * be anything: null is returned, meaning no image, unless it is a name this class makes and the file is there.
	 */
	public String importFrom(Path directory, String filename, String id, String mode, String previousFilename) throws IOException {
		Matcher matcher = filename == null ? null : FILENAME.matcher(filename);
		if (matcher == null || !matcher.matches() || !Files.isRegularFile(directory.resolve(filename))) {
			remove(previousFilename);
			return null;
		}
		try (InputStream content = Files.newInputStream(directory.resolve(filename))) {
			return write(id + "-" + mode + "." + matcher.group(2), content, previousFilename);
		}
	}

	private String write(String filename, InputStream content, String previousFilename) throws IOException {
		Files.createDirectories(imagesDir);
		Files.copy(content, imagesDir.resolve(filename), StandardCopyOption.REPLACE_EXISTING);
		if (!filename.equals(previousFilename)) {
			remove(previousFilename);
		}
		return filename;
	}

	/** Null if there is no such image. */
	public Path find(String filename) {
		if (filename == null || !FILENAME.matcher(filename).matches()) {
			return null;
		}
		Path file = imagesDir.resolve(filename);
		return Files.isRegularFile(file) ? file : null;
	}

	/** filename may be null. */
	public void remove(String filename) {
		Path file = find(filename);
		if (file == null) {
			return;
		}
		try {
			Files.deleteIfExists(file);
		} catch (IOException e) {
			throw new IllegalStateException("Failed to remove background image " + filename, e);
		}
	}
}
