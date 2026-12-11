package cliloader;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Bootstraps BoxLang and launches the installed runtime with the CommandBox CLI
 * module.
 */
public class CommandBoxCLIMain {

	private static final int MINIMUM_JAVA_VERSION = 21;
	private static final String INSTALLER_ARCHIVE = "boxlang-installer.zip";
	private static final String BOXLANG_VERSION = "boxlang-version";
	private static final String BOXLANG_JAR = "boxlang.jar";
	private static final String MINISERVER_JAR = "boxlang-miniserver.jar";
	private static final String BOXLANG_VERSION_PROPERTIES = "version.properties";
	private static final String SYSTEM_MODULES_ARCHIVE = "commandbox-system-modules.zip";
	private static final String COMMANDBOX_HOME_PROPERTY = "CommandBox_home";
	private static final String BOXLANG_HOME_PROPERTY = "boxlang.home";
	private static final String BOXLANG_INSTALL_HOME_PROPERTY = "boxlang.install.home";
	private static final String BOXLANG_HOME_ENVIRONMENT = "BOXLANG_HOME";
	private static final String BOXLANG_INSTALL_HOME_ENVIRONMENT = "BOXLANG_INSTALL_HOME";
	private static final String BVM_HOME_ENVIRONMENT = "BVM_HOME";
	private static final String BOXLANG_PROCESS_PATH_ENVIRONMENT = "BOXLANG_PROCESS_PATH";
	private static final String LEGACY_BOX_PROCESS_PATH_ENVIRONMENT = "BOX_PROCESS_PATH";
	private static final String CLI_PROCESS_PATH_PROPERTY = "cfml.cli.processPath";
	private static final int SHUTDOWN_CHECK_MILLIS = 100;
	private static final int MAX_SHUTDOWN_CHECKS = 100;
	private static boolean debugEnabled;

	/**
	 * Records the binary this process was started by, so anything that needs to launch CommandBox
	 * again - a service, a spawned process - can use the exact same binary.  BOXLANG_PROCESS_PATH is
	 * what the shell wrappers export; a native launcher can't add to its own environment, so the
	 * path it was started from (`java.class.path` is the launcher itself) is published as the system
	 * property counterpart.  Started as `java -jar box.jar` neither is available and nothing is set.
	 */
	private static void captureProcessPath() {
		if (System.getProperty(CLI_PROCESS_PATH_PROPERTY, "").length() > 0) {
			return;
		}
		String classPath = System.getProperty("java.class.path", "");
		String lower = classPath.toLowerCase(Locale.ROOT);
		// Only a single class path entry can be the launcher itself - a real class path has several
		// entries and none of them is the binary we were started by
		boolean singleEntry = classPath.length() > 0
				&& classPath.indexOf(File.pathSeparatorChar) == -1;
		if (singleEntry && (lower.endsWith("box.exe") || lower.endsWith("/box") || lower.endsWith("\\box"))) {
			System.setProperty(CLI_PROCESS_PATH_PROPERTY, classPath);
			return;
		}
		String envPath = System.getenv(BOXLANG_PROCESS_PATH_ENVIRONMENT);
		if (envPath == null || envPath.length() == 0) {
			// Launchers installed before BL-2807 recorded the path in the legacy variable
			envPath = System.getenv(LEGACY_BOX_PROCESS_PATH_ENVIRONMENT);
		}
		if (envPath != null && envPath.length() > 0) {
			System.setProperty(CLI_PROCESS_PATH_PROPERTY, envPath);
		}
	}

	/**
	 * The binary this process was started by, for the bootstrap identity line.
	 *
	 * @return Recorded process path, or {@code unknown} when it was never recorded, which
	 *         happens when the launcher is started as {@code java -jar box.jar}.
	 */
	private static String getProcessPath() {
		String processPath = System.getProperty(CLI_PROCESS_PATH_PROPERTY, "");
		return processPath.length() > 0 ? processPath : "unknown";
	}

	/**
	 * Installs BoxLang when needed, then launches the installed runtime and
	 * forwards the arguments.
	 *
	 * @param arguments The command-line arguments supplied to the launcher.
	 * @throws Exception If the runtime cannot be loaded or invoked.
	 */
	public static void main(String[] arguments) throws Exception {
		registerShutdownHook();
		debugEnabled = containsDebugFlag(arguments);
		captureProcessPath();
		// First line out so it is obvious which bootstrap ran and what started it
		debug("Bootstrap: Java CLI launcher (CommandBoxCLIMain) | binary: " + getProcessPath() + " | args: "
				+ Arrays.toString(arguments));
		debug("CLI Java Version: "
				+ System.getProperty("java.vm.version", System.getProperty("java.version", "Unknown")));
		debug("CLI Java Home: " + System.getProperty("java.home", "Unknown"));
		debug("CLI Java Vendor: " + System.getProperty("java.vendor", "Unknown"));
		debug("Operating system: " + System.getProperty("os.name", "Unknown") + " (Windows: " + isWindows() + ")");
		arguments = removeDebugFlag(arguments);
		String workingDirectory = resolveWorkingDir(arguments);
		arguments = removeWorkingDir(arguments);
		debug("Working directory: " + workingDirectory);
		debug("Forwarded arguments: " + Arrays.toString(arguments));
		verifyJavaVersion();
		applyJavaProperties();
		debug("BVM_HOME: " + getEnvironmentIgnoreCase(BVM_HOME_ENVIRONMENT));
		debug("BOXLANG_INSTALL_HOME: " + getEnvironmentIgnoreCase(BOXLANG_INSTALL_HOME_ENVIRONMENT));
		debug("BOXLANG_HOME: " + getEnvironmentIgnoreCase(BOXLANG_HOME_ENVIRONMENT));
		debug("PATH: " + getEnvironmentIgnoreCase("PATH"));
		File launcherDirectory = new File(
				CommandBoxCLIMain.class.getProtectionDomain().getCodeSource().getLocation().toURI()).getParentFile();
		debug("Launcher directory: " + launcherDirectory.getAbsolutePath());
		applyAdjacentProperties(launcherDirectory);
		File commandBoxHome = resolveCommandBoxHome(arguments, launcherDirectory);
		debug("CommandBox home: " + commandBoxHome.getAbsolutePath());
		System.setProperty(COMMANDBOX_HOME_PROPERTY, commandBoxHome.getAbsolutePath());
		arguments = removeArgument(arguments, COMMANDBOX_HOME_PROPERTY);
		debug("Arguments after bootstrap options: " + Arrays.toString(arguments));
		Path systemBoxJson = commandBoxHome.toPath().resolve("cfml/box.json");
		if (Files.notExists(systemBoxJson)) {
			if (!commandBoxHome.mkdirs() && !commandBoxHome.isDirectory()) {
				throw new IOException("Unable to create CommandBox home: " + commandBoxHome);
			}
			extractSystemModules(commandBoxHome.toPath());
		}
		File boxLangHome = resolveBoxLangHome(launcherDirectory);
		debug("BoxLang runtime home: " + boxLangHome.getAbsolutePath());
		BoxLangInstallation boxLang = detectBoxLang(launcherDirectory);
		if (boxLang == null) {
			File boxLangInstallHome = resolveInstallerInstallHome(launcherDirectory);
			debug("BoxLang was not detected; installing to: " + boxLangInstallHome.getAbsolutePath());
			installBoxLang(boxLangInstallHome, boxLangHome);
			boxLang = new BoxLangInstallation(getExecutable(boxLangInstallHome), "installer default");
		} else if (shouldUpdateBoxLang(boxLangHome)) {
			debug("Installed BoxLang is older than the bundled version; updating.");
			File boxLangInstallHome = boxLang.getExecutable().toPath().toRealPath().getParent().getParent().toFile();
			installBoxLang(boxLangInstallHome, boxLangHome);
			boxLang = new BoxLangInstallation(getExecutable(boxLangInstallHome), "installer default");
		}
		extractBxCliModule(boxLangHome.toPath(), boxLang.getExecutable());
		createBoxLauncher(boxLang.getExecutable());
		launchBoxLang(boxLang.getExecutable(), boxLangHome, commandBoxHome, arguments, boxLang.getSource(),
				workingDirectory);
	}

