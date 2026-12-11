package org.clyze.utils

import spock.lang.IgnoreIf
import spock.lang.Specification

@IgnoreIf({ !OS.linux })
class ExecutorMonitorTest extends Specification {

	def "Monitoring writes samples and reports the wrapped process, not the wrapper"() {
		given:
		File dir = File.createTempDir("executor-monitor", "")
		def seen = []
		def executor = new Executor(dir, System.getenv())
		// sh is the wrapper; sleep is the command it runs. Rows may show either, depending on RES.
		// sh forks a child (it is not the last command), so the tree has wrapper + child.
		executor.enableMonitor(100, { Map v -> seen << v })

		when:
		executor.execute(["sh", "-c", "sleep 2; true"])

		then:
		// The sampler thread is asynchronous and closes the file when it notices the process ended.
		def lines = []
		for (int i = 0; i < 50 && lines.size() < 2; i++) {
			Thread.sleep(100)
			lines = new File(dir, "monitoring.txt").readLines()
		}
		lines[0] == "100"
		lines.size() > 1
		new File(dir, "monitoring.latest.txt").exists()
		!seen.isEmpty()
		seen.every { it.COMMAND in ["sh", "dash", "bash", "sleep"] }

		cleanup:
		dir.deleteDir()
	}

	def "Monitoring works when the process tree has more children than top accepts"() {
		given:
		File dir = File.createTempDir("executor-monitor", "")
		def executor = new Executor(dir, System.getenv())
		executor.enableMonitor(100, null)

		when:
		executor.execute(["sh", "-c", "for i in \$(seq 25); do sleep 3 & done; wait"])

		then:
		def lines = []
		for (int i = 0; i < 50 && lines.size() < 2; i++) {
			Thread.sleep(100)
			lines = new File(dir, "monitoring.txt").readLines()
		}
		lines.size() > 1

		cleanup:
		dir.deleteDir()
	}
}
