package org.clyze.utils

import groovy.transform.CompileStatic
import groovy.transform.TupleConstructor
import groovy.util.logging.Log4j
import java.util.concurrent.Executors

@CompileStatic
@Log4j
@TupleConstructor
class Executor {

	static final Closure STDOUT_PRINTER = { String line -> println line }

	File currWorkingDir = new File(".")
	Map<String, String> environment

	boolean isMonitoringEnabled
	long monitoringInterval
	Closure monitorClosure

	private static final class Invocation {
		List<String> command
		File outputFile		
	}

	Executor executeWithRedirectedOutput(List<String> command, File outputFile, Closure outputLineProcessor = STDOUT_PRINTER) {		
		return invoke(new Invocation(command: command, outputFile: outputFile), outputLineProcessor)
	}

	Executor execute(List<String> command, Closure outputLineProcessor = STDOUT_PRINTER) {
		return invoke(new Invocation(command: command), outputLineProcessor)
	}

	private final Executor invoke(Invocation invo, Closure outputLineProcessor) {
		Process process = startProcess(invo.command, invo.outputFile)

		String command = invo.command.join(" ")

		def executorService = Executors.newSingleThreadExecutor()
		// Add a shutdown hook in case the JVM terminates during the execution of the process.
		// The descendants go first: once the process itself is destroyed, its children are
		// reparented to init and can no longer be found through it (e.g. the C++ compiler
		// that a Souffle compilation forks would survive the JVM).
		def shutdownActions = {
			log.debug "Destroying process: $command"
			process.descendants().forEach { ProcessHandle ph -> ph.destroyForcibly() }
			process.destroyForcibly()
			log.debug "Process destroyed: $command"
			executorService.shutdownNow()
		}
		def shutdownThread = new Thread(shutdownActions)
		Runtime.getRuntime().addShutdownHook(shutdownThread)

		// Special handling for macOS.
		try {
			if (isMonitoringEnabled)
				executorService.submit({ doSampling(process) })

			if (OS.macOS && !invo.outputFile) {
				// If there is no output file, read the inputstream before waiting for the process.
				// This is necessary to ensure that the process does not block while the stream having reached its buffer size.
				while (process.isAlive()) {
					try {
						process.inputStream.readLines().each { outputLineProcessor(it.trim()) }
					} catch (IOException ex) {
						// This exception is usually thrown, unless
						// the input stream generated too much information.
						log.debug "Warning: ${ex.message}"
					}
				}
			}
			
			// Wait for process to terminate
			def returnCode = process.waitFor()	
				
			if (invo.outputFile) {
				// If an outputFile is present, read its contents
				invo.outputFile.readLines().each { outputLineProcessor(it.trim()) }
			} else if (!OS.macOS) {
				// Else read the from process stream
				process.inputStream.readLines().each { outputLineProcessor(it.trim()) }
			}

			// Check return code and raise exception at failure indication
			if (returnCode != 0)
				throw new RuntimeException("Command exited with non-zero status:\n $command")

		} catch (e) {
			shutdownActions.call()
			throw e
		} finally {
			executorService.shutdown()
			// The process has ended (or was destroyed above), so the hook is no longer
			// needed; without this, one dead hook thread per command stays registered for
			// the JVM's lifetime. Hooks cannot be removed while the JVM is shutting down,
			// in which case the registered hook does the work anyway.
			try {
				Runtime.runtime.removeShutdownHook(shutdownThread)
			} catch (IllegalStateException ignored) { }
		}
		return this
	}

	Process startProcess(List<String> command, File outputFile=null) {
		def pb = new ProcessBuilder(command)
		pb.directory(currWorkingDir)
		pb.redirectErrorStream(true)
		if (outputFile) {
			pb.redirectOutput(outputFile)
		}
		pb.environment().clear()
		pb.environment().putAll(this.environment)
		pb.start()
	}

	Executor enableMonitor(long monitoringInterval, Closure monitorClosure = null) {
		this.monitoringInterval = monitoringInterval
		this.monitorClosure = monitorClosure
		isMonitoringEnabled = true
		return this
	}