	/**
	 * Interrupts the main thread when the JVM is shutting down so CommandBox can
	 * stop
	 * anything it started (such as a server) before the process exits.
	 *
	 * This matters when there is no interactive terminal to deliver a Ctrl-C to--
	 * for
	 * example a process started by a service manager, which sends a console control
	 * event that becomes a shutdown rather than a keystroke. Without this, the JVM
	 * simply exits and any child processes CommandBox started are left running.
	 *
	 * Mirrors the hook the BoxLang CLI module registers (ShutdownInterruptor), so
	 * both
	 * entry points into the CLI behave the same way.
	 *
	 * Note that {@code main} never returns here: BoxRunner runs in-process and
	 * calls
	 * System.exit(), so the hook must rely on main's liveness rather than a "main
	 * finished" flag.
	 */
	private static void registerShutdownHook() {
		final Thread mainThread = Thread.currentThread();
		Runtime.getRuntime().addShutdownHook(new Thread(new Runnable() {
			public void run() {
				debug("Process is shutting down; interrupting the main thread so CommandBox can clean up");
				try {
					debug("Interrupting the main thread, state=" + mainThread.getState());
					mainThread.interrupt();

					// If main is already parked in the JVM's shutdown sequence, it can never
					// finish while we run, so waiting on it just burns the whole grace period.
					if (mainThreadIsParked(mainThread)) {
						debug("Main thread already parked in the shutdown sequence; not waiting on it");
						return;
					}

					long startedAt = System.currentTimeMillis();
					int i = 0;
					// Give main a bounded grace period to finish its own cleanup (i.e. stop
					// the server) before the JVM halts.
					for (; mainThread.isAlive() && i < MAX_SHUTDOWN_CHECKS; i++) {
						// Main can park mid-wait: it finishes unwinding and then calls
						// System.exit(), which blocks because a signal handler already owns
						// the shutdown sequence.
						if (mainThreadIsParked(mainThread)) {
							debug("Main thread parked after " + (System.currentTimeMillis() - startedAt)
									+ "ms; not waiting on it");
							return;
						}
						try {
							Thread.sleep(SHUTDOWN_CHECK_MILLIS);
						} catch (InterruptedException e) {
							debug("Shutdown hook was interrupted; giving up on the main thread");
							break;
						}
					}

					debug(mainThread.isAlive()
							? "Main thread still running after " + (System.currentTimeMillis() - startedAt)
									+ "ms; giving up so the JVM can exit"
							: "Main thread exited after " + (System.currentTimeMillis() - startedAt)
									+ "ms; cleanup is done");
				} catch (Throwable e) {
					debug("Unexpected error while waiting on the main thread: " + e);
				}
			}
		}));
	}

	/**
	 * Is the main thread parked somewhere it can no longer make progress from?
	 *
	 * Either it is inside ApplicationShutdownHooks.runHooks() joining this very
	 * hook, or it is
	 * parked in java.lang.Shutdown.exit() because another thread (a SIGINT/SIGTERM
	 * handler)
	 * already owns the shutdown sequence and holds the Shutdown class monitor
	 * forever. In
	 * both cases waiting on main just burns the whole grace period.
	 */
	private static boolean mainThreadIsParked(Thread mainThread) {
		for (StackTraceElement frame : mainThread.getStackTrace()) {
			String className = frame.getClassName();

			if (className.contains("ApplicationShutdownHooks")) {
				debug("Main thread is joining the JVM shutdown hooks, state=" + mainThread.getState());
				return true;
			}
			if (className.equals("java.lang.Shutdown")) {
				debug("Main thread is parked in Shutdown." + frame.getMethodName() + ", state="
						+ mainThread.getState());
				return true;
			}
		}

		return false;
	}

	/**
	 * Stops before BoxLang setup when the current JVM cannot run BoxLang.
	 */
	private static void verifyJavaVersion() {
		int javaVersion = getJavaMajorVersion();
		if (javaVersion < MINIMUM_JAVA_VERSION) {
			System.err.println("CommandBox requires Java " + MINIMUM_JAVA_VERSION + " or newer.");
			System.err.println("Current Java version: " + System.getProperty("java.version", "Unknown"));
			System.err.println("Current Java home: " + System.getProperty("java.home", "Unknown"));
			System.err.println("Install Java " + MINIMUM_JAVA_VERSION + " or newer and try again.");
			System.exit(1);
		}
	}

	/**
	 * Parses Java 8 and modern Java version strings into a feature version.
	 *
	 * @return Java feature version, or zero when it cannot be parsed.
	 */
	private static int getJavaMajorVersion() {
		String version = System.getProperty("java.version", "");
		try {
			if (version.startsWith("1.")) {
				return Integer.parseInt(version.substring(2, 3));
			}
			int end = 0;
			while (end < version.length() && Character.isDigit(version.charAt(end))) {
				end++;
			}
			return end == 0 ? 0 : Integer.parseInt(version.substring(0, end));
		} catch (NumberFormatException exception) {
			return 0;
		}
	}

	/**
	 * Applies semicolon-delimited JVM properties supplied through the property environment
	 * variables, least specific first: BOXLANG_PROPS, then the process layer named after the
	 * launcher (<LAUNCHER>_PROPS), then the legacy CommandBox variable.
	 *
	 * Properties set later win, because setting the same key again replaces the value.
	 */
	private static void applyJavaProperties() {
		applyJavaProperties("BOXLANG_PROPS");
		applyJavaProperties(getLauncherEnvPrefix() + "_PROPS");
		applyJavaProperties("BOX_JAVA_PROPS");
	}

	/**
	 * Applies one semicolon-delimited property variable.
	 *
	 * @param variableName Name of the environment variable to read.
	 */
	private static void applyJavaProperties(String variableName) {
		String javaProperties = getEnvironmentIgnoreCase(variableName);
		debug(variableName + ": " + (javaProperties == null ? "<not set>" : javaProperties));
		if (javaProperties == null || javaProperties.trim().isEmpty()) {
			return;
		}
		for (String property : javaProperties.split(";")) {
			int separator = property.indexOf('=');
			if (separator > 0) {
				System.setProperty(property.substring(0, separator), property.substring(separator + 1));
				debug("Applied JVM property: " + property.substring(0, separator) + "="
						+ property.substring(separator + 1));
			} else {
				debug("Ignored malformed " + variableName + " entry: " + property);
			}
		}
	}

	/**
	 * Applies every entry in the properties file beside the launcher as a JVM
	 * system property.
	 *
	 * The legacy LoaderCLIMain read the whole file into system properties, so the
	 * same file entry like "boxlang.home=/opt/boxlang" was a general -D escape
	 * hatch. This restores that behavior for the current launcher.
	 *
	 * Values are applied unconditionally, which matches the legacy loader: the file
	 * wins over properties that are already set. Note that resolveCommandBoxHome still
	 * lets an explicit -CommandBox_home argument take precedence over the file,
	 * because it checks the command line first.
	 *
	 * @param launcherDirectory Directory containing the launcher.
	 * @throws IOException If the properties file cannot be read.
	 */
	private static void applyAdjacentProperties(File launcherDirectory) throws IOException {
		Properties adjacentProperties = loadAdjacentProperties(launcherDirectory);
		for (String propertyName : adjacentProperties.stringPropertyNames()) {
			System.setProperty(propertyName, adjacentProperties.getProperty(propertyName));
			debug("Applied JVM property from adjacent properties file: " + propertyName);
		}
	}

	/**
	 * Resolves the CommandBox home using command-line, adjacent properties,
	 * environment, and default values.
	 *
	 * @param arguments         Launcher arguments.
	 * @param launcherDirectory Directory containing the launcher.
	 * @return Resolved CommandBox home.
	 * @throws IOException If adjacent properties cannot be read.
	 */
	private static File resolveCommandBoxHome(String[] arguments, File launcherDirectory) throws IOException {
		String commandLineHome = findArgumentValue(arguments, COMMANDBOX_HOME_PROPERTY);
		debug("CommandBox home command-line value: " + commandLineHome);
		if (commandLineHome != null) {
			return resolveHome(commandLineHome, launcherDirectory);
		}

		Properties adjacentProperties = loadAdjacentProperties(launcherDirectory);
		debug("Adjacent properties: " + adjacentProperties);
		String propertiesHome = getPropertyIgnoreCase(adjacentProperties, "cli.home");
		if (propertiesHome == null) {
			propertiesHome = getPropertyIgnoreCase(adjacentProperties, COMMANDBOX_HOME_PROPERTY);
		}
		if (propertiesHome != null) {
			return resolveHome(propertiesHome, launcherDirectory);
		}

		String environmentHome = getEnvironmentIgnoreCase(COMMANDBOX_HOME_PROPERTY);
		debug("CommandBox home environment value: " + environmentHome);
		if (environmentHome != null) {
			return resolveHome(environmentHome, launcherDirectory);
		}
		String systemHome = getPropertyIgnoreCase(System.getProperties(), COMMANDBOX_HOME_PROPERTY);
		debug("CommandBox home JVM property value: " + systemHome);
		if (systemHome != null) {
			return resolveHome(systemHome, launcherDirectory);
		}
		String defaultHome = System.getProperty("user.home");
		return defaultHome == null ? launcherDirectory : new File(defaultHome, ".CommandBox");
	}

