import java.io.File;
import java.io.OutputStream;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.stream.Stream;

public class CommandBoxCLIMainDetectionTest {
	private static final boolean WINDOWS = System.getProperty("os.name").toLowerCase().contains("win");
	private static final String EXECUTABLE = WINDOWS ? "boxlang.bat" : "boxlang";

	public static void main(String[] args) throws Exception {
		if (args.length > 0) {
			checkDetection(args);
			return;
		}

		Path root = Files.createTempDirectory("commandbox-detection-test-");
		try {
			testBvmPrecedence(root.resolve("bvm"));
			testInstallHomeAfterMissingBvm(root.resolve("install"));
			if (WINDOWS) {
				testWindowsHomeAfterMissingInstall(root.resolve("windows-home"));
			}
			testJvmHomeAfterMissingEnvironment(root.resolve("jvm-home"));
			testJvmInstallHomeAfterMissingJvmHome(root.resolve("jvm-install"));
			testAdjacentHomeAfterMissingJvmInstall(root.resolve("adjacent"));
			Path systemInstall = WINDOWS ? Path.of("C:\\boxlang") : Path.of("/usr/local/boxlang");
			Path systemExecutable = systemInstall.resolve("bin").resolve(EXECUTABLE);
			if (Files.isRegularFile(systemExecutable)) {
				testSystemDefaultAfterMissingOverrides(root.resolve("system-default"), systemExecutable);
			} else if (!WINDOWS) {
				testDefaultHomeAfterMissingOverrides(root.resolve("default"));
			}
			if (hasSystemDefault()) {
				System.out.println("SKIP: PATH and missing-installation checks; a system default exists");
			} else {
				testPathAfterMissingOverrides(root.resolve("path"));
				testMissingInstallation(root.resolve("missing"));
			}
		} finally {
			try (Stream<Path> paths = Files.walk(root)) {
				paths.sorted(Comparator.reverseOrder()).forEach(path -> {
					try {
						Files.delete(path);
					} catch (Exception exception) {
						throw new RuntimeException("Unable to clean test fixture " + path, exception);
					}
				});
			}
		}
	}

	private static void testBvmPrecedence(Path root) throws Exception {
		Path bvm = root.resolve("bvm");
		Path bvmExecutable = executable(bvm.resolve("current"));
		Path install = root.resolve("install");
		executable(install);
		run(root, "BVM_HOME", bvmExecutable, Map.of(
				"BVM_HOME", bvm.toString(), "BOXLANG_INSTALL_HOME", install.toString()), Map.of(), false);
	}

	private static void testInstallHomeAfterMissingBvm(Path root) throws Exception {
		Path install = root.resolve("install");
		Path expected = executable(install);
		run(root, "BOXLANG_INSTALL_HOME", expected, Map.of(
				"BVM_HOME", root.resolve("missing-bvm").toString(),
				"BOXLANG_INSTALL_HOME", install.toString()), Map.of(), false);
	}

	private static void testWindowsHomeAfterMissingInstall(Path root) throws Exception {
		Path install = root.resolve("windows-install");
		Path expected = executable(install);
		Files.createDirectories(install.resolve("home"));
		run(root, "BOXLANG_HOME", expected, Map.of(
				"BVM_HOME", root.resolve("missing-bvm").toString(),
				"BOXLANG_INSTALL_HOME", root.resolve("missing-install").toString(),
				"BOXLANG_HOME", install.resolve("home").toString()), Map.of(), false);
	}

	private static void testJvmHomeAfterMissingEnvironment(Path root) throws Exception {
		Path install = root.resolve("jvm-home");
		Path expected = executable(install);
		Path configuredHome = WINDOWS ? install.resolve("home") : install;
		Files.createDirectories(configuredHome);
		run(root, "boxlang.home JVM property", expected, missingEnvironment(root),
				Map.of("boxlang.home", configuredHome.toString()), false);
	}

	private static void testJvmInstallHomeAfterMissingJvmHome(Path root) throws Exception {
		Path install = root.resolve("jvm-install");
		Path expected = executable(install);
		run(root, "boxlang.install.home JVM property", expected, missingEnvironment(root), Map.of(
				"boxlang.home", root.resolve("missing-jvm-home").toString(),
				"boxlang.install.home", install.toString()), false);
	}

	private static void testAdjacentHomeAfterMissingJvmInstall(Path root) throws Exception {
		Path install = root.resolve("adjacent-install");
		Path expected = executable(install);
		writeAdjacentHome(root, install);
		run(root, "boxlang.install.home adjacent property", expected, missingEnvironment(root), Map.of(
				"boxlang.home", root.resolve("missing-jvm-home").toString(),
				"boxlang.install.home", root.resolve("missing-jvm-install").toString()), false);
	}

	private static void testDefaultHomeAfterMissingOverrides(Path root) throws Exception {
		Path expected = executable(root.resolve("user-home").resolve(".local").resolve("boxlang"));
		writeAdjacentHome(root, root.resolve("missing-adjacent"));
		run(root, "default install home", expected, missingEnvironment(root), Map.of(
				"boxlang.home", root.resolve("missing-jvm-home").toString(),
				"boxlang.install.home", root.resolve("missing-jvm-install").toString()), false);
	}

	private static void testSystemDefaultAfterMissingOverrides(Path root, Path expected) throws Exception {
		writeAdjacentHome(root, root.resolve("missing-adjacent"));
		run(root, "default install home", expected, missingEnvironment(root), Map.of(
				"boxlang.home", root.resolve("missing-jvm-home").toString(),
				"boxlang.install.home", root.resolve("missing-jvm-install").toString()), false);
	}

