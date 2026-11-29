package org.clyze.input

import groovy.transform.CompileStatic
import groovy.transform.TupleConstructor
import groovy.util.logging.Log4j
import java.nio.file.Paths
import org.apache.commons.io.FileUtils
import org.clyze.utils.JHelper

@CompileStatic
@Log4j
@TupleConstructor
class PlatformManager {

	private static final boolean DEBUG = false

	@SuppressWarnings('unused')
	// static final String ARTIFACTORY_PLATFORMS_URL = "http://centauri.di.uoa.gr:8081/artifactory/Platforms"
    static final String ARTIFACTORY_PLATFORMS_URL = "https://github.com/plast-lab/doop-benchmarks/raw/refs/heads/main/"
	static final Map<String, Set<String>> ARTIFACTS_FOR_PLATFORM = platformArtifacts

	String platformsLib
	// Unused since the SDK stub platforms were removed; kept for the constructor.
	String androidSdkDir
	/* A directory to use for caching generated platform JARs. */
	String cacheDir

	/**
	 * Find the files of an analysis platform.
	 * @param platform      the platform name (such as "java_8")
	 * @param useServer     if true, an external platforms server may be used to download files
	 * @param useLocalJava  a local Java installation to use for retrieving platform files (optional)
	 * @return
	 */
	List<String> find(String platform, boolean useServer = false, String useLocalJava = null) {
        List<String> platformParts = platform.split("_").toList()
        int partsCount = platformParts.size()
        String platformKind = platformParts.get(0)
        String version = partsCount > 1 ? platformParts.get(1) : ""
        String variant = partsCount > 2 ? platformParts.get(2) : ""
		switch (platformKind) {
			case "java":
				// Special case: generate "rt.jar" for Java 9+ from local installation.
				if (useLocalJava) {
					try {
						int javaVersion = Integer.parseInt(version)
						if (javaVersion >= 9) {
							String rtJar = getJava9PlusJar(platform, new File(useLocalJava, 'jmods'), false).canonicalPath
							return [rtJar] as List<String>
						}
					} catch (Exception ex) {
						log.debug "Could not parse Java platform version: ${version}"
					}
				}
				// Every platform JAR carries full debug information, so the
				// "_debug" variants (java_7_debug, java_8_debug) are the plain ones.
				String vVersion = (variant && variant != "debug") ? "${version}_$variant" : version
				return find0(platform, getJavaPlatformPath(platform, vVersion, useServer, useLocalJava))
			case "android":
				def platformSuffix = "platforms/android-${version}"
				List<String> files = find0Platform(platform, platformsLib, variant, platformSuffix)
				if (!allPlatformFilesExist(files) && useServer) {
					log.info "Could not resolve platform '${platform}', trying platforms server: ${ARTIFACTORY_PLATFORMS_URL}"
					files = find0Platform(platform, ARTIFACTORY_PLATFORMS_URL, variant, platformSuffix)
				}
				return files
			default:
				log.debug "Cannot handle platform kind: ${platformKind}"
		}
		return [] as List
	}

	private String getJavaPlatformPath(String platform, String vVersion, boolean useServer, String useJavaPath) {
		// Special case: a Java installation path has been provided.
		if (useJavaPath) {
			File javaPath = new File(useJavaPath)
			if (javaPath.exists()) {
				File releaseFile = new File(javaPath, 'release')
				if (releaseFile.exists()) {
					Properties releaseProps = new Properties()
					releaseProps.load(new FileInputStream(releaseFile.canonicalPath))
					String javaVersion = releaseProps.getProperty('JAVA_VERSION')
					if (javaVersion) {
						javaVersion = javaVersion.trim()
						javaVersion = javaVersion.startsWith('"') ? javaVersion.substring(1) : javaVersion
						javaVersion = javaVersion.endsWith('"') ? javaVersion.substring(0, javaVersion.length() - 1) : javaVersion
						println "Using local Java platform ${javaVersion}"
						try {
							String releaseVer = JHelper.getJavaVersion(javaVersion)
							if (!releaseVer.equals(vVersion))
								log.warn "WARNING: requested Java platform ${vVersion} but local platform is ${releaseVer}"
						} catch (Exception ex) {
							log.warn "WARNING: could not parse Java version: ${javaVersion}"
						}
					}

				}
				return new File(javaPath, 'lib').canonicalPath
			} else
				log.warn "WARNING: Java library does not exist: ${javaPath}"
		}
		// If no platforms library is provided, use the server (or crash if this is not allowed).
		if (platformsLib == null) {
			if (useServer) {
				platformsLib = ARTIFACTORY_PLATFORMS_URL
			} else {
				throw new RuntimeException("ERROR: no platforms library available, cannot find platform '${platform}'.")
			}
		}
		return "${platformsLib}/JREs/jre1.${vVersion}/lib"
	}

	static final List<String> find0Platform(String platform, String platformsLib,
											String variant, String platformSuffix) {
		return find0(platform, "${platformsLib}/Android/${variant}/Android/Sdk/${platformSuffix}")
	}

	static final List<String> find0(String platform, String path) {
		def artifacts = ARTIFACTS_FOR_PLATFORM[platform]
		if (!artifacts)
			throw new RuntimeException("Invalid platform: $platform")
		artifacts.collect { "$path/$it" as String }
	}

	static boolean allPlatformFilesExist(Collection<String> paths) {
		return paths.findAll { !(new File(it)).exists() }.size() == 0
	}