	/**
	 * Loads the properties file beside the launcher.
	 *
	 * The file is named after the launcher, so box.jar uses box.properties. The legacy
	 * commandbox.properties and cli.properties names are still accepted when the launcher named
	 * file is absent.
	 *
	 * @param launcherDirectory Directory containing the launcher.
	 * @return Loaded properties, or an empty set when no file exists.
	 * @throws IOException If the properties file cannot be read.
	 */
	private static Properties loadAdjacentProperties(File launcherDirectory) throws IOException {
		Properties properties = new Properties();
		File launcherProperties = new File(launcherDirectory, getLauncherStem() + ".properties");
		File commandBoxProperties = new File(launcherDirectory, "commandbox.properties");
		File cliProperties = new File(launcherDirectory, "cli.properties");
		File propertiesFile = launcherProperties.isFile() ? launcherProperties
				: commandBoxProperties.isFile() ? commandBoxProperties : cliProperties;
		debug("Checking properties file: " + launcherProperties.getAbsolutePath());
		debug("Checking properties file: " + commandBoxProperties.getAbsolutePath());
		debug("Checking properties file: " + cliProperties.getAbsolutePath());
		if (propertiesFile.isFile()) {
			debug("Loading properties file: " + propertiesFile.getAbsolutePath());
			try (FileInputStream input = new FileInputStream(propertiesFile)) {
				properties.load(input);
			}
		}
		return properties;
	}

	/**
	 * File name of the launcher without its extension, for example box.
	 *
	 * @return The launcher stem, or "box" when it cannot be determined.
	 */
	private static String getLauncherStem() {
		try {
			File launcher = new File(
					CommandBoxCLIMain.class.getProtectionDomain().getCodeSource().getLocation().toURI());
			String name = launcher.getName();
			int dot = name.lastIndexOf('.');
			return dot > 0 ? name.substring(0, dot) : name;
		} catch (Exception exception) {
			return "box";
		}
	}