	private static void testPathAfterMissingOverrides(Path root) throws Exception {
		Path bin = root.resolve("path-bin");
		Files.createDirectories(bin);
		Path expected = Files.createFile(bin.resolve(EXECUTABLE));
		if (!WINDOWS && !expected.toFile().setExecutable(true)) {
			throw new IllegalStateException("Unable to make PATH fixture executable: " + expected);
		}
		writeAdjacentHome(root, root.resolve("missing-adjacent"));
		run(root, "PATH", expected, missingEnvironment(root), Map.of(
				"boxlang.home", root.resolve("missing-jvm-home").toString(),
				"boxlang.install.home", root.resolve("missing-jvm-install").toString()), true);
	}

	private static void testMissingInstallation(Path root) throws Exception {
		writeAdjacentHome(root, root.resolve("missing-adjacent"));
		run(root, "NONE", null, missingEnvironment(root), Map.of(
				"boxlang.home", root.resolve("missing-jvm-home").toString(),
				"boxlang.install.home", root.resolve("missing-jvm-install").toString()), true);
	}

	private static Map<String, String> missingEnvironment(Path root) {
		return Map.of("BVM_HOME", root.resolve("missing-bvm").toString(),
				"BOXLANG_INSTALL_HOME", root.resolve("missing-install").toString(),
				"BOXLANG_HOME", root.resolve("missing-home").toString());
	}

	private static Path executable(Path installHome) throws Exception {
		Path bin = Files.createDirectories(installHome.resolve("bin"));
		return Files.createFile(bin.resolve(EXECUTABLE));
	}

	private static void writeAdjacentHome(Path root, Path installHome) throws Exception {
		Files.createDirectories(root);
		Properties properties = new Properties();
		properties.setProperty("boxlang.install.home", installHome.toString());
		try (OutputStream output = Files.newOutputStream(root.resolve("commandbox.properties"))) {
			properties.store(output, null);
		}
	}

	private static boolean hasSystemDefault() {
		if (WINDOWS) {
			return Files.isRegularFile(Path.of("C:\\boxlang\\bin\\boxlang.bat"));
		}
		return Files.isRegularFile(Path.of("/usr/local/boxlang/bin/boxlang"))
				|| Files.isRegularFile(Path.of("/usr/local/bin/boxlang"))
				|| Files.isRegularFile(Path.of("/usr/bin/boxlang"));
	}

	private static void run(Path root, String expectedSource, Path expectedExecutable,
			Map<String, String> environment, Map<String, String> properties, boolean isolatedPath) throws Exception {
		Files.createDirectories(root.resolve("user-home"));
		List<String> command = new ArrayList<>();
		command.add(Path.of(System.getProperty("java.home"), "bin", WINDOWS ? "java.exe" : "java").toString());
		command.add("-Duser.home=" + root.resolve("user-home"));
		properties.forEach((key, value) -> command.add("-D" + key + "=" + value));
		command.add("-cp");
		command.add(System.getProperty("java.class.path"));
		command.add(CommandBoxCLIMainDetectionTest.class.getName());
		command.add("child");
		command.add(root.toString());
		command.add(expectedSource);
		command.add(expectedExecutable == null ? "" : expectedExecutable.toString());

		ProcessBuilder builder = new ProcessBuilder(command).directory(root.toFile()).redirectErrorStream(true);
		Map<String, String> childEnvironment = builder.environment();
		childEnvironment.keySet().removeIf(key -> key.equalsIgnoreCase("BVM_HOME")
				|| key.equalsIgnoreCase("BOXLANG_INSTALL_HOME") || key.equalsIgnoreCase("BOXLANG_HOME"));
		childEnvironment.putAll(environment);
		if (isolatedPath) {
			String systemPath = WINDOWS ? System.getenv("SystemRoot") + "\\System32" : "/usr/bin:/bin";
			childEnvironment.put("PATH", root.resolve("path-bin") + File.pathSeparator + systemPath);
		}
		Process process = builder.start();
		String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
		if (process.waitFor() != 0) {
			throw new AssertionError(expectedSource + " scenario failed:\n" + output);
		}
		System.out.println("PASS: " + root.getFileName());
	}

	private static void checkDetection(String[] args) throws Exception {
		Class<?> launcher = Class.forName("cliloader.CommandBoxCLIMain");
		Method detect = launcher.getDeclaredMethod("detectBoxLang", File.class);
		detect.setAccessible(true);
		Object installation = detect.invoke(null, new File(args[1]));
		if ("NONE".equals(args[2])) {
			if (installation != null) {
				throw new AssertionError("Unexpected installation: " + installation);
			}
			return;
		}
		if (installation == null) {
			throw new AssertionError("No installation found; expected " + args[2]);
		}
		Method getSource = installation.getClass().getDeclaredMethod("getSource");
		Method getExecutable = installation.getClass().getDeclaredMethod("getExecutable");
		getSource.setAccessible(true);
		getExecutable.setAccessible(true);
		String actualSource = (String) getSource.invoke(installation);
		File actualExecutable = (File) getExecutable.invoke(installation);
		if (!args[2].equals(actualSource)
				|| !new File(args[3]).getCanonicalFile().equals(actualExecutable.getCanonicalFile())) {
			throw new AssertionError("Expected " + args[2] + " at " + args[3]
					+ "; found " + actualSource + " at " + actualExecutable);
		}
	}
}