	Executor disableMonitor() {
		isMonitoringEnabled = false
		return this
	}

	void doSampling(Process process) {
		try {
			sample(process)
		} catch (InterruptedException ignored) {
			// Executor shut down (process ended or was destroyed): stop quietly.
		} catch (Throwable t) {
			// The sampling task runs in an executor whose Future is never read,
			// so report failures here or they are lost.
			log.warn "Process monitoring failed: ${t.message ?: t}", t
		}
	}

	// procps "top -p" accepts at most 20 pids.
	private static final int MAX_SAMPLED_PIDS = 20

	/**
	 * Returns the pids to sample: the process itself plus its current
	 * descendants. The process may be a wrapper (e.g., "time" or "timeout")
	 * around the command that actually does the work. If there are too many
	 * descendants for "top", the ones with the largest resident memory are kept.
	 */
	private static List<Long> processTreePids(Process process) {
		List<Long> descendants = process.toHandle().descendants().collect { ProcessHandle h -> h.pid() }
		int room = MAX_SAMPLED_PIDS - 1
		if (descendants.size() > room) {
			// Rank by resident pages (2nd field of /proc/<pid>/statm); unreadable counts as 0.
			Map<Long, Long> rss = [:]
			descendants.each { Long p ->
				try {
					rss[p] = new File("/proc/$p/statm").text.trim().split()[1].toLong()
				} catch (Exception ignored) {
					rss[p] = 0L
				}
			}
			descendants = descendants.sort(false) { Long p -> -rss[p] }.take(room)
		}
		return [process.pid()] + descendants
	}

	private static double toMB(String res) {
		// If RES ends with "g" it's measured in GB, with "t" in TB, with "m" in MB, otherwise in KB. Convert to MB.
		if (res.endsWith("g")) return res[0..-2].toDouble() * 1024
		else if (res.endsWith("t")) return res[0..-2].toDouble() * 1024 * 1024
		else if (res.endsWith("m")) return res[0..-2].toDouble()
		else return res.toDouble() / 1024
	}

	private void sample(Process process) {
		def monitorFile = new File(currWorkingDir, "monitoring.txt")
		def monitorFileLatest = new File(currWorkingDir, "monitoring.latest.txt")
		log.info "Runtime info monitored in $monitorFile.absolutePath (& $monitorFileLatest.absolutePath)"
		monitorFile.withWriter { writer ->
			writer.writeLine "$monitoringInterval"
			while (process.alive) {
				// Sample the whole process tree and report the member with the largest
				// resident memory, so that wrappers (time, timeout, chpst) do not hide
				// the real process. For a single process this is that process.
				List<Long> pids = processTreePids(process)
				startProcess(["top", "-b", "-n", "1", "-p", pids.join(",")]).inputStream.newReader().withReader { reader ->
					Map<String, Object> best = null
					reader.readLines().each { String line ->
						def parts = line.trim().split()
						// Only process rows (not headers) whose first field is one of the sampled pids.
						if (parts.length >= 12 && parts[0].isLong() && pids.contains(parts[0] as long)) {
							Map<String, Object> values = [
									"PID"      : parts[0],
									"USER"     : parts[1],
									"PR"       : parts[2],
									"NI"       : parts[3],
									"VIRT"     : parts[4],
									"RES"      : parts[5],
									"SHR"      : parts[6],
									"S"        : parts[7],
									"CPU_PER"  : parts[8],
									"MEM_PER"  : parts[9],
									"TIME_PLUS": parts[10],
									"COMMAND"  : parts[11]
							]
							values.RES = toMB(values.RES as String)
							if (best == null || (values.RES as double) >= (best.RES as double))
								best = values
						}
					}
					if (best != null) {
						def info = "${best.PID}\t${(best.RES as double).toLong()}MB\t${(best.CPU_PER as String).toDouble()}\t${best.COMMAND}"
						writer.writeLine info
						// Delete previous contents
						monitorFileLatest.withWriter { it.writeLine info }

						monitorClosure?.call best
					}
					null
				}
				Thread.currentThread().sleep(monitoringInterval)
			}
		}
	}
}