	/**
	 * Prefix for the process specific environment variables, derived from the launcher file
	 * name: box -> BOX, commandbox-miniserver -> COMMANDBOX_MINISERVER.
	 *
	 * @return The upper cased prefix.
	 */
	private static String getLauncherEnvPrefix() {
		return getLauncherStem().toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9]", "_");
	}

	/**
	 * Resolves the directory containing the installed BoxLang binaries and JARs.
	 *
	 * @param commandBoxHome Resolved CommandBox home.
	 * @return BoxLang installation home.
	 */
	private static File resolveInstallerInstallHome(File launcherDirectory) throws IOException {
		String environmentHome = getEnvironmentIgnoreCase(BOXLANG_INSTALL_HOME_ENVIRONMENT);
		if (environmentHome != null) {
			return new File(environmentHome);
		}
		Properties adjacentProperties = loadAdjacentProperties(launcherDirectory);
		String configuredHome = getPropertyIgnoreCase(adjacentProperties, BOXLANG_INSTALL_HOME_PROPERTY);
		if (configuredHome != null) {
			return resolveHome(configuredHome, launcherDirectory);
		}
		return getDefaultInstallerInstallHome();
	}

	private static File getDefaultInstallerInstallHome() {
		return isWindows() ? new File("C:\\boxlang") : new File("/usr/local/boxlang");
	}

	/**
	 * Detects BoxLang according to the platform-specific environment and PATH
	 * precedence.
	 *
	 * @return Detected installation, or null when installation is required.
	 * @throws IOException          If PATH lookup cannot be executed.
	 * @throws InterruptedException If PATH lookup is interrupted.
	 */
	private static BoxLangInstallation detectBoxLang(File launcherDirectory) throws IOException, InterruptedException {
		String bvmHome = getEnvironmentIgnoreCase(BVM_HOME_ENVIRONMENT);
		String installHome = getEnvironmentIgnoreCase(BOXLANG_INSTALL_HOME_ENVIRONMENT);
		String boxLangHome = getEnvironmentIgnoreCase(BOXLANG_HOME_ENVIRONMENT);
		String configuredHome = getPropertyIgnoreCase(System.getProperties(), BOXLANG_HOME_PROPERTY);
		String configuredInstallHome = getPropertyIgnoreCase(System.getProperties(), BOXLANG_INSTALL_HOME_PROPERTY);
		Properties adjacentProperties = loadAdjacentProperties(launcherDirectory);
		String adjacentInstallHome = getPropertyIgnoreCase(adjacentProperties, BOXLANG_INSTALL_HOME_PROPERTY);
		debug("BVM_HOME: " + bvmHome);
		debug("BOXLANG_INSTALL_HOME: " + installHome);
		debug("BOXLANG_HOME: " + boxLangHome);
		debug("boxlang.home JVM property: " + configuredHome);
		debug("boxlang.install.home JVM property: " + configuredInstallHome);
		debug("boxlang.install.home adjacent property: " + adjacentInstallHome);

		BoxLangInstallation installation;
		// Check the BVM-managed current installation first because it selects the
		// active BoxLang version.
		if (bvmHome != null) {
			installation = findInstallation(new File(bvmHome, "current/bin"), "BVM_HOME");
			if (installation != null) {
				return installation;
			}
		}
		// Check the explicit install home because it directly identifies the BoxLang
		// installation directory.
		if (installHome != null) {
			installation = findInstallation(new File(installHome, "bin"), "BOXLANG_INSTALL_HOME");
			if (installation != null) {
				return installation;
			}
		}
		// Check the Windows runtime home because its executable lives beside the home
		// subdirectory.
		if (isWindows() && boxLangHome != null) {
			installation = findInstallation(new File(boxLangHome, "../bin"), "BOXLANG_HOME");
			if (installation != null) {
				return installation;
			}
		}
		// Check the configured JVM home because it is an explicit local installation
		// override.
		if (configuredHome != null) {
			File executableDirectory = isWindows() ? new File(configuredHome, "../bin")
					: new File(configuredHome, "bin");
			installation = findInstallation(executableDirectory, "boxlang.home JVM property");
			if (installation != null) {
				return installation;
			}
		}
		// Check the JVM installer-home property because it explicitly identifies a
		// local installation.
		if (configuredInstallHome != null) {
			installation = findInstallation(new File(configuredInstallHome, "bin"), "boxlang.install.home JVM property");
			if (installation != null) {
				return installation;
			}
		}
		// Check the adjacent installer-home property because it configures this
		// launcher installation.
		if (adjacentInstallHome != null) {
			installation = findInstallation(new File(adjacentInstallHome, "bin"), "boxlang.install.home adjacent property");
			if (installation != null) {
				return installation;
			}
		}
		// Check the default install locations before falling back to PATH. When no home is
		// configured the installer writes the runtime to its default install home, and the PATH
		// probe below only finds that installation through the symlinks it created, which requires
		// the directory holding them to be on this process's PATH - not guaranteed for a shell that
		// never sourced the profile the installer updated, for a service, or for another user.
		//
		// These are install homes (the runtime tree containing bin/boxlang and lib), not BoxLang
		// homes: a BoxLang home holds user state and its bin directory only contains the module
		// shim, never the runtime.
		for (File defaultInstallHome : getDefaultInstallHomes(launcherDirectory)) {
			BoxLangInstallation defaultInstallation = findInstallation(new File(defaultInstallHome, "bin"),
					"default install home");
			if (defaultInstallation != null) {
				return defaultInstallation;
			}
		}
		// Check the standard bin directories by absolute path for the same reason: the symlinks are
		// present even when the directory holding them is missing from PATH.
		for (File defaultBinDirectory : getDefaultBinDirectories()) {
			BoxLangInstallation binInstallation = findInstallation(defaultBinDirectory, "default bin directory");
			if (binInstallation != null) {
				return binInstallation;
			}
		}
		// Check PATH last because command lookup starts a child process and is more
		// expensive.
		BoxLangInstallation pathInstallation = findOnPath();
		debug(pathInstallation == null ? "BoxLang was not found on PATH."
				: "BoxLang found on PATH: " + pathInstallation.getExecutable());
		return pathInstallation;
	}

	/**
	 * Default locations where the installer places the BoxLang runtime.
	 *
	 * These are install homes - the tree containing bin/boxlang and lib - not BoxLang homes, which
	 * hold user configuration and only carry the module shim in their bin directory.
	 *
	 * @param launcherDirectory Directory containing the launcher.
	 * @return Install homes to probe, in priority order.
	 * @throws IOException If the launcher's adjacent properties cannot be read.
	 */
	private static List<File> getDefaultInstallHomes(File launcherDirectory) throws IOException {
		List<File> installHomes = new ArrayList<File>();
		// Check both the configured installer destination and the platform default.
		addIfAbsent(installHomes, resolveInstallerInstallHome(launcherDirectory));
		addIfAbsent(installHomes, getDefaultInstallerInstallHome());
		String userHome = System.getProperty("user.home");
		if (userHome == null) {
			return installHomes;
		}
		if (!isWindows()) {
			// The installer uses a user-local home when it runs without root or --system.
			addIfAbsent(installHomes, new File(userHome, ".local/boxlang"));
		}
		// BVM keeps each version in its own directory and points current at the active one, so the
		// same layout is honoured here when BVM_HOME is not exported for this process.
		File bvmHome = new File(userHome, ".bvm");
		addIfAbsent(installHomes, new File(bvmHome, "current"));
		addIfAbsent(installHomes, findNewestVersionHome(new File(bvmHome, "versions")));
		return installHomes;
	}

	/**
	 * Finds the newest version directory beneath a BVM versions directory.
	 *
	 * @param versionsDirectory Directory holding one directory per installed version.
	 * @return Newest version directory, or null when none is present.
	 */
	private static File findNewestVersionHome(File versionsDirectory) {
		File[] versionDirectories = versionsDirectory.listFiles(File::isDirectory);
		if (versionDirectories == null) {
			return null;
		}
		File newest = null;
		for (File versionDirectory : versionDirectories) {
			if (newest == null || compareVersions(versionDirectory.getName(), newest.getName()) > 0) {
				newest = versionDirectory;
			}
		}
		return newest;
	}

	/**
	 * Standard bin directories that hold the launcher symlinks created at install time.
	 *
	 * @return Directories to probe for the platform executable, in priority order.
	 */
	private static List<File> getDefaultBinDirectories() {
		List<File> binDirectories = new ArrayList<File>();
		if (!isWindows()) {
			binDirectories.add(new File("/usr/local/bin"));
			binDirectories.add(new File("/usr/bin"));
			String userHome = System.getProperty("user.home");
			if (userHome != null) {
				binDirectories.add(new File(userHome, ".local/bin"));
			}
		}
		return binDirectories;
	}

	/**
	 * Adds a directory to a probe list unless an equivalent path is already present.
	 *
	 * @param directories Directories to probe.
	 * @param directory   Directory to add.
	 */
	private static void addIfAbsent(List<File> directories, File directory) {
		if (directory == null) {
			return;
		}
		String candidate = directory.getPath();
		for (File existing : directories) {
			if (existing.getPath().equals(candidate)) {
				return;
			}
		}
		directories.add(directory);
	}

	/**
	 * Checks a specific BoxLang installation directory.
	 *
	 * @param binDirectory Directory containing the platform executable.
	 * @param source       Description of the location being checked.
	 * @return Detected installation, or null when the executable is absent.
	 */
	private static BoxLangInstallation findInstallation(File binDirectory, String source) {
		File executable = new File(binDirectory, isWindows() ? "boxlang.bat" : "boxlang");
		debug("Checking " + source + " executable: " + executable.getAbsolutePath());
		return executable.isFile() ? new BoxLangInstallation(executable, source) : null;
	}

	/**
	 * Resolves BoxLang from PATH using the operating system's command lookup
	 * utility.
	 *
	 * @return Detected installation, or null when PATH does not provide BoxLang.
	 * @throws IOException          If the lookup process cannot be started.
	 * @throws InterruptedException If the lookup process is interrupted.
	 */
	private static BoxLangInstallation findOnPath() throws IOException, InterruptedException {
		List<String> command = isWindows() ? Arrays.asList("where.exe", "boxlang")
				: Arrays.asList("sh", "-c", "command -v boxlang");
		debug("Checking PATH with: " + command);
		Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
		String output = new String(readAllBytes(process.getInputStream()), StandardCharsets.UTF_8).trim();
		int exitCode = process.waitFor();
		debug("PATH lookup exit code: " + exitCode + ", output: " + output);
		if (exitCode != 0 || output.isEmpty()) {
			return null;
		}
		File executable = new File(output.split("\\R")[0].trim());
		return executable.isFile() ? new BoxLangInstallation(executable, "PATH") : null;
	}

	/**
	 * Resolves the executable path for a known installer destination.
	 *
	 * @param installHome Installer destination.
	 * @return Platform executable.
	 */
	private static File getExecutable(File installHome) {
		return new File(installHome, isWindows() ? "bin/boxlang.bat" : "bin/boxlang");
	}

	/**
	 * Resolves BoxLang's runtime home for configuration, logs, cache, and modules.
	 *
	 * @param launcherDirectory Directory containing the launcher.
	 * @return BoxLang runtime home.
	 * @throws IOException If adjacent properties cannot be read.
	 */
	private static File resolveBoxLangHome(File launcherDirectory) throws IOException {
		Properties adjacentProperties = loadAdjacentProperties(launcherDirectory);
		String configuredHome = getPropertyIgnoreCase(adjacentProperties, BOXLANG_HOME_PROPERTY);
		debug("boxlang.home property: " + configuredHome);
		if (configuredHome != null) {
			return resolveHome(configuredHome, launcherDirectory);
		}
		String environmentHome = getEnvironmentIgnoreCase(BOXLANG_HOME_ENVIRONMENT);
		debug("BOXLANG_HOME: " + environmentHome);
		if (environmentHome != null) {
			return new File(environmentHome);
		}
		String systemHome = getPropertyIgnoreCase(System.getProperties(), BOXLANG_HOME_PROPERTY);
		debug("boxlang.home JVM property: " + systemHome);
		if (systemHome != null) {
			return resolveHome(systemHome, launcherDirectory);
		}
		String userHome = System.getProperty("user.home");
		return userHome == null ? launcherDirectory : new File(userHome, ".boxlang");
	}

	/**
	 * Resolves a configured path relative to the launcher when it is not absolute.
	 *
	 * @param value             Configured path.
	 * @param launcherDirectory Directory containing the launcher.
	 * @return Resolved path.
	 */
	private static File resolveHome(String value, File launcherDirectory) {
		File home = new File(value);
		return home.isAbsolute() ? home : new File(launcherDirectory, value);
	}

	/**
	 * Finds an equals-form command-line option without regard to case.
	 *
	 * @param arguments Launcher arguments.
	 * @param name      Option name without the leading dash.
	 * @return Option value, or null when absent.
	 */
	private static String findArgumentValue(String[] arguments, String name) {
		String prefix = "-" + name.toLowerCase(Locale.ROOT) + "=";
		for (String argument : arguments) {
			if (argument.toLowerCase(Locale.ROOT).startsWith(prefix)) {
				return argument.substring(prefix.length());
			}
		}
		return null;
	}

	/**
	 * Removes an equals-form bootstrap option before forwarding arguments to
	 * CommandBox.
	 *
	 * @param arguments Launcher arguments.
	 * @param name      Option name without the leading dash.
	 * @return Arguments without the named option.
	 */
	private static String[] removeArgument(String[] arguments, String name) {
		String prefix = "-" + name.toLowerCase(Locale.ROOT) + "=";
		List<String> remainingArguments = new ArrayList<String>();
		for (String argument : arguments) {
			if (!argument.toLowerCase(Locale.ROOT).startsWith(prefix)) {
				remainingArguments.add(argument);
			}
		}
		return remainingArguments.toArray(new String[remainingArguments.size()]);
	}

	/**
	 * Reads an environment variable without regard to case.
	 *
	 * @param name Environment variable name.
	 * @return Environment value, or null when absent.
	 */
	private static String getEnvironmentIgnoreCase(String name) {
		for (Map.Entry<String, String> entry : System.getenv().entrySet()) {
			if (entry.getKey().equalsIgnoreCase(name)) {
				return entry.getValue();
			}
		}
		return null;
	}

	/**
	 * Reads a map-backed property without regard to key case.
	 *
	 * @param properties Properties map.
	 * @param name       Property name.
	 * @return Property value, or null when absent.
	 */
	private static String getPropertyIgnoreCase(Map<?, ?> properties, String name) {
		for (Map.Entry<?, ?> entry : properties.entrySet()) {
			if (entry.getKey().toString().equalsIgnoreCase(name)) {
				return entry.getValue().toString();
			}
		}
		return null;
	}

	/**
	 * Extracts the bundled platform installer and runs it with explicit
	 * noninteractive options.
	 *
	 * @param boxLangInstallHome Directory where the installer places BoxLang
	 *                           binaries and JARs.
	 * @param boxLangHome        Runtime home for BoxLang configuration and user
	 *                           data.
	 * @throws IOException          If extraction, execution, or installation fails.
	 * @throws InterruptedException If the installer process is interrupted.
	 */
	private static void installBoxLang(File boxLangInstallHome, File boxLangHome)
			throws IOException, InterruptedException {
		String resourceName = isWindows() ? "install-boxlang.ps1" : "install-boxlang.sh";
		Path temporaryDirectory = Files.createTempDirectory("commandbox-installer-");
		Path installerDirectory = temporaryDirectory.resolve("installer");
		Path installerPath = installerDirectory.resolve(resourceName);
		try {
			debug("Installer archive resource: " + INSTALLER_ARCHIVE);
			debug("Installer temporary directory: " + temporaryDirectory);
			extractInstallerArchive(installerDirectory);
			if (Files.notExists(installerPath)) {
				throw new IOException("Missing installer script in archive: " + resourceName);
			}
			Path boxLangJar = extractOptionalResource(BOXLANG_JAR, temporaryDirectory);
			Path miniServerJar = extractOptionalResource(MINISERVER_JAR, temporaryDirectory);
			List<String> command = new ArrayList<String>();
			if (isWindows()) {
				command.addAll(Arrays.asList("powershell", "-NoProfile", "-ExecutionPolicy", "Bypass", "-File",
						installerPath.toString()));
			} else {
				command.addAll(Arrays.asList("bash", installerPath.toString()));
			}
			if (boxLangJar != null && miniServerJar != null) {
				command.addAll(Arrays.asList(
						"--force", "--non-interactive", "--without-jre", "--without-commandbox",
						"--boxlang-path", boxLangJar.toString(),
						"--miniserver-path", miniServerJar.toString(),
						"--installer-scripts-path", installerDirectory.toString()));
				debug("Using bundled BoxLang runtime artifacts for offline installation.");
			} else {
				command.addAll(Arrays.asList(
						getBoxLangVersion(), "--non-interactive", "--without-jre", "--without-commandbox",
						"--installer-scripts-path", installerDirectory.toString()));
			}
			ProcessBuilder processBuilder = new ProcessBuilder(command).inheritIO();
			debug("Installer command: " + command);
			debug("Installer BOXLANG_INSTALL_HOME: " + boxLangInstallHome.getAbsolutePath());
			debug("Installer BOXLANG_HOME: " + boxLangHome.getAbsolutePath());
			processBuilder.environment().put("BOXLANG_INSTALL_HOME", boxLangInstallHome.getAbsolutePath());
			processBuilder.environment().put("BOXLANG_HOME", boxLangHome.getAbsolutePath());
			int exitCode = processBuilder.start().waitFor();
			debug("Installer exit code: " + exitCode);
			if (exitCode != 0) {
				throw new IOException("BoxLang installer failed with exit code " + exitCode);
			}
		} finally {
			deleteDirectory(temporaryDirectory);
		}
	}

	/**
	 * Reads the BoxLang version selected when the launcher was built.
	 *
	 * @return The BoxLang version.
	 * @throws IOException If the bundled version resource cannot be read.
	 */
	private static String getBoxLangVersion() throws IOException {
		try (InputStream input = CommandBoxCLIMain.class.getClassLoader().getResourceAsStream(BOXLANG_VERSION)) {
			if (input == null) {
				return "latest";
			}
			return new String(readAllBytes(input), StandardCharsets.UTF_8).trim();
		}
	}

	/**
	 * Determines whether the installed BoxLang should be updated to the bundled
	 * version.
	 *
	 * The installed version is read from version.properties in the BoxLang home.
	 * When the
	 * launcher bundles a BoxLang runtime jar, its manifest implementation version
	 * is the update
	 * target. An update is needed only when the installed version is older than the
	 * bundled one.
	 *
	 * @param boxLangHome BoxLang home directory containing user configuration and
	 *                    version data.
	 * @return True when the installed BoxLang is older than the bundled version.
	 */
	private static boolean shouldUpdateBoxLang(File boxLangHome) {
		String bundledVersion = getBundledBoxLangVersion();
		if (bundledVersion == null) {
			debug("No bundled BoxLang version; skipping update check.");
			return false;
		}
		String installedVersion = getInstalledBoxLangVersion(boxLangHome);
		debug("BoxLang installed version: " + installedVersion + ", bundled version: " + bundledVersion);
		if (installedVersion == null) {
			return true;
		}
		return compareVersions(installedVersion, bundledVersion) < 0;
	}

	/**
	 * Reads the installed BoxLang version from version.properties in the BoxLang
	 * home.
	 *
	 * @param boxLangHome BoxLang home directory.
	 * @return Installed version, or null when the version file is absent or
	 *         unreadable.
	 */
	private static String getInstalledBoxLangVersion(File boxLangHome) {
		try {
			Path versionProperties = boxLangHome.toPath().resolve(BOXLANG_VERSION_PROPERTIES);
			if (!Files.isRegularFile(versionProperties)) {
				debug("BoxLang version.properties not found: " + versionProperties);
				return null;
			}
			Properties properties = new Properties();
			try (InputStream input = Files.newInputStream(versionProperties)) {
				properties.load(input);
			}
			String version = properties.getProperty("version");
			return version == null || version.trim().isEmpty() ? null : version.trim();
		} catch (IOException exception) {
			debug("Unable to read installed BoxLang version: " + exception.getMessage());
			return null;
		}
	}

	/**
	 * Reads the BoxLang version bundled in this launcher from the runtime jar
	 * manifest.
	 *
	 * @return Bundled implementation version, or null when the jar is not bundled
	 *         or unreadable.
	 */
	private static String getBundledBoxLangVersion() {
		Path bundledJar = extractOptionalResourceToTemp(BOXLANG_JAR);
		if (bundledJar == null) {
			return null;
		}
		try (java.util.jar.JarFile jar = new java.util.jar.JarFile(bundledJar.toFile())) {
			java.util.jar.Manifest manifest = jar.getManifest();
			if (manifest == null) {
				return null;
			}
			return manifest.getMainAttributes().getValue("Implementation-Version");
		} catch (IOException exception) {
			debug("Unable to read bundled BoxLang version: " + exception.getMessage());
			return null;
		} finally {
			try {
				Files.deleteIfExists(bundledJar);
			} catch (IOException exception) {
				debug("Unable to remove temporary bundled jar: " + exception.getMessage());
			}
		}
	}

	/**
	 * Extracts a bundled classpath resource to a temporary file.
	 *
	 * @param resourceName Classpath resource name.
	 * @return Extracted temporary path, or null when the resource is absent.
	 */
	private static Path extractOptionalResourceToTemp(String resourceName) {
		try (InputStream input = CommandBoxCLIMain.class.getClassLoader().getResourceAsStream(resourceName)) {
			if (input == null) {
				debug("Optional resource was not bundled: " + resourceName);
				return null;
			}
			Path temporary = Files.createTempFile("commandbox-", ".tmp");
			Files.copy(input, temporary, StandardCopyOption.REPLACE_EXISTING);
			return temporary;
		} catch (IOException exception) {
			debug("Unable to extract bundled resource: " + exception.getMessage());
			return null;
		}
	}

	/**
	 * Copies an optional bundled resource into the installer temporary directory.
	 *
	 * @param resourceName         Classpath resource name.
	 * @param destinationDirectory Temporary installer directory.
	 * @return Extracted path, or null when the resource is not bundled.
	 * @throws IOException If the resource cannot be copied.
	 */
	private static Path extractOptionalResource(String resourceName, Path destinationDirectory) throws IOException {
		try (InputStream input = CommandBoxCLIMain.class.getClassLoader().getResourceAsStream(resourceName)) {
			if (input == null) {
				debug("Optional installer resource was not bundled: " + resourceName);
				return null;
			}
			Path destination = destinationDirectory.resolve(resourceName);
			Files.copy(input, destination, StandardCopyOption.REPLACE_EXISTING);
			debug("Extracted optional installer resource: " + destination);
			return destination;
		}
	}

	/**
	 * Extracts the bundled bx-cli module zip or installs it with BoxLang's module
	 * installer.
	 *
	 * @param boxLangHome       BoxLang runtime home directory.
	 * @param boxLangExecutable Resolved BoxLang executable used to locate its
	 *                          installed scripts.
	 * @throws IOException          If the JAR resource cannot be read or files
	 *                              cannot be written.
	 * @throws InterruptedException If the module installer process is interrupted.
	 */
	private static void extractBxCliModule(Path boxLangHome, File boxLangExecutable)
			throws IOException, InterruptedException {
		Path moduleDir = boxLangHome.resolve("modules/bx-cli");
		if (isModuleCurrent(moduleDir)) {
			debug("bx-cli module is current; skipping extraction: " + moduleDir);
			return;
		}
		try (InputStream input = CommandBoxCLIMain.class.getClassLoader().getResourceAsStream("bx-cli.zip")) {
			if (input == null) {
				installBxCliModule(boxLangHome, boxLangExecutable);
				return;
			}
			try (ZipInputStream zip = new ZipInputStream(input)) {
				ZipEntry entry;
				while ((entry = zip.getNextEntry()) != null) {
					if (entry.isDirectory()) {
						continue;
					}
					Path destination = moduleDir.resolve(entry.getName()).normalize();
					if (!destination.startsWith(moduleDir)) {
						throw new IOException("Invalid bx-cli module entry: " + entry.getName());
					}
					Files.createDirectories(destination.getParent());
					Files.copy(zip, destination, StandardCopyOption.REPLACE_EXISTING);
				}
			}
		}
		debug("bx-cli module extracted to: " + moduleDir);
	}

	/**
	 * Determines whether the installed bx-cli module meets the bundled version.
	 *
	 * The module's box.json version is compared against the version bundled in this
	 * launcher.
	 * The module is current when its version is equal to or newer than the bundled
	 * version.
	 *
	 * @param moduleDir Installed bx-cli module directory.
	 * @return True when the module exists and is not older than the bundled
	 *         version.
	 */
	private static boolean isModuleCurrent(Path moduleDir) {
		Path moduleBoxJson = moduleDir.resolve("box.json");
		if (!Files.isRegularFile(moduleBoxJson)) {
			debug("bx-cli module box.json not found: " + moduleBoxJson);
			return false;
		}
		String installedVersion = readBoxJsonVersion(moduleBoxJson);
		String bundledVersion = getBundledBxCliVersion();
		debug("bx-cli installed version: " + installedVersion + ", bundled version: " + bundledVersion);
		if (installedVersion == null) {
			return false;
		}
		if (bundledVersion == null) {
			return true;
		}
		return compareVersions(installedVersion, bundledVersion) >= 0;
	}

	/**
	 * Reads the version field from a module box.json without a JSON library.
	 *
	 * @param boxJsonPath Module box.json path.
	 * @return Version value, or null when absent or unreadable.
	 */
	private static String readBoxJsonVersion(Path boxJsonPath) {
		try {
			String content = new String(readAllBytes(Files.newInputStream(boxJsonPath)), StandardCharsets.UTF_8);
			int versionIndex = content.indexOf("\"version\"");
			if (versionIndex < 0) {
				versionIndex = content.indexOf("'version'");
			}
			if (versionIndex < 0) {
				return null;
			}
			int colonIndex = content.indexOf(':', versionIndex);
			if (colonIndex < 0) {
				return null;
			}
			int quoteIndex = content.indexOf('"', colonIndex + 1);
			if (quoteIndex < 0) {
				return null;
			}
			int endQuoteIndex = content.indexOf('"', quoteIndex + 1);
			if (endQuoteIndex < 0) {
				return null;
			}
			return content.substring(quoteIndex + 1, endQuoteIndex).trim();
		} catch (IOException exception) {
			debug("Unable to read module box.json: " + boxJsonPath);
			return null;
		}
	}

	/**
	 * Reads the bx-cli version bundled in this launcher.
	 *
	 * @return Bundled version, or null when the resource is unavailable.
	 */
	private static String getBundledBxCliVersion() {
		try (InputStream input = CommandBoxCLIMain.class.getClassLoader().getResourceAsStream("bx-cli-version")) {
			if (input == null) {
				return null;
			}
			return new String(readAllBytes(input), StandardCharsets.UTF_8).trim();
		} catch (IOException exception) {
			return null;
		}
	}

	/**
	 * Compares two semantic version strings numerically per dot-separated segment.
	 *
	 * @param left  Left version.
	 * @param right Right version.
	 * @return Negative when left is older, zero when equal, positive when left is
	 *         newer.
	 */
	private static int compareVersions(String left, String right) {
		String[] leftParts = left.split("[.\\-]");
		String[] rightParts = right.split("[.\\-]");
		int length = Math.max(leftParts.length, rightParts.length);
		for (int index = 0; index < length; index++) {
			int leftValue = index < leftParts.length ? parseVersionSegment(leftParts[index]) : 0;
			int rightValue = index < rightParts.length ? parseVersionSegment(rightParts[index]) : 0;
			if (leftValue != rightValue) {
				return leftValue - rightValue;
			}
		}
		return 0;
	}

	/**
	 * Parses a version segment into an integer, treating non-numeric segments as
	 * zero.
	 *
	 * @param segment Version segment.
	 * @return Numeric value.
	 */
	private static int parseVersionSegment(String segment) {
		StringBuilder digits = new StringBuilder();
		for (int index = 0; index < segment.length(); index++) {
			char character = segment.charAt(index);
			if (Character.isDigit(character)) {
				digits.append(character);
			}
		}
		if (digits.length() == 0) {
			return 0;
		}
		try {
			return Integer.parseInt(digits.toString());
		} catch (NumberFormatException exception) {
			return 0;
		}
	}

	/**
	 * Installs bx-cli through the scripts installed with BoxLang for thin
	 * launchers.
	 */
	private static void installBxCliModule(Path boxLangHome, File boxLangExecutable)
			throws IOException, InterruptedException {
		Path installHome = boxLangExecutable.toPath().toRealPath().getParent().getParent();
		Path scriptDirectory = isWindows() ? installHome.resolve("bin") : installHome.resolve("scripts");
		Path script = scriptDirectory.resolve(isWindows() ? "install-bx-module.ps1" : "install-bx-module.sh");
		if (Files.notExists(script)) {
			throw new IOException("BoxLang module installer was not installed: " + script);
		}
		List<String> command = isWindows()
				? Arrays.asList("powershell", "-NoProfile", "-ExecutionPolicy", "Bypass", "-File", script.toString(),
						"bx-cli")
				: Arrays.asList("sh", script.toString(), "bx-cli");
		ProcessBuilder processBuilder = new ProcessBuilder(command).inheritIO();
		processBuilder.environment().put("BOXLANG_HOME", boxLangHome.toString());
		processBuilder.environment().put("BOXLANG_INSTALL_HOME", installHome.toString());
		int exitCode = processBuilder.start().waitFor();
		if (exitCode != 0) {
			throw new IOException("BoxLang module installer failed with exit code " + exitCode);
		}
		debug("bx-cli module installed to: " + boxLangHome.resolve("modules/bx-cli"));
	}

	/**
	 * Creates the CommandBox executable beside the BoxLang executable exposed on
	 * PATH.
	 *
	 * @param boxLangExecutable The resolved BoxLang executable.
	 * @throws IOException          If the launcher cannot be written.
	 * @throws InterruptedException If PATH lookup is interrupted.
	 */
	private static void createBoxLauncher(File boxLangExecutable) throws IOException, InterruptedException {
		Path boxLangPath = boxLangExecutable.toPath().toRealPath();
		Path launcher = boxLangPath.getParent().resolve(isWindows() ? "box.bat" : "box");
		String executablePath = boxLangPath.toString();
		// Record this launcher in BOXLANG_PROCESS_PATH, leaving an inherited value alone, so the
		// BoxLang launcher can find box.options / box.properties and BOX_OPTS / BOX_PROPS.
		String contents = isWindows()
				? "@echo off\r\n"
						+ "if not defined BOXLANG_PROCESS_PATH set \"BOXLANG_PROCESS_PATH=%~f0\"\r\n"
						+ "\"" + executablePath + "\" cli %*\r\n"
				: "#!/bin/sh\n"
						+ "if [ -z \"${BOXLANG_PROCESS_PATH:-}\" ]; then\n"
						+ "\tBOXLANG_PROCESS_PATH=\"$0\"\n"
						+ "fi\n"
						+ "export BOXLANG_PROCESS_PATH\n"
						+ "exec \"" + executablePath + "\" cli \"$@\"\n";
		Files.write(launcher, contents.getBytes(StandardCharsets.UTF_8));
		if (!isWindows() && !launcher.toFile().setExecutable(true, false)) {
			throw new IOException("Unable to make CommandBox launcher executable: " + launcher);
		}
		if (isWindows()) {
			debug("CommandBox launcher created at: " + launcher);
			return;
		}
		BoxLangInstallation pathInstallation = findOnPath();
		if (pathInstallation != null) {
			Path systemLauncher = pathInstallation.getExecutable().toPath().getParent().resolve("box");
			if (!systemLauncher.equals(launcher)) {
				Files.deleteIfExists(systemLauncher);
				Files.createSymbolicLink(systemLauncher, launcher);
				debug("CommandBox system link created at: " + systemLauncher);
			}
		}
		debug("CommandBox launcher created at: " + launcher);
	}

	/**
	 * Extracts bundled CommandBox configuration and modules into a newly created
	 * home.
	 *
	 * @param commandBoxHome CommandBox home directory.
	 * @throws IOException If the JAR resource cannot be read or contains an unsafe
	 *                     entry.
	 */
	private static void extractSystemModules(Path commandBoxHome) throws IOException {
		Path cfmlDirectory = commandBoxHome.resolve("cfml");
		try (InputStream input = CommandBoxCLIMain.class.getClassLoader().getResourceAsStream(SYSTEM_MODULES_ARCHIVE)) {
			if (input == null) {
				debug("Optional system modules archive was not bundled: " + SYSTEM_MODULES_ARCHIVE);
				return;
			}
			try (ZipInputStream zip = new ZipInputStream(input)) {
				ZipEntry entry;
				while ((entry = zip.getNextEntry()) != null) {
					Path destination = cfmlDirectory.resolve(entry.getName()).normalize();
					if (!destination.startsWith(cfmlDirectory)) {
						throw new IOException("Invalid CommandBox system module entry: " + entry.getName());
					}
					if (entry.isDirectory()) {
						Files.createDirectories(destination);
					} else {
						Files.createDirectories(destination.getParent());
						Files.copy(zip, destination, StandardCopyOption.REPLACE_EXISTING);
					}
				}
			}
		}
		debug("CommandBox system modules extracted to: " + cfmlDirectory.resolve("modules"));
	}

	/**
	 * Loads the installed BoxLang runtime JARs into this JVM and invokes the
	 * BoxLang
	 * runtime directly with the CommandBox CLI module.
	 *
	 * @param executable       BoxLang executable used to locate the installed
	 *                         runtime.
	 * @param boxLangHome      Runtime home for BoxLang configuration and user data.
	 * @param commandBoxHome   CommandBox home resolved by the launcher.
	 * @param arguments        Arguments forwarded to CommandBox.
	 * @param source           Source used to detect the executable.
	 * @param workingDirectory Working directory for the CommandBox session.
	 * @throws Exception If the runtime cannot be loaded or invoked.
	 */
	private static void launchBoxLang(File executable, File boxLangHome, File commandBoxHome, String[] arguments,
			String source, String workingDirectory) throws Exception {
		debug("BoxLang executable candidate: " + executable.getAbsolutePath());
		debug("BoxLang executable source: " + source);
		// Resolve symlinks — PATH may point to a symlink (e.g. /usr/local/bin/boxlang
		// -> /usr/local/boxlang/bin/boxlang) and we need the real install tree.
		File realExecutable = executable.toPath().toRealPath().toFile();
		debug("BoxLang real executable: " + realExecutable.getAbsolutePath());
		// The executable lives in installRoot/bin, so the runtime JARs live in
		// installRoot/lib.
		File installRoot = realExecutable.getParentFile() == null ? null
				: realExecutable.getParentFile().getParentFile();
		File libraryDirectory = installRoot == null ? null : new File(installRoot, "lib");
		File boxLangJar = resolveBoxLangJar(libraryDirectory);
		debug("BoxLang install root: " + (installRoot == null ? "unresolved" : installRoot.getAbsolutePath()));
		debug("BoxLang library directory: "
				+ (libraryDirectory == null ? "unresolved" : libraryDirectory.getAbsolutePath()));
		if (boxLangJar == null) {
			throw new IOException("BoxLang runtime was not installed in: " + libraryDirectory);
		}
		debug("BoxLang runtime jar: " + boxLangJar.getAbsolutePath());
		// Settings previously passed to a child process environment now configure the
		// in-process runtime as system properties.
		System.setProperty(BOXLANG_HOME_PROPERTY, boxLangHome.getAbsolutePath());
		System.setProperty(COMMANDBOX_HOME_PROPERTY, commandBoxHome.getAbsolutePath());
		System.setProperty("cfml.cli.pwd", workingDirectory);
		System.setProperty("COMMANDBOX_INSTALLER_BOOTSTRAP", "true");
		// Only the BoxLang runtime jar is loaded. The mini server jar is installed
		// alongside it in the library directory and must stay off this classpath.
		// The runtime is then invoked directly with the cli module.
		List<URL> jarUrls = new ArrayList<URL>();
		jarUrls.add(boxLangJar.toURI().toURL());
		debug("BoxLang runtime JARs: " + jarUrls);
		URLClassLoader boxLangLoader = new URLClassLoader(jarUrls.toArray(new URL[jarUrls.size()]),
				CommandBoxCLIMain.class.getClassLoader());
		Class<?> boxRunner = Class.forName("ortus.boxlang.runtime.BoxRunner", true, boxLangLoader);
		Method main = boxRunner.getMethod("main", String[].class);
		String[] forwardedArguments = new String[arguments.length + 1];
		forwardedArguments[0] = "module:cli";
		System.arraycopy(arguments, 0, forwardedArguments, 1, arguments.length);
		debug("Invoking BoxRunner in-process with: " + Arrays.toString(forwardedArguments));
		main.invoke(null, (Object) forwardedArguments);
	}

	/**
	 * Selects the BoxLang runtime jar from an installed library directory.
	 *
	 * Candidate jars must contain "boxlang" in their name, compared without regard
	 * to case. The mini server jar also carries that name fragment and is excluded.
	 * When multiple runtime jars are installed, the highest version wins, falling
	 * back to the most recently modified file.
	 *
	 * @param libraryDirectory BoxLang library directory.
	 * @return Runtime jar, or null when no runtime jar is installed.
	 */
	private static File resolveBoxLangJar(File libraryDirectory) {
		if (libraryDirectory == null) {
			return null;
		}
		File[] runtimeJars = libraryDirectory.listFiles((directory, name) -> {
			String lowerCaseName = name.toLowerCase(Locale.ROOT);
			return lowerCaseName.endsWith(".jar")
					&& lowerCaseName.contains("boxlang")
					&& !lowerCaseName.contains("miniserver");
		});
		if (runtimeJars == null || runtimeJars.length == 0) {
			return null;
		}
		Arrays.sort(runtimeJars, CommandBoxCLIMain::compareRuntimeJars);
		return runtimeJars[runtimeJars.length - 1];
	}

	/**
	 * Orders two BoxLang runtime jars so the preferred runtime sorts last.
	 *
	 * An unversioned {@code boxlang.jar} outranks versioned names, then the highest
	 * embedded version wins, and finally the most recently modified file wins.
	 *
	 * @param left  Left jar.
	 * @param right Right jar.
	 * @return Negative when the left jar is preferred less, positive when more.
	 */
	private static int compareRuntimeJars(File left, File right) {
		String leftName = left.getName().toLowerCase(Locale.ROOT);
		String rightName = right.getName().toLowerCase(Locale.ROOT);
		boolean leftUnversioned = leftName.equals(BOXLANG_JAR);
		boolean rightUnversioned = rightName.equals(BOXLANG_JAR);
		if (leftUnversioned != rightUnversioned) {
			return leftUnversioned ? 1 : -1;
		}
		String leftVersion = extractJarVersion(left.getName());
		String rightVersion = extractJarVersion(right.getName());
		if (leftVersion != null && rightVersion != null) {
			int versionComparison = compareVersions(leftVersion, rightVersion);
			if (versionComparison != 0) {
				return versionComparison;
			}
		}
		return Long.compare(left.lastModified(), right.lastModified());
	}

	/**
	 * Extracts the first version-like token from a jar file name.
	 *
	 * @param fileName Jar file name.
	 * @return Version string, or null when the name carries no version.
	 */
	private static String extractJarVersion(String fileName) {
		StringBuilder version = new StringBuilder();
		for (int index = 0; index < fileName.length(); index++) {
			char character = fileName.charAt(index);
			if (Character.isDigit(character)) {
				version.append(character);
			} else if (character == '.' && version.length() > 0) {
				version.append(character);
			} else if (version.length() > 0) {
				break;
			}
		}
		while (version.length() > 0 && version.charAt(version.length() - 1) == '.') {
			version.setLength(version.length() - 1);
		}
		return version.length() == 0 ? null : version.toString();
	}

	/**
	 * Safely extracts the bundled installer archive into a temporary directory.
	 *
	 * @param destinationDirectory Temporary extraction directory.
	 * @throws IOException If the resource is missing or contains an unsafe entry.
	 */
	private static void extractInstallerArchive(Path destinationDirectory) throws IOException {
		debug("Extracting installer archive to: " + destinationDirectory);
		InputStream resource = CommandBoxCLIMain.class.getClassLoader().getResourceAsStream(INSTALLER_ARCHIVE);
		if (resource == null) {
			throw new IOException("Missing launcher resource: " + INSTALLER_ARCHIVE);
		}
		try (InputStream input = resource) {
			Files.createDirectories(destinationDirectory);
			try (ZipInputStream zip = new ZipInputStream(input)) {
				ZipEntry entry;
				while ((entry = zip.getNextEntry()) != null) {
					debug("Extracting installer entry: " + entry.getName());
					Path destination = destinationDirectory.resolve(entry.getName()).normalize();
					if (!destination.startsWith(destinationDirectory)) {
						throw new IOException("Invalid installer archive entry: " + entry.getName());
					}
					if (entry.isDirectory()) {
						Files.createDirectories(destination);
					} else {
						Files.createDirectories(destination.getParent());
						Files.copy(zip, destination, StandardCopyOption.REPLACE_EXISTING);
					}
				}
			}
		}
	}

	/**
	 * Determines whether the current operating system is Windows.
	 *
	 * @return True for Windows platforms.
	 */
	private static boolean isWindows() {
		return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("windows");
	}

	/**
	 * Checks whether the launcher debug flag was supplied.
	 *
	 * @param arguments Launcher arguments.
	 * @return True when {@code -clidebug} is present.
	 */
	private static boolean containsDebugFlag(String[] arguments) {
		for (String argument : arguments) {
			if (argument.equalsIgnoreCase("-clidebug")) {
				return true;
			}
		}
		return false;
	}

	/**
	 * Removes the bootstrap-only debug flag before forwarding arguments to BoxLang.
	 *
	 * @param arguments Launcher arguments.
	 * @return Arguments without {@code -clidebug}.
	 */
	private static String[] removeDebugFlag(String[] arguments) {
		List<String> remainingArguments = new ArrayList<String>();
		for (String argument : arguments) {
			if (!argument.equalsIgnoreCase("-clidebug")) {
				remainingArguments.add(argument);
			}
		}
		return remainingArguments.toArray(new String[remainingArguments.size()]);
	}

	/**
	 * Resolves the working directory from a {@code -cliworkingdir} flag or defaults
	 * to {@code user.dir}.
	 * Supports both {@code -cliworkingdir=/path} and {@code -cliworkingdir /path}
	 * forms.
	 *
	 * @param arguments Launcher arguments.
	 * @return Resolved working directory with a trailing file separator.
	 */
	private static String resolveWorkingDir(String[] arguments) {
		String workingDir = System.getProperty("user.dir");
		for (int i = 0; i < arguments.length; i++) {
			String arg = arguments[i];
			if (arg.equalsIgnoreCase("-cliworkingdir")) {
				if (i + 1 < arguments.length && !arguments[i + 1].startsWith("-")) {
					workingDir = arguments[i + 1];
				}
			} else if (arg.toLowerCase(Locale.ROOT).startsWith("-cliworkingdir=")) {
				workingDir = arg.substring("-cliworkingdir=".length());
			}
		}
		if (!workingDir.endsWith(File.separator)) {
			workingDir += File.separator;
		}
		return workingDir;
	}

	/**
	 * Removes the bootstrap-only working directory flag before forwarding arguments
	 * to BoxLang.
	 *
	 * @param arguments Launcher arguments.
	 * @return Arguments without {@code -cliworkingdir}.
	 */
	private static String[] removeWorkingDir(String[] arguments) {
		List<String> remainingArguments = new ArrayList<String>();
		for (int i = 0; i < arguments.length; i++) {
			String arg = arguments[i];
			if (arg.equalsIgnoreCase("-cliworkingdir")) {
				// Also skip the next argument if it's the value (not another flag)
				if (i + 1 < arguments.length && !arguments[i + 1].startsWith("-")) {
					i++;
				}
			} else if (arg.toLowerCase(Locale.ROOT).startsWith("-cliworkingdir=")) {
				// Skip this argument entirely
			} else {
				remainingArguments.add(arg);
			}
		}
		return remainingArguments.toArray(new String[remainingArguments.size()]);
	}

	/**
	 * Writes diagnostic information when CLI debugging is enabled.
	 *
	 * @param message Diagnostic message.
	 */
	private static void debug(String message) {
		if (debugEnabled) {
			System.out.println("[clidebug] " + message);
		}
	}

	/**
	 * Recursively removes a temporary extraction directory.
	 *
	 * @param directory Directory to remove.
	 * @throws IOException If a directory entry cannot be removed.
	 */
	private static void deleteDirectory(Path directory) throws IOException {
		if (Files.notExists(directory)) {
			return;
		}
		try (Stream<Path> paths = Files.walk(directory)) {
			paths.sorted(Comparator.reverseOrder()).forEach(path -> {
				try {
					Files.deleteIfExists(path);
				} catch (IOException exception) {
					throw new RuntimeException(exception);
				}
			});
		}
	}

	/**
	 * Reads all bytes from an input stream on Java 8.
	 *
	 * @param input Input stream to read.
	 * @return Stream bytes.
	 * @throws IOException If the stream cannot be read.
	 */
	private static byte[] readAllBytes(InputStream input) throws IOException {
		ByteArrayOutputStream output = new ByteArrayOutputStream();
		byte[] buffer = new byte[8192];
		int length;
		while ((length = input.read(buffer)) != -1) {
			output.write(buffer, 0, length);
		}
		return output.toByteArray();
	}

	/**
	 * Describes a detected BoxLang executable and how it was found.
	 */
	private static final class BoxLangInstallation {

		private final File executable;
		private final String source;

		BoxLangInstallation(File executable, String source) {
			this.executable = executable;
			this.source = source;
		}

		private File getExecutable() {
			return executable;
		}

		private String getSource() {
			return source;
		}

	}

}