    /**
     * Returns the artifacts for every supported platform.
     */
    static Map<String, Set<String>> getPlatformArtifacts() {

        return [
            // JDKs
            "java_1"                : ["rt.jar"],
            "java_2"                : ["rt.jar"],
            "java_3"                : ["rt.jar"],
            "java_4"                : ["rt.jar", "jce.jar", "jsse.jar"],
            "java_5"                : ["rt.jar", "jce.jar", "jsse.jar"],
            "java_6"                : ["rt.jar", "jce.jar", "jsse.jar"],
            "java_7"                : ["rt.jar", "jce.jar", "jsse.jar", "tools.jar"],
            "java_7_debug"          : ["rt.jar", "jce.jar", "jsse.jar", "tools.jar"],
            "java_8"                : ["rt.jar", "jce.jar", "jsse.jar"],
            "java_8_debug"          : ["rt.jar", "jce.jar", "jsse.jar"],
            "java_8_mini"           : ["rt.jar", "jce.jar", "jsse.jar"],
            // Oracle's JDK 8 (1.8.0_202), with its Oracle-only classes (com.sun.image.codec.jpeg, ...)
            "java_8_oracle"         : ["rt.jar", "jce.jar", "jsse.jar"],
            "java_8_sound-modulo"   : ["rt.jar", "jce.jar", "jsse.jar"],
            "java_9"                : ["rt.jar"],
            "java_10"               : ["rt.jar"],
            "java_11"               : ["rt.jar"],
            "java_12"               : ["rt.jar"],
            "java_13"               : ["rt.jar"],
            "java_14"               : ["rt.jar"],
            "java_15"               : ["rt.jar"],
            "java_16"               : ["rt.jar"],
            "java_17"               : ["rt.jar"],
            "java_18"               : ["rt.jar"],
            "java_19"               : ["rt.jar"],
            "java_20"               : ["rt.jar"],
            "java_21"               : ["rt.jar"],
            "java_22"               : ["rt.jar"],
            "java_23"               : ["rt.jar"],
            "java_24"               : ["rt.jar"],
            "java_25"               : ["rt.jar"],
            "java_26"               : ["rt.jar"],
            "java_27"               : ["rt.jar"],
            // Android: the full framework of API 23-37 (Android 6.0-17), Robolectric's
            // android-all (an AOSP build for the JVM), and jdk-classes-not-in-android.jar, the classes of the
            // Java platform it was built against that android.jar does not define
            // (both written by doop-benchmarks' Android/fetch-android-platforms.sh)
            "android_23_fulljars"   : ["android.jar", "jdk-classes-not-in-android.jar"],
            "android_24_fulljars"   : ["android.jar", "jdk-classes-not-in-android.jar"],
            "android_25_fulljars"   : ["android.jar", "jdk-classes-not-in-android.jar"],
            "android_26_fulljars"   : ["android.jar", "jdk-classes-not-in-android.jar"],
            "android_27_fulljars"   : ["android.jar", "jdk-classes-not-in-android.jar"],
            "android_28_fulljars"   : ["android.jar", "jdk-classes-not-in-android.jar"],
            "android_29_fulljars"   : ["android.jar", "jdk-classes-not-in-android.jar"],
            "android_30_fulljars"   : ["android.jar", "jdk-classes-not-in-android.jar"],
            "android_31_fulljars"   : ["android.jar", "jdk-classes-not-in-android.jar"],
            "android_32_fulljars"   : ["android.jar", "jdk-classes-not-in-android.jar"],
            "android_33_fulljars"   : ["android.jar", "jdk-classes-not-in-android.jar"],
            "android_34_fulljars"   : ["android.jar", "jdk-classes-not-in-android.jar"],
            "android_35_fulljars"   : ["android.jar", "jdk-classes-not-in-android.jar"],
            "android_36_fulljars"   : ["android.jar", "jdk-classes-not-in-android.jar"],
            "android_37_fulljars"   : ["android.jar", "jdk-classes-not-in-android.jar"],
            // Python
            "python_2"              : [],
        ] as Map
    }


	/**
	 * Return a JAR that contains all platform classes from Java 9+ installations.
	 * @param platformId  the name of the platform (such as 'java_9')
	 * @param jmodsDir    the 'jmods' directory of the target Java installation
	 * @param useCached   if true, a cached local version may be used
	 * @return            the path to the platform JAR
	 */
	File getJava9PlusJar(String platformId, File jmodsDir, boolean useCached = true) {
		File rtJar = Paths.get(cacheDir, platformId, 'rt.jar').toFile()
		if (!useCached || !rtJar.exists()) {
			File jarOutDir = rtJar.parentFile
			if (!jarOutDir.exists())
				jarOutDir.mkdirs()
			File tmpDir = File.createTempDir()
			if (!jmodsDir.exists())
				throw new RuntimeException("ERROR: 'jmods' directory does not exist: ${jmodsDir}")
			jmodsDir.eachFile { File f ->
				if (f.name.endsWith('.jmod')) {
					String fPath = f.canonicalPath
					println "Processing: ${fPath}"
					String[] jmodCmd = ['jmod', 'extract', '--dir', tmpDir.canonicalPath, fPath]
					JHelper.runWithOutput(jmodCmd, 'JMOD')
				}
			}
			String rtJarPath = rtJar.canonicalPath
			String[] jarCmd = ['jar', '-cf', rtJarPath, '-C', "${tmpDir}/classes", '.']
			JHelper.runWithOutput(jarCmd, 'JAR')
			println "Generated platform JAR for '${platformId}': ${rtJarPath}"
			FileUtils.deleteQuietly(tmpDir)
		}
		return rtJar
	}
}
