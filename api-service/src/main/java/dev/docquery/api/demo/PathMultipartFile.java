package dev.docquery.api.demo;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

import org.springframework.web.multipart.MultipartFile;

/** A file on disk presented as an upload, so maintenance uploads go through the normal upload path. */
final class PathMultipartFile implements MultipartFile {

	private final Path path;

	private final String contentType;

	PathMultipartFile(Path path, String contentType) {
		this.path = path;
		this.contentType = contentType;
	}

	@Override
	public String getName() {
		return "file";
	}

	@Override
	public String getOriginalFilename() {
		return this.path.getFileName().toString();
	}

	@Override
	public String getContentType() {
		return this.contentType;
	}

	@Override
	public boolean isEmpty() {
		return getSize() == 0;
	}

	@Override
	public long getSize() {
		try {
			return Files.size(this.path);
		}
		catch (IOException ex) {
			return 0;
		}
	}

	@Override
	public byte[] getBytes() throws IOException {
		return Files.readAllBytes(this.path);
	}

	@Override
	public InputStream getInputStream() throws IOException {
		return Files.newInputStream(this.path);
	}

	@Override
	public void transferTo(java.io.File dest) throws IOException {
		Files.copy(this.path, dest.toPath(), StandardCopyOption.REPLACE_EXISTING);
	}

}
