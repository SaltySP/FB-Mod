package net.filebot;

import static java.nio.charset.StandardCharsets.*;

import java.io.File;
import java.io.IOException;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Base64;
import java.util.Map;

/**
 * Create symlinks with administrator rights via a single UAC prompt
 */
public class WindowsElevatedSymlink {

	public static boolean isRequired() throws IOException {
		if (!System.getProperty("os.name").startsWith("Windows"))
			return false;

		// try to create a test link, so we don't depend on localized error messages
		Path folder = Files.createTempDirectory("symlink-test");
		Path link = folder.resolve("link");
		try {
			Files.createSymbolicLink(link, folder.resolve("target"));
			return false;
		} catch (FileSystemException e) {
			return true;
		} finally {
			Files.deleteIfExists(link);
			Files.deleteIfExists(folder);
		}
	}

	public static void create(Map<File, File> links) throws IOException, InterruptedException {
		StringBuilder script = new StringBuilder();
		script.append("Add-Type -Namespace Win32 -Name Native -MemberDefinition '[DllImport(\"kernel32.dll\", CharSet=CharSet.Unicode)] public static extern byte CreateSymbolicLinkW(string link, string target, int flags);'\r\n");

		for (Map.Entry<File, File> it : links.entrySet()) {
			File link = it.getKey().getAbsoluteFile();
			File target = it.getValue().getAbsoluteFile();

			if (Files.exists(link.toPath(), LinkOption.NOFOLLOW_LINKS))
				throw new IOException("File already exists: " + link);

			Files.createDirectories(link.getParentFile().toPath());
			script.append("[void][Win32.Native]::CreateSymbolicLinkW(" + literal(link.getPath()) + ", " + literal(linkTarget(link, target)) + ", " + (target.isDirectory() ? 1 : 0) + ")\r\n");
		}

		Path file = Files.createTempFile("filebot-symlink", ".ps1");
		try {
			Files.write(file, script.toString().getBytes(UTF_8));

			String arguments = "-NoProfile -ExecutionPolicy Bypass -WindowStyle Hidden -File \"" + file + "\"";
			String command = "Start-Process powershell.exe -Verb RunAs -Wait -ArgumentList " + literal(arguments);
			new ProcessBuilder("powershell.exe", "-NoProfile", "-EncodedCommand", Base64.getEncoder().encodeToString(command.getBytes(UTF_16LE))).inheritIO().start().waitFor();
		} finally {
			Files.deleteIfExists(file);
		}

		for (File link : links.keySet()) {
			if (!Files.isSymbolicLink(link.toPath()))
				throw new IOException("Symlink was not created (UAC declined or drive not visible to administrator): " + link);
		}
	}

	// relative path on the same drive if it leads to the same file, absolute path otherwise
	private static String linkTarget(File link, File target) {
		try {
			Path parent = link.toPath().getParent();
			Path relative = parent.toRealPath(LinkOption.NOFOLLOW_LINKS).relativize(target.toPath());
			if (Files.isSameFile(parent.toRealPath().resolve(relative), target.toPath())) {
				return relative.toString();
			}
		} catch (IOException | IllegalArgumentException e) {
			// different drive
		}
		return target.getPath();
	}

	// base64 encode strings, so that no file name can ever be interpreted as PowerShell code
	private static String literal(String s) {
		return "([Text.Encoding]::UTF8.GetString([Convert]::FromBase64String('" + Base64.getEncoder().encodeToString(s.getBytes(UTF_8)) + "')))";
	}

}